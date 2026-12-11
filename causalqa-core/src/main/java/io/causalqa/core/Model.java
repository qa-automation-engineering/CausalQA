package io.causalqa.core;

import java.util.*;
import java.util.stream.Collectors;

/** Transport-independent, immutable observations. Missing evidence is never a successful run. */
public final class Model {
    private Model() {}
    public enum Kind { HTTP, PROJECTION, EVENT, TRACE, GRPC, SQL, KAFKA, METRIC }
    public enum Outcome { COMPLETE, INCOMPLETE, INFRA_ERROR, BLOCKED }
    public record Observation(String id,String step,String component,Kind kind,List<String> parents,Object data,boolean complete) {
        public Observation {identifier(id);identifier(step);identifier(component);Objects.requireNonNull(kind);parents=List.copyOf(parents);if(new HashSet<>(parents).size()!=parents.size()||parents.contains(id))throw new IllegalArgumentException("Invalid parent identities");parents.forEach(Model::identifier);data=Json.freeze(data);}
        public Map<String,Object> json(){return Json.obj("id",id,"step",step,"component",component,"kind",kind.name(),"parents",parents,"data",data,"complete",complete);}
        public static Observation from(Object v){var m=Json.map(v);Json.keys(m,Set.of("id","step","component","kind","parents","data","complete"));return new Observation(Json.str(Json.need(m,"id")),Json.str(Json.need(m,"step")),Json.str(Json.need(m,"component")),Kind.valueOf(Json.str(Json.need(m,"kind"))),Json.list(Json.need(m,"parents")).stream().map(Json::str).toList(),Json.need(m,"data"),Json.bool(Json.need(m,"complete")));}
    }
    public record Run(String runId,String version,String fixture,String scenarioDigest,long seed,Outcome outcome,List<Observation> observations,List<String> completed,String detail) {
        public Run {identifier(runId);identifier(fixture);Objects.requireNonNull(version);Objects.requireNonNull(scenarioDigest);if(!scenarioDigest.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid scenario digest");Objects.requireNonNull(outcome);observations=List.copyOf(observations);completed=List.copyOf(completed);Objects.requireNonNull(detail);if(observations.size()>100000||completed.size()>10000)throw new IllegalArgumentException("Run exceeds observation budget");if(observations.stream().map(Observation::id).distinct().count()!=observations.size())throw new IllegalArgumentException("Duplicate observation identity");if(new HashSet<>(completed).size()!=completed.size())throw new IllegalArgumentException("Duplicate completed step");completed.forEach(Model::identifier);}
        public Map<String,Observation> byId(){return observations.stream().collect(Collectors.toUnmodifiableMap(Observation::id,x->x));}
        public Map<String,Object> json(){return Json.obj("schemaVersion",1,"runId",runId,"version",version,"fixture",fixture,"scenarioDigest",scenarioDigest,"seed",seed,"outcome",outcome.name(),"observations",observations.stream().map(Observation::json).toList(),"completed",completed,"detail",detail);}
        public static Run from(Object v){var m=Json.map(v);Json.keys(m,Set.of("schemaVersion","runId","version","fixture","scenarioDigest","seed","outcome","observations","completed","detail"));if(Json.integer(Json.need(m,"schemaVersion"))!=1)throw new IllegalArgumentException("Unsupported observation version");return new Run(Json.str(Json.need(m,"runId")),Json.str(Json.need(m,"version")),Json.str(Json.need(m,"fixture")),Json.str(Json.need(m,"scenarioDigest")),Json.longValue(Json.need(m,"seed")),Outcome.valueOf(Json.str(Json.need(m,"outcome"))),Json.list(Json.need(m,"observations")).stream().map(Observation::from).toList(),Json.list(Json.need(m,"completed")).stream().map(Json::str).toList(),Json.str(Json.need(m,"detail")));}
    }
    public static void identifier(String s){if(s==null||!s.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}"))throw new IllegalArgumentException("Invalid identifier");}
}
