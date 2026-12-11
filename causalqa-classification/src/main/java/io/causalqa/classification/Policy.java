package io.causalqa.classification;

import io.causalqa.core.*;
import io.causalqa.core.Model.Run;
import io.causalqa.scenario.Scenario;
import io.causalqa.diff.SemanticDiff.Rule;
import io.causalqa.invariants.InvariantEngine;
import java.util.*;

/** Comparison rules have an exact observation identity and JSON pointer. */
public record Policy(Map<String,List<Rule>> normalization,List<InvariantEngine.Rule> invariants,Map<String,Object> source) {
    public Policy {var copy=new TreeMap<String,List<Rule>>();normalization.forEach((k,v)->{Model.identifier(k);copy.put(k,List.copyOf(v));});normalization=Collections.unmodifiableMap(copy);invariants=List.copyOf(invariants);source=Json.map(Json.freeze(source));if(invariants.stream().map(InvariantEngine.Rule::id).distinct().count()!=invariants.size())throw new IllegalArgumentException("Duplicate invariant");}
    public static Policy compile(Scenario scenario,Object v){var m=Json.map(Json.freeze(v));Json.keys(m,Set.of("schemaVersion","normalization","invariants"));if(Json.integer(Json.need(m,"schemaVersion"))!=1)throw new IllegalArgumentException("Unsupported policy version");Set<String> expected=expected(scenario);var map=new TreeMap<String,List<Rule>>();for(var e:Json.map(Json.need(m,"normalization")).entrySet()){if(!expected.contains(e.getKey()))throw new IllegalArgumentException("Rule references unknown observation: "+e.getKey());List<Rule> rules=Json.list(e.getValue()).stream().map(Rule::from).toList();new io.causalqa.diff.SemanticDiff(rules);map.put(e.getKey(),rules);}
        var rules=Json.list(Json.need(m,"invariants")).stream().map(InvariantEngine.Rule::from).toList();if(rules.size()>1000)throw new IllegalArgumentException("Too many invariants");for(var r:rules)if(!expected.containsAll(r.dependencies()))throw new IllegalArgumentException("Invariant references unknown observation: "+r.id());
        return new Policy(map,rules,Json.obj("schemaVersion",1,"normalization",map.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,e->e.getValue().stream().map(Rule::json).toList())),"invariants",rules.stream().map(InvariantEngine.Rule::json).toList()));}
    public static Set<String> expected(Scenario scenario){Set<String> ids=new TreeSet<>();for(var s:scenario.steps()){if(s.op()==Scenario.Op.OBSERVE){ids.add(s.id()+":recorded");continue;}ids.add(s.id()+":http");if(s.op()==Scenario.Op.SNAPSHOT)for(String n:List.of("aggregate","resource","ledger","notification"))ids.add(s.id()+":"+n);if(s.op()==Scenario.Op.EVENTS)ids.add(s.id()+":events");}return Collections.unmodifiableSet(ids);}
    public static boolean provenance(Scenario scenario,Run run){
        Map<String,Scenario.Step> steps=scenario.byId();
        for(var o:run.observations()){
            var step=steps.get(o.step());if(step==null||!o.id().startsWith(step.id()+":"))return false;
            if(step.op()==Scenario.Op.OBSERVE){if(!o.id().equals(step.id()+":recorded")||o.kind()!=Model.Kind.valueOf(Json.str(step.args().get("source").literal()))||!o.component().equals(step.args().get("component").literal())||!new TreeSet<>(o.parents()).equals(new TreeSet<>(step.depends().stream().map(d->d+":recorded").toList())))return false;}
            else if(o.id().equals(step.id()+":http")){if(o.kind()!=Model.Kind.HTTP||!o.component().equals("gateway")||!new TreeSet<>(o.parents()).equals(new TreeSet<>(step.depends().stream().map(d->d+":http").toList())))return false;}
            else if(o.id().equals(step.id()+":events")){if(step.op()!=Scenario.Op.EVENTS||o.kind()!=Model.Kind.EVENT||!o.component().equals("event-journal")||!o.parents().equals(List.of(step.id()+":http")))return false;}
            else {String component=o.id().substring(step.id().length()+1);if(step.op()!=Scenario.Op.SNAPSHOT||!Set.of("aggregate","resource","ledger","notification").contains(component)||o.kind()!=Model.Kind.PROJECTION||!o.component().equals(component)||!o.parents().equals(List.of(step.id()+":http")))return false;}
        }return true;
    }
    public String digest(){return Json.digest(source);}
    public Policy subset(Scenario sub){Set<String> ids=expected(sub);Map<String,Object> rules=new TreeMap<>();normalization.forEach((k,v)->{if(ids.contains(k))rules.put(k,v.stream().map(Rule::json).toList());});return compile(sub,Json.obj("schemaVersion",1,"normalization",rules,"invariants",invariants.stream().filter(r->ids.containsAll(r.dependencies())).map(InvariantEngine.Rule::json).toList()));}
}
