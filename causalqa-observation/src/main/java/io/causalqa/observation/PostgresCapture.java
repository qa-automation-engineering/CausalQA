package io.causalqa.observation;

import io.causalqa.classification.Policy;
import io.causalqa.core.Json;
import io.causalqa.core.Model.*;
import io.causalqa.scenario.Compiler;
import io.causalqa.scenario.Scenario;
import java.util.*;

/** A declared quiescent, paid-and-cancelled OrderFlow business checkpoint. */
public final class PostgresCapture {
    private PostgresCapture(){}
    public record Capture(Scenario scenario,Policy policy,Run run,Map<String,Object> provenance){}
    public static Scenario scenario(){return Compiler.compile(Json.obj("schemaVersion",1,"name","orderflow-paid-cancelled-checkpoint","fixture","recorded","seed",42,
        "steps",Arrays.stream(PostgresOrderFlow.Service.values()).map(s->Json.obj("id","sql-"+s.label(),"op","OBSERVE","depends",List.of(),"args",Json.obj("source","SQL","component",s.label()),"required",true)).toList()));}
    private static Object ref(String component,String key){return Json.obj("observation","sql-"+component+":recorded","path","/"+key);}
    private static Object lit(Object value){return Json.obj("literal",value);}
    private static Object op(String name,Object... args){return Json.obj("op",name,"args",Arrays.asList(args));}
    private static Object eq(String component,String key,Object value){return op("eq",ref(component,key),lit(value));}
    private static Object rule(String id,Object expression){return Json.obj("id",id,"expression",expression,"requiredObservations",List.of());}
    public static Policy policy(Scenario scenario){return Policy.compile(scenario,Json.obj("schemaVersion",1,"normalization",Json.obj(),"invariants",List.of(
        rule("cancelled-order",eq("order","status","CANCELLED")),
        rule("released-order-reservation",eq("order","reservation","RELEASED")),
        rule("refunded-order-payment",eq("order","payment","REFUNDED")),
        rule("cancelled-order-delivery",eq("order","delivery","CANCELLED")),
        rule("released-inventory",eq("inventory","status","RELEASED")),
        rule("positive-reservation-quantity",op("gt",ref("inventory","quantity"),lit(0))),
        rule("paid-amount-positive",op("gt",ref("payment","requested"),lit(0))),
        rule("captured-original-amount",op("eq",ref("payment","captured"),ref("payment","requested"))),
        rule("full-refund",op("eq",ref("payment","refunded"),ref("payment","captured"))),
        rule("refunded-payment",eq("payment","status","REFUNDED")),
        rule("cancelled-delivery",eq("delivery","status","CANCELLED")),
        rule("notifications-observed",op("gt",ref("notification","count"),lit(0))),
        rule("notification-identities-unique",op("eq",ref("notification","count"),ref("notification","distinct_count"))))));}
    public static Capture from(PostgresOrderFlow.Snapshot snapshot,String declaredVersion){
        if(declaredVersion==null||!declaredVersion.matches("[a-f0-9]{40}"))throw new IllegalArgumentException("Declare the tested 40-character source revision");
        Scenario scenario=scenario();Policy policy=policy(scenario);var observations=new ArrayList<Observation>();var completed=new ArrayList<String>();
        for(var s:PostgresOrderFlow.Service.values()){
            String label=s.label(),step="sql-"+label;var a=snapshot.first().get(label);var b=snapshot.second().get(label);
            boolean complete=a!=null&&b!=null&&!b.isEmpty()&&Json.equal(a,b)&&snapshot.stableServices().contains(label);
            observations.add(new Observation(step+":recorded",step,label,Kind.SQL,List.of(),b==null?Map.of():b,complete));if(complete)completed.add(step);
        }
        Outcome outcome=completed.size()==5?Outcome.COMPLETE:Outcome.INCOMPLETE;
        String detail="Native PostgreSQL read-only observations, two separate rounds; revision declared by operator, not attested by database";
        Run run=new Run(UUID.randomUUID().toString(),declaredVersion,"recorded",scenario.digest(),scenario.seed(),outcome,observations,completed,detail);
        return new Capture(scenario,policy,RecordedCapture.read(scenario,run.json()),Json.obj("kind","native-orderflow-sql-v1","declaredRevision",declaredVersion,"startedAt",snapshot.startedAt().toString(),"finishedAt",snapshot.finishedAt().toString(),"stableServices",snapshot.stableServices(),"firstRound",snapshot.first(),"secondRound",snapshot.second(),"scope",detail));
    }
}
