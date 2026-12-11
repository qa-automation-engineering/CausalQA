package io.causalqa.diff;

import io.causalqa.core.Json;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Deterministic path-scoped comparison. No implicit ignoring or fuzzy equality. */
public final class SemanticDiff {
    public enum Mode { UUID, TIME, TOLERANCE, UNORDERED, KEYED, ALLOW_ADDED, ALLOW_VALUE }
    public enum Type { MISSING, ADDED, TYPE, VALUE, LENGTH, DUPLICATE_KEY, EXPECTED_CHANGE, INVALID_RULE, LIMIT }
    public record Rule(String path,Mode mode,Object argument,Object candidate) {
        public Rule {Json.pointer(path);Objects.requireNonNull(mode);argument=Json.freeze(argument);candidate=Json.freeze(candidate);switch(mode){
            case TOLERANCE->{if(Json.num(argument).signum()<0)throw new IllegalArgumentException("Negative tolerance");}
            case TIME->{long seconds=Json.longValue(argument);if(seconds<0||seconds>86400)throw new IllegalArgumentException("Invalid timestamp tolerance");}
            case KEYED->{String key=Json.str(argument);if(key.isEmpty()||key.length()>128)throw new IllegalArgumentException("Invalid array key");}
            case UUID,UNORDERED,ALLOW_ADDED->{if(argument!=null||candidate!=null)throw new IllegalArgumentException("Unexpected rule arguments");}
            case ALLOW_VALUE->{}
        }}
        public static Rule from(Object v){var m=Json.map(v);Json.keys(m,Set.of("path","mode","argument","candidate"));Mode mode=Mode.valueOf(Json.str(Json.need(m,"mode")));if(mode==Mode.ALLOW_VALUE&&(!m.containsKey("argument")||!m.containsKey("candidate")))throw new IllegalArgumentException("Explicit old and new values required");return new Rule(Json.str(Json.need(m,"path")),mode,m.get("argument"),m.get("candidate"));}
        public Map<String,Object> json(){return Json.obj("path",path,"mode",mode.name(),"argument",argument,"candidate",candidate);}
    }
    public record Difference(String path,Type type,Object baseline,Object candidate,boolean allowed,String reason) {
        public Map<String,Object> json(){return Json.obj("path",path,"type",type.name(),"baseline",baseline==Json.MISSING?null:baseline,"candidate",candidate==Json.MISSING?null:candidate,"baselinePresent",baseline!=Json.MISSING,"candidatePresent",candidate!=Json.MISSING,"allowed",allowed,"reason",reason);}
    }
    public record Result(List<Difference> differences,boolean complete) {
        public Result {differences=List.copyOf(differences);}
        public boolean matches(){return complete&&differences.stream().allMatch(Difference::allowed);}
    }
    private static final int LIMIT=1000;
    private final Map<String,Rule> rules;
    public SemanticDiff(List<Rule> rules){Map<String,Rule> map=new TreeMap<>();if(rules.size()>1000)throw new IllegalArgumentException("Too many rules");for(Rule r:rules)if(map.putIfAbsent(r.path(),r)!=null)throw new IllegalArgumentException("Conflicting rule path: "+r.path());this.rules=Map.copyOf(map);}
    public Result compare(Object a,Object b){State state=new State();walk("",a,b,state);return new Result(state.items,!state.limit&&!state.invalid);}
    private static class State {final List<Difference> items=new ArrayList<>();boolean limit,invalid;void add(String path,Type type,Object a,Object b,boolean allow,String reason){if(items.size()>=LIMIT){limit=true;return;}if(type==Type.INVALID_RULE)invalid=true;items.add(new Difference(path,type,a,b,allow,reason));}}
    private void walk(String path,Object a,Object b,State s){
        if(s.limit)return;
        Rule rule=rules.get(path);
        if(rule!=null){try{if(apply(rule,path,a,b,s))return;}catch(IllegalArgumentException|DateTimeException ex){s.add(path,Type.INVALID_RULE,a,b,false,"Rule cannot be evaluated on supplied values");return;}}
        if(a==Json.MISSING||b==Json.MISSING){if(a!=b)s.add(path,a==Json.MISSING?Type.ADDED:Type.MISSING,a,b,false,"Field presence changed");return;}
        if(a==null||b==null){if(a!=b)s.add(path,Type.TYPE,a,b,false,"Null/type mismatch");return;}
        if(a instanceof Map<?,?> am&&b instanceof Map<?,?> bm){Set<String> keys=new TreeSet<>(Json.map(am).keySet());keys.addAll(Json.map(bm).keySet());for(String key:keys)walk(path+"/"+Json.esc(key),am.containsKey(key)?am.get(key):Json.MISSING,bm.containsKey(key)?bm.get(key):Json.MISSING,s);return;}
        if(a instanceof List<?> al&&b instanceof List<?> bl){if(al.size()!=bl.size())s.add(path,Type.LENGTH,al.size(),bl.size(),false,"Array length changed");for(int i=0;i<Math.max(al.size(),bl.size())&&!s.limit;i++)walk(path+"/"+i,i<al.size()?al.get(i):Json.MISSING,i<bl.size()?bl.get(i):Json.MISSING,s);return;}
        boolean sameType=(a instanceof Number&&b instanceof Number)||(a instanceof String&&b instanceof String)||(a instanceof Boolean&&b instanceof Boolean);
        if(!sameType){s.add(path,Type.TYPE,a,b,false,"JSON value type changed");return;}
        if(!Json.equal(a,b))s.add(path,Type.VALUE,a,b,false,"Value changed");
    }
    private boolean apply(Rule r,String path,Object a,Object b,State s){
        switch(r.mode()){
            case UUID->{if(!(a instanceof String x)||!(b instanceof String y)||!isUuid(x)||!isUuid(y))throw new IllegalArgumentException("Expected UUID values");if(!x.equals(y))s.add(path,Type.EXPECTED_CHANGE,a,b,true,"Explicit technical UUID rule");return true;}
            case TIME->{if(!(a instanceof String x)||!(b instanceof String y))throw new IllegalArgumentException("Expected timestamps");Instant aa=Instant.parse(x),bb=Instant.parse(y);if(!aa.equals(bb)&&Duration.between(aa,bb).abs().compareTo(Duration.ofSeconds(Json.longValue(r.argument())))<=0){s.add(path,Type.EXPECTED_CHANGE,a,b,true,"Within explicit time tolerance");return true;}return aa.equals(bb);}
            case TOLERANCE->{BigDecimal aa=Json.num(a),bb=Json.num(b);if(aa.compareTo(bb)==0)return true;if(aa.subtract(bb).abs().compareTo(Json.num(r.argument()))<=0){s.add(path,Type.EXPECTED_CHANGE,a,b,true,"Within explicit decimal tolerance");return true;}return false;}
            case UNORDERED->{List<?> aa=Json.list(a),bb=Json.list(b);List<String> x=aa.stream().map(Json::canonical).sorted().toList(),y=bb.stream().map(Json::canonical).sorted().toList();if(x.equals(y)){if(!Json.equal(aa,bb))s.add(path,Type.EXPECTED_CHANGE,a,b,true,"Unordered multiset matches");return true;}s.add(path,Type.VALUE,a,b,false,"Unordered multiset changed");return true;}
            case KEYED->{List<Object> aa=Json.list(a),bb=Json.list(b);String key=Json.str(r.argument());Map<String,Object> am=keyed(aa,key),bm=keyed(bb,key);if(am==null||bm==null){s.add(path,Type.DUPLICATE_KEY,a,b,false,"Missing, non-scalar or duplicate logical key");s.invalid=true;return true;}Set<String> keys=new TreeSet<>(am.keySet());keys.addAll(bm.keySet());for(String k:keys)walk(path+"/"+Json.esc(k),am.getOrDefault(k,Json.MISSING),bm.getOrDefault(k,Json.MISSING),s);if(am.keySet().equals(bm.keySet())&&!Json.equal(aa,bb)&&am.keySet().stream().allMatch(k->Json.equal(am.get(k),bm.get(k))))s.add(path,Type.EXPECTED_CHANGE,a,b,true,"Logical-key collection reordered");return true;}
            case ALLOW_ADDED->{if(a==Json.MISSING&&b!=Json.MISSING){s.add(path,Type.EXPECTED_CHANGE,a,b,true,"Explicit allowed addition");return true;}return false;}
            case ALLOW_VALUE->{if(a!=Json.MISSING&&b!=Json.MISSING&&Json.equal(a,r.argument())&&Json.equal(b,r.candidate())){if(!Json.equal(a,b))s.add(path,Type.EXPECTED_CHANGE,a,b,true,"Approved old/new value pair");return true;}return false;}
        }throw new IllegalStateException();
    }
    private static boolean isUuid(String s){try{return UUID.fromString(s).toString().equalsIgnoreCase(s);}catch(IllegalArgumentException e){return false;}}
    private static Map<String,Object> keyed(List<Object> values,String key){Map<String,Object> out=new TreeMap<>();for(Object value:values){if(!(value instanceof Map<?,?> m)||!m.containsKey(key))return null;Object k=m.get(key);if(!(k instanceof String)&&!(k instanceof Number))return null;String canonical=Json.canonical(k);if(out.putIfAbsent(canonical,value)!=null)return null;}return out;}
}
