package io.causalqa.observation;

import io.causalqa.classification.Policy;
import io.causalqa.core.Json;
import io.causalqa.core.Model.*;
import io.causalqa.scenario.Compiler;
import io.causalqa.scenario.Scenario;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/**
 * Narrow, read-only importer for the owned OrderFlow CI artifact format.
 * It never extracts a ZIP, follows an attachment URL, or executes a recorded request.
 * The scope is a declared projection of selected scenarios, not a reconstruction
 * of all the traffic or proof that an archive was produced by a trusted CI service.
 */
public final class OrderFlowArchive {
    private static final long ARCHIVE_LIMIT=64L*1024*1024;
    private static final int ENTRY_LIMIT=1024*1024;
    private static final long READ_LIMIT=32L*1024*1024;
    private static final String UUID_PATTERN="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final Pattern ATTACHMENT=Pattern.compile(UUID_PATTERN+"-attachment\\.txt");
    private static final Pattern EVENT=Pattern.compile("Observed\\[message=Message\\[id=("+UUID_PATTERN+"), orderId=("+UUID_PATTERN+"), correlationId=("+UUID_PATTERN+"), type=([A-Z_]{1,64}), sku=([A-Z0-9_-]{1,64}), quantity=([0-9]{1,9}), amount=([0-9]{1,18}), schemaVersion=([0-9]{1,4})\\], partition=([0-9]{1,9}), offset=([0-9]{1,18})\\]");
    private static final Pattern HTTP=Pattern.compile("Correlation: "+UUID_PATTERN+"\\RStatus: ([0-9]{3})\\R([\\s\\S]+)");
    private static final Set<String> PAYMENT=Set.of("requested","captured","refunded","status");
    private static final Set<String> ORDER=Set.of("status","reservation","payment","delivery","version");
    private static final Set<String> RECOVERY=Set.of("count","recovered_count","quarantined_count","attempts");
    private static final Map<String,String> TESTS=Map.ofEntries(
        Map.entry("paid", "io.orderflow.tests.WorkflowIT.D01_paidLedgerMatchesOrder"),
        Map.entry("cancel", "io.orderflow.tests.WorkflowIT.D04_orderHistoryVersionMonotonic"),
        Map.entry("delivered", "io.orderflow.tests.FinancialDataIT.D09_completedDeliveryHistoryMatchesTerminalState"),
        Map.entry("independent", "io.orderflow.tests.FinancialDataIT.D15_independentLedgersCannotCrossAllocateRefunds"),
        Map.entry("balance", "io.orderflow.tests.OperationalQueriesIT.D18_refundableBalanceMatchesLedger"),
        Map.entry("history", "io.orderflow.tests.ExplicitLifecycleIT.D21_createdAndReservedAreCommittedHistoryStates"),
        Map.entry("payload", "io.orderflow.tests.EventLifecycleIT.K13_envelopeCarriesExactBusinessPayload"),
        Map.entry("reconcile", "io.orderflow.tests.EventLifecycleIT.K19_reconciliationPublishesSingleLogicalConfirmation"),
        Map.entry("lifecycle", "io.orderflow.tests.ExplicitLifecycleIT.K21_createdAndReservedArePublishedInCausalOrder"),
        Map.entry("retry", "io.orderflow.tests.DeadLetterRecoveryIT.R16_reconciliationRecoversAfterBrokerRetryExhaustion"),
        Map.entry("operator", "io.orderflow.tests.DeadLetterRecoveryIT.R18_exhaustedRecoveryRequiresExplicitOperatorRetry"));

    public record Capture(Scenario scenario,Policy policy,Run run,Map<String,Object> provenance) {}
    private record Spec(String id,String source,String component,List<String> depends) {}
    private record Sample(String path,String hash,Object value,List<Map<String,Object>> sources) {
        Sample(String path,String hash,Object value){this(path,hash,value,List.of(Json.obj("entry",path,"sha256",hash)));}
    }
    private static final List<Spec> SPECS=List.of(
        spec("paid-ledger","SQL","payment"),spec("cancel-history","HTTP","order"),
        spec("cancel-state","SQL","order"),spec("delivery-history","HTTP","delivery"),
        spec("delivery-state","SQL","delivery"),spec("independent-ledgers","SQL","payment"),
        spec("balance-before","HTTP","payment"),spec("balance-after","HTTP","payment","balance-before"),
        spec("committed-history","HTTP","order"),spec("event-payload","KAFKA","events"),
        spec("event-reconcile","KAFKA","events"),spec("event-lifecycle","KAFKA","events"),
        spec("retry-before","SQL","payment"),spec("retry-dlt","KAFKA","events"),
        spec("retry-state","SQL","payment","retry-before"),spec("retry-after","SQL","payment","retry-before"),
        spec("operator-before","SQL","payment"),spec("operator-quarantine","SQL","payment"),
        spec("operator-recovered","SQL","payment","operator-quarantine"),
        spec("operator-after","SQL","payment","operator-before"));
    private static Spec spec(String id,String source,String component,String... parents){return new Spec(id,source,component,List.of(parents));}
    private OrderFlowArchive(){}

    public static Scenario scenario(){return Compiler.compile(Json.obj("schemaVersion",1,"name","orderflow-ci-projections-v1","fixture","recorded","seed",42,
        "steps",SPECS.stream().map(s->Json.obj("id",s.id(),"op","OBSERVE","depends",s.depends(),"args",Json.obj("source",s.source(),"component",s.component()),"required",true)).toList()));}
    private static Object ref(String id,String path){return Json.obj("observation",id+":recorded","path",path);}
    private static Object lit(Object v){return Json.obj("literal",v);}
    private static Object op(String name,Object... args){return Json.obj("op",name,"args",Arrays.asList(args));}
    private static Object rule(String id,Object expr){return Json.obj("id",id,"expression",expr,"requiredObservations",List.of());}
    private static Object eq(String id,String path,Object value){return op("eq",ref(id,path),lit(value));}
    private static Object eqRefs(String a,String ap,String b,String bp){return op("eq",ref(a,ap),ref(b,bp));}
    private static Object paid(String id){return op("and",eq(id,"/status","CAPTURED"),op("and",eqRefs(id,"/requested",id,"/captured"),eq(id,"/refunded",0)));}
    public static Policy policy(Scenario s){
        var rules=new ArrayList<Object>();
        rules.add(rule("paid-ledger",paid("paid-ledger")));
        rules.add(rule("cancel-state",op("and",eq("cancel-state","/status","CANCELLED"),op("and",eq("cancel-state","/payment","REFUNDED"),eq("cancel-state","/reservation","RELEASED")))));
        rules.add(rule("cancel-history-version",eqRefs("cancel-history","/lastVersion","cancel-state","/version")));
        rules.add(rule("delivery-state",eq("delivery-state","/status","DELIVERED")));
        rules.add(rule("delivery-history",eq("delivery-history","/states",List.of("READY","SHIPPED","DELIVERED"))));
        rules.add(rule("independent-refund",op("and",eq("independent-ledgers","/0/requested",101),op("and",eqRefs("independent-ledgers","/0/captured","independent-ledgers","/0/refunded"),eq("independent-ledgers","/0/status","REFUNDED")))));
        rules.add(rule("independent-other",op("and",eq("independent-ledgers","/1/requested",199),op("and",eqRefs("independent-ledgers","/1/captured","independent-ledgers","/1/requested"),eq("independent-ledgers","/1/refunded",0)))));
        rules.add(rule("balance-paid",op("and",eqRefs("balance-before","/requested","balance-before","/netCaptured"),eqRefs("balance-before","/netCaptured","balance-before","/refundable"))));
        rules.add(rule("balance-refunded",op("and",eq("balance-after","/status","REFUNDED"),op("and",eq("balance-after","/netCaptured",0),eq("balance-after","/refundable",0)))));
        rules.add(rule("committed-lifecycle",eq("committed-history","/states",List.of("CREATED","RESERVATION_PENDING","RESERVED","PAYMENT_PENDING","PAID","FULFILLING"))));
        rules.add(rule("lifecycle-order",op("before",ref("event-lifecycle","/types"),lit("ORDER_STATUS_RESERVED"),lit("ORDER_STATUS_PAYMENT_PENDING"))));
        rules.add(rule("reconcile-order",op("before",ref("event-reconcile","/types"),lit("PAYMENT_UNCERTAIN"),lit("PAYMENT_CAPTURED"))));
        rules.add(rule("payload-amount",eq("event-payload","/amount",369)));
        rules.add(rule("payload-quantity",eq("event-payload","/quantity",3)));
        rules.add(rule("payload-reservation-before-capture",op("before",ref("event-payload","/types"),lit("RESERVED"),lit("PAYMENT_CAPTURED"))));
        rules.add(rule("payload-capture-before-delivery",op("before",ref("event-payload","/types"),lit("PAYMENT_CAPTURED"),lit("DELIVERY_READY"))));
        rules.add(rule("retry-uncertain",op("and",eq("retry-before","/status","UNCERTAIN"),eq("retry-before","/captured",0))));
        rules.add(rule("retry-dlt",eq("retry-dlt","/types",List.of("RECONCILE"))));
        rules.add(rule("retry-recovered",op("and",eq("retry-state","/recovered_count",1),eq("retry-state","/quarantined_count",0))));
        rules.add(rule("retry-attempt-budget",op("and",op("ge",ref("retry-state","/attempts"),lit(1)),op("le",ref("retry-state","/attempts"),lit(5)))));
        rules.add(rule("retry-paid",paid("retry-after")));
        rules.add(rule("operator-quarantine",op("and",eq("operator-quarantine","/quarantined_count",1),eq("operator-quarantine","/attempts",5))));
        rules.add(rule("operator-uncertain",eq("operator-before","/status","UNCERTAIN")));
        rules.add(rule("operator-recovered",op("and",eq("operator-recovered","/recovered_count",1),eq("operator-recovered","/quarantined_count",0))));
        rules.add(rule("operator-paid",paid("operator-after")));
        rules.add(rule("operator-attempt-budget",op("and",op("ge",ref("operator-recovered","/attempts"),lit(1)),op("le",ref("operator-recovered","/attempts"),lit(5)))));
        // Retry counts are explicitly bounded by invariants; counts within that range
        // may differ due to scheduling. This allowance is not applied to money or state.
        var retry=Json.obj("path","/attempts","mode","TOLERANCE","argument",4);
        return Policy.compile(s,Json.obj("schemaVersion",1,"normalization",Json.obj("retry-state:recorded",List.of(retry),"operator-recovered:recorded",List.of(retry)),"invariants",rules));
    }

    public static Capture read(Path file)throws IOException {
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>ARCHIVE_LIMIT)throw new IOException("Expected bounded regular ZIP file");
        String hash=sha(file);Scenario scenario=scenario();Policy policy=policy(scenario);
        try(Reader r=new Reader(file)){
            var meta=Json.map(r.json("run-meta.json"));String version=Json.str(Json.need(meta,"commit"));
            if(!version.matches("[a-f0-9]{40}")||Json.bool(Json.need(meta,"dirty"))||!"full".equals(meta.get("profile"))||List.of("maven_exit","pact_exit","exit_code").stream().anyMatch(k->Json.integer(Json.need(meta,k))!=0))throw new IOException("Archive lacks a clean completed full OrderFlow run");
            var manifest=Json.list(r.json("scenario-results.json"));if(manifest.isEmpty()||manifest.size()>10000)throw new IOException("Invalid scenario manifest count");
            Set<String> manifestIds=new HashSet<>();Map<String,Integer> matched=new HashMap<>();
            for(Object raw:manifest){var row=Json.map(raw);String id=Json.str(Json.need(row,"id"));if(!manifestIds.add(id)||!"PASS".equals(row.get("status")))throw new IOException("Nonpassing or duplicate manifest entry");String name=Json.str(Json.need(row,"class_name"))+"."+Json.str(Json.need(row,"method_name"));matched.merge(name,1,Integer::sum);}
            if(TESTS.values().stream().anyMatch(n->matched.getOrDefault(n,0)!=1))throw new IOException("Required named scenario absent or ambiguous in manifest");
            Map<String,List<Map<String,Object>>> attachments=new HashMap<>();
            for(String n:r.names())if(n.matches("allure-results/"+UUID_PATTERN+"-result\\.json")){
                var result=Json.map(r.json(n));String name=Json.str(Json.need(result,"fullName"));if(!TESTS.containsValue(name))continue;
                if(!"passed".equals(result.get("status"))||!Json.list(result.getOrDefault("parameters",List.of())).isEmpty()||attachments.containsKey(name))throw new IOException("Selected Allure result failed or ambiguous");
                attachments.put(name,Json.list(result.getOrDefault("attachments",List.of())).stream().map(Json::map).toList());
            }
            if(!attachments.keySet().containsAll(TESTS.values()))throw new IOException("Selected Allure results missing");
            Map<String,Sample> selected=new LinkedHashMap<>();
            selected.put("paid-ledger",single(r,attachments,"paid","DB payment",PAYMENT));
            selected.put("cancel-history",history(r,attachments,"cancel","orders",true));
            selected.put("cancel-state",single(r,attachments,"cancel","DB order",ORDER));
            selected.put("delivery-history",history(r,attachments,"delivered","deliveries",false));
            selected.put("delivery-state",single(r,attachments,"delivered","DB delivery",Set.of("status")));
            List<Sample> independent=rows(r,attachments,"independent","DB payment",PAYMENT);
            Map<Long,Sample> byAmount=new TreeMap<>();for(Sample a:independent){long amount=Json.longValue(Json.at(a.value(),"/requested"));Sample previous=byAmount.putIfAbsent(amount,a);if(previous!=null&&!Json.equal(previous.value(),a.value()))throw new IOException("Conflicting independent ledger samples");}
            if(byAmount.size()!=2)throw new IOException("Expected two independent ledger identities");selected.put("independent-ledgers",combine(new ArrayList<>(byAmount.values()),byAmount.values().stream().map(Sample::value).toList()));
            List<Sample> balances=http(r,attachments,"balance","payments","balance");if(balances.size()!=2)throw new IOException("Expected before/after balance observations");
            String bid=Json.str(Json.at(balances.getFirst().value(),"/orderId"));if(!bid.matches(UUID_PATTERN)||!bid.equals(Json.at(balances.getLast().value(),"/orderId")))throw new IOException("Balance aggregate changed");
            selected.put("balance-before",project(balances.getFirst(),Set.of("requested","netCaptured","refundable","status"),Set.of("orderId")));
            selected.put("balance-after",project(balances.getLast(),Set.of("requested","netCaptured","refundable","status"),Set.of("orderId")));
            selected.put("committed-history",history(r,attachments,"history","orders",true));
            selected.put("event-payload",events(r,attachments,"payload"));selected.put("event-reconcile",events(r,attachments,"reconcile"));selected.put("event-lifecycle",events(r,attachments,"lifecycle"));
            for(String test:List.of("retry","operator")){
                List<Sample> payments=rows(r,attachments,test,"DB payment",PAYMENT);
                if(payments.size()!=2)throw new IOException("Expected two payment milestones");
                selected.put(test+"-before",payments.getFirst());selected.put(test+"-after",payments.getLast());
                List<Sample> states=rows(r,attachments,test,"DB payment",RECOVERY);if(states.isEmpty())throw new IOException("Missing recovery observations");
                if(test.equals("retry")){selected.put("retry-dlt",events(r,attachments,test));selected.put("retry-state",states.getLast());}
                else {if(states.size()<2)throw new IOException("Missing operator milestones");selected.put("operator-quarantine",states.get(states.size()-2));selected.put("operator-recovered",states.getLast());}
            }
            List<Observation> observations=new ArrayList<>();Map<String,Object> provenance=new TreeMap<>();
            for(Spec s:SPECS){Sample sample=selected.get(s.id());if(sample==null)throw new IOException("Required projection missing: "+s.id());observations.add(new Observation(s.id()+":recorded",s.id(),s.component(),Kind.valueOf(s.source()),s.depends().stream().map(p->p+":recorded").toList(),sample.value(),true));provenance.put(s.id(),sample.sources());}
            if(!hash.equals(sha(file)))throw new IOException("Archive changed during import");
            Run run=new Run("of-"+hash.substring(0,40),version,"recorded",scenario.digest(),scenario.seed(),Outcome.COMPLETE,observations,SPECS.stream().map(Spec::id).toList(),"OrderFlow CI selected projections; archive SHA-256 "+hash);
            return new Capture(scenario,policy,RecordedCapture.read(scenario,run.json()),Json.obj("archiveSha256",hash,"testedCommit",version,"manifestInvocations",manifest.size(),"selectedScenarios",TESTS.size(),"projections",provenance,"scope","Archived selected observations; not a new native service run"));
        }
    }
    private static Sample single(Reader r,Map<String,List<Map<String,Object>>> a,String test,String label,Set<String> fields)throws IOException {var values=rows(r,a,test,label,fields);if(values.size()!=1)throw new IOException("Expected one selected SQL projection: "+test);return values.getFirst();}
    private static List<Sample> rows(Reader r,Map<String,List<Map<String,Object>>> a,String test,String label,Set<String> fields)throws IOException {
        List<Sample> out=new ArrayList<>();for(var item:a.get(TESTS.get(test)))if(label.equals(item.get("name"))){Sample sample=r.attachment(item);Map<String,Object> row=parseRow(Json.str(sample.value()));if(row.keySet().equals(fields))out.add(new Sample(sample.path(),sample.hash(),row,sample.sources()));else if(!row.keySet().equals(PAYMENT)&&!row.keySet().equals(RECOVERY))throw new IOException("Unexpected projection fields");}return List.copyOf(out);
    }
    public static Map<String,Object> parseRow(String text)throws IOException {
        if(text.length()>4096||!text.startsWith("{")||!text.endsWith("}"))throw new IOException("Unsupported SQL attachment format");
        Map<String,Object> out=new TreeMap<>();String body=text.substring(1,text.length()-1);if(body.isEmpty())return Map.of();
        for(String field:body.split(", ",-1)){String[] parts=field.split("=",-1);if(parts.length!=2||!parts[0].matches("[a-z_]{1,40}")||out.containsKey(parts[0]))throw new IOException("Invalid or duplicate SQL projection field");String v=parts[1];if(v.matches("-?[0-9]{1,18}"))out.put(parts[0],new BigDecimal(v));else if(v.matches("[A-Z_]{1,40}"))out.put(parts[0],v);else throw new IOException("Unsupported SQL projection value");}return Json.map(Json.freeze(out));
    }
    private static List<Sample> http(Reader r,Map<String,List<Map<String,Object>>> a,String test,String resource,String suffix)throws IOException {
        List<Sample> out=new ArrayList<>();String pattern="API GET /api/"+resource+"/"+UUID_PATTERN+"/"+suffix;
        for(var item:a.get(TESTS.get(test)))if(Json.str(Json.need(item,"name")).matches(pattern)){Sample source=r.attachment(item);var m=HTTP.matcher(Json.str(source.value()));if(!m.matches()||!m.group(1).equals("200"))throw new IOException("Expected successful recorded HTTP observation");out.add(new Sample(source.path(),source.hash(),Json.parse(m.group(2)),source.sources()));}return List.copyOf(out);
    }
    private static Sample history(Reader r,Map<String,List<Map<String,Object>>> a,String test,String resource,boolean versioned)throws IOException {
        var list=http(r,a,test,resource,"history");if(list.size()!=1)throw new IOException("Expected one history observation");var sample=list.getFirst();List<Object> entries=Json.list(sample.value());if(entries.isEmpty()||entries.size()>100)throw new IOException("Invalid history size");List<String> states=new ArrayList<>(),events=new ArrayList<>();List<Long> versions=new ArrayList<>();
        for(Object raw:entries){var row=Json.map(raw);Set<String> expected=versioned?Set.of("event_type","status","version","created_at"):Set.of("status","created_at");if(!row.keySet().equals(expected))throw new IOException("Unexpected history schema");Instant.parse(Json.str(row.get("created_at")));states.add(state(row.get("status")));if(versioned){events.add(state(row.get("event_type")));versions.add(Json.longValue(row.get("version")));}}
        Object projected=versioned?Json.obj("states",states,"events",events,"versions",versions,"lastVersion",versions.getLast()):Json.obj("states",states);
        return new Sample(sample.path(),sample.hash(),projected,sample.sources());
    }
    private static String state(Object x)throws IOException {String s=Json.str(x);if(!s.matches("[A-Z_]{1,64}"))throw new IOException("Unsupported state or event type");return s;}
    private static Sample project(Sample s,Set<String> fields,Set<String> excluded)throws IOException {var m=new TreeMap<>(Json.map(s.value()));Set<String> keys=new HashSet<>(fields);keys.addAll(excluded);if(!m.keySet().equals(keys))throw new IOException("Unexpected HTTP projection schema");excluded.forEach(m::remove);for(var e:m.entrySet())if(e.getKey().equals("status"))state(e.getValue());else Json.longValue(e.getValue());return new Sample(s.path(),s.hash(),Json.freeze(m),s.sources());}
    private static Sample events(Reader r,Map<String,List<Map<String,Object>>> a,String test)throws IOException {
        var list=a.get(TESTS.get(test)).stream().filter(x->"Observed Kafka events".equals(x.get("name"))).toList();
        if(list.size()!=1)throw new IOException("Expected one Kafka observation: "+test);
        Sample sample=r.attachment(list.getFirst());Object full=parseEvents(Json.str(sample.value()));
        // K13/K19 await DELIVERY_READY, not the later status projection. One optional
        // trailing notification from the final broker poll is outside that window.
        Object projected=window(test,full);
        return new Sample(sample.path(),sample.hash(),projected,List.of(Json.obj("entry",sample.path(),"sha256",sample.hash(),
            "observedCount",Json.list(Json.at(full,"/records")).size(),"comparedCount",Json.list(Json.at(projected,"/records")).size(),
            "window",Set.of("payload","reconcile").contains(test)?"through DELIVERY_READY; only a single trailing ORDER_STATUS_FULFILLING may be outside the window":"full captured sequence")));
    }
    public static Object window(String test,Object data)throws IOException {
        if(!Set.of("payload","reconcile").contains(test))return data;
        Map<String,Object> value=new TreeMap<>(Json.map(data));List<Object> types=Json.list(value.get("types")),records=Json.list(value.get("records"));
        if(types.size()!=records.size()||types.isEmpty())throw new IOException("Invalid observed event projection");
        int ready=types.indexOf("DELIVERY_READY"),n=types.size();
        if(ready<0)throw new IOException("Required DELIVERY_READY milestone was not observed");
        if(ready==n-2&&"ORDER_STATUS_FULFILLING".equals(types.getLast())){
            Object last=Json.at(records.getLast(),"/eventIdentity");
            boolean duplicate=records.subList(0,n-1).stream().anyMatch(x->Json.equal(Json.at(x,"/eventIdentity"),last));
            if(!duplicate){value.put("types",types.subList(0,n-1));value.put("records",records.subList(0,n-1));}
        }
        return Json.freeze(value);
    }
    public static Object parseEvents(String text)throws IOException {
        if(text.length()>ENTRY_LIMIT||!text.startsWith("[")||!text.endsWith("]"))throw new IOException("Invalid recorded event list");String body=text.substring(1,text.length()-1);Matcher m=EVENT.matcher(body);int end=0;String order=null,corr=null,sku=null;int partition=-1,qty=-1;long previous=-1,amount=-1;List<Object> records=new ArrayList<>();List<String> types=new ArrayList<>();Map<String,Integer> ids=new LinkedHashMap<>();
        while(m.find()){if(!body.substring(end,m.start()).equals(end==0?"":", "))throw new IOException("Unexpected event text");end=m.end();String id=m.group(1);int p=Integer.parseInt(m.group(9)),q=Integer.parseInt(m.group(6));long a=Long.parseLong(m.group(7)),offset=Long.parseLong(m.group(10));int schema=Integer.parseInt(m.group(8));
            if(order==null){order=m.group(2);corr=m.group(3);partition=p;sku=m.group(5);qty=q;amount=a;}if(!order.equals(m.group(2))||!corr.equals(m.group(3))||partition!=p||offset<=previous||q!=qty||a!=amount||!sku.equals(m.group(5))||q<1||a<1||schema!=1)throw new IOException("Inconsistent aggregate, partition, payload or offset sequence");previous=offset;types.add(m.group(4));int logical=ids.computeIfAbsent(id,k->ids.size());records.add(Json.obj("eventIdentity",logical,"type",m.group(4),"schemaVersion",schema));if(records.size()>1000)throw new IOException("Event count limit");}
        if(end!=body.length()||records.isEmpty())throw new IOException("Incomplete event parse");return Json.obj("sku",sku,"quantity",qty,"amount",amount,"types",types,"records",records);
    }
    private static Sample combine(List<Sample> samples,Object value){return new Sample(String.join(";",samples.stream().map(Sample::path).toList()),Json.digest(samples.stream().map(Sample::hash).toList()),value,samples.stream().flatMap(x->x.sources().stream()).toList());}
    private static String sha(Path p)throws IOException {try{var digest=MessageDigest.getInstance("SHA-256");try(var in=new DigestInputStream(Files.newInputStream(p),digest)){if(in.transferTo(OutputStream.nullOutputStream())>ARCHIVE_LIMIT)throw new IOException("Archive limit exceeded");}return HexFormat.of().formatHex(digest.digest());}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static final class Reader implements AutoCloseable {
        final ZipFile zip;final Set<String> names=new TreeSet<>();long bytes;
        Reader(Path p)throws IOException {zip=new ZipFile(p.toFile());try{var entries=zip.entries();while(entries.hasMoreElements()){ZipEntry e=entries.nextElement();String n=e.getName();if(n.startsWith("/")||n.contains("\\")||Arrays.asList(n.split("/",-1)).contains("..")||n.indexOf('\0')>=0||!names.add(n)||names.size()>10000)throw new IOException("Unsafe or duplicate ZIP entry");}}catch(IOException|RuntimeException ex){zip.close();throw ex;}}
        Set<String> names(){return Collections.unmodifiableSet(names);}
        byte[] read(String name)throws IOException {ZipEntry e=zip.getEntry(name);if(e==null||e.isDirectory()||e.getSize()>ENTRY_LIMIT)throw new IOException("Missing or oversized selected ZIP entry");try(InputStream in=zip.getInputStream(e)){byte[] b=in.readNBytes(ENTRY_LIMIT+1);bytes+=b.length;if(b.length>ENTRY_LIMIT||bytes>READ_LIMIT)throw new IOException("Archive read budget exceeded");return b;}}
        Object json(String n)throws IOException{return Json.parse(read(n));}
        Sample attachment(Map<String,Object> item)throws IOException {String source=Json.str(Json.need(item,"source"));if(!ATTACHMENT.matcher(source).matches()||!"text/plain".equals(item.get("type")))throw new IOException("Unsupported attachment reference");String name="allure-results/"+source;byte[] b=read(name);String value;try{value=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString();}catch(java.nio.charset.CharacterCodingException ex){throw new IOException("Invalid UTF-8 attachment",ex);}return new Sample(name,Json.sha256(b),value);}
        public void close()throws IOException{zip.close();}
    }
}
