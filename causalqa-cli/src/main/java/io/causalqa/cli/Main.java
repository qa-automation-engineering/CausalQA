package io.causalqa.cli;

import io.causalqa.application.CausalQA;
import io.causalqa.classification.Policy;
import io.causalqa.core.*;
import io.causalqa.core.Model.Run;
import io.causalqa.evidence.EvidenceStore;
import io.causalqa.fixtures.FixtureMode;
import io.causalqa.observation.RecordedCapture;
import io.causalqa.observation.OrderFlowArchive;
import io.causalqa.observation.PostgresOrderFlow;
import io.causalqa.observation.PostgresCapture;
import io.causalqa.plans.DemoPlans;
import io.causalqa.scenario.Compiler;
import io.causalqa.server.LocalServer;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;

public final class Main {
    private Main(){}
    public static void main(String[] args){var out=new PrintStream(System.out,true,StandardCharsets.UTF_8);var err=new PrintStream(System.err,true,StandardCharsets.UTF_8);int code=execute(args,out,err);out.flush();err.flush();System.exit(code);}
    public static int execute(String[] args,PrintStream out,PrintStream err){try{
        if(args.length==0||Set.of("help","--help","-h").contains(args[0])){out.println(help());return 0;}
        if(args[0].equals("--version")){out.println("CausalQA 1.0.1");return 0;}
        String command=args[0];Map<String,String> opts=options(args);if(opts.containsKey("help")){out.println(help());return 0;}
        Path storePath=Path.of(opts.getOrDefault("store","causalqa-runs"));CausalQA app=new CausalQA();
        switch(command){
            case "init"->{allowed(opts,"fixture","seed","out","journey");var p=DemoPlans.choose(opts.getOrDefault("fixture","orders"),number(opts,"seed",42),opts.getOrDefault("journey","standard"));Path dest=Path.of(opts.getOrDefault("out","causalqa-project"));Files.createDirectory(dest);writeNew(dest.resolve("scenario.json"),p.scenario().source());writeNew(dest.resolve("policy.json"),p.policy().source());out.println("Created scenario.json and policy.json");return 0;}
            case "import-openapi"->{allowed(opts,"contract","operation","status","out");Object schema=OpenApiContract.response(ScenarioDocument.read(requiredPath(opts,"contract")),required(opts,"operation"),opts.getOrDefault("status","200"));writeNew(requiredPath(opts,"out"),schema);out.println("Selected JSON response contract exported; server URLs were not used");return 0;}
            case "validate"->{allowed(opts,"scenario","policy");var s=Compiler.compile(ScenarioDocument.read(requiredPath(opts,"scenario")));var p=Policy.compile(s,ScenarioDocument.read(requiredPath(opts,"policy")));out.println(Json.canonical(Json.obj("valid",true,"steps",s.steps().size(),"scenarioDigest",s.digest(),"policyDigest",p.digest())));return 0;}
            case "demo"->{allowed(opts,"fixture","variant","seed","mode","store","journey");var p=DemoPlans.choose(opts.getOrDefault("fixture","orders"),number(opts,"seed",42),opts.getOrDefault("journey","standard"));var b=app.execute(new EvidenceStore(storePath),p.scenario(),p.policy(),FixtureMode.valueOf(opts.getOrDefault("variant","REFUND_SHORT")),CausalQA.EnvironmentMode.valueOf(opts.getOrDefault("mode","SEQUENTIAL")),Duration.ofSeconds(90));show(out,b);return CausalQA.exitCode(b.comparison());}
            case "minimize-workflow"->{
                allowed(opts,"scenario","policy","baseline","candidate","confirm","signature","trials","seconds","store","out");
                if(!"owned-test-lab".equals(required(opts,"confirm")))throw new IllegalArgumentException("Explicit owned local test lab confirmation required");
                Object result=io.causalqa.application.HttpWorkflow.minimize(new EvidenceStore(storePath),ScenarioDocument.read(requiredPath(opts,"scenario")),ScenarioDocument.read(requiredPath(opts,"policy")),ScenarioDocument.read(requiredPath(opts,"baseline")),ScenarioDocument.read(requiredPath(opts,"candidate")),required(opts,"signature"),Math.toIntExact(number(opts,"trials",15)),Duration.ofSeconds(number(opts,"seconds",120)));
                if(opts.containsKey("out"))writeNew(requiredPath(opts,"out"),Json.at(result,"/workflow"));out.println(Json.canonical(result));return Json.bool(Json.at(result,"/verifiedSignature"))?0:3;
            }
            case "workflow"->{
                allowed(opts,"scenario","policy","baseline","candidate","confirm","store","seconds");
                if(!"owned-test-lab".equals(required(opts,"confirm")))throw new IllegalArgumentException("Explicit owned local test lab confirmation required");
                var result=io.causalqa.application.HttpWorkflow.compare(new EvidenceStore(storePath),ScenarioDocument.read(requiredPath(opts,"scenario")),ScenarioDocument.read(requiredPath(opts,"policy")),ScenarioDocument.read(requiredPath(opts,"baseline")),ScenarioDocument.read(requiredPath(opts,"candidate")),Duration.ofSeconds(number(opts,"seconds",90)));
                show(out,result);return CausalQA.exitCode(result.comparison());
            }
            case "run"->{allowed(opts,"scenario","policy","variant","mode","store");var s=Compiler.compile(ScenarioDocument.read(requiredPath(opts,"scenario")));var p=Policy.compile(s,ScenarioDocument.read(requiredPath(opts,"policy")));if(s.fixture().equals("recorded"))throw new IllegalArgumentException("Use compare for recorded captures");var b=app.execute(new EvidenceStore(storePath),s,p,FixtureMode.valueOf(opts.getOrDefault("variant","CLEAN")),CausalQA.EnvironmentMode.valueOf(opts.getOrDefault("mode","SEQUENTIAL")),Duration.ofSeconds(90));show(out,b);return CausalQA.exitCode(b.comparison());}
            case "compare"->{allowed(opts,"scenario","policy","baseline","candidate","store");var s=Compiler.compile(ScenarioDocument.read(requiredPath(opts,"scenario")));var p=Policy.compile(s,ScenarioDocument.read(requiredPath(opts,"policy")));Object av=Json.read(requiredPath(opts,"baseline")),bv=Json.read(requiredPath(opts,"candidate"));Run a=s.fixture().equals("recorded")?RecordedCapture.read(s,av):Run.from(av);Run b=s.fixture().equals("recorded")?RecordedCapture.read(s,bv):Run.from(bv);var result=new EvidenceStore(storePath).save(s,p,a,b);show(out,result);return CausalQA.exitCode(result.comparison());}
            case "capture-orderflow-sql"->{allowed(opts,"order-id","version","port","confirm","out");if(!"owned-test-lab".equals(required(opts,"confirm")))throw new IllegalArgumentException("Explicit owned local test lab confirmation required");String version=required(opts,"version");if(!version.matches("[a-f0-9]{40}"))throw new IllegalArgumentException("Invalid declared source revision");UUID orderId=UUID.fromString(required(opts,"order-id"));Path dest=requiredPath(opts,"out");if(Files.exists(dest,LinkOption.NOFOLLOW_LINKS))throw new IllegalArgumentException("Capture output must be new");var readers=PostgresOrderFlow.localReaders(Math.toIntExact(number(opts,"port",15432)),System.getenv("CAUSALQA_ORDERFLOW_READER_PASSWORD"));PostgresOrderFlow.Snapshot snapshot;try{snapshot=PostgresOrderFlow.capture(readers,orderId);}catch(java.sql.SQLException ex){throw new IOException("Native PostgreSQL collection failed: "+ex.getMessage());}var c=PostgresCapture.from(snapshot,version);Files.createDirectory(dest);writeNew(dest.resolve("scenario.json"),c.scenario().source());writeNew(dest.resolve("policy.json"),c.policy().source());writeNew(dest.resolve("run.json"),c.run().json());writeNew(dest.resolve("capture-provenance.json"),c.provenance());out.println(Json.canonical(Json.obj("runId",c.run().runId(),"outcome",c.run().outcome().name(),"stableServices",snapshot.stableServices())));return c.run().outcome()==io.causalqa.core.Model.Outcome.COMPLETE?0:3;}
            case "capture-orderflow-native"->{allowed(opts,"order-id","correlation-id","version","port","kafka-port","grpc-port","sku","confirm","out");if(!"owned-test-lab".equals(required(opts,"confirm")))throw new IllegalArgumentException("Explicit owned local test lab confirmation required");String version=required(opts,"version");if(!version.matches("[a-f0-9]{40}"))throw new IllegalArgumentException("Invalid declared source revision");UUID orderId=UUID.fromString(required(opts,"order-id")),correlationId=UUID.fromString(required(opts,"correlation-id"));Path dest=requiredPath(opts,"out");if(Files.exists(dest,LinkOption.NOFOLLOW_LINKS))throw new IllegalArgumentException("Capture output must be new");var nativeAccess=io.causalqa.observation.NativeTransport.load();var readers=PostgresOrderFlow.localReaders(Math.toIntExact(number(opts,"port",15432)),System.getenv("CAUSALQA_ORDERFLOW_READER_PASSWORD"));PostgresOrderFlow.Snapshot sql;try{sql=PostgresOrderFlow.capture(readers,orderId);}catch(java.sql.SQLException ex){throw new IOException("Native SQL collection failed: "+ex.getMessage());}var stock=nativeAccess.stock(Math.toIntExact(number(opts,"grpc-port",19090)),opts.getOrDefault("sku","SKU-1"),Duration.ofSeconds(5));var events=nativeAccess.events(Math.toIntExact(number(opts,"kafka-port",19092)),orderId,correlationId,Duration.ofSeconds(30));var c=io.causalqa.observation.NativeOrderFlowCapture.from(sql,stock,events,version);Files.createDirectory(dest);writeNew(dest.resolve("scenario.json"),c.scenario().source());writeNew(dest.resolve("policy.json"),c.policy().source());writeNew(dest.resolve("run.json"),c.run().json());writeNew(dest.resolve("capture-provenance.json"),c.provenance());out.println(Json.canonical(Json.obj("runId",c.run().runId(),"outcome",c.run().outcome().name(),"events",events.records().size())));return c.run().outcome()==io.causalqa.core.Model.Outcome.COMPLETE?0:3;}
            case "capture-orderflow-live"->{allowed(opts,"version","api-port","port","kafka-port","grpc-port","trace-port","confirm","out");if(!"owned-test-lab".equals(required(opts,"confirm")))throw new IllegalArgumentException("Explicit owned local test lab confirmation required");Path dest=requiredPath(opts,"out");if(Files.exists(dest,LinkOption.NOFOLLOW_LINKS))throw new IllegalArgumentException("Capture output must be new");var c=io.causalqa.observation.LiveOrderFlowJourney.run(Math.toIntExact(number(opts,"api-port",8080)),Math.toIntExact(number(opts,"port",15432)),Math.toIntExact(number(opts,"kafka-port",19092)),Math.toIntExact(number(opts,"grpc-port",19090)),Math.toIntExact(number(opts,"trace-port",16686)),required(opts,"version"));io.causalqa.observation.LiveOrderFlowJourney.write(c,dest);out.println(Json.canonical(Json.obj("runId",c.run().runId(),"outcome",c.run().outcome().name(),"observations",c.run().observations().size())));return 0;}
            case "compare-orderflow-live"->{allowed(opts,"baseline","candidate","store");var a=io.causalqa.observation.LiveOrderFlowJourney.read(requiredPath(opts,"baseline"));var b=io.causalqa.observation.LiveOrderFlowJourney.read(requiredPath(opts,"candidate"));var result=new EvidenceStore(storePath).save(a.scenario(),a.policy(),a.run(),b.run(),Json.obj("kind","orderflow-live-v1","baseline",a.provenance(),"candidate",b.provenance()));show(out,result);return CausalQA.exitCode(result.comparison());}
            case "compare-orderflow"->{allowed(opts,"baseline","candidate","store");var a=OrderFlowArchive.read(requiredPath(opts,"baseline"));var b=OrderFlowArchive.read(requiredPath(opts,"candidate"));var result=new EvidenceStore(storePath).save(a.scenario(),a.policy(),a.run(),b.run(),Json.obj("kind","orderflow-ci-archive-v1","baseline",a.provenance(),"candidate",b.provenance()));show(out,result);return CausalQA.exitCode(result.comparison());}
            case "minimize"->{allowed(opts,"id","signature","trials","seconds","store");var store=new EvidenceStore(storePath);var b=store.load(required(opts,"id"));var m=app.minimize(store,b,required(opts,"signature"),Math.toIntExact(number(opts,"trials",15)),Duration.ofSeconds(number(opts,"seconds",120)));out.println(Json.canonical(m.json()));return m.verified()==null?3:0;}
            case "report"->{allowed(opts,"id","store","format","out");var b=new EvidenceStore(storePath).load(required(opts,"id"));String name=switch(opts.getOrDefault("format","html")){case "html"->"report.html";case "json"->"comparison.json";case "csv"->"findings.csv";case "junit"->"junit.xml";default->throw new IllegalArgumentException("Unknown report format");};Path input=b.directory().resolve(name);if(opts.containsKey("out")){Files.copy(input,Path.of(opts.get("out")));out.println("Report exported: "+Path.of(opts.get("out")).toAbsolutePath().normalize());}else out.print(Files.readString(input,StandardCharsets.UTF_8));return 0;}
            case "gate"->{allowed(opts,"id","store");var b=new EvidenceStore(storePath).load(required(opts,"id"));show(out,b);return CausalQA.exitCode(b.comparison());}
            case "stability"->{allowed(opts,"ids","store");var ids=Arrays.asList(required(opts,"ids").split(",",-1));if(ids.size()<2||ids.size()>100||new HashSet<>(ids).size()!=ids.size())throw new IllegalArgumentException("Expected 2..100 distinct comparison bundle IDs");var store=new EvidenceStore(storePath);var comparisons=new ArrayList<io.causalqa.classification.ComparisonEngine.Comparison>();for(String id:ids)comparisons.add(store.load(id).comparison());var result=io.causalqa.classification.ComparisonEngine.stability(comparisons);boolean permitted=Set.of(io.causalqa.classification.ComparisonEngine.Status.PASS,io.causalqa.classification.ComparisonEngine.Status.EXPECTED_CHANGE).contains(result.status());out.println(Json.canonical(Json.obj("stability",result.json(),"releaseAllowed",permitted,"ids",ids)));return permitted?0:switch(result.status()){case REGRESSION->2;case INFRA_ERROR->4;default->3;};}
            case "history"->{allowed(opts,"store");out.println(Json.canonical(new EvidenceStore(storePath).history()));return 0;}
            case "health"->{
                allowed(opts,"port");int port=Math.toIntExact(number(opts,"port",18780));if(port<1||port>65535)throw new IllegalArgumentException("Invalid local health port");
                try(var client=java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).proxy(java.net.ProxySelector.of(null)).build()){
                    var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+"/api/metadata")).timeout(Duration.ofSeconds(2)).GET().build();var reply=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofInputStream());
                    try(var input=reply.body()){byte[] bytes=input.readNBytes(65537);if(reply.statusCode()!=200||bytes.length>65536)throw new IOException("Local workspace is not ready");var data=Json.map(Json.parse(bytes));Json.list(Json.need(data,"fixtures"));Json.list(Json.need(data,"variants"));}
                }out.println("CausalQA workspace ready");return 0;
            }
            case "serve"->{allowed(opts,"port","store","container");if(opts.containsKey("container")&&!"owned-local-lab".equals(opts.get("container")))throw new IllegalArgumentException("Explicit owned-local-lab container mode required");try(LocalServer server=new LocalServer(storePath,Math.toIntExact(number(opts,"port",18780)),opts.containsKey("container"))){out.println("CausalQA: "+server.origin());out.flush();Runtime.getRuntime().addShutdownHook(new Thread(server::close));new CountDownLatch(1).await();}return 0;}
            default->throw new IllegalArgumentException("Unknown command: "+command);
        }
    }catch(IllegalArgumentException|ArithmeticException e){err.println("Invalid input: "+e.getMessage());return 3;}catch(InterruptedException e){Thread.currentThread().interrupt();err.println("Interrupted");return 4;}catch(java.sql.SQLException|IOException|RuntimeException e){err.println("Execution or evidence error: "+e.getMessage());return 4;}}
    private static void show(PrintStream out,EvidenceStore.Bundle b){out.println(Json.canonical(Json.obj("id",b.id(),"status",b.comparison().status().name(),"releaseAllowed",b.comparison().releaseAllowed(),"complete",b.comparison().complete(),"signatures",b.comparison().signatures(),"report","report.html","reportPath",b.directory().resolve("report.html").toAbsolutePath().normalize().toString())));}
    private static void writeNew(Path p,Object v)throws IOException{Files.writeString(p,Json.canonical(v)+"\n",StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);}
    private static Map<String,String> options(String[] args){Map<String,String> opts=new LinkedHashMap<>();for(int i=1;i<args.length;i++){String key=args[i];if(key.equals("--help")){opts.put("help","true");continue;}if(!key.startsWith("--")||key.length()<3||i+1>=args.length||args[i+1].startsWith("--"))throw new IllegalArgumentException("Expected --name value");if(opts.putIfAbsent(key.substring(2),args[++i])!=null)throw new IllegalArgumentException("Duplicate option: "+key);}return opts;}
    private static void allowed(Map<String,String> opts,String... keys){Json.keys(new HashMap<String,Object>(opts),Set.of(keys));}
    private static String required(Map<String,String> opts,String key){String v=opts.get(key);if(v==null||v.isBlank())throw new IllegalArgumentException("Required --"+key);return v;}
    private static Path requiredPath(Map<String,String> opts,String key){return Path.of(required(opts,key));}
    private static long number(Map<String,String> opts,String key,long d){return opts.containsKey(key)?Long.parseLong(opts.get(key)):d;}
    private static String help(){return """
      CausalQA — deterministic comparison of owned synthetic backend fixtures and recorded observations
      init     [--fixture orders|subscriptions] [--journey standard|lifecycle] [--seed 42] [--out new-directory]
      import-openapi --contract OpenAPI-3.1-JSON-or-YAML --operation operationId --out schema.json [--status 200]
      validate --scenario JSON-or-YAML --policy JSON-or-YAML
      demo     [--fixture orders|subscriptions] [--journey standard|lifecycle] [--variant REFUND_SHORT] [--mode SEQUENTIAL|PARALLEL] [--store dir]
      run      --scenario file --policy file [--variant CLEAN] [--mode SEQUENTIAL|PARALLEL] [--store dir]
      minimize-workflow --scenario workflow-v2.json --policy file --baseline environment.json --candidate environment.json --confirm owned-test-lab --signature signature [--out reduced.json] [--trials 15] [--seconds 120] [--store dir]
      workflow --scenario workflow-v2.json --policy file --baseline environment.json --candidate environment.json --confirm owned-test-lab [--seconds 90] [--store dir]
      compare  --scenario file --policy file --baseline file --candidate file [--store dir]
      capture-orderflow-sql --order-id uuid --version commit --confirm owned-test-lab --out new-directory [--port 15432]
      capture-orderflow-native --order-id uuid --correlation-id uuid --version commit --confirm owned-test-lab --out new-directory [--port 15432] [--kafka-port 19092] [--grpc-port 19090] [--sku SKU-1]
      capture-orderflow-live --version commit --confirm owned-test-lab --out new-directory [--api-port 8080] [--port 15432] [--kafka-port 19092] [--grpc-port 19090] [--trace-port 16686]
      compare-orderflow-live --baseline capture-directory --candidate capture-directory [--store dir]
      compare-orderflow --baseline full-run.zip --candidate full-run.zip [--store dir]
      minimize --id bundle --signature signature [--trials 15] [--seconds 120] [--store dir]
      report   --id bundle [--format html|json|csv|junit] [--out new-file] [--store dir]
      gate     --id bundle [--store dir]
      stability --ids bundle1,bundle2[,bundle3] [--store dir]
      history  [--store dir]
      health   [--port 18780]
      serve    [--port 18780] [--store dir] [--container owned-local-lab]
      Exit codes: 0 permitted/success, 2 confirmed regression, 3 incomplete/blocked/invalid, 4 infrastructure/evidence error.
      Live replay supports bundled isolated fixture JVMs and the fixed authorized OrderFlow cancellation journey. SQL capture reads fixed local OrderFlow projections with an explicit reader credential. Recorded imports never connect to their sources.
      """;}
}