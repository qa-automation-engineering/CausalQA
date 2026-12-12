package io.causalqa.server;

import com.sun.net.httpserver.*;
import io.causalqa.application.CausalQA;
import io.causalqa.classification.Policy;
import io.causalqa.core.Json;
import io.causalqa.evidence.*;
import io.causalqa.fixtures.FixtureMode;
import io.causalqa.plans.DemoPlans;
import io.causalqa.scenario.Compiler;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local application; no external destinations or arbitrary command/SQL execution. */
public final class LocalServer implements AutoCloseable {
    private static final SecureRandom TOKENS = new SecureRandom();
    private final HttpRuntime runtime;private final boolean containerMode;private final EvidenceStore store;private final ProjectStore projects;private final JobRegistry jobs;private final CausalQA app=new CausalQA();private final AtomicBoolean busy=new AtomicBoolean();private final String token;private final String origin;
    public LocalServer(Path evidence,int port)throws IOException{this(evidence,port,false);}
    public LocalServer(Path evidence,int port,boolean containerMode)throws IOException{this.containerMode=containerMode;if(port<0||port>65535)throw new IllegalArgumentException("Invalid port");store=new EvidenceStore(evidence);projects=new ProjectStore(evidence.resolve(".projects"));jobs=new JobRegistry(evidence.resolve(".jobs"));byte[] bytes=new byte[32];TOKENS.nextBytes(bytes);token=HexFormat.of().formatHex(bytes);runtime=HttpRuntime.create(port,containerMode);origin="http://127.0.0.1:"+runtime.port();runtime.start(this::handle);}
    public String origin(){return origin;}
    private void handle(HttpExchange ex)throws IOException {
        try{
            if(!containerMode&&!ex.getRemoteAddress().getAddress().isLoopbackAddress()||!("127.0.0.1:"+runtime.port()).equals(ex.getRequestHeaders().getFirst("Host"))){json(ex,403,Json.obj("error","Local session only"));return;}
            String path=ex.getRequestURI().getRawPath(),method=ex.getRequestMethod();if(ex.getRequestURI().getRawQuery()!=null){json(ex,400,Json.obj("error","Query parameters are not accepted"));return;}
            if(method.equals("GET")){
                switch(path){case "/"->send(ex,200,"text/html; charset=utf-8",resource("index.html").replace("__SESSION_TOKEN__",token));case "/quickstart"->send(ex,200,"text/html; charset=utf-8",resource("quickstart.html"));case "/quickstart/ru"->send(ex,200,"text/html; charset=utf-8",resource("quickstart-ru.html"));case "/app.js"->send(ex,200,"text/javascript; charset=utf-8",resource("app.js"));case "/styles.css"->send(ex,200,"text/css; charset=utf-8",resource("styles.css"));case "/api/metadata"->json(ex,200,Json.obj("fixtures",List.of("orders","subscriptions"),"variants",Arrays.stream(FixtureMode.values()).map(Enum::name).toList(),"experiments",DemoPlans.defects().stream().map(DemoPlans.Experiment::json).toList()));case "/api/history"->json(ex,200,Json.obj("runs",store.history(),"busy",busy.get(),"registry",store.registrySummary()));case "/api/projects"->json(ex,200,Json.obj("projects",projects.list()));case "/api/jobs"->json(ex,200,Json.obj("jobs",jobs.list()));default->{if(path.matches("/api/jobs/[a-f0-9-]{36}")){json(ex,200,jobView(jobs.get(path.substring("/api/jobs/".length()))));}else if(path.matches("/api/projects/[a-f0-9-]{36}")){json(ex,200,projectView(projects.load(path.substring("/api/projects/".length()))));}else if(path.matches("/export/[a-f0-9-]{36}/(json|csv|junit|html|workflow)")){export(ex,path);}else if(path.matches("/api/result/[a-f0-9-]{36}")){var b=store.load(path.substring("/api/result/".length()));json(ex,200,bundle(b));}else if(path.matches("/report/[a-f0-9-]{36}")){var b=store.load(path.substring("/report/".length()));send(ex,200,"text/html; charset=utf-8",ReportWriter.html(b.comparison()));}else json(ex,404,Json.obj("error","Not found"));}}
                return;
            }
            if(!method.equals("POST")){json(ex,405,Json.obj("error","Method not supported"));return;}
            if(!origin.equals(ex.getRequestHeaders().getFirst("Origin"))||!token.equals(ex.getRequestHeaders().getFirst("X-CausalQA-Session"))||!"application/json".equalsIgnoreCase(ex.getRequestHeaders().getFirst("Content-Type"))){json(ex,403,Json.obj("error","Local session confirmation required"));return;}
            Map<String,Object> input;try(var in=ex.getRequestBody()){byte[] raw=in.readNBytes(1024*1024+1);if(raw.length>1024*1024){json(ex,413,Json.obj("error","Request limit exceeded"));return;}input=Json.map(Json.parse(raw));}
            if(path.matches("/api/jobs/[a-f0-9-]{36}/cancel")){Json.keys(input,Set.of());json(ex,200,jobs.cancel(path.split("/")[3]));return;}
            if(path.equals("/api/jobs")){
                Json.keys(input,Set.of("scenario","policy","variant","environmentMode"));
                var scenario=Compiler.compile(document(Json.need(input,"scenario")));var policy=Policy.compile(scenario,document(Json.need(input,"policy")));
                var variant=FixtureMode.valueOf(Json.str(Json.need(input,"variant")));var mode=CausalQA.EnvironmentMode.valueOf(Json.str(Json.need(input,"environmentMode")));
                if(scenario.fixture().equals("recorded"))throw new IllegalArgumentException("Recorded captures use offline comparison");
                if(!busy.compareAndSet(false,true)){json(ex,409,Json.obj("error","A comparison is already executing"));return;}
                try{json(ex,202,jobs.submit(()->Json.obj("id",app.execute(store,scenario,policy,variant,mode,Duration.ofSeconds(90)).id()),()->busy.set(false)));}
                catch(IOException|RuntimeException failure){busy.set(false);throw failure;}
                return;
            }
            if(path.equals("/api/workflow/minimize")){
                Json.keys(input,Set.of("id","signature","baseline","candidate","confirm"));
                if(!"owned-test-lab".equals(input.get("confirm")))throw new IllegalArgumentException("Explicit owned local test lab confirmation required");
                var original=store.load(Json.str(Json.need(input,"id")));
                var provenance=Json.map(Json.parse(verifiedFile(original,"capture-provenance.json")));
                if(!"user-http-workflow-v2".equals(provenance.get("kind"))||original.comparison().status()!=io.causalqa.classification.ComparisonEngine.Status.REGRESSION||!original.comparison().signatures().contains(Json.str(input.get("signature"))))throw new IllegalArgumentException("An observed user-workflow regression signature is required");
                if(!busy.compareAndSet(false,true)){json(ex,409,Json.obj("error","A comparison is already executing"));return;}
                try{json(ex,200,io.causalqa.application.HttpWorkflow.minimize(store,Json.need(provenance,"workflow"),original.policy().source(),document(Json.need(input,"baseline")),document(Json.need(input,"candidate")),Json.str(Json.need(input,"signature")),12,Duration.ofSeconds(100)));}
                finally{busy.set(false);}return;
            }
            if(path.equals("/api/workflow/validate")){
                Json.keys(input,Set.of("scenario","policy"));var plan=io.causalqa.application.HttpWorkflow.compile(document(Json.need(input,"scenario")));
                var policy=Policy.compile(plan.scenario(),document(Json.need(input,"policy")));json(ex,200,Json.obj("valid",true,"steps",plan.scenario().steps().size(),"scenarioDigest",plan.scenario().digest(),"policyDigest",policy.digest()));return;
            }
            if(path.equals("/api/workflow/jobs")){
                Json.keys(input,Set.of("scenario","policy","baseline","candidate","confirm"));
                if(!"owned-test-lab".equals(input.get("confirm")))throw new IllegalArgumentException("Explicit owned local test lab confirmation required");
                Object scenario=document(Json.need(input,"scenario")),policy=document(Json.need(input,"policy")),baseline=document(Json.need(input,"baseline")),candidate=document(Json.need(input,"candidate"));
                var plan=io.causalqa.application.HttpWorkflow.compile(scenario);Policy.compile(plan.scenario(),policy);
                var a=io.causalqa.application.HttpWorkflow.Environment.compile(baseline);var b=io.causalqa.application.HttpWorkflow.Environment.compile(candidate);
                io.causalqa.application.HttpWorkflow.isolation(a,b);io.causalqa.application.HttpWorkflow.preflight(plan,a);io.causalqa.application.HttpWorkflow.preflight(plan,b);
                if(!busy.compareAndSet(false,true)){json(ex,409,Json.obj("error","A comparison is already executing"));return;}
                try{json(ex,202,jobs.submit(()->Json.obj("id",io.causalqa.application.HttpWorkflow.compare(store,scenario,policy,baseline,candidate,Duration.ofSeconds(90)).id()),()->busy.set(false)));}
                catch(IOException|RuntimeException failure){busy.set(false);throw failure;}
                return;
            }
            if(path.equals("/api/projects")){Json.keys(input,Set.of("name","scenario","policy"));json(ex,201,projects.save(Json.need(input,"name"),document(Json.need(input,"scenario")),document(Json.need(input,"policy"))));return;}
            if(path.equals("/api/plan")){Json.keys(input,Set.of("fixture","seed","journey"));var p=DemoPlans.choose(Json.str(Json.need(input,"fixture")),Json.longValue(Json.need(input,"seed")),Json.str(input.getOrDefault("journey","standard")));json(ex,200,Json.obj("scenario",p.scenario().source(),"policy",p.policy().source(),"scenarioText",Json.canonical(p.scenario().source()),"policyText",Json.canonical(p.policy().source())));return;}
            if(path.equals("/api/validate")){Json.keys(input,Set.of("scenario","policy"));var s=Compiler.compile(document(Json.need(input,"scenario")));var p=Policy.compile(s,document(Json.need(input,"policy")));json(ex,200,Json.obj("valid",true,"steps",s.steps().size(),"scenarioDigest",s.digest(),"policyDigest",p.digest()));return;}
            if(!Set.of("/api/run","/api/minimize").contains(path)){json(ex,404,Json.obj("error","Not found"));return;}
            if(!busy.compareAndSet(false,true)){json(ex,409,Json.obj("error","A comparison is already executing"));return;}
            try{
                if(path.equals("/api/run")){Json.keys(input,Set.of("scenario","policy","variant","environmentMode"));var s=Compiler.compile(document(Json.need(input,"scenario")));var p=Policy.compile(s,document(Json.need(input,"policy")));if(s.fixture().equals("recorded"))throw new IllegalArgumentException("Recorded captures use offline comparison");var b=app.execute(store,s,p,FixtureMode.valueOf(Json.str(Json.need(input,"variant"))),CausalQA.EnvironmentMode.valueOf(Json.str(Json.need(input,"environmentMode"))),Duration.ofSeconds(90));json(ex,200,bundle(b));}
                else {Json.keys(input,Set.of("id","signature"));var b=store.load(Json.str(Json.need(input,"id")));var r=app.minimize(store,b,Json.str(Json.need(input,"signature")),12,Duration.ofSeconds(100));json(ex,200,r.json());}
            }finally{busy.set(false);}
        }catch(IllegalArgumentException exn){json(ex,400,Json.obj("error",exn.getMessage()==null?"Invalid input":exn.getMessage()));}
        catch(IOException|RuntimeException exn){json(ex,500,Json.obj("error","Unable to execute or verify requested evidence"));}
        finally{ex.close();}
    }
    private static Object document(Object input){return input instanceof String text?Json.parse(text):input;}
    private static Object projectView(Map<String,Object> stored){var result=new TreeMap<String,Object>(stored);result.put("scenarioText",Json.canonical(stored.get("scenario")));result.put("policyText",Json.canonical(stored.get("policy")));return result;}
    private Object jobView(Object stored){
        var result=new TreeMap<String,Object>(Json.map(stored));
        if("COMPLETED".equals(result.get("status"))){
            try{result.put("result",bundle(store.load(Json.str(Json.at(result,"/result/id")))));}
            catch(IOException|RuntimeException ex){result.put("status","INVALID");result.put("detail","Stored execution evidence could not be verified");result.put("result",null);}
        }
        return result;
    }
    private static Object comparisonView(EvidenceStore.Bundle bundle){
        var comparison=new TreeMap<String,Object>(Json.map(bundle.comparison().json()));var findings=new ArrayList<Object>();
        for(Object value:Json.list(comparison.get("findings"))){
            var finding=new TreeMap<String,Object>(Json.map(value));var difference=new TreeMap<String,Object>(Json.map(finding.get("difference")));
            difference.put("baselineText",Json.bool(difference.get("baselinePresent"))?Json.canonical(difference.get("baseline")):"(absent)");
            difference.put("candidateText",Json.bool(difference.get("candidatePresent"))?Json.canonical(difference.get("candidate")):"(absent)");
            finding.put("difference",difference);findings.add(finding);
        }
        comparison.put("findings",findings);return comparison;
    }
    private static byte[] verifiedFile(EvidenceStore.Bundle b,String name)throws IOException{
        var hashes=Json.map(Json.at(Json.read(b.directory().resolve("manifest.json")),"/files"));
        Path p=b.directory().resolve(name);
        if(!hashes.containsKey(name)||!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||Files.size(p)>Json.MAX_BYTES)throw new IOException("Evidence file unavailable");
        byte[] bytes=Files.readAllBytes(p);if(!Json.sha256(bytes).equals(hashes.get(name)))throw new IOException("Evidence digest mismatch");return bytes;
    }
    private void export(HttpExchange ex,String path)throws IOException{
        String[] parts=path.split("/");var b=store.load(parts[2]);
        if(parts[3].equals("workflow")){
            var provenance=Json.map(Json.parse(verifiedFile(b,"capture-provenance.json")));if(!"user-http-workflow-v2".equals(provenance.get("kind")))throw new IllegalArgumentException("This bundle has no user workflow");
            ex.getResponseHeaders().set("Content-Disposition","attachment; filename=workflow.json");send(ex,200,"application/json; charset=utf-8",Json.canonical(Json.need(provenance,"workflow")));return;
        }
        String name=switch(parts[3]){case "json"->"comparison.json";case "csv"->"findings.csv";case "junit"->"junit.xml";case "html"->"report.html";default->throw new IllegalArgumentException("Unknown export");};
        String type=switch(parts[3]){case "json"->"application/json";case "csv"->"text/csv";case "junit"->"application/xml";default->"text/html";};
        ex.getResponseHeaders().set("Content-Disposition","attachment; filename="+name);
        send(ex,200,type+"; charset=utf-8",new String(verifiedFile(b,name),StandardCharsets.UTF_8));
    }
    private static Object bundle(EvidenceStore.Bundle b)throws IOException{
        Object traceEvidence=Map.of(),workflow=null;
        if(Files.isRegularFile(b.directory().resolve("capture-provenance.json"),LinkOption.NOFOLLOW_LINKS)){
            var provenance=Json.map(Json.parse(verifiedFile(b,"capture-provenance.json")));
            if("user-http-workflow-v2".equals(provenance.get("kind")))workflow=Json.need(provenance,"workflow");
            if("orderflow-live-v1".equals(provenance.get("kind"))){
                Object a=Json.at(provenance,"/baseline/traces"),c=Json.at(provenance,"/candidate/traces");
                if(a!=Json.MISSING&&c!=Json.MISSING)traceEvidence=Json.obj("baseline",a,"candidate",c);
            }
        }
        return Json.obj("id",b.id(),"scenario",b.scenario().source(),"policy",b.policy().source(),
                "baselineVersion",b.baseline().version(),"candidateVersion",b.candidate().version(),
                "baselineOutcome",b.baseline().outcome().name(),"candidateOutcome",b.candidate().outcome().name(),
                "traceEvidence",traceEvidence,"workflow",workflow,"comparison",comparisonView(b),"scenarioText",Json.canonical(b.scenario().source()),"policyText",Json.canonical(b.policy().source()));
    }
    private static String resource(String name)throws IOException{try(InputStream in=LocalServer.class.getResourceAsStream("/web/"+name)){if(in==null)throw new IOException("Web resource missing");return new String(in.readAllBytes(),StandardCharsets.UTF_8);}}
    private static void json(HttpExchange ex,int status,Object value)throws IOException{send(ex,status,"application/json; charset=utf-8",Json.canonical(value));}
    private static void send(HttpExchange ex,int status,String type,String body)throws IOException {byte[] raw=body.getBytes(StandardCharsets.UTF_8);var headers=ex.getResponseHeaders();headers.set("Content-Type",type);headers.set("Cache-Control","no-store");headers.set("X-Content-Type-Options","nosniff");headers.set("X-Frame-Options","DENY");headers.set("Referrer-Policy","no-referrer");headers.set("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");ex.sendResponseHeaders(status,raw.length);ex.getResponseBody().write(raw);}
    @Override public void close(){jobs.close();runtime.close();}
}