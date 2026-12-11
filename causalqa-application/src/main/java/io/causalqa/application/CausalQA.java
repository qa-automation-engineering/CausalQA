package io.causalqa.application;

import io.causalqa.core.*;
import io.causalqa.core.Model.Run;
import io.causalqa.classification.*;
import io.causalqa.classification.ComparisonEngine.Comparison;
import io.causalqa.classification.ComparisonEngine.Status;
import io.causalqa.evidence.EvidenceStore;
import io.causalqa.fixtures.FixtureMode;
import io.causalqa.minimizer.FailureMinimizer;
import io.causalqa.plans.DemoPlans;
import io.causalqa.replay.ReplayEngine;
import io.causalqa.scenario.Scenario;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.*;

/** Use cases are shared by the CLI and the local browser application. */
public final class CausalQA {
    public record Pair(Run baseline,Run candidate,Comparison comparison){}
    public enum EnvironmentMode { SEQUENTIAL, PARALLEL }
    private final ReplayEngine replay=new ReplayEngine();
    private final ComparisonEngine comparator=new ComparisonEngine();
    public Pair compare(Scenario scenario,Policy policy,FixtureMode candidate,EnvironmentMode mode,Duration budget){
        if(budget.isNegative()||budget.isZero()||budget.compareTo(Duration.ofMinutes(10))>0)throw new IllegalArgumentException("Invalid comparison budget");
        Run a,b;long deadline=System.nanoTime()+budget.toNanos();
        if(mode==EnvironmentMode.SEQUENTIAL){a=replay.execute(scenario,FixtureMode.CLEAN,ReplayEngine.Schedule.SEQUENTIAL,budget);long left=deadline-System.nanoTime();if(left<=0){b=new Run(java.util.UUID.randomUUID().toString(),candidate.name(),scenario.fixture(),scenario.digest(),scenario.seed(),Model.Outcome.BLOCKED,java.util.List.of(),java.util.List.of(),"Pair budget exhausted before candidate");}else b=replay.execute(scenario,candidate,ReplayEngine.Schedule.PARALLEL_READS,Duration.ofNanos(left));}
        else try(ExecutorService pool=Executors.newVirtualThreadPerTaskExecutor()){
            var fa=pool.submit(()->replay.execute(scenario,FixtureMode.CLEAN,ReplayEngine.Schedule.PARALLEL_READS,budget));var fb=pool.submit(()->replay.execute(scenario,candidate,ReplayEngine.Schedule.PARALLEL_READS,budget));
            try{a=fa.get();b=fb.get();}catch(InterruptedException e){fa.cancel(true);fb.cancel(true);Thread.currentThread().interrupt();throw new IllegalStateException("Comparison interrupted",e);}catch(ExecutionException e){fa.cancel(true);fb.cancel(true);throw new IllegalStateException("Comparison task failed",e);}
        }
        return new Pair(a,b,comparator.compare(scenario,policy,a,b));
    }
    public EvidenceStore.Bundle execute(EvidenceStore store,Scenario scenario,Policy policy,FixtureMode candidate,EnvironmentMode mode,Duration budget)throws IOException{
        Pair p=compare(scenario,policy,candidate,mode,budget);return store.save(scenario,policy,p.baseline(),p.candidate());
    }
    public EvidenceStore.Bundle demo(EvidenceStore store,String fixture,FixtureMode candidate,long seed,EnvironmentMode mode)throws IOException {var plan=DemoPlans.standard(fixture,seed);return execute(store,plan.scenario(),plan.policy(),candidate,mode,Duration.ofSeconds(90));}
    public record Minimization(FailureMinimizer.Result result,EvidenceStore.Bundle verified){public Object json(){return Json.obj("minimization",result.json(),"verifiedBundle",verified==null?null:verified.id(),"verifiedSignature",verified!=null&&verified.comparison().signatures().contains(result.signature()));}}
    public Minimization minimize(EvidenceStore store,EvidenceStore.Bundle bundle,String signature,int maxTrials,Duration budget)throws IOException {
        if(bundle.scenario().fixture().equals("recorded")||!bundle.baseline().version().equals("CLEAN")||bundle.comparison().status()!=Status.REGRESSION||!bundle.comparison().signatures().contains(signature))throw new IllegalArgumentException("Minimization requires a reproducible owned-fixture regression and an observed signature");
        FixtureMode mode=FixtureMode.valueOf(bundle.candidate().version());long deadline=System.nanoTime()+budget.toNanos();
        var r=new FailureMinimizer().minimize(bundle.scenario(),bundle.policy(),signature,maxTrials,budget,(s,p,left)->compare(s,p,mode,EnvironmentMode.SEQUENTIAL,left).comparison());
        EvidenceStore.Bundle verified=null;long left=deadline-System.nanoTime();if(r.reproduced()&&left>0){Pair pair=compare(r.scenario(),r.policy(),mode,EnvironmentMode.SEQUENTIAL,Duration.ofNanos(left));if(pair.comparison().status()==Status.REGRESSION&&pair.comparison().signatures().contains(signature))verified=store.save(r.scenario(),r.policy(),pair.baseline(),pair.candidate());}
        return new Minimization(r,verified);
    }
    public static int exitCode(Comparison c){return switch(c.status()){case PASS,EXPECTED_CHANGE->c.releaseAllowed()?0:3;case REGRESSION->2;case FLAKY,INCONCLUSIVE,BLOCKED->3;case INFRA_ERROR->4;};}
}
