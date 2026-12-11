package io.causalqa.observation;

import io.causalqa.classification.Policy;
import io.causalqa.core.Json;
import io.causalqa.core.Model.*;
import io.causalqa.scenario.Compiler;
import io.causalqa.scenario.Scenario;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.SQLException;
import java.time.Duration;
import java.util.*;

/** Fixed paid-order cancellation journey for an explicitly authorized disposable OrderFlow environment.
 * Only generated test identities and the local synthetic payment provider are used. */
public final class LiveOrderFlowJourney {
    private LiveOrderFlowJourney(){}
    private static final long AMOUNT=5000L;
    private static final int QTY=2;
    private static final String SKU="SKU-1";
    private static final Set<String> CAPTURE_FILES=Set.of("scenario.json","policy.json","run.json","capture-provenance.json");
    public record Capture(Scenario scenario,Policy policy,Run run,Map<String,Object> provenance){}
    private record Exchange(int status,Map<String,Object> body,String trace,String parent){}
    private static String token(){return UUID.randomUUID().toString().replace("-","");}
    private static String secret(String key){String v=System.getenv(key);if(v==null||v.length()<12)throw new IllegalArgumentException("Required local lab credential: "+key);return v;}
    private static Map<String,String> headers(String user,String password,UUID correlation,String trace,String parent){
        return Map.of("Authorization","Basic "+Base64.getEncoder().encodeToString((user+":"+password).getBytes(StandardCharsets.UTF_8)),
                "X-Correlation-ID",correlation.toString(),"traceparent","00-"+trace+"-"+parent+"-01");
    }
    private static Exchange exchange(int port,String path,String method,Object body,String user,String password,UUID correlation,String key)throws IOException,InterruptedException{
        String trace=token(),parent=token().substring(0,16);
        var h=new HashMap<>(headers(user,password,correlation,trace,parent));
        if(key!=null)h.put("Idempotency-Key",key);
        var r=LocalLabHttp.request(port,path,method,body,h,Duration.ofSeconds(10));
        return new Exchange(r.status(),Json.map(r.data()),trace,parent);
    }
    private static void status(Exchange x,int expected,String step)throws IOException{
        if(x.status()!=expected)throw new IOException(step+" returned HTTP "+x.status()+", expected "+expected);
    }
    private static Map<String,Object> order(Exchange x,UUID id,UUID correlation)throws IOException{
        if(!id.toString().equals(x.body().get("id"))||!correlation.toString().equals(x.body().get("correlationId")))
            throw new IOException("Order identity does not match the created synthetic aggregate");
        var state=Json.map(Json.need(x.body(),"state"));
        return Json.obj("httpStatus",x.status(),"sku",Json.need(x.body(),"sku"),"quantity",Json.need(x.body(),"quantity"),
                "unitPrice",Json.need(x.body(),"unitPrice"),"status",Json.need(state,"status"),
                "reservation",Json.need(state,"reservation"),"payment",Json.need(state,"payment"),"delivery",Json.need(state,"delivery"),
                "version",Json.need(x.body(),"version"));
    }
    private static Map<String,Object> payment(Exchange x,UUID id)throws IOException{
        status(x,200,"payment observation");
        if(!id.toString().equals(x.body().get("orderId")))throw new IOException("Payment aggregate mismatch");
        return Json.obj("httpStatus",x.status(),"requested",Json.need(x.body(),"requested"),"captured",Json.need(x.body(),"captured"),
                "refunded",Json.need(x.body(),"refunded"),"status",Json.need(x.body(),"status"));
    }
    private static Exchange awaitOrder(int port,UUID id,UUID corr,String password,String wanted)throws IOException,InterruptedException{
        long deadline=System.nanoTime()+Duration.ofSeconds(90).toNanos();
        do{
            var x=exchange(port,"/api/orders/"+id,"GET",null,"alice",password,corr,null);
            status(x,200,"order observation");String state=Json.str(order(x,id,corr).get("status"));
            if(state.equals(wanted))return x;
            if(Set.of("FAILED","DELIVERED","SHIPPED","CANCELLED").contains(state))throw new IOException("Unexpected terminal state: "+state);
            Thread.sleep(400);
        }while(System.nanoTime()<deadline);
        throw new IOException("Order did not reach required state: "+wanted);
    }
    private static Object step(String id,Kind kind,String component,String... deps){
        return Json.obj("id",id,"op","OBSERVE","depends",List.of(deps),"args",Json.obj("source",kind.name(),"component",component),"required",true);
    }
    public static Scenario scenario(){
        List<Object> steps=new ArrayList<>();
        steps.add(step("create",Kind.HTTP,"order"));
        steps.add(step("ready",Kind.HTTP,"order","create"));
        steps.add(step("payment-before",Kind.HTTP,"payment","ready"));
        steps.add(step("cancel",Kind.HTTP,"order","payment-before"));
        steps.add(step("terminal",Kind.HTTP,"order","cancel"));
        steps.add(step("payment-after",Kind.HTTP,"payment","terminal"));
        for(var x:Json.list(NativeOrderFlowCapture.scenario().source().get("steps"))){
            var m=new TreeMap<>(Json.map(x));m.put("depends",List.of("terminal"));steps.add(m);
        }
        steps.add(step("trace-create",Kind.TRACE,"order-service","create"));
        steps.add(step("trace-cancel",Kind.TRACE,"order-service","cancel"));
        return Compiler.compile(Json.obj("schemaVersion",1,"name","orderflow-live-paid-cancelled","fixture","recorded","seed",42,"steps",steps));
    }
    private static Object ref(String id,String key){return Json.obj("observation",id+":recorded","path","/"+key);}
    private static Object lit(Object value){return Json.obj("literal",value);}
    private static Object op(String name,Object... args){return Json.obj("op",name,"args",Arrays.asList(args));}
    private static Object rule(String id,Object expression){return Json.obj("id",id,"expression",expression,"requiredObservations",List.of());}
    public static Policy policy(Scenario scenario){
        List<Object> rules=new ArrayList<>(Json.list(NativeOrderFlowCapture.policy(NativeOrderFlowCapture.scenario()).source().get("invariants")));
        rules.add(rule("created-http",op("eq",ref("create","httpStatus"),lit(201))));
        rules.add(rule("created-state",op("eq",ref("create","status"),lit("CREATED"))));
        rules.add(rule("ready-state",op("eq",ref("ready","status"),lit("FULFILLING"))));
        rules.add(rule("ready-payment",op("eq",ref("ready","payment"),lit("CAPTURED"))));
        rules.add(rule("requested-test-amount",op("eq",ref("payment-before","requested"),lit(AMOUNT))));
        rules.add(rule("captured-test-amount",op("eq",ref("payment-before","captured"),lit(AMOUNT))));
        rules.add(rule("no-refund-before-cancel",op("eq",ref("payment-before","refunded"),lit(0))));
        rules.add(rule("cancel-http",op("eq",ref("cancel","httpStatus"),lit(202))));
        rules.add(rule("terminal-cancelled",op("eq",ref("terminal","status"),lit("CANCELLED"))));
        rules.add(rule("http-refund-complete",op("eq",ref("payment-after","refunded"),ref("payment-before","captured"))));
        rules.add(rule("http-sql-refund-consistent",op("eq",ref("payment-after","refunded"),ref("sql-payment","refunded"))));
        rules.add(rule("stock-restored",op("eq",ref("grpc-stock","reserved"),lit(0))));
        rules.add(rule("trace-create-exported",op("eq",ref("trace-create","observed"),lit(true))));
        rules.add(rule("trace-cancel-exported",op("eq",ref("trace-cancel","observed"),lit(true))));
        return Policy.compile(scenario,Json.obj("schemaVersion",1,"normalization",Json.obj(),"invariants",rules));
    }
    private static Observation observation(Scenario s,String step,Object data){
        var descriptor=s.byId().get(step);
        var kind=Kind.valueOf(Json.str(descriptor.args().get("source").literal()));
        String component=Json.str(descriptor.args().get("component").literal());
        return new Observation(step+":recorded",step,component,kind,descriptor.depends().stream().map(x->x+":recorded").toList(),data,true);
    }
    public static Capture run(int apiPort,int pgPort,int kafkaPort,int grpcPort,int tracePort,String version)throws IOException,InterruptedException,SQLException{
        if(version==null||!version.matches("[a-f0-9]{40}"))throw new IllegalArgumentException("Declare exact lab source revision");
        for(int p:List.of(apiPort,pgPort,kafkaPort,grpcPort,tracePort))if(p<1024||p>65535)throw new IllegalArgumentException("Invalid local lab port");
        String alice=secret("CAUSALQA_ORDERFLOW_ALICE_PASSWORD"),ops=secret("CAUSALQA_ORDERFLOW_OPS_PASSWORD");
        var readers=PostgresOrderFlow.localReaders(pgPort,secret("CAUSALQA_ORDERFLOW_READER_PASSWORD"));
        var transport=NativeTransport.load();
        UUID correlation=UUID.randomUUID();
        var created=exchange(apiPort,"/api/orders","POST",Json.obj("sku",SKU,"quantity",QTY,"unitPrice",AMOUNT/QTY),"alice",alice,correlation,token());
        status(created,201,"create order");UUID id=UUID.fromString(Json.str(Json.need(created.body(),"id")));
        var createData=order(created,id,correlation);
        var ready=awaitOrder(apiPort,id,correlation,alice,"FULFILLING");
        var readyData=order(ready,id,correlation);
        var paid=payment(exchange(apiPort,"/api/payments/"+id,"GET",null,"ops",ops,correlation,null),id);
        var cancel=exchange(apiPort,"/api/orders/"+id+"/cancel","POST",null,"alice",alice,correlation,null);
        status(cancel,202,"cancel order");var cancelData=order(cancel,id,correlation);
        var terminal=awaitOrder(apiPort,id,correlation,alice,"CANCELLED");
        var terminalData=order(terminal,id,correlation);
        var refunded=payment(exchange(apiPort,"/api/payments/"+id,"GET",null,"ops",ops,correlation,null),id);
        PostgresOrderFlow.Snapshot sql=null;NativeTransport.Events events=null;boolean settled=false;
        long deadline=System.nanoTime()+Duration.ofSeconds(90).toNanos();
        do{
            sql=PostgresOrderFlow.capture(readers,id);events=transport.events(kafkaPort,id,correlation,Duration.ofSeconds(20));
            var statusEvents=events.records().stream().filter(e->Json.str(e.get("type")).startsWith("ORDER_STATUS_")).map(e->e.get("eventIdentity")).distinct().count();
            boolean finalEvent=events.records().stream().anyMatch(e->"ORDER_STATUS_CANCELLED".equals(e.get("type")));
            Object count=sql.second().getOrDefault("notification",Map.of()).get("count");
            settled=sql.stable()&&sql.second().values().stream().noneMatch(Map::isEmpty)&&finalEvent&&count instanceof Number&&Json.longValue(count)==statusEvents;
            if(settled)break;
            Thread.sleep(400);
        }while(System.nanoTime()<deadline);
        if(!settled)throw new IOException("Terminal database and event checkpoint did not settle");
        var stock=transport.stock(grpcPort,SKU,Duration.ofSeconds(5));
        var nativeCapture=NativeOrderFlowCapture.from(sql,stock,events,version);
        if(nativeCapture.run().outcome()!=Outcome.COMPLETE)throw new IOException("Incomplete native checkpoint");
        var traceCreate=JaegerTrace.await(tracePort,created.trace(),created.parent(),"order-service",Duration.ofSeconds(40));
        var traceCancel=JaegerTrace.await(tracePort,cancel.trace(),cancel.parent(),"order-service",Duration.ofSeconds(40));
        Scenario scenario=scenario();Policy policy=policy(scenario);
        List<Observation> observations=new ArrayList<>();
        observations.add(observation(scenario,"create",createData));observations.add(observation(scenario,"ready",readyData));
        observations.add(observation(scenario,"payment-before",paid));observations.add(observation(scenario,"cancel",cancelData));
        observations.add(observation(scenario,"terminal",terminalData));observations.add(observation(scenario,"payment-after",refunded));
        for(var o:nativeCapture.run().observations())observations.add(observation(scenario,o.step(),o.data()));
        observations.add(observation(scenario,"trace-create",traceCreate.summary()));observations.add(observation(scenario,"trace-cancel",traceCancel.summary()));
        Run run=new Run(UUID.randomUUID().toString(),version,"recorded",scenario.digest(),scenario.seed(),Outcome.COMPLETE,observations,
                scenario.steps().stream().map(Scenario.Step::id).toList(),"Executed local paid-order cancellation with HTTP, SQL, Kafka, gRPC and exported traces.");
        return new Capture(scenario,policy,RecordedCapture.read(scenario,run.json()),Json.obj("scope","Fresh owned synthetic OrderFlow lab",
                "orderId",id.toString(),"correlationId",correlation.toString(),"native",nativeCapture.provenance(),
                "traces",Json.obj("create",traceCreate.provenance(),"cancel",traceCancel.provenance())));
    }
    public static void write(Capture capture,Path dest)throws IOException{
        Files.createDirectory(dest);
        var files=Map.of("scenario.json",capture.scenario().source(),"policy.json",capture.policy().source(),
                "run.json",capture.run().json(),"capture-provenance.json",capture.provenance());
        Map<String,Object> hashes=new TreeMap<>();
        for(var e:files.entrySet()){
            byte[] data=(Json.canonical(e.getValue())+"\n").getBytes(StandardCharsets.UTF_8);
            Files.write(dest.resolve(e.getKey()),data,StandardOpenOption.CREATE_NEW);hashes.put(e.getKey(),Json.sha256(data));
        }
        Files.writeString(dest.resolve("manifest.json"),Json.canonical(Json.obj("schemaVersion",1,"files",hashes))+"\n",StandardOpenOption.CREATE_NEW);
    }
    public static Capture read(Path dest)throws IOException{
        if(!Files.isDirectory(dest,LinkOption.NOFOLLOW_LINKS))throw new IOException("Capture directory is missing");
        var manifest=Json.map(Json.read(dest.resolve("manifest.json")));Json.keys(manifest,Set.of("schemaVersion","files"));
        if(Json.integer(Json.need(manifest,"schemaVersion"))!=1)throw new IOException("Invalid capture manifest");
        var hashes=Json.map(Json.need(manifest,"files"));if(!hashes.keySet().equals(CAPTURE_FILES))throw new IOException("Incomplete capture manifest");
        Map<String,Object> values=new HashMap<>();
        for(String name:CAPTURE_FILES){
            Path p=dest.resolve(name);if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||Files.size(p)>Json.MAX_BYTES)throw new IOException("Invalid capture file");
            byte[] data=Files.readAllBytes(p);if(!Json.sha256(data).equals(hashes.get(name)))throw new IOException("Capture digest mismatch");
            values.put(name,Json.parse(data));
        }
        Scenario s=Compiler.compile(values.get("scenario.json"));Policy p=Policy.compile(s,values.get("policy.json"));
        if(!s.digest().equals(scenario().digest())||!p.digest().equals(policy(s).digest()))throw new IOException("Unexpected live journey policy");
        return new Capture(s,p,RecordedCapture.read(s,values.get("run.json")),Json.map(values.get("capture-provenance.json")));
    }
}
