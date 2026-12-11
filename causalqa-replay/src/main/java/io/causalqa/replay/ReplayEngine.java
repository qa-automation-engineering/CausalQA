package io.causalqa.replay;

import io.causalqa.core.*;
import io.causalqa.core.Model.*;
import io.causalqa.scenario.Scenario;
import io.causalqa.scenario.Scenario.*;
import io.causalqa.environment.OwnedLab;
import io.causalqa.fixtures.FixtureMode;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Executes compiled capabilities in a fresh owned JVM. Read-only ready steps may run concurrently. */
public final class ReplayEngine {
    public enum Schedule { SEQUENTIAL, PARALLEL_READS }
    public Run execute(Scenario scenario,FixtureMode mode,Schedule schedule,Duration budget){
        Objects.requireNonNull(scenario);Objects.requireNonNull(mode);Objects.requireNonNull(schedule);if(budget.isZero()||budget.isNegative()||budget.compareTo(Duration.ofMinutes(10))>0)throw new IllegalArgumentException("Run budget must be positive and at most ten minutes");
        String runId=UUID.randomUUID().toString();if(scenario.fixture().equals("recorded"))return new Run(runId,mode.name(),scenario.fixture(),scenario.digest(),scenario.seed(),Outcome.BLOCKED,List.of(),List.of(),"Recorded scenarios can only be compared offline");List<Observation> observations=new ArrayList<>();List<String> completed=new ArrayList<>();Map<String,Map<String,Object>> captured=new HashMap<>();long deadline=System.nanoTime()+budget.toNanos();Outcome outcome=Outcome.COMPLETE;String detail="All compiled steps executed";
        try(OwnedLab lab=OwnedLab.start(scenario.fixture(),mode,scenario.seed());ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor()){
            var remaining=new LinkedHashMap<>(scenario.byId());Set<String> done=new HashSet<>();
            while(!remaining.isEmpty()){
                if(Thread.currentThread().isInterrupted())throw new InterruptedException("Run interrupted");if(System.nanoTime()>=deadline)throw new TimeoutException("Run budget exhausted");
                List<Step> ready=remaining.values().stream().filter(s->done.containsAll(s.depends())).toList();if(ready.isEmpty())throw new IllegalStateException("Compiled graph stalled");
                Step first=ready.getFirst();List<Step> batch=schedule==Schedule.PARALLEL_READS&&first.op().readOnly?ready.stream().filter(s->s.op().readOnly).limit(4).toList():List.of(first);
                Map<String,Future<StepResult>> futures=new LinkedHashMap<>();
                for(Step step:batch){Map<String,Object> args=resolve(step,captured);futures.put(step.id(),executor.submit(()->perform(lab,step,args)));}
                try{
                    for(Step step:batch){long left=deadline-System.nanoTime();if(left<=0)throw new TimeoutException("Run budget exhausted");StepResult result=futures.get(step.id()).get(left,TimeUnit.NANOSECONDS);observations.addAll(result.observations());if(result.status()==503)throw new IOException("Owned fixture dependency unavailable at "+step.id());if(result.status()!=200){outcome=Outcome.INCOMPLETE;detail="Business operation rejected at "+step.id()+" (HTTP "+result.status()+")";break;}captured.put(step.id(),result.output());completed.add(step.id());done.add(step.id());remaining.remove(step.id());}
                }finally{futures.values().forEach(f->{if(!f.isDone())f.cancel(true);});}
                if(outcome!=Outcome.COMPLETE)break;
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();outcome=Outcome.INFRA_ERROR;detail="Execution interrupted";}
        catch(TimeoutException e){outcome=Outcome.INFRA_ERROR;detail="Execution budget exhausted";}
        catch(IOException|ExecutionException|IllegalStateException e){outcome=Outcome.INFRA_ERROR;Throwable cause=e instanceof ExecutionException&&e.getCause()!=null?e.getCause():e;detail="Owned fixture or execution failure: "+cause.getClass().getSimpleName();}
        catch(IllegalArgumentException e){outcome=Outcome.INCOMPLETE;detail="Invalid captured value or fixture response";}
        return new Run(runId,mode.name(),scenario.fixture(),scenario.digest(),scenario.seed(),outcome,observations,completed,detail);
    }
    private Map<String,Object> resolve(Step s,Map<String,Map<String,Object>> captured){Map<String,Object> out=new TreeMap<>();for(var a:s.args().entrySet()){Arg arg=a.getValue();Object v;if(arg.reference()){var values=captured.get(arg.fromStep());if(values==null||!values.containsKey(arg.field()))throw new IllegalArgumentException("Missing capture");v=values.get(arg.field());}else v=arg.literal();io.causalqa.scenario.Compiler.validateLiteral(a.getKey(),v,s.op().inputs.get(a.getKey()));out.put(a.getKey(),v);}return Collections.unmodifiableMap(out);}
    private record StepResult(int status,Map<String,Object> output,List<Observation> observations){}
    private StepResult perform(OwnedLab lab,Step s,Map<String,Object> args)throws IOException,InterruptedException{
        var response=lab.invoke(s.op(),args);var body=Json.map(response.body());String id=s.id();List<String> parents=s.depends().stream().map(x->x+":http").toList();List<Observation> obs=new ArrayList<>();
        // HTTP envelope is real. Projections are separated by their service-owned fields.
        obs.add(new Observation(id+":http",id,"gateway",Kind.HTTP,parents,Json.obj("status",response.status(),"body",s.op()==Op.SNAPSHOT&&response.status()==200?Json.obj("available",true):body),true));
        if(response.status()==200&&s.op()==Op.SNAPSHOT){for(String name:List.of("aggregate","resource","ledger","notification")){Object value=Json.at(body,"/"+name);obs.add(new Observation(id+":"+name,id,name,Kind.PROJECTION,List.of(id+":http"),value==Json.MISSING?null:value,value!=Json.MISSING));}}
        if(response.status()==200&&s.op()==Op.EVENTS){Object types=Json.at(body,"/types");obs.add(new Observation(id+":events",id,"event-journal",Kind.EVENT,List.of(id+":http"),types==Json.MISSING?null:types,types!=Json.MISSING));}
        return new StepResult(response.status(),body,List.copyOf(obs));
    }
}
