package io.causalqa.verification;

import io.causalqa.classification.ComparisonEngine;
import io.causalqa.classification.ComparisonEngine.Status;
import io.causalqa.core.Json;
import io.causalqa.core.Model.Outcome;
import io.causalqa.evidence.EvidenceStore;
import io.causalqa.observation.OrderFlowArchive;
import io.causalqa.observation.PostgresCapture;
import io.causalqa.observation.PostgresOrderFlow;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.zip.*;

/** Tests use synthetic parser fixtures; real OrderFlow artifacts have a separate acceptance command. */
public final class ObservationVerification {
    private static final String COMMIT="a".repeat(40);
    private static final String ORDER="11111111-1111-4111-8111-111111111111", CORR="22222222-2222-4222-8222-222222222222";
    private ObservationVerification(){}
    private static void add(List<Verification.Case> c,String id,Verification.Check check){c.add(new Verification.Case("observation/"+id,"observation",false,check));}
    private static void yes(boolean condition,String name){if(!condition)throw new AssertionError(name);}
    private static void same(Object a,Object b){yes(Json.equal(a,b),"JSON values differ");}
    private static void reject(Verification.Check test)throws Exception{try{test.run();}catch(IllegalArgumentException|IOException e){return;}throw new AssertionError("Expected rejected input");}
    private static String record(String eventId,String type,String order,String corr,int partition,long offset,int quantity,long amount){
        return "Observed[message=Message[id="+eventId+", orderId="+order+", correlationId="+corr+", type="+type+", sku=SKU-1, quantity="+quantity+", amount="+amount+", schemaVersion=1], partition="+partition+", offset="+offset+"]";
    }
    private static String event(int n,String type,long offset){return record(String.format(Locale.ROOT,"%08x-3333-4333-8333-333333333333",n),type,ORDER,CORR,0,offset,3,369);}
    private static String list(String... s){return "["+String.join(", ",s)+"]";}
    private static void zipRejected(Map<String,String> entries)throws Exception {
        Path file=Files.createTempFile("causalqa-archive-test-",".zip");try{try(var zip=new ZipOutputStream(Files.newOutputStream(file))){for(var e:entries.entrySet()){zip.putNextEntry(new ZipEntry(e.getKey()));zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));zip.closeEntry();}}reject(()->OrderFlowArchive.read(file));}finally{Files.deleteIfExists(file);}
    }
    private static Map<String,Map<String,Object>> rows(long refund){return Map.of(
        "order",Map.of("status","CANCELLED","reservation","RELEASED","payment","REFUNDED","delivery","CANCELLED","version",10L),
        "inventory",Map.of("sku","SKU-1","quantity",1,"status","RELEASED"),
        "payment",Map.of("requested",100L,"captured",100L,"refunded",refund,"status","REFUNDED"),
        "delivery",Map.of("status","CANCELLED"),"notification",Map.of("count",2L,"distinct_count",2L));}
    private static PostgresOrderFlow.Snapshot snapshot(Map<String,Map<String,Object>> a,Map<String,Map<String,Object>> b){Set<String> stable=new HashSet<>();a.forEach((k,v)->{if(v.equals(b.get(k)))stable.add(k);});return new PostgresOrderFlow.Snapshot(a,b,Instant.EPOCH,Instant.EPOCH.plusSeconds(1),stable);}
    private static ComparisonEngine.Comparison compare(PostgresOrderFlow.Snapshot a,PostgresOrderFlow.Snapshot b){var x=PostgresCapture.from(a,COMMIT);var y=PostgresCapture.from(b,COMMIT);return new ComparisonEngine().compare(x.scenario(),x.policy(),x.run(),y.run());}
    private static PostgresOrderFlow.Snapshot stable(long refund){var rows=rows(refund);return snapshot(rows,rows);}
    public static void addCases(List<Verification.Case> c){
        add(c,"sql-typed-exact-projection",()->same(Json.obj("requested",277,"captured",277,"refunded",0,"status","CAPTURED"),OrderFlowArchive.parseRow("{requested=277, captured=277, refunded=0, status=CAPTURED}")));
        add(c,"sql-large-exact-number",()->same(Json.obj("n",123456789012345678L),OrderFlowArchive.parseRow("{n=123456789012345678}")));
        add(c,"sql-negative-value-is-preserved",()->same(Json.obj("n",-1),OrderFlowArchive.parseRow("{n=-1}")));
        add(c,"sql-empty-row",()->same(Json.obj(),OrderFlowArchive.parseRow("{}")));
        add(c,"sql-duplicate-key-rejected",()->reject(()->OrderFlowArchive.parseRow("{n=1, n=2}")));
        add(c,"sql-unsupported-map-rejected",()->reject(()->OrderFlowArchive.parseRow("{n=1,b=2}")));
        add(c,"sql-unknown-value-format-rejected",()->reject(()->OrderFlowArchive.parseRow("{n=abc}")));
        add(c,"sql-malformed-key-rejected",()->reject(()->OrderFlowArchive.parseRow("{n;=1}")));
        add(c,"sql-size-bound",()->reject(()->OrderFlowArchive.parseRow("{"+"a".repeat(4096)+"}")));
        add(c,"kafka-ordered-payload",()->{Object e=OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8),event(2,"DELIVERY_READY",11)));same(List.of("RESERVED","DELIVERY_READY"),Json.at(e,"/types"));same(369,Json.at(e,"/amount"));same(3,Json.at(e,"/quantity"));});
        add(c,"kafka-duplicate-logical-identity-retained",()->{Object e=OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8),event(1,"RESERVED",9)));same(Json.at(e,"/records/0/eventIdentity"),Json.at(e,"/records/1/eventIdentity"));});
        add(c,"kafka-distinct-identities-retained",()->{Object e=OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8),event(2,"RESERVED",9)));yes(!Json.equal(Json.at(e,"/records/0/eventIdentity"),Json.at(e,"/records/1/eventIdentity")),"Identity collision");});
        add(c,"kafka-cross-partition-rejected",()->reject(()->OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8),record("33333333-3333-4333-8333-333333333333","DELIVERY_READY",ORDER,CORR,1,9,3,369)))));
        add(c,"kafka-reversed-offset-rejected",()->reject(()->OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8),event(2,"DELIVERY_READY",7)))));
        add(c,"kafka-repeated-offset-rejected",()->reject(()->OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8),event(2,"DELIVERY_READY",8)))));
        add(c,"kafka-cross-aggregate-rejected",()->reject(()->OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8),record("33333333-3333-4333-8333-333333333333","DELIVERY_READY",CORR,CORR,0,9,3,369)))));
        add(c,"kafka-cross-correlation-rejected",()->reject(()->OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8),record("33333333-3333-4333-8333-333333333333","DELIVERY_READY",ORDER,ORDER,0,9,3,369)))));
        add(c,"kafka-inconsistent-business-payload-rejected",()->reject(()->OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8),record("33333333-3333-4333-8333-333333333333","DELIVERY_READY",ORDER,CORR,0,9,3,368)))));
        add(c,"kafka-malformed-suffix-rejected",()->reject(()->OrderFlowArchive.parseEvents("["+event(1,"RESERVED",8)+", garbage]")));
        add(c,"kafka-empty-capture-rejected",()->reject(()->OrderFlowArchive.parseEvents("[]")));
        add(c,"bounded-observation-window",()->{Object e=OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8),event(2,"DELIVERY_READY",9),event(3,"ORDER_STATUS_FULFILLING",10)));same(List.of("RESERVED","DELIVERY_READY"),Json.at(OrderFlowArchive.window("payload",e),"/types"));});
        add(c,"full-lifecycle-window-preserved",()->{Object e=OrderFlowArchive.parseEvents(list(event(1,"DELIVERY_READY",9),event(2,"ORDER_STATUS_FULFILLING",10)));same(e,OrderFlowArchive.window("lifecycle",e));});
        add(c,"window-does-not-ignore-unexpected-suffix",()->{Object e=OrderFlowArchive.parseEvents(list(event(1,"DELIVERY_READY",9),event(2,"PAYMENT_REFUNDED",10)));same(e,OrderFlowArchive.window("payload",e));});
        add(c,"window-does-not-ignore-duplicate-event",()->{Object e=OrderFlowArchive.parseEvents(list(event(1,"DELIVERY_READY",9),event(1,"ORDER_STATUS_FULFILLING",10)));same(e,OrderFlowArchive.window("payload",e));});
        add(c,"window-requires-actual-milestone",()->reject(()->OrderFlowArchive.window("payload",OrderFlowArchive.parseEvents(list(event(1,"RESERVED",8))))));
        add(c,"archive-missing-meta",()->zipRejected(Map.of("empty.txt","fixture")));
        add(c,"archive-traversal-entry",()->zipRejected(Map.of("../bad.txt","fixture")));
        add(c,"archive-dirty-source",()->zipRejected(Map.of("run-meta.json",Json.canonical(Json.obj("commit",COMMIT,"dirty",true,"profile","full","maven_exit",0,"pact_exit",0,"exit_code",0)))));
        add(c,"archive-failed-run",()->zipRejected(Map.of("run-meta.json",Json.canonical(Json.obj("commit",COMMIT,"dirty",false,"profile","full","maven_exit",1,"pact_exit",0,"exit_code",1)))));
        add(c,"archive-non-full-profile",()->zipRejected(Map.of("run-meta.json",Json.canonical(Json.obj("commit",COMMIT,"dirty",false,"profile","smoke","maven_exit",0,"pact_exit",0,"exit_code",0)))));
        String meta=Json.canonical(Json.obj("commit",COMMIT,"dirty",false,"profile","full","maven_exit",0,"pact_exit",0,"exit_code",0));
        add(c,"archive-empty-manifest",()->zipRejected(Map.of("run-meta.json",meta,"scenario-results.json","[]")));
        add(c,"archive-missing-selected-scenario",()->zipRejected(Map.of("run-meta.json",meta,"scenario-results.json",Json.canonical(List.of(Json.obj("id","fixture","status","PASS","class_name","sample","method_name","case"))))));
        add(c,"archive-policy-covers-all-projections",()->{var s=OrderFlowArchive.scenario();var p=OrderFlowArchive.policy(s);yes(s.steps().size()==20&&p.invariants().size()==26,"Archive contract size mismatch");});
        add(c,"postgres-configuration-rejects-non-user-port",()->reject(()->PostgresOrderFlow.localReaders(1,"fixture")));
        add(c,"postgres-configuration-rejects-empty-reader-password",()->reject(()->PostgresOrderFlow.localReaders(15432,"")));
        add(c,"postgres-stable-five-service-projections",()->yes(PostgresCapture.from(stable(100),COMMIT).run().outcome()==Outcome.COMPLETE,"Stable capture incomplete"));
        add(c,"postgres-good-good-pass",()->yes(compare(stable(100),stable(100)).status()==Status.PASS,"Equal business snapshots not accepted"));
        add(c,"postgres-short-refund-regression",()->{var r=compare(stable(100),stable(99));yes(r.status()==Status.REGRESSION&&r.signatures().contains("invariant|full-refund")&&!r.releaseAllowed(),"Money invariant not enforced");});
        add(c,"postgres-bad-baseline-inconclusive",()->yes(compare(stable(99),stable(99)).status()==Status.INCONCLUSIVE,"Invalid baseline accepted"));
        add(c,"postgres-changing-snapshot-incomplete",()->yes(PostgresCapture.from(snapshot(rows(100),rows(99)),COMMIT).run().outcome()==Outcome.INCOMPLETE,"Changing state called complete"));
        add(c,"postgres-missing-order-incomplete",()->{var data=new TreeMap<>(rows(100));data.put("order",Map.of());yes(PostgresCapture.from(snapshot(data,data),COMMIT).run().outcome()==Outcome.INCOMPLETE,"Missing order called complete");});
        add(c,"postgres-inconsistent-stability-claim-incomplete",()->yes(PostgresCapture.from(new PostgresOrderFlow.Snapshot(rows(100),rows(99),Instant.EPOCH,Instant.EPOCH,rows(100).keySet()),COMMIT).run().outcome()==Outcome.INCOMPLETE,"Inconsistent snapshot claim accepted"));
        add(c,"postgres-invalid-revision-rejected",()->reject(()->PostgresCapture.from(stable(100),"unknown")));
        add(c,"postgres-notification-duplicate-regression",()->{var data=new TreeMap<>(rows(100));data.put("notification",Map.of("count",2L,"distinct_count",1L));yes(compare(stable(100),snapshot(data,data)).signatures().contains("invariant|notification-identities-unique"),"Duplicate projection missed");});
        add(c,"postgres-snapshot-defensive-copy",()->{var data=new TreeMap<>(rows(100));var s=snapshot(data,data);data.clear();yes(s.first().size()==5,"Mutable snapshot");});
        add(c,"capture-provenance-hash-checked",()->{Path dir=Files.createTempDirectory("causalqa-capture-evidence-");try{var a=PostgresCapture.from(stable(100),COMMIT);var b=PostgresCapture.from(stable(99),COMMIT);var store=new EvidenceStore(dir);var saved=store.save(a.scenario(),a.policy(),a.run(),b.run(),Json.obj("baseline",a.provenance(),"candidate",b.provenance()));yes(store.load(saved.id()).comparison().status()==Status.REGRESSION,"Recomputed gate differs");Files.writeString(saved.directory().resolve("capture-provenance.json"),"{}",StandardCharsets.UTF_8);reject(()->store.load(saved.id()));}finally{try(var files=Files.walk(dir)){for(Path p:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}});
    }
}
