package io.causalqa.observation;

import io.causalqa.classification.Policy;
import io.causalqa.core.Json;
import io.causalqa.core.Model.*;
import io.causalqa.scenario.Compiler;
import io.causalqa.scenario.Scenario;
import java.util.*;

/** Extends the SQL checkpoint with observed event envelopes and independent protobuf stock query. */
public final class NativeOrderFlowCapture {
    private NativeOrderFlowCapture(){}
    public record Capture(Scenario scenario,Policy policy,Run run,Map<String,Object> provenance){}
    private static Object step(String id,String source,String component){
        return Json.obj("id",id,"op","OBSERVE","depends",List.of(),"args",Json.obj("source",source,"component",component),"required",true);
    }
    private static Object ref(String id,String field){return Json.obj("observation",id+":recorded","path",field);}
    private static Object lit(Object value){return Json.obj("literal",value);}
    private static Object op(String name,Object... args){return Json.obj("op",name,"args",Arrays.asList(args));}
    private static Object rule(String id,Object expression){return Json.obj("id",id,"expression",expression,"requiredObservations",List.of());}
    public static Scenario scenario(){
        List<Object> steps=new ArrayList<>(Json.list(PostgresCapture.scenario().source().get("steps")));
        steps.add(step("kafka-events","KAFKA","events"));steps.add(step("grpc-stock","GRPC","inventory"));
        return Compiler.compile(Json.obj("schemaVersion",1,"name","orderflow-native-cancelled-checkpoint","fixture","recorded","seed",42,"steps",steps));
    }
    public static Policy policy(Scenario s){
        List<Object> rules=new ArrayList<>(Json.list(PostgresCapture.policy(PostgresCapture.scenario()).source().get("invariants")));
        rules.add(rule("same-inventory-sku",op("eq",ref("grpc-stock","/sku"),ref("sql-inventory","/sku"))));
        rules.add(rule("stock-available",op("ge",ref("grpc-stock","/available"),lit(0))));
        rules.add(rule("stock-reserved",op("ge",ref("grpc-stock","/reserved"),lit(0))));
        rules.add(rule("stock-sold",op("ge",ref("grpc-stock","/sold"),lit(0))));
        rules.add(rule("event-captured",op("eq",ref("kafka-events","/captured"),lit(true))));
        rules.add(rule("event-refunded",op("eq",ref("kafka-events","/refunded"),lit(true))));
        rules.add(rule("event-cancelled",op("eq",ref("kafka-events","/cancelled"),lit(true))));
        rules.add(rule("event-business-payload",op("eq",ref("kafka-events","/consistent"),lit(true))));
        return Policy.compile(s,Json.obj("schemaVersion",1,"normalization",Json.obj(),"invariants",rules));
    }
    public static Capture from(PostgresOrderFlow.Snapshot sql,NativeTransport.Stock stock,NativeTransport.Events events,String version){
        var base=PostgresCapture.from(sql,version);Scenario s=scenario();Policy p=policy(s);
        List<Observation> obs=new ArrayList<>(base.run().observations());List<String> completed=new ArrayList<>(base.run().completed());
        Map<String,Object> payment=sql.second().getOrDefault("payment",Map.of());
        Map<String,Object> inventory=sql.second().getOrDefault("inventory",Map.of());
        int capture=-1,refund=-1,cancel=-1;
        boolean consistent=payment.containsKey("requested")&&inventory.containsKey("quantity")&&inventory.containsKey("sku");
        int idx=0;
        for(var e:events.records()){
            String type=Json.str(Json.need(e,"type"));
            if(type.equals("PAYMENT_CAPTURED")&&capture<0)capture=idx;
            if(type.equals("PAYMENT_REFUNDED")&&refund<0)refund=idx;
            if(type.equals("ORDER_STATUS_CANCELLED")&&cancel<0)cancel=idx;
            consistent&=Json.equal(e.get("amount"),payment.get("requested"))&&
                    Json.equal(e.get("quantity"),inventory.get("quantity"))&&Json.equal(e.get("sku"),inventory.get("sku"));
            idx++;
        }
        Map<String,Object> payload=Json.obj("records",events.records(),"captured",capture>=0,
                "refunded",capture>=0&&refund>capture,"cancelled",refund>=0&&cancel>refund,"consistent",consistent);
        obs.add(new Observation("kafka-events:recorded","kafka-events","events",Kind.KAFKA,List.of(),payload,true));
        obs.add(new Observation("grpc-stock:recorded","grpc-stock","inventory",Kind.GRPC,List.of(),stock.json(),true));
        completed.add("kafka-events");completed.add("grpc-stock");
        Outcome outcome=base.run().outcome()==Outcome.COMPLETE?Outcome.COMPLETE:Outcome.INCOMPLETE;
        Run run=new Run(UUID.randomUUID().toString(),version,"recorded",s.digest(),s.seed(),outcome,obs,completed,
                "Native SQL, Kafka read-committed snapshot and gRPC stock. Operator-declared checkpoint, no atomic cross-system snapshot.");
        return new Capture(s,p,RecordedCapture.read(s,run.json()),Json.obj("kind","orderflow-native-checkpoint-v1",
                "sql",base.provenance(),"kafka",events.provenance(),"grpcMethod","orderflow.inventory.v1.InventoryQuery/GetStock"));
    }
}
