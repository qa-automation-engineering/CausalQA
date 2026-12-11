package io.causalqa.invariants;

import io.causalqa.core.Json;
import io.causalqa.core.Model.*;
import java.math.BigDecimal;
import java.util.*;

/** Explicit typed expression tree. No code evaluation; missing operands are UNKNOWN. */
public final class InvariantEngine {
    public enum Verdict { PASS, FAIL, UNKNOWN }
    public record Rule(String id,Object expression,List<String> requiredObservations) {
        public Rule {io.causalqa.core.Model.identifier(id);expression=Json.freeze(expression);requiredObservations=List.copyOf(requiredObservations);requiredObservations.forEach(io.causalqa.core.Model::identifier);if(new HashSet<>(requiredObservations).size()!=requiredObservations.size())throw new IllegalArgumentException("Duplicate required observation");validate(expression,new HashSet<>(),0);}
        public static Rule from(Object v){var m=Json.map(v);Json.keys(m,Set.of("id","expression","requiredObservations"));return new Rule(Json.str(Json.need(m,"id")),Json.need(m,"expression"),Json.list(Json.need(m,"requiredObservations")).stream().map(Json::str).toList());}
        public Set<String> dependencies(){Set<String> result=new TreeSet<>(requiredObservations);validate(expression,result,0);return Set.copyOf(result);}
        public Map<String,Object> json(){return Json.obj("id",id,"expression",expression,"requiredObservations",requiredObservations);}
    }
    public record Check(String id,Verdict verdict,String reason){public Map<String,Object> json(){return Json.obj("id",id,"verdict",verdict.name(),"reason",reason);}}
    public static List<Check> evaluate(List<Rule> rules,Run run){Map<String,Observation> obs=run.byId();return rules.stream().map(r->check(r,obs)).toList();}
    private static Check check(Rule r,Map<String,Observation> obs){
        for(String id:r.dependencies()){Observation o=obs.get(id);if(o==null||!o.complete())return new Check(r.id(),Verdict.UNKNOWN,"Required observation absent or incomplete: "+id);}
        try{Object v=eval(r.expression(),obs,0);if(v==Json.MISSING||!(v instanceof Boolean b))return new Check(r.id(),Verdict.UNKNOWN,"Missing or nonboolean result");return new Check(r.id(),b?Verdict.PASS:Verdict.FAIL,b?"Invariant satisfied":"Explicit business invariant violated");}
        catch(IllegalArgumentException|ArithmeticException e){return new Check(r.id(),Verdict.UNKNOWN,"Invalid or incompatible invariant operands");}
    }
    private static final Map<String,Integer> ARITY=Map.ofEntries(Map.entry("eq",2),Map.entry("ne",2),Map.entry("le",2),Map.entry("lt",2),Map.entry("ge",2),Map.entry("gt",2),Map.entry("add",2),Map.entry("sub",2),Map.entry("mul",2),Map.entry("and",2),Map.entry("or",2),Map.entry("not",1),Map.entry("implies",2),Map.entry("count",1),Map.entry("sum",1),Map.entry("unique",1),Map.entry("contains",2),Map.entry("before",3));
    private static void validate(Object expr,Set<String> refs,int depth){if(depth>32)throw new IllegalArgumentException("Invariant depth limit");var m=Json.map(expr);if(m.size()==1&&m.containsKey("literal"))return;
        if(m.containsKey("observation")){Json.keys(m,Set.of("observation","path"));String id=Json.str(Json.need(m,"observation"));io.causalqa.core.Model.identifier(id);refs.add(id);Json.pointer(Json.str(Json.need(m,"path")));return;}
        Json.keys(m,Set.of("op","args"));String op=Json.str(Json.need(m,"op"));var args=Json.list(Json.need(m,"args"));if(!ARITY.containsKey(op)||args.size()!=ARITY.get(op))throw new IllegalArgumentException("Invalid invariant operation or arity");for(Object a:args)validate(a,refs,depth+1);
    }
    private static Object eval(Object expr,Map<String,Observation> obs,int depth){var m=Json.map(expr);if(m.containsKey("literal"))return m.get("literal");if(m.containsKey("observation")){var o=obs.get(Json.str(m.get("observation")));return o==null||!o.complete()?Json.MISSING:Json.at(o.data(),Json.str(m.get("path")));}
        String op=Json.str(m.get("op"));List<Object> args=Json.list(m.get("args")).stream().map(a->eval(a,obs,depth+1)).toList();if(args.contains(Json.MISSING))return Json.MISSING;Object a=args.getFirst(),b=args.size()>1?args.get(1):null;
        return switch(op){case "eq"->Json.equal(a,b);case "ne"->!Json.equal(a,b);case "le"->Json.num(a).compareTo(Json.num(b))<=0;case "lt"->Json.num(a).compareTo(Json.num(b))<0;case "ge"->Json.num(a).compareTo(Json.num(b))>=0;case "gt"->Json.num(a).compareTo(Json.num(b))>0;case "add"->Json.num(a).add(Json.num(b));case "sub"->Json.num(a).subtract(Json.num(b));case "mul"->Json.num(a).multiply(Json.num(b));case "and"->Json.bool(a)&&Json.bool(b);case "or"->Json.bool(a)||Json.bool(b);case "not"->!Json.bool(a);case "implies"->!Json.bool(a)||Json.bool(b);case "count"->BigDecimal.valueOf(Json.list(a).size());case "sum"->Json.list(a).stream().map(Json::num).reduce(BigDecimal.ZERO,BigDecimal::add);case "unique"->{List<Object> l=Json.list(a);yield l.stream().map(Json::canonical).distinct().count()==l.size();}case "contains"->Json.list(a).stream().anyMatch(x->Json.equal(x,b));case "before"->{var values=Json.list(a);int x=index(values,b),y=index(values,args.get(2));yield x>=0&&y>=0&&x<y;}default->throw new IllegalArgumentException("Unsupported invariant");};
    }
    private static int index(List<Object> list,Object value){for(int i=0;i<list.size();i++)if(Json.equal(list.get(i),value))return i;return -1;}
    public static Object ref(String id,String path){return Json.obj("observation",id,"path",path);}
    public static Object lit(Object value){return Json.obj("literal",value);}
    public static Object op(String name,Object... args){return Json.obj("op",name,"args",Arrays.asList(args));}
}
