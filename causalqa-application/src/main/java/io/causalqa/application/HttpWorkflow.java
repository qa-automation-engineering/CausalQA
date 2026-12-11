package io.causalqa.application;

import io.causalqa.core.Json;
import io.causalqa.core.Model;
import io.causalqa.scenario.Scenario;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/** User-defined stateful HTTP workflows against two explicitly owned local environments. */
public final class HttpWorkflow {
    private HttpWorkflow(){}
    private static final Set<String> METHODS=Set.of("GET","POST","PUT","PATCH","DELETE");
    private static final Pattern VARIABLE=Pattern.compile("\\{([A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+)\\}");
    public record Environment(URI origin,String version,Map<String,Object> reset,Map<String,String> headers,Map<String,Map<String,Object>> connections){
        public static Environment compile(Object value)throws IOException{
            var data=Json.map(value);Json.keys(data,Set.of("baseUri","version","reset","headers","connections"));URI origin=data.containsKey("baseUri")?URI.create(Json.str(data.get("baseUri"))):null;
            if(origin!=null&&(!"http".equals(origin.getScheme())||!"127.0.0.1".equals(origin.getHost())||origin.getPort()<1||origin.getPort()>65535||origin.getRawUserInfo()!=null||origin.getRawQuery()!=null||origin.getRawFragment()!=null||!Set.of("","/").contains(origin.getRawPath())))throw new IllegalArgumentException("Explicit loopback HTTP environment required");
            String version=Json.str(Json.need(data,"version"));Model.identifier(version);Map<String,Object> reset=null;
            if(data.containsKey("reset")){reset=Json.map(data.get("reset"));Json.keys(reset,Set.of("method","path","body"));requestShape(reset);var refs=new HashSet<String>();references(reset,refs);if(!refs.isEmpty())throw new IllegalArgumentException("Environment reset cannot depend on workflow captures");}
            var headers=new TreeMap<String,String>();
            for(var entry:Json.map(data.getOrDefault("headers",Map.of())).entrySet()){
                String key=entry.getKey();if(!key.matches("[A-Za-z0-9-]{1,64}")||Set.of("host","connection","content-length","transfer-encoding","content-type").contains(key.toLowerCase(Locale.ROOT)))throw new IllegalArgumentException("Unsupported request header");
                Object configured=entry.getValue();String header;
                if(configured instanceof Map<?,?>){var reference=Json.map(configured);Json.keys(reference,Set.of("env"));String variable=Json.str(Json.need(reference,"env"));if(!variable.matches("[A-Za-z_][A-Za-z0-9_]{0,127}"))throw new IllegalArgumentException("Invalid header environment variable");header=System.getenv(variable);if(header==null)throw new IllegalArgumentException("Required header environment variable is unavailable");}
                else header=Json.str(configured);
                if(header.length()>8192||header.codePoints().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Invalid request header value");headers.put(key,header);
            }
            var connections=new TreeMap<String,Map<String,Object>>();
            for(var entry:Json.map(data.getOrDefault("connections",Map.of())).entrySet()){
                Model.identifier(entry.getKey());var configured=new TreeMap<String,Object>(Json.map(Json.freeze(entry.getValue())));String protocol=Json.str(Json.need(configured,"protocol"));int port=Json.integer(Json.need(configured,"port"));
                if(!Set.of("GRPC","SQL","KAFKA","TRACE").contains(protocol)||port<1||port>65535)throw new IllegalArgumentException("Invalid approved native connection");
                if(protocol.equals("GRPC")){java.nio.file.Path descriptor=java.nio.file.Path.of(Json.str(Json.need(configured,"descriptor")));if(!java.nio.file.Files.isRegularFile(descriptor,java.nio.file.LinkOption.NOFOLLOW_LINKS)||java.nio.file.Files.size(descriptor)>2*1024*1024)throw new IllegalArgumentException("Approved descriptor set unavailable");String hash=Json.sha256(java.nio.file.Files.readAllBytes(descriptor));if(configured.containsKey("descriptorSha256")&&!hash.equals(configured.get("descriptorSha256")))throw new IllegalArgumentException("Approved descriptor digest changed");configured.put("descriptorSha256",hash);}
                connections.put(entry.getKey(),Json.map(Json.freeze(configured)));
            }
            if(origin==null&&reset!=null)throw new IllegalArgumentException("An explicit HTTP origin is required for environment reset");
            return new Environment(origin==null?null:URI.create("http://127.0.0.1:"+origin.getPort()),version,reset,Map.copyOf(headers),Map.copyOf(connections));
        }
    }
    public record Plan(Scenario scenario,List<Map<String,Object>> steps,Map<String,Object> source){}
    public record Capture(Model.Run run,Object lifecycle){}
    public static Plan compile(Object value){
        var data=Json.map(Json.freeze(value));Json.keys(data,Set.of("schemaVersion","name","seed","steps"));
        if(Json.integer(Json.need(data,"schemaVersion"))!=2)throw new IllegalArgumentException("HTTP workflow schemaVersion must be 2");
        String name=Json.str(Json.need(data,"name"));Model.identifier(name);long seed=Json.longValue(Json.need(data,"seed"));if(seed<0)throw new IllegalArgumentException("Negative seed");
        List<Object> steps=Json.list(Json.need(data,"steps"));if(steps.isEmpty()||steps.size()>500)throw new IllegalArgumentException("Expected 1..500 workflow steps");
        var originals=new LinkedHashMap<String,Map<String,Object>>();var descriptors=new ArrayList<Object>();
        for(Object raw:steps){
            var step=Json.map(raw);Json.keys(step,Set.of("id","component","depends","method","path","body","capture","when","require","await","expectStatus","cleanup","compensate","required","responseSchema","protocol","connection","operation"));
            String id=Json.str(Json.need(step,"id")),component=Json.str(Json.need(step,"component"));Model.identifier(id);Model.identifier(component);
            if(id.contains(":")||id.contains(".")||originals.putIfAbsent(id,step)!=null)throw new IllegalArgumentException("Invalid or repeated step identifier");
            String protocol=protocol(step);
            if(protocol.equals("HTTP"))requestShape(step);else{Model.identifier(Json.str(Json.need(step,"connection")));Json.map(Json.need(step,"operation"));}
            if(step.containsKey("responseSchema"))io.causalqa.core.JsonContract.compile(step.get("responseSchema"));var captures=Json.map(step.getOrDefault("capture",Map.of()));
            for(var entry:captures.entrySet()){Model.identifier(entry.getKey());if(entry.getKey().contains("."))throw new IllegalArgumentException("Invalid capture name");var spec=Json.map(entry.getValue());Json.keys(spec,Set.of("path","type"));pointer(Json.str(Json.need(spec,"path")));if(!Set.of("STRING","INTEGER","NUMBER","BOOLEAN","OBJECT","ARRAY").contains(Json.str(Json.need(spec,"type"))))throw new IllegalArgumentException("Invalid capture type");}
            if(step.containsKey("await")){if(!(protocol.equals("HTTP")&&"GET".equals(step.get("method"))||Set.of("SQL","KAFKA","TRACE").contains(protocol)))throw new IllegalArgumentException("Only explicitly read-only operations may be polled");var wait=Json.map(step.get("await"));Json.keys(wait,Set.of("path","equals","attempts","intervalMs"));pointer(Json.str(Json.need(wait,"path")));Json.need(wait,"equals");int attempts=Json.integer(Json.need(wait,"attempts")),interval=Json.integer(Json.need(wait,"intervalMs"));if(attempts<1||attempts>100||interval<1||interval>1000||(long)attempts*interval>30000)throw new IllegalArgumentException("Invalid bounded polling budget");}
            for(String key:List.of("when","require"))if(step.containsKey(key)){var condition=Json.map(step.get(key));Json.keys(condition,Set.of("ref","equals"));Json.str(Json.need(condition,"ref"));Json.need(condition,"equals");}
            for(String key:List.of("cleanup","compensate"))if(step.containsKey(key)){var operation=Json.map(step.get(key));Json.keys(operation,Set.of("method","path","body"));requestShape(operation);}
            if(step.containsKey("expectStatus")){int status=Json.integer(step.get("expectStatus"));if(status<100||status>599)throw new IllegalArgumentException("Invalid HTTP status");}
            descriptors.add(Json.obj("id",id,"op","OBSERVE","depends",step.getOrDefault("depends",List.of()),"args",Json.obj("source",protocol,"component",component),"required",Json.bool(step.getOrDefault("required",true))));
        }
        Scenario scenario=io.causalqa.scenario.Compiler.compile(Json.obj("schemaVersion",1,"name","http-"+Json.digest(data).substring(0,20),"fixture","recorded","seed",seed,"steps",descriptors));
        var ancestors=new HashMap<String,Set<String>>();var ordered=new ArrayList<Map<String,Object>>();
        for(var compiled:scenario.steps()){
            var parents=new HashSet<String>();for(String dep:compiled.depends()){parents.add(dep);parents.addAll(ancestors.get(dep));}ancestors.put(compiled.id(),Set.copyOf(parents));var step=originals.get(compiled.id());
            var refs=new HashSet<String>();var primary=new TreeMap<String,Object>(step);primary.remove("cleanup");primary.remove("compensate");primary.remove("responseSchema");references(primary,refs);for(String ref:refs){String[] parts=ref.split("\\.",-1);if(parts.length!=2||!parents.contains(parts[0])||!Json.map(originals.get(parts[0]).getOrDefault("capture",Map.of())).containsKey(parts[1]))throw new IllegalArgumentException("Reference lacks declared capture or dependency: "+ref);}
            for(String phase:List.of("cleanup","compensate"))if(step.containsKey(phase)){
                var lifecycleRefs=new HashSet<String>();references(step.get(phase),lifecycleRefs);
                for(String ref:lifecycleRefs){String[] parts=ref.split("\\.",-1);if(parts.length!=2||!(parents.contains(parts[0])||compiled.id().equals(parts[0]))||!Json.map(originals.get(parts[0]).getOrDefault("capture",Map.of())).containsKey(parts[1]))throw new IllegalArgumentException("Lifecycle reference lacks declared capture: "+ref);}
            }
            ordered.add(step);
        }
        return new Plan(scenario,List.copyOf(ordered),data);
    }
    public static io.causalqa.evidence.EvidenceStore.Bundle compare(io.causalqa.evidence.EvidenceStore store,Object workflow,Object policyDocument,Object baselineDocument,Object candidateDocument,Duration budget)throws IOException {
        var plan=compile(workflow);var policy=io.causalqa.classification.Policy.compile(plan.scenario(),policyDocument);
        var baseline=Environment.compile(baselineDocument);var candidate=Environment.compile(candidateDocument);
        isolation(baseline,candidate);preflight(plan,baseline);preflight(plan,candidate);
        if(budget.isNegative()||budget.isZero()||budget.compareTo(Duration.ofMinutes(10))>0)throw new IllegalArgumentException("Invalid workflow pair budget");
        long end=System.nanoTime()+budget.toNanos();var a=execute(plan,baseline,Duration.ofNanos(Math.max(1,budget.toNanos()/2)));
        long left=end-System.nanoTime();Capture b=left>0?execute(plan,candidate,Duration.ofNanos(left)):new Capture(new Model.Run(UUID.randomUUID().toString(),candidate.version(),"recorded",plan.scenario().digest(),plan.scenario().seed(),Model.Outcome.BLOCKED,List.of(),List.of(),"Pair budget exhausted before candidate"),List.of());
        return store.save(plan.scenario(),policy,a.run(),b.run(),Json.obj("kind","user-http-workflow-v2","workflow",plan.source(),"baselineLifecycle",a.lifecycle(),"candidateLifecycle",b.lifecycle()));
    }
    public static Object minimize(io.causalqa.evidence.EvidenceStore store,Object workflow,Object policyDocument,Object baselineDocument,Object candidateDocument,String signature,int trials,Duration budget)throws IOException {
        var full=compile(workflow);var policy=io.causalqa.classification.Policy.compile(full.scenario(),policyDocument);
        var baseline=Environment.compile(baselineDocument);var candidate=Environment.compile(candidateDocument);
        if(baseline.reset()==null||candidate.reset()==null)throw new IllegalArgumentException("Workflow minimization requires explicit owned reset operations for both environments");isolation(baseline,candidate);
        long end=System.nanoTime()+budget.toNanos();var bundles=new ArrayList<String>();
        var result=new io.causalqa.minimizer.FailureMinimizer().minimize(full.scenario(),policy,signature,trials,budget,(scenario,subsetPolicy,left)->{
            var ids=scenario.byId().keySet();var source=new TreeMap<String,Object>(full.source());source.put("steps",full.steps().stream().filter(step->ids.contains(Json.str(step.get("id")))).toList());
            try{var saved=compare(store,source,subsetPolicy.source(),baselineDocument,candidateDocument,left);bundles.add(saved.id());return saved.comparison();}
            catch(IOException ex){throw new IllegalStateException("Unable to persist HTTP minimization evidence",ex);}
        });
        var ids=result.scenario().byId().keySet();var reduced=new TreeMap<String,Object>(full.source());reduced.put("steps",full.steps().stream().filter(step->ids.contains(Json.str(step.get("id")))).toList());
        var compiled=compile(reduced);var finalPolicy=io.causalqa.classification.Policy.compile(compiled.scenario(),result.policy().source());
        io.causalqa.evidence.EvidenceStore.Bundle verified=null;long left=end-System.nanoTime();
        if(result.reproduced()&&left>0){var proof=compare(store,reduced,finalPolicy.source(),baselineDocument,candidateDocument,Duration.ofNanos(left));bundles.add(proof.id());if(proof.comparison().status()==io.causalqa.classification.ComparisonEngine.Status.REGRESSION&&proof.comparison().signatures().contains(signature))verified=proof;}
        var description=new TreeMap<String,Object>(Json.map(result.json()));description.put("scenario",compiled.scenario().source());
        return Json.obj("minimization",description,"workflow",reduced,"trialBundles",bundles,"verifiedBundle",verified==null?null:verified.id(),"verifiedSignature",verified!=null);
    }
    private static String protocol(Map<String,Object> step){String value=Json.str(step.getOrDefault("protocol","HTTP"));if(!Set.of("HTTP","GRPC","SQL","KAFKA","TRACE").contains(value))throw new IllegalArgumentException("Unknown workflow protocol");return value;}
    public static void preflight(Plan plan,Environment environment)throws IOException{
        for(var step:plan.steps()){
            String protocol=protocol(step);
            if(protocol.equals("HTTP")){if(environment.origin()==null)throw new IllegalArgumentException("HTTP workflow steps require an explicitly configured origin");continue;}
            var connection=environment.connections().get(Json.str(step.get("connection")));
            if(connection==null||!protocol.equals(connection.get("protocol")))throw new IllegalArgumentException("Workflow source lacks a matching approved native connection");
            io.causalqa.observation.WorkflowTransport.load().validate(connection,Json.map(step.get("operation")));
        }
    }
    public static void isolation(Environment baseline,Environment candidate){
        if(baseline.origin()!=null&&baseline.origin().equals(candidate.origin()))throw new IllegalArgumentException("Baseline and candidate require independent origins");
        for(var a:baseline.connections().values())for(var b:candidate.connections().values())if(a.get("protocol").equals(b.get("protocol"))&&Json.equal(a.get("port"),b.get("port"))){
            String protocol=Json.str(a.get("protocol"));boolean shared=switch(protocol){case "SQL"->Objects.equals(a.get("database"),b.get("database"));case "KAFKA"->Objects.equals(a.get("topic"),b.get("topic"));default->true;};
            if(shared)throw new IllegalArgumentException("Baseline and candidate cannot share the same native test state or observation origin");
        }
    }
    private static void pointer(String value){if(!value.isEmpty()&&(!value.startsWith("/")||value.matches(".*~(?![01]).*")))throw new IllegalArgumentException("Invalid JSON pointer");}
    private static void requestShape(Map<String,Object> step){
        if(!METHODS.contains(Json.str(Json.need(step,"method"))))throw new IllegalArgumentException("Unsupported method");
        String path=Json.str(Json.need(step,"path"));if(!path.startsWith("/")||path.startsWith("//")||path.length()>2048||path.indexOf('#')>=0||path.indexOf('\\')>=0||path.codePoints().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Invalid relative request path");
    }
    private static void references(Object value,Set<String> refs){
        if(value instanceof Map<?,?>){var map=Json.map(value);if(map.containsKey("ref"))refs.add(Json.str(map.get("ref")));for(var entry:map.entrySet())if(!entry.getKey().equals("capture"))references(entry.getValue(),refs);}
        else if(value instanceof List<?> list)for(Object item:list)references(item,refs);
        else if(value instanceof String text){var matcher=VARIABLE.matcher(text);while(matcher.find())refs.add(matcher.group(1));}
    }
    private static Object resolve(Object value,Map<String,Object> variables){
        if(value instanceof Map<?,?>){var map=Json.map(value);if(map.keySet().equals(Set.of("ref"))){String key=Json.str(map.get("ref"));if(!variables.containsKey(key))throw new IllegalArgumentException("Captured value unavailable: "+key);return variables.get(key);}var copy=new TreeMap<String,Object>();map.forEach((k,v)->copy.put(k,resolve(v,variables)));return copy;}
        if(value instanceof List<?> list)return list.stream().map(v->resolve(v,variables)).toList();
        return value;
    }
    private static String path(String template,Map<String,Object> variables){var matcher=VARIABLE.matcher(template);var output=new StringBuilder();while(matcher.find()){String key=matcher.group(1);if(!variables.containsKey(key))throw new IllegalArgumentException("Captured path value unavailable");Object value=variables.get(key);if(!(value instanceof String||value instanceof Number))throw new IllegalArgumentException("Request path requires a scalar capture");matcher.appendReplacement(output,java.util.regex.Matcher.quoteReplacement(URLEncoder.encode(value.toString(),StandardCharsets.UTF_8).replace("+","%20")));}matcher.appendTail(output);return output.toString();}
    private static boolean condition(Object value,Map<String,Object> variables){var test=Json.map(value);String name=Json.str(Json.need(test,"ref"));if(!variables.containsKey(name))throw new IllegalArgumentException("Condition input unavailable");return Json.equal(variables.get(name),Json.need(test,"equals"));}
    private static Object call(HttpClient client,Environment environment,Map<String,Object> operation,Map<String,Object> variables,long deadline)throws IOException,InterruptedException{
        long remaining=deadline-System.nanoTime();if(remaining<=0)throw new IOException("Workflow execution budget exhausted");
        String protocol=protocol(operation);
        if(!protocol.equals("HTTP")){
            var connection=environment.connections().get(Json.str(Json.need(operation,"connection")));
            if(connection==null)throw new IllegalArgumentException("Approved native connection unavailable");
            try{return io.causalqa.observation.WorkflowTransport.load().invoke(connection,Json.map(resolve(Json.need(operation,"operation"),variables)),Duration.ofNanos(Math.min(remaining,Duration.ofSeconds(5).toNanos())));}
            catch(IllegalArgumentException ex){throw ex;}catch(RuntimeException ex){throw new IOException("Native workflow observation failed",ex);}
        }
        if(environment.origin()==null)throw new IllegalArgumentException("Explicit HTTP origin required");
        String relative=path(Json.str(operation.get("path")),variables);URI destination=URI.create(environment.origin().toString()+relative);
        if(!destination.getAuthority().equals(environment.origin().getAuthority()))throw new IllegalArgumentException("Request origin changed");
        var body=operation.containsKey("body")?HttpRequest.BodyPublishers.ofString(Json.canonical(resolve(operation.get("body"),variables))):HttpRequest.BodyPublishers.noBody();
        var builder=HttpRequest.newBuilder(destination).timeout(Duration.ofNanos(Math.min(remaining,Duration.ofSeconds(5).toNanos()))).header("Content-Type","application/json").method(Json.str(operation.get("method")),body);environment.headers().forEach(builder::header);var request=builder.build();
        var response=client.send(request,HttpResponse.BodyHandlers.ofInputStream());try(var input=response.body()){byte[] bytes=input.readNBytes(1024*1024+1);if(bytes.length>1024*1024)throw new IOException("Workflow response budget exceeded");Object result=bytes.length==0?null:Json.parse(bytes);return Json.obj("status",response.statusCode(),"body",result);}
    }
    private static void capture(Map<String,Object> step,Object response,Map<String,Object> variables){
        for(var entry:Json.map(step.getOrDefault("capture",Map.of())).entrySet()){
            var spec=Json.map(entry.getValue());Object value=Json.at(response,Json.str(spec.get("path")));String type=Json.str(spec.get("type"));
            boolean valid=switch(type){case "STRING"->value instanceof String;case "INTEGER"->value instanceof Number&&Json.num(value).stripTrailingZeros().scale()<=0;case "NUMBER"->value instanceof Number;case "BOOLEAN"->value instanceof Boolean;case "OBJECT"->value instanceof Map<?,?>;case "ARRAY"->value instanceof List<?>;default->false;};
            if(!valid)throw new IllegalArgumentException("Captured field has an unexpected type: "+entry.getKey());variables.put(step.get("id")+"."+entry.getKey(),value);
        }
    }
    public static Capture execute(Plan plan,Environment environment,Duration budget){
        if(budget.isNegative()||budget.isZero()||budget.compareTo(Duration.ofMinutes(10))>0)throw new IllegalArgumentException("Invalid workflow budget");
        var variables=new HashMap<String,Object>();var observations=new ArrayList<Model.Observation>();var completed=new ArrayList<String>();var executed=new ArrayList<Map<String,Object>>();var lifecycle=new ArrayList<Object>();long capturedBytes=0;
        long deadline=System.nanoTime()+budget.toNanos();Model.Outcome outcome=Model.Outcome.COMPLETE;String detail="All declared workflow operations completed";
        try(var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).proxy(java.net.ProxySelector.of(null)).build()){
            try{
                preflight(plan,environment);
                if(environment.reset()!=null){Object reset=call(client,environment,environment.reset(),variables,deadline);int status=Json.integer(Json.at(reset,"/status"));lifecycle.add(Json.obj("phase","reset","status",status));if(status<200||status>=300)throw new IOException("Owned environment reset failed");}
                for(var step:plan.steps()){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedException();String id=Json.str(step.get("id"));
                    if(step.containsKey("require")&&!condition(step.get("require"),variables))throw new IllegalArgumentException("Required precondition failed: "+id);
                    boolean skip=step.containsKey("when")&&!condition(step.get("when"),variables);boolean converged=true;Object result;
                    if(skip)result=Json.obj("skipped",true);
                    else{
                        result=call(client,environment,step,variables,deadline);executed.add(step);
                        if(step.containsKey("await")){var wait=Json.map(step.get("await"));int attempts=Json.integer(wait.get("attempts"));for(int i=1;i<attempts&&!Json.equal(Json.at(result,Json.str(wait.get("path"))),wait.get("equals"));i++){Thread.sleep(Json.integer(wait.get("intervalMs")));result=call(client,environment,step,variables,deadline);}converged=Json.equal(Json.at(result,Json.str(wait.get("path"))),wait.get("equals"));}
                    }
                    boolean contractValid=true;
                    if(!skip&&step.containsKey("responseSchema")){var errors=io.causalqa.core.JsonContract.compile(step.get("responseSchema")).check(Json.at(result,"/body"));var withContract=new TreeMap<String,Object>(Json.map(result));withContract.put("contractErrors",errors);result=withContract;contractValid=errors.isEmpty();}
                    capturedBytes+=Json.canonical(result).getBytes(StandardCharsets.UTF_8).length;
                    if(capturedBytes>4L*1024*1024){
                        var compiled=plan.scenario().byId().get(id);observations.add(new Model.Observation(id+":recorded",id,Json.str(step.get("component")),Model.Kind.valueOf(protocol(step)),compiled.depends().stream().map(d->d+":recorded").toList(),Json.obj("truncated",true,"responseSha256",Json.digest(result),"observedBytes",capturedBytes),false));
                        if(!skip){try{capture(step,result,variables);}catch(IllegalArgumentException ignored){}}
                        outcome=Model.Outcome.INFRA_ERROR;detail="Workflow observation storage budget exceeded";break;
                    }
                    boolean sourceComplete=skip||Json.bool(Json.map(result).getOrDefault("observationComplete",true));
                    boolean operationValid=skip||Json.bool(Json.map(result).getOrDefault("operationValid",true));
                    Object semantic=result;
                    if(!skip&&Json.map(result).containsKey("evidence")){lifecycle.add(Json.obj("phase","observation","step",id,"protocol",protocol(step),"evidence",Json.map(result).get("evidence")));var clean=new TreeMap<String,Object>(Json.map(result));clean.remove("evidence");clean.remove("observationComplete");semantic=clean;}
                    var compiled=plan.scenario().byId().get(id);observations.add(new Model.Observation(id+":recorded",id,Json.str(step.get("component")),Model.Kind.valueOf(protocol(step)),compiled.depends().stream().map(d->d+":recorded").toList(),semantic,sourceComplete));
                    if(!sourceComplete){outcome=Json.bool(Json.map(result).getOrDefault("transportFailure",false))?Model.Outcome.INFRA_ERROR:Model.Outcome.INCOMPLETE;detail="Native observation is incomplete at "+id;break;}
                    if(!operationValid){outcome=Model.Outcome.INCOMPLETE;detail="Approved source contract violated at "+id;break;}
                    if(!converged){outcome=Model.Outcome.INCOMPLETE;detail="Asynchronous result did not converge within its explicit polling budget at "+id;break;}
                    if(!contractValid){outcome=Model.Outcome.INCOMPLETE;detail="Response contract violated at "+id;break;}
                    if(!skip){if(Json.integer(Json.at(result,"/status"))!=Json.integer(step.getOrDefault("expectStatus",protocol(step).equals("GRPC")?0:200))){outcome=Model.Outcome.INCOMPLETE;detail="HTTP status did not match the explicit expectation at "+id;break;}capture(step,result,variables);}
                    completed.add(id);
                }
            }catch(InterruptedException ex){Thread.currentThread().interrupt();outcome=Model.Outcome.INFRA_ERROR;detail="Workflow interrupted";}
            catch(IOException ex){outcome=Model.Outcome.INFRA_ERROR;detail="Workflow transport or execution budget failed";}
            catch(IllegalArgumentException ex){outcome=Model.Outcome.INCOMPLETE;detail=ex.getMessage();}
            finally{
                boolean interrupted=Thread.interrupted();long cleanupDeadline=System.nanoTime()+Duration.ofSeconds(10).toNanos();
                for(var step:executed.reversed())for(String phase:outcome==Model.Outcome.COMPLETE?List.of("cleanup"):List.of("compensate","cleanup"))if(step.containsKey(phase)){
                    try{Object result=call(client,environment,Json.map(step.get(phase)),variables,Math.min(cleanupDeadline,System.nanoTime()+Duration.ofSeconds(3).toNanos()));int status=Json.integer(Json.at(result,"/status"));lifecycle.add(Json.obj("step",step.get("id"),"phase",phase,"status",status));if(status<200||status>=300){outcome=Model.Outcome.INFRA_ERROR;detail="Owned workflow cleanup failed";}}
                    catch(IOException|InterruptedException|RuntimeException ex){outcome=Model.Outcome.INFRA_ERROR;detail="Owned workflow cleanup failed";lifecycle.add(Json.obj("step",step.get("id"),"phase",phase,"status","FAILED"));}
                }
                if(interrupted)Thread.currentThread().interrupt();
            }
        }
        return new Capture(new Model.Run(UUID.randomUUID().toString(),environment.version(),"recorded",plan.scenario().digest(),plan.scenario().seed(),outcome,observations,completed,detail),List.copyOf(lifecycle));
    }
}
