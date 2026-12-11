package io.causalqa.minimizer;

import io.causalqa.core.Json;
import io.causalqa.scenario.Scenario;
import io.causalqa.scenario.Compiler;
import io.causalqa.classification.Policy;
import io.causalqa.classification.ComparisonEngine.Comparison;
import io.causalqa.classification.ComparisonEngine.Status;
import java.time.Duration;
import java.util.*;

/** Dependency-closed delta debugging. Only an observed matching signature is accepted. */
public final class FailureMinimizer {
    @FunctionalInterface public interface Trial {Comparison execute(Scenario scenario,Policy policy,Duration remaining);}
    public record Attempt(List<String> steps,String status,boolean reproduced,boolean complete){public Object json(){return Json.obj("steps",steps,"status",status,"reproduced",reproduced,"complete",complete);}}
    public record Result(Scenario scenario,Policy policy,String signature,int originalSteps,List<Attempt> attempts,boolean reproduced,boolean budgetExhausted,boolean oneMinimal){public Object json(){return Json.obj("scenario",scenario.source(),"policy",policy.source(),"signature",signature,"originalSteps",originalSteps,"reducedSteps",scenario.steps().size(),"attempts",attempts.stream().map(Attempt::json).toList(),"reproduced",reproduced,"budgetExhausted",budgetExhausted,"oneMinimal",oneMinimal);}}
    public Result minimize(Scenario full,Policy policy,String signature,int maxTrials,Duration budget,Trial trial){
        Objects.requireNonNull(signature);if(signature.isBlank()||maxTrials<1||maxTrials>100||budget.isZero()||budget.isNegative()||budget.compareTo(Duration.ofMinutes(10))>0)throw new IllegalArgumentException("Invalid minimization budget");long end=System.nanoTime()+budget.toNanos();List<Attempt> attempts=new ArrayList<>();Set<String> keep=new TreeSet<>(full.byId().keySet());Set<String> required=new HashSet<>();full.steps().stream().filter(Scenario.Step::required).forEach(s->required.add(s.id()));
        if(signature.startsWith("invariant|")){String id=signature.substring("invariant|".length());var rule=policy.invariants().stream().filter(r->r.id().equals(id)).findFirst().orElseThrow(()->new IllegalArgumentException("Unknown invariant signature"));for(String obs:rule.dependencies())required.add(stepOf(obs));}else{String obs=signature.split("\\|",-1)[0];if(!Policy.expected(full).contains(obs))throw new IllegalArgumentException("Unknown observation signature");required.add(stepOf(obs));}
        Set<String> mandatory=Compiler.closure(full,required);var first=run(full,policy,signature,trial,end,attempts);if(!first)return new Result(full,policy,signature,full.steps().size(),List.copyOf(attempts),false,false,false);
        int partitions=2;boolean minimal=false;
        while(attempts.size()<maxTrials&&System.nanoTime()<end){List<String> removable=keep.stream().filter(x->!mandatory.contains(x)).toList();if(removable.isEmpty()){minimal=true;break;}int chunk=(removable.size()+partitions-1)/partitions;boolean improved=false;
            for(int i=0;i<removable.size()&&attempts.size()<maxTrials&&System.nanoTime()<end;i+=chunk){Set<String> next=new TreeSet<>(keep);next.removeAll(removable.subList(i,Math.min(i+chunk,removable.size())));
                // Remove dependent optional steps when their prerequisites are removed.
                boolean changed;do{changed=false;for(var s:full.steps())if(next.contains(s.id())&&!next.containsAll(s.depends())){next.remove(s.id());changed=true;}}while(changed);
                if(next.equals(keep)||!next.containsAll(mandatory))continue;Scenario sub=full.subset(next);Policy p=policy.subset(sub);if(run(sub,p,signature,trial,end,attempts)){keep=next;partitions=Math.max(2,partitions-1);improved=true;break;}}
            if(improved)continue;if(partitions>=removable.size()){minimal=true;break;}partitions=Math.min(removable.size(),partitions*2);
        }
        Scenario finalScenario=full.subset(keep);Policy finalPolicy=policy.subset(finalScenario);
        boolean exhausted=attempts.size()>=maxTrials||System.nanoTime()>=end;
        // A budget stop is not proof that every remaining single deletion was tried.
        boolean oneMinimal=minimal&&!exhausted&&attempts.stream().allMatch(a->a.reproduced()||a.complete()&&Set.of("PASS","EXPECTED_CHANGE","REGRESSION").contains(a.status()));
        return new Result(finalScenario,finalPolicy,signature,full.steps().size(),List.copyOf(attempts),true,exhausted,oneMinimal);
    }
    private static String stepOf(String observation){int i=observation.indexOf(':');if(i<=0)throw new IllegalArgumentException("Invalid observation identity");return observation.substring(0,i);}
    private static boolean run(Scenario s,Policy p,String signature,Trial trial,long end,List<Attempt> attempts){long left=end-System.nanoTime();if(left<=0)return false;Comparison c=trial.execute(s,p,Duration.ofNanos(left));boolean matched=c.status()==Status.REGRESSION&&c.signatures().contains(signature);attempts.add(new Attempt(s.steps().stream().map(Scenario.Step::id).toList(),c.status().name(),matched,c.complete()));return matched;}
}
