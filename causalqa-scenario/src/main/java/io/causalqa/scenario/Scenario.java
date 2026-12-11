package io.causalqa.scenario;

import io.causalqa.core.Json;
import io.causalqa.core.Model;
import java.util.*;

/** Typed finite DSL. Operations are logical capabilities, not URLs or scripts. */
public record Scenario(String name,String fixture,long seed,List<Step> steps,Map<String,Object> source) {
    public enum Type { INTEGER, STRING, BOOLEAN }
    public enum Op {
        CREATE(Map.of("units",Type.INTEGER,"price",Type.INTEGER),Map.of("id",Type.STRING),false),
        ADJUST(Map.of("id",Type.STRING,"units",Type.INTEGER),Map.of(),false),
        CONFIRM(Map.of("id",Type.STRING),Map.of(),false),
        RENEW(Map.of("id",Type.STRING,"key",Type.STRING),Map.of(),false),
        CANCEL(Map.of("id",Type.STRING),Map.of(),false),
        CHANGE_PLAN(Map.of("id",Type.STRING,"price",Type.INTEGER,"key",Type.STRING),Map.of(),false),
        SUSPEND(Map.of("id",Type.STRING),Map.of(),false),
        RESTORE(Map.of("id",Type.STRING),Map.of(),false),
        VIEW(Map.of("id",Type.STRING),Map.of(),true),
        SNAPSHOT(Map.of("id",Type.STRING),Map.of(),true),
        EVENTS(Map.of("id",Type.STRING),Map.of(),true),
        CATALOG(Map.of(),Map.of(),true),
        OBSERVE(Map.of("source",Type.STRING,"component",Type.STRING),Map.of(),true);
        public final Map<String,Type> inputs,outputs; public final boolean readOnly;
        Op(Map<String,Type> inputs,Map<String,Type> outputs,boolean readOnly){this.inputs=inputs;this.outputs=outputs;this.readOnly=readOnly;}
    }
    public record Arg(Object literal,String fromStep,String field) {
        public boolean reference(){return fromStep!=null;}
        public Object json(){return reference()?Json.obj("ref",fromStep+"."+field):literal;}
    }
    public record Step(String id,Op op,List<String> depends,Map<String,Arg> args,boolean required) {
        public Step {Model.identifier(id);depends=List.copyOf(depends);args=Map.copyOf(args);Objects.requireNonNull(op);}
        public Map<String,Object> json(){var m=new TreeMap<String,Object>();args.forEach((k,v)->m.put(k,v.json()));return Json.obj("id",id,"op",op.name(),"depends",depends,"args",m,"required",required);}
    }
    public Scenario {Model.identifier(name);if(!Set.of("orders","subscriptions","recorded").contains(fixture))throw new IllegalArgumentException("Unknown scenario fixture");steps=List.copyOf(steps);source=Json.map(Json.freeze(source));}
    public String digest(){return Json.digest(source);}
    public Map<String,Step> byId(){var out=new LinkedHashMap<String,Step>();steps.forEach(s->out.put(s.id(),s));return Collections.unmodifiableMap(out);}
    public Scenario subset(Set<String> ids){return Compiler.compile(Json.obj("schemaVersion",1,"name",name,"fixture",fixture,"seed",seed,"steps",steps.stream().filter(s->ids.contains(s.id())).map(Step::json).toList()));}
}
