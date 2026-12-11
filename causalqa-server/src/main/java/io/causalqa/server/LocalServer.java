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
    private final HttpServer server;private final ExecutorService pool=Executors.newFixedThreadPool(8);private final EvidenceStore store;private final ProjectStore projects;private final CausalQA app=new CausalQA();private final AtomicBoolean busy=new AtomicBoolean();private final String token;private final String origin;
    public LocalServer(Path evidence,int port)throws IOException{if(port<0||port>65535)throw new IllegalArgumentException("Invalid port");store=new EvidenceStore(evidence);projects=new ProjectStore(evidence.resolve(".projects"));byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);token=HexFormat.of().formatHex(bytes);server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),port),32);origin="http://127.0.0.1:"+server.getAddress().getPort();server.setExecutor(pool);server.createContext("/",this::handle);server.start();}
    public String origin(){return origin;}
    private void handle(HttpExchange ex)throws IOException {
        try{
            if(!ex.getRemoteAddress().getAddress().isLoopbackAddress()||!("127.0.0.1:"+server.getAddress().getPort()).equals(ex.getRequestHeaders().getFirst("Host"))){json(ex,403,Json.obj("error","Local session only"));return;}
            String path=ex.getRequestURI().getRawPath(),method=ex.getRequestMethod();if(ex.getRequestURI().getRawQuery()!=null){json(ex,400,Json.obj("error","Query parameters are not accepted"));return;}
            if(method.equals("GET")){
                switch(path){case "/"->send(ex,200,"text/html; charset=utf-8",resource("index.html").replace("__SESSION_TOKEN__",token));case "/app.js"->send(ex,200,"text/javascript; charset=utf-8",resource("app.js"));case "/styles.css"->send(ex,200,"text/css; charset=utf-8",resource("styles.css"));case "/api/metadata"->json(ex,200,Json.obj("fixtures",List.of("orders","subscriptions"),"variants",Arrays.stream(FixtureMode.values()).map(Enum::name).toList(),"experiments",DemoPlans.defects().stream().map(DemoPlans.Experiment::json).toList()));case "/api/history"->json(ex,200,Json.obj("runs",store.history(),"busy",busy.get()));case "/api/projects"->json(ex,200,Json.obj("projects",projects.list()));default->{if(path.matches("/api/projects/[a-f0-9-]{36}")){json(ex,200,projects.load(path.substring("/api/projects/".length())));}else if(path.matches("/export/[a-f0-9-]{36}/(json|csv|junit|html)")){export(ex,path);}else if(path.matches("/api/result/[a-f0-9-]{36}")){var b=store.load(path.substring("/api/result/".length()));json(ex,200,bundle(b));}else if(path.matches("/report/[a-f0-9-]{36}")){var b=store.load(path.substring("/report/".length()));send(ex,200,"text/html; charset=utf-8",ReportWriter.html(b.comparison()));}else json(ex,404,Json.obj("error","Not found"));}}
                return;
            }
            if(!method.equals("POST")){json(ex,405,Json.obj("error","Method not supported"));return;}
            if(!origin.equals(ex.getRequestHeaders().getFirst("Origin"))||!token.equals(ex.getRequestHeaders().getFirst("X-CausalQA-Session"))||!"application/json".equalsIgnoreCase(ex.getRequestHeaders().getFirst("Content-Type"))){json(ex,403,Json.obj("error","Local session confirmation required"));return;}
            Map<String,Object> input;try(var in=ex.getRequestBody()){byte[] raw=in.readNBytes(1024*1024+1);if(raw.length>1024*1024){json(ex,413,Json.obj("error","Request limit exceeded"));return;}input=Json.map(Json.parse(raw));}
            if(path.equals("/api/projects")){Json.keys(input,Set.of("name","scenario","policy"));json(ex,201,projects.save(Json.need(input,"name"),Json.need(input,"scenario"),Json.need(input,"policy")));return;}
            if(path.equals("/api/plan")){Json.keys(input,Set.of("fixture","seed","journey"));var p=DemoPlans.choose(Json.str(Json.need(input,"fixture")),Json.longValue(Json.need(input,"seed")),Json.str(input.getOrDefault("journey","standard")));json(ex,200,Json.obj("scenario",p.scenario().source(),"policy",p.policy().source()));return;}
            if(path.equals("/api/validate")){Json.keys(input,Set.of("scenario","policy"));var s=Compiler.compile(Json.need(input,"scenario"));var p=Policy.compile(s,Json.need(input,"policy"));json(ex,200,Json.obj("valid",true,"steps",s.steps().size(),"scenarioDigest",s.digest(),"policyDigest",p.digest()));return;}
            if(!Set.of("/api/run","/api/minimize").contains(path)){json(ex,404,Json.obj("error","Not found"));return;}
            if(!busy.compareAndSet(false,true)){json(ex,409,Json.obj("error","A comparison is already executing"));return;}
            try{
                if(path.equals("/api/run")){Json.keys(input,Set.of("scenario","policy","variant","environmentMode"));var s=Compiler.compile(Json.need(input,"scenario"));var p=Policy.compile(s,Json.need(input,"policy"));if(s.fixture().equals("recorded"))throw new IllegalArgumentException("Recorded captures use offline comparison");var b=app.execute(store,s,p,FixtureMode.valueOf(Json.str(Json.need(input,"variant"))),CausalQA.EnvironmentMode.valueOf(Json.str(Json.need(input,"environmentMode"))),Duration.ofSeconds(90));json(ex,200,bundle(b));}
                else {Json.keys(input,Set.of("id","signature"));var b=store.load(Json.str(Json.need(input,"id")));var r=app.minimize(store,b,Json.str(Json.need(input,"signature")),12,Duration.ofSeconds(100));json(ex,200,r.json());}
            }finally{busy.set(false);}
        }catch(IllegalArgumentException exn){json(ex,400,Json.obj("error",exn.getMessage()==null?"Invalid input":exn.getMessage()));}
        catch(IOException|RuntimeException exn){json(ex,500,Json.obj("error","Unable to execute or verify requested evidence"));}
        finally{ex.close();}
    }
    private static byte[] verifiedFile(EvidenceStore.Bundle b,String name)throws IOException{
        var hashes=Json.map(Json.at(Json.read(b.directory().resolve("manifest.json")),"/files"));
        Path p=b.directory().resolve(name);
        if(!hashes.containsKey(name)||!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||Files.size(p)>Json.MAX_BYTES)throw new IOException("Evidence file unavailable");
        byte[] bytes=Files.readAllBytes(p);if(!Json.sha256(bytes).equals(hashes.get(name)))throw new IOException("Evidence digest mismatch");return bytes;
    }
    private void export(HttpExchange ex,String path)throws IOException{
        String[] parts=path.split("/");var b=store.load(parts[2]);
        String name=switch(parts[3]){case "json"->"comparison.json";case "csv"->"findings.csv";case "junit"->"junit.xml";case "html"->"report.html";default->throw new IllegalArgumentException("Unknown export");};
        String type=switch(parts[3]){case "json"->"application/json";case "csv"->"text/csv";case "junit"->"application/xml";default->"text/html";};
        ex.getResponseHeaders().set("Content-Disposition","attachment; filename="+name);
        send(ex,200,type+"; charset=utf-8",new String(verifiedFile(b,name),StandardCharsets.UTF_8));
    }
    private static Object bundle(EvidenceStore.Bundle b)throws IOException{
        Object traceEvidence=Map.of();
        if(Files.isRegularFile(b.directory().resolve("capture-provenance.json"),LinkOption.NOFOLLOW_LINKS)){
            var provenance=Json.map(Json.parse(verifiedFile(b,"capture-provenance.json")));
            if("orderflow-live-v1".equals(provenance.get("kind"))){
                Object a=Json.at(provenance,"/baseline/traces"),c=Json.at(provenance,"/candidate/traces");
                if(a!=Json.MISSING&&c!=Json.MISSING)traceEvidence=Json.obj("baseline",a,"candidate",c);
            }
        }
        return Json.obj("id",b.id(),"scenario",b.scenario().source(),"policy",b.policy().source(),
                "baselineVersion",b.baseline().version(),"candidateVersion",b.candidate().version(),
                "baselineOutcome",b.baseline().outcome().name(),"candidateOutcome",b.candidate().outcome().name(),
                "traceEvidence",traceEvidence,"comparison",b.comparison().json());
    }
    private static String resource(String name)throws IOException{try(InputStream in=LocalServer.class.getResourceAsStream("/web/"+name)){if(in==null)throw new IOException("Web resource missing");return new String(in.readAllBytes(),StandardCharsets.UTF_8);}}
    private static void json(HttpExchange ex,int status,Object value)throws IOException{send(ex,status,"application/json; charset=utf-8",Json.canonical(value));}
    private static void send(HttpExchange ex,int status,String type,String body)throws IOException {byte[] raw=body.getBytes(StandardCharsets.UTF_8);var headers=ex.getResponseHeaders();headers.set("Content-Type",type);headers.set("Cache-Control","no-store");headers.set("X-Content-Type-Options","nosniff");headers.set("X-Frame-Options","DENY");headers.set("Referrer-Policy","no-referrer");headers.set("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");ex.sendResponseHeaders(status,raw.length);ex.getResponseBody().write(raw);}
    @Override public void close(){server.stop(0);pool.shutdownNow();}
}
