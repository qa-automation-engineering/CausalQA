package io.causalqa.verification;

import com.sun.net.httpserver.HttpServer;
import io.causalqa.application.HttpWorkflow;
import io.causalqa.classification.ComparisonEngine;
import io.causalqa.classification.Policy;
import io.causalqa.core.Json;
import io.causalqa.core.Model;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class HttpWorkflowTest {
    @TempDir Path evidence;
    private static Object source(Object... steps){return Json.obj("schemaVersion",2,"name","http-refund","seed",42,"steps",List.of(steps));}
    private static Map<String,Object> create(){return Json.obj("id","create","component","orders","depends",List.of(),"method","POST","path","/orders","body",Json.obj("units",1),"capture",Json.obj("id",Json.obj("path","/body/id","type","STRING")),"cleanup",Json.obj("method","DELETE","path","/orders/{create.id}"));}
    private static Map<String,Object> read(){return Json.obj("id","read","component","ledger","depends",List.of("create"),"method","GET","path","/orders/{create.id}","await",Json.obj("path","/body/ready","equals",true,"attempts",3,"intervalMs",1));}
    private static final class Lab implements AutoCloseable {
        final HttpServer server;
        final AtomicInteger deleted=new AtomicInteger(),reads=new AtomicInteger(),requests=new AtomicInteger(),resets=new AtomicInteger();
        Lab(int refund)throws Exception{
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),8);
            server.createContext("/",ex->{
                requests.incrementAndGet();Object body;
                if(ex.getRequestURI().getPath().equals("/__reset")){resets.incrementAndGet();reads.set(0);body=Json.obj("reset",true);}
                else if(ex.getRequestURI().getPath().equals("/noise"))body=Json.obj("noise","same");
                else if(ex.getRequestMethod().equals("DELETE")){deleted.incrementAndGet();body=Json.obj("deleted",true);}
                else if(ex.getRequestMethod().equals("POST"))body=Json.obj("id","owned-order");
                else body=Json.obj("refund",refund,"ready",reads.incrementAndGet()>1);
                byte[] bytes=Json.canonical(body).getBytes(StandardCharsets.UTF_8);ex.getResponseHeaders().set("Content-Type","application/json");ex.sendResponseHeaders(200,bytes.length);ex.getResponseBody().write(bytes);ex.close();
            });server.start();
        }
        HttpWorkflow.Environment environment(String version)throws Exception{return HttpWorkflow.Environment.compile(Json.obj("baseUri","http://127.0.0.1:"+server.getAddress().getPort(),"version",version));}
        @Override public void close(){server.stop(0);}
    }
    @Test void comparesIndependentLiveSystemsAndCleansBoth()throws Exception{
        var plan=HttpWorkflow.compile(source(create(),read()));
        try(var baseline=new Lab(100);var candidate=new Lab(90)){
            var a=HttpWorkflow.execute(plan,baseline.environment("baseline"),Duration.ofSeconds(5));
            var b=HttpWorkflow.execute(plan,candidate.environment("candidate"),Duration.ofSeconds(5));
            var policy=Policy.compile(plan.scenario(),Json.obj("schemaVersion",1,"normalization",Map.of(),"invariants",List.of()));
            var comparison=new ComparisonEngine().compare(plan.scenario(),policy,a.run(),b.run());
            assertEquals(ComparisonEngine.Status.REGRESSION,comparison.status());assertTrue(comparison.complete());assertFalse(comparison.releaseAllowed());
            assertEquals(1,baseline.deleted.get());assertEquals(1,candidate.deleted.get());assertEquals(2,baseline.reads.get());assertEquals(2,candidate.reads.get());
        }
    }
    @Test void reducesUserWorkflowAndIndependentlyReproducesIt()throws Exception{
        Object noise=Json.obj("id","noise","component","diagnostics","depends",List.of(),"method","GET","path","/noise","required",false);
        Object workflow=source(create(),noise,read());
        Object policy=Json.obj("schemaVersion",1,"normalization",Map.of(),"invariants",List.of());
        try(var baseline=new Lab(100);var candidate=new Lab(90)){
            Object a=Json.obj("baseUri",baseline.environment("baseline").origin().toString(),"version","baseline","reset",Json.obj("method","POST","path","/__reset"));
            Object b=Json.obj("baseUri",candidate.environment("candidate").origin().toString(),"version","candidate","reset",Json.obj("method","POST","path","/__reset"));
            var store=new io.causalqa.evidence.EvidenceStore(evidence);
            Object reduced=HttpWorkflow.minimize(store,workflow,policy,a,b,"read:recorded|VALUE|/body/refund",10,Duration.ofSeconds(15));
            assertEquals(true,Json.at(reduced,"/verifiedSignature"));assertEquals(2,Json.integer(Json.at(reduced,"/minimization/reducedSteps")));
            assertTrue(baseline.resets.get()>=3);assertTrue(candidate.resets.get()>=3);
            var reproduced=HttpWorkflow.compare(store,Json.at(reduced,"/workflow"),policy,a,b,Duration.ofSeconds(5));assertEquals(ComparisonEngine.Status.REGRESSION,reproduced.comparison().status());
        }
    }
    @Test void failedResponseContractCannotApproveRelease()throws Exception{
        var constrained=new java.util.TreeMap<>(read());constrained.put("responseSchema",Json.obj("type","object","required",List.of("refund"),"properties",Json.obj("refund",Json.obj("const",100))));
        var plan=HttpWorkflow.compile(source(create(),constrained));
        try(var lab=new Lab(90)){var capture=HttpWorkflow.execute(plan,lab.environment("test"),Duration.ofSeconds(5));assertEquals(Model.Outcome.INCOMPLETE,capture.run().outcome());assertTrue(capture.run().byId().get("read:recorded").complete());assertFalse(Json.list(Json.at(capture.run().byId().get("read:recorded").data(),"/contractErrors")).isEmpty());assertEquals(1,lab.deleted.get());}
    }
    @Test void unconvergedReadRetainsItsActualObservation()throws Exception{
        var bounded=new java.util.TreeMap<>(read());bounded.put("await",Json.obj("path","/body/ready","equals",true,"attempts",1,"intervalMs",1));
        var plan=HttpWorkflow.compile(source(create(),bounded));
        try(var lab=new Lab(100)){var capture=HttpWorkflow.execute(plan,lab.environment("test"),Duration.ofSeconds(5));assertEquals(Model.Outcome.INCOMPLETE,capture.run().outcome());assertTrue(capture.run().byId().get("read:recorded").complete());assertEquals(false,Json.at(capture.run().byId().get("read:recorded").data(),"/body/ready"));assertEquals(1,lab.deleted.get());}
    }
    @Test void conditionalBranchDoesNotExecuteItsMutation()throws Exception{
        var conditional=Json.obj("id","optional","component","orders","depends",List.of("create"),"method","POST","path","/never","when",Json.obj("ref","create.id","equals","another-order"));
        var plan=HttpWorkflow.compile(source(create(),conditional));
        try(var lab=new Lab(100)){var result=HttpWorkflow.execute(plan,lab.environment("test"),Duration.ofSeconds(5));assertEquals(Model.Outcome.COMPLETE,result.run().outcome());assertEquals(2,lab.requests.get());assertEquals(true,Json.at(result.run().byId().get("optional:recorded").data(),"/skipped"));}
    }
    @Test void missingDependencyIsRejectedBeforeNetworkAccess(){var broken=new java.util.TreeMap<>(read());broken.put("depends",List.of());assertThrows(IllegalArgumentException.class,()->HttpWorkflow.compile(source(create(),broken)));}
    @Test void pollingCannotRepeatMutations(){var broken=new java.util.TreeMap<>(read());broken.put("method","POST");assertThrows(IllegalArgumentException.class,()->HttpWorkflow.compile(source(create(),broken)));}
    @Test void externalEnvironmentIsRejected(){assertThrows(IllegalArgumentException.class,()->HttpWorkflow.Environment.compile(Json.obj("baseUri","https://example.com","version","test")));}
    @Test void requestCannotReplaceExplicitOrigin(){var broken=new java.util.TreeMap<>(create());broken.put("path","//example.com/other");assertThrows(IllegalArgumentException.class,()->HttpWorkflow.compile(source(broken)));}
    @Test void incorrectCapturedTypeCannotPass()throws Exception{
        var broken=new java.util.TreeMap<>(create());broken.put("capture",Json.obj("id",Json.obj("path","/body/id","type","INTEGER")));
        var plan=HttpWorkflow.compile(source(broken));
        try(var lab=new Lab(100)){assertNotEquals(Model.Outcome.COMPLETE,HttpWorkflow.execute(plan,lab.environment("test"),Duration.ofSeconds(5)).run().outcome());}
    }
    @Test void failingPreconditionStillCleansCreatedData()throws Exception{
        var broken=new java.util.TreeMap<>(read());broken.put("require",Json.obj("ref","create.id","equals","missing-order"));
        var plan=HttpWorkflow.compile(source(create(),broken));
        try(var lab=new Lab(100)){var result=HttpWorkflow.execute(plan,lab.environment("test"),Duration.ofSeconds(5));assertEquals(Model.Outcome.INCOMPLETE,result.run().outcome());assertEquals(1,lab.deleted.get());}
    }
}
