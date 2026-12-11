package io.causalqa.scenario;

import io.causalqa.core.Json;
import io.causalqa.core.Model;
import java.util.*;
import static io.causalqa.scenario.Scenario.*;

/** Compiles and validates dependencies before executing any operation. */
public final class Compiler {
    private Compiler() {}
    public static Scenario compile(Object input){
        Map<String,Object> doc=Json.map(Json.freeze(input));Json.keys(doc,Set.of("schemaVersion","name","fixture","seed","steps"));
        if(Json.integer(Json.need(doc,"schemaVersion"))!=1)throw new IllegalArgumentException("Unsupported DSL version");
        String name=Json.str(Json.need(doc,"name")),fixture=Json.str(Json.need(doc,"fixture"));Model.identifier(name);
        long seed=Json.longValue(Json.need(doc,"seed"));if(seed<0)throw new IllegalArgumentException("Seed must be nonnegative");
        List<Object> inputSteps=Json.list(Json.need(doc,"steps"));if(inputSteps.isEmpty()||inputSteps.size()>500)throw new IllegalArgumentException("Expected 1..500 steps");
        Map<String,Step> steps=new LinkedHashMap<>();
        for(Object raw:inputSteps){var m=Json.map(raw);Json.keys(m,Set.of("id","op","depends","args","required"));String id=Json.str(Json.need(m,"id"));Model.identifier(id);if(id.contains(".")||id.contains(":"))throw new IllegalArgumentException("Step id cannot contain dot or colon");Op op=Op.valueOf(Json.str(Json.need(m,"op")));if((op==Op.OBSERVE)!=fixture.equals("recorded"))throw new IllegalArgumentException("Recorded scenarios accept only OBSERVE operations");if(Set.of(Op.RENEW,Op.CHANGE_PLAN,Op.SUSPEND,Op.RESTORE).contains(op)&&!fixture.equals("subscriptions"))throw new IllegalArgumentException("Operation requires subscriptions fixture");
            List<String> deps=Json.list(m.getOrDefault("depends",List.of())).stream().map(Json::str).toList();if(new HashSet<>(deps).size()!=deps.size()||deps.contains(id))throw new IllegalArgumentException("Invalid dependencies: "+id);deps.forEach(Model::identifier);
            var args=Json.map(Json.need(m,"args"));if(!args.keySet().equals(op.inputs.keySet()))throw new IllegalArgumentException("Incorrect arguments: "+id);
            Map<String,Arg> parsed=new TreeMap<>();for(var a:args.entrySet()){Object value=a.getValue();Arg arg;if(value instanceof Map<?,?>){var ref=Json.map(value);Json.keys(ref,Set.of("ref"));String[] parts=Json.str(Json.need(ref,"ref")).split("\\.",-1);if(parts.length!=2||parts[0].isBlank()||parts[1].isBlank())throw new IllegalArgumentException("Invalid reference: "+id);arg=new Arg(null,parts[0],parts[1]);}else{validateLiteral(a.getKey(),value,op.inputs.get(a.getKey()));arg=new Arg(value,null,null);}parsed.put(a.getKey(),arg);}
            if(op==Op.OBSERVE){if(parsed.values().stream().anyMatch(Arg::reference))throw new IllegalArgumentException("Recorded descriptors must be literals");Model.Kind.valueOf(Json.str(parsed.get("source").literal()));Model.identifier(Json.str(parsed.get("component").literal()));}
            Step step=new Step(id,op,deps,parsed,Json.bool(m.getOrDefault("required",true)));if(steps.putIfAbsent(id,step)!=null)throw new IllegalArgumentException("Duplicate step: "+id);
        }
        Map<String,Integer> indegree=new HashMap<>();Map<String,List<String>> children=new HashMap<>();for(Step s:steps.values()){indegree.put(s.id(),s.depends().size());for(String dep:s.depends()){if(!steps.containsKey(dep))throw new IllegalArgumentException("Unknown dependency: "+dep);children.computeIfAbsent(dep,x->new ArrayList<>()).add(s.id());}}
        PriorityQueue<String> queue=new PriorityQueue<>();indegree.forEach((id,d)->{if(d==0)queue.add(id);});List<Step> order=new ArrayList<>();Map<String,Set<String>> ancestors=new HashMap<>();
        while(!queue.isEmpty()){String id=queue.remove();Step s=steps.get(id);Set<String> seen=new HashSet<>();for(String dep:s.depends()){seen.add(dep);seen.addAll(ancestors.get(dep));}ancestors.put(id,Set.copyOf(seen));order.add(s);for(String child:children.getOrDefault(id,List.of()))if(indegree.merge(child,-1,Integer::sum)==0)queue.add(child);}
        if(order.size()!=steps.size())throw new IllegalArgumentException("Cyclic scenario dependencies");
        for(Step s:order)for(var a:s.args().entrySet())if(a.getValue().reference()){Arg ref=a.getValue();Step owner=steps.get(ref.fromStep());if(owner==null||!ancestors.get(s.id()).contains(owner.id()))throw new IllegalArgumentException("Reference lacks dependency: "+s.id());if(owner.op().outputs.get(ref.field())!=s.op().inputs.get(a.getKey()))throw new IllegalArgumentException("Unknown or incompatible reference: "+s.id());}
        // Two independent mutations of a shared logical aggregate are ambiguous. Require a causal dependency.
        for(int i=0;i<order.size();i++)for(int j=i+1;j<order.size();j++){Step a=order.get(i),b=order.get(j);Arg x=a.args().get("id"),y=b.args().get("id");if(x!=null&&x.equals(y)&&(!a.op().readOnly||!b.op().readOnly)&&!ancestors.get(b.id()).contains(a.id()))throw new IllegalArgumentException("Unordered shared-aggregate access: "+a.id()+", "+b.id());}
        return new Scenario(name,fixture,seed,order,Json.obj("schemaVersion",1,"name",name,"fixture",fixture,"seed",seed,"steps",order.stream().map(Step::json).toList()));
    }
    public static void validateLiteral(String name,Object value,Type type){switch(type){case INTEGER->{int n=Json.integer(value);int max=name.equals("price")?1000000:1000;if(n<1||n>max)throw new IllegalArgumentException("Out-of-range "+name);}case STRING->{String s=Json.str(value);if(!s.matches("[A-Za-z0-9_-]{1,80}"))throw new IllegalArgumentException("Invalid string "+name);}case BOOLEAN->Json.bool(value);}}
    public static Set<String> closure(Scenario scenario,Set<String> keep){Map<String,Step> byId=scenario.byId();Set<String> result=new HashSet<>();Deque<String> pending=new ArrayDeque<>(keep);while(!pending.isEmpty()){String id=pending.pop();if(!result.add(id))continue;Step step=byId.get(id);if(step==null)throw new IllegalArgumentException("Unknown step");pending.addAll(step.depends());}return Set.copyOf(result);}
}
