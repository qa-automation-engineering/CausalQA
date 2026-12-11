package io.causalqa.subscriptionflow;

import io.causalqa.classification.*;
import io.causalqa.core.Json;
import io.causalqa.core.Model.*;
import io.causalqa.evidence.EvidenceStore;
import io.causalqa.observation.RecordedCapture;
import io.causalqa.scenario.Compiler;
import io.causalqa.scenario.Scenario;
import io.causalqa.subscriptionflow.Domain.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;

/** Independently specified workflow oracles over real local service responses, SQL and Kafka. */
public final class Journey {
    private Journey(){}
    private static final String TOPIC="subscriptionflow.lab.v1";
    private static final List<String> ROLES=List.of("subscription","billing","entitlement","notification");
    private record Spec(String id,String aggregate,Action action,Plan plan,int days,boolean decline,boolean reject,
                        String result,Plan finalPlan,Status status,int period,long expectedDelta,List<Long> ledger,boolean entitlementPresent){}
    private static final List<Spec> CASES=List.of(
        new Spec("create","primary",Action.CREATE,Plan.BASIC,30,false,false,"APPLIED",Plan.BASIC,Status.ACTIVE,1,1000,List.of(1000L),true),
        new Spec("renew","primary",Action.RENEW,Plan.BASIC,30,false,false,"APPLIED",Plan.BASIC,Status.ACTIVE,2,1000,List.of(1000L),true),
        new Spec("upgrade","primary",Action.CHANGE,Plan.PRO,15,false,false,"APPLIED",Plan.PRO,Status.ACTIVE,2,750,List.of(750L),true),
        new Spec("downgrade","primary",Action.CHANGE,Plan.BASIC,10,false,false,"APPLIED",Plan.BASIC,Status.ACTIVE,2,-500,List.of(-500L),true),
        new Spec("declined-renewal","primary",Action.RENEW,Plan.BASIC,30,true,false,"DECLINED",Plan.BASIC,Status.SUSPENDED,2,1000,List.of(),true),
        new Spec("recover","primary",Action.RECOVER,Plan.BASIC,30,false,false,"APPLIED",Plan.BASIC,Status.ACTIVE,3,1000,List.of(1000L),true),
        new Spec("compensate-upgrade","primary",Action.CHANGE,Plan.PRO,15,false,true,"COMPENSATED",Plan.BASIC,Status.ACTIVE,3,750,List.of(750L,-750L),true),
        new Spec("cancel","primary",Action.CANCEL,Plan.BASIC,10,false,false,"APPLIED",Plan.BASIC,Status.CANCELLED,3,-333,List.of(-333L),true),
        new Spec("declined-create","declined",Action.CREATE,Plan.BASIC,30,true,false,"DECLINED",Plan.BASIC,Status.FAILED,0,1000,List.of(),true),
        new Spec("compensated-create","compensated",Action.CREATE,Plan.BASIC,30,false,true,"COMPENSATED",Plan.BASIC,Status.FAILED,0,1000,List.of(1000L,-1000L),false)
    );
    private static List<String> events(Spec s){
        return switch(s.result()){
            case "APPLIED"->List.of("BILLING_REQUESTED","BILLING_APPLIED","ENTITLEMENT_APPLY","ENTITLEMENT_APPLIED","FINISHED_APPLIED");
            case "DECLINED"->List.of("BILLING_REQUESTED","BILLING_DECLINED","ENTITLEMENT_FALLBACK","ENTITLEMENT_FALLBACK_APPLIED","FINISHED_DECLINED");
            case "COMPENSATED"->List.of("BILLING_REQUESTED","BILLING_APPLIED","ENTITLEMENT_APPLY","ENTITLEMENT_REJECTED","BILLING_REVERSE","BILLING_REVERSED","FINISHED_COMPENSATED");
            default->throw new IllegalStateException();
        };
    }
    private static Object step(String id,Kind kind,String component,List<String> deps){
        return Json.obj("id",id,"op","OBSERVE","depends",deps,"args",Json.obj("source",kind.name(),"component",component),"required",true);
    }
    public static Scenario scenario(){
        List<Object> steps=new ArrayList<>();String previous=null;
        for(var s:CASES){
            String id=s.id();
            steps.add(step(id+"-http",Kind.HTTP,"subscription",previous==null?List.of():List.of(previous)));
            for(String role:ROLES)steps.add(step(id+"-"+role,Kind.SQL,role,List.of(id+"-http")));
            steps.add(step(id+"-events",Kind.KAFKA,"events",ROLES.stream().map(r->id+"-"+r).toList()));
            previous=id+"-events";
        }
        return Compiler.compile(Json.obj("schemaVersion",1,"name","subscriptionflow-distributed-workflows","fixture","recorded","seed",42,"steps",steps));
    }
    private static Object rule(String id,String observation,String path,Object expected){
        return Json.obj("id",id,"expression",Json.obj("op","eq","args",List.of(
                Json.obj("observation",observation+":recorded","path",path),Json.obj("literal",expected))),"requiredObservations",List.of());
    }
    public static Policy policy(Scenario scenario){
        List<Object> rules=new ArrayList<>();Map<String,List<Object>> ledgers=new HashMap<>(),notices=new HashMap<>();
        Map<String,Integer> counts=new HashMap<>();Map<String,String> entitlements=new HashMap<>();
        for(var s:CASES){
            String id=s.id();var ledger=ledgers.computeIfAbsent(s.aggregate(),k->new ArrayList<>());
            var notification=notices.computeIfAbsent(s.aggregate(),k->new ArrayList<>());
            int count=counts.merge(s.aggregate(),1,Integer::sum);
            for(int j=0;j<s.ledger().size();j++)ledger.add(Json.obj("operation",id,"kind",j==0?"APPLY":"REVERSE","delta",s.ledger().get(j)));
            long net=ledger.stream().map(Json::map).mapToLong(x->Json.longValue(x.get("delta"))).sum();
            notification.add(Json.obj("operation",id,"status",s.status().name(),"plan",s.finalPlan().name(),"result",s.result()));
            if(!s.reject())entitlements.put(s.aggregate(),id);
            Object entitlement=s.entitlementPresent()?Json.obj("present",true,"plan",s.finalPlan().name(),"active",s.status()==Status.ACTIVE,
                    "operation",entitlements.get(s.aggregate())):Json.obj("present",false);
            Object state=Json.obj("plan",s.finalPlan().name(),"status",s.status().name(),"period",s.period(),"version",count*2);
            Object expectedOp=Json.obj("phase","COMPLETE","result",s.result());
            Object http=Json.obj("createStatus",202,"replayStatus",202,"conflictStatus",409,"operation",expectedOp);
            rules.add(rule(id+"-http-contract",id+"-http","",http));
            rules.add(rule(id+"-subscription-state",id+"-subscription","/sql",state));
            rules.add(rule(id+"-billing-net",id+"-billing","/sql/net",net));
            rules.add(rule(id+"-ledger-exact",id+"-billing","/sql/entries",List.copyOf(ledger)));
            rules.add(rule(id+"-entitlement-state",id+"-entitlement","/sql",entitlement));
            rules.add(rule(id+"-notification-exact",id+"-notification","/sql",List.copyOf(notification)));
            for(String role:ROLES){
                String ref=id+"-"+role+":recorded";
                rules.add(Json.obj("id",id+"-"+role+"-rest-sql","expression",Json.obj("op","eq","args",List.of(
                        Json.obj("observation",ref,"path","/http"),Json.obj("observation",ref,"path","/sql"))),"requiredObservations",List.of()));
            }
            rules.add(rule(id+"-event-order",id+"-events","/types",events(s)));
            rules.add(rule(id+"-event-money",id+"-events","/deltas",Collections.nCopies(events(s).size(),s.expectedDelta())));
            rules.add(rule(id+"-event-identities",id+"-events","/unique",true));
        }
        return Policy.compile(scenario,Json.obj("schemaVersion",1,"normalization",Json.obj(),"invariants",rules));
    }
    private record Config(int pg,int kafka,Map<String,Integer> http,String reader,String token){
        Config{
            for(int p:List.of(pg,kafka))if(p<1024||p>65535)throw new IllegalArgumentException("Invalid lab port");
            for(int p:http.values())if(p<1024||p>65535)throw new IllegalArgumentException("Invalid lab port");
            if(reader==null||reader.length()<16||token==null||token.length()<16)throw new IllegalArgumentException("Explicit local fixture credentials required");
            http=Map.copyOf(http);
        }
    }
    private record Reply(int status,Object data){}
    private static Reply request(HttpClient client,Config c,String role,String method,String path,Object body)throws Exception{
        if(!ROLES.contains(role)||!path.matches("/[A-Za-z0-9/_-]{1,120}")||!Set.of("GET","POST").contains(method))throw new IllegalArgumentException("Fixed local fixture request expected");
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+c.http().get(role)+path)).timeout(Duration.ofSeconds(5))
                .header("Authorization","Bearer "+c.token()).header("Accept","application/json");
        if(body!=null)builder.header("Content-Type","application/json");
        builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(Json.canonical(body)));
        var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());
        try(var stream=response.body()){
            byte[] data=stream.readNBytes(1024*1024+1);if(data.length>1024*1024)throw new IOException("Fixture response exceeds budget");
            return new Reply(response.statusCode(),Json.parse(data));
        }
    }
    private static Object read(HttpClient http,Config c,String role,String path)throws Exception{
        var r=request(http,c,role,"GET",path,null);if(r.status()!=200)throw new IOException("Fixture "+role+" HTTP "+r.status());return r.data();
    }
    private static Map<String,Object> awaitOperation(HttpClient http,Config c,UUID sub,UUID op)throws Exception{
        long deadline=System.nanoTime()+Duration.ofSeconds(45).toNanos();
        do{
            var value=Json.map(read(http,c,"subscription","/operations/"+op));
            if("COMPLETE".equals(value.get("phase"))){
                var notices=Json.list(read(http,c,"notification","/state/"+sub));
                if(notices.stream().map(Json::map).anyMatch(n->op.toString().equals(n.get("operation_id"))))return value;
            }
            Thread.sleep(200);
        }while(System.nanoTime()<deadline);
        throw new IOException("Subscription completion or notification deadline");
    }
    private static List<Map<String,Object>> rows(Connection c,String sql,UUID id)throws SQLException{
        try(PreparedStatement p=c.prepareStatement(sql)){p.setObject(1,id);p.setQueryTimeout(5);p.setMaxRows(1000);try(var rs=p.executeQuery()){
            List<Map<String,Object>> out=new ArrayList<>();var md=rs.getMetaData();
            while(rs.next()){Map<String,Object> row=new TreeMap<>();for(int i=1;i<=md.getColumnCount();i++){Object v=rs.getObject(i);row.put(md.getColumnLabel(i),v instanceof UUID?v.toString():v);}out.add(row);}return out;
        }}
    }
    private static Object one(List<Map<String,Object>> values){if(values.size()>1)throw new IllegalStateException("Duplicate projection row");return values.isEmpty()?Map.of():values.getFirst();}
    private static Object sql(Config cfg,String role,UUID sub)throws SQLException{
        var p=new Properties();p.setProperty("user","subflow_"+role+"_reader");p.setProperty("password",cfg.reader());p.setProperty("connectTimeout","3");p.setProperty("socketTimeout","5");p.setProperty("readOnly","true");
        try(Connection c=DriverManager.getConnection("jdbc:postgresql://127.0.0.1:"+cfg.pg()+"/subflow_"+role,p)){
            c.setReadOnly(true);c.setAutoCommit(false);
            try{
                try(var st=c.createStatement();var rs=st.executeQuery("show transaction_read_only")){if(!rs.next()||!"on".equals(rs.getString(1)))throw new SQLException("Read-only transaction required");}
                String table=switch(role){case "subscription"->"subscription";case "billing"->"ledger";case "entitlement"->"entitlement";case "notification"->"notification";default->throw new IllegalArgumentException();};
                try(var st=c.createStatement();var rs=st.executeQuery("select has_table_privilege(current_user,'"+table+"','SELECT'),has_table_privilege(current_user,'"+table+"','INSERT'),has_table_privilege(current_user,'"+table+"','UPDATE'),has_table_privilege(current_user,'"+table+"','DELETE')")){
                    if(!rs.next()||!rs.getBoolean(1)||rs.getBoolean(2)||rs.getBoolean(3)||rs.getBoolean(4))throw new SQLException("Invalid fixture reader privileges");
                }
                return switch(role){
                    case "subscription"->one(rows(c,"select plan,status,period,version from subscription where id=?",sub));
                    case "billing"->Json.obj("net",Json.map(one(rows(c,"select coalesce(sum(delta),0) as net from ledger where subscription_id=?",sub))).get("net"),
                            "entries",rows(c,"select operation_id,kind,delta from ledger where subscription_id=? order by seq",sub));
                    case "entitlement"->one(rows(c,"select plan,active,last_operation from entitlement where subscription_id=?",sub));
                    case "notification"->rows(c,"select operation_id,status,plan,result from notification where subscription_id=? order by seq",sub);
                    default->throw new IllegalArgumentException();
                };
            }finally{c.rollback();}
        }
    }
    private static String logical(Map<UUID,String> names,Object id){
        String name=names.get(UUID.fromString(Json.str(id)));
        if(name==null)throw new IllegalArgumentException("Unknown fixture operation identity");return name;
    }
    private static Object normalize(String role,Object raw,Map<UUID,String> names){
        if(role.equals("subscription"))return raw;
        if(role.equals("billing")){
            var m=Json.map(raw);List<Object> entries=Json.list(m.get("entries")).stream().map(Json::map)
                    .map(x->(Object)Json.obj("operation",logical(names,x.get("operation_id")),"kind",x.get("kind"),"delta",x.get("delta"))).toList();
            return Json.obj("net",m.get("net"),"entries",entries);
        }
        if(role.equals("entitlement")){
            var m=Json.map(raw);if(m.isEmpty())return Json.obj("present",false);
            return Json.obj("present",true,"plan",m.get("plan"),"active",m.get("active"),"operation",logical(names,m.get("last_operation")));
        }
        return Json.list(raw).stream().map(Json::map).map(x->Json.obj("operation",logical(names,x.get("operation_id")),"status",x.get("status"),"plan",x.get("plan"),"result",x.get("result"))).toList();
    }
    private static Map<String,Object> broker(Config cfg,UUID sub,UUID op,Map<String,Object> proof){
        Properties p=new Properties();p.put("bootstrap.servers","127.0.0.1:"+cfg.kafka());p.put("key.deserializer",StringDeserializer.class.getName());p.put("value.deserializer",StringDeserializer.class.getName());
        p.put("enable.auto.commit","false");p.put("allow.auto.create.topics","false");p.put("auto.offset.reset","none");p.put("isolation.level","read_committed");p.put("default.api.timeout.ms","5000");p.put("request.timeout.ms","5000");p.put("max.poll.records","100");
        try(KafkaConsumer<String,String> consumer=new KafkaConsumer<>(p)){
            var partitions=consumer.partitionsFor(TOPIC,Duration.ofSeconds(5)).stream().map(x->new TopicPartition(TOPIC,x.partition())).toList();
            if(partitions.size()!=3)throw new IllegalStateException("Fixture partition count");
            consumer.assign(partitions);var begin=consumer.beginningOffsets(partitions,Duration.ofSeconds(5));var end=consumer.endOffsets(partitions,Duration.ofSeconds(5));
            long count=0;for(var tp:partitions){long n=end.get(tp)-begin.get(tp);if(n<0||(count+=n)>10000)throw new IllegalStateException("Fixture event budget");consumer.seek(tp,begin.get(tp));}
            List<String> types=new ArrayList<>();List<Long> deltas=new ArrayList<>();Set<UUID> identities=new HashSet<>();List<Object> coordinates=new ArrayList<>();
            Integer partition=null;long previous=-1,deadline=System.nanoTime()+Duration.ofSeconds(20).toNanos();boolean unique=true;
            while(System.nanoTime()<deadline){
                boolean done=true;for(var tp:partitions)if(consumer.position(tp,Duration.ofSeconds(2))<end.get(tp)){done=false;break;}
                if(done){
                    if(!consumer.beginningOffsets(partitions,Duration.ofSeconds(5)).equals(begin))throw new IllegalStateException("Fixture retention changed");
                    proof.put("broker",Json.obj("topic",TOPIC,"coordinates",coordinates,"observedRecords",types.size()));
                    return Json.obj("types",types,"deltas",deltas,"unique",unique);
                }
                for(var row:consumer.poll(Duration.ofMillis(200))){
                    var tp=new TopicPartition(TOPIC,row.partition());if(row.offset()>=end.get(tp)||!sub.toString().equals(row.key()))continue;
                    if(row.value()==null||row.value().length()>65536)throw new IllegalStateException("Invalid fixture record");
                    Message m=Message.from(row.value(),row.key());if(!op.equals(m.intent().request().operation()))continue;
                    if(partition!=null&&partition!=row.partition()||row.offset()<=previous)throw new IllegalStateException("Invalid aggregate event order");
                    partition=row.partition();previous=row.offset();unique&=identities.add(m.id());types.add(m.event().name());deltas.add(m.intent().delta());
                    coordinates.add(Json.obj("partition",row.partition(),"offset",row.offset(),"eventId",m.id().toString(),"payload",m.intent().json()));
                }
            }
            throw new IllegalStateException("Incomplete fixture event window");
        }
    }
    private static Observation observation(Scenario s,String id,Object value){
        var step=s.byId().get(id);
        return new Observation(id+":recorded",id,Json.str(step.args().get("component").literal()),
                Kind.valueOf(Json.str(step.args().get("source").literal())),step.depends().stream().map(x->x+":recorded").toList(),value,true);
    }
    private static void write(Path path,Object value)throws IOException{Files.writeString(path,Json.canonical(value)+"\n",StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);}
    private static void capture(Config cfg,String version,Path out)throws Exception{
        if(!version.matches("[a-f0-9]{40}:(CLEAN|PRORATION_SHORT)"))throw new IllegalArgumentException("Declared fixture revision and variant required");
        if(Files.exists(out))throw new IOException("New capture directory required");
        Scenario scenario=scenario();Policy policy=policy(scenario);
        List<Observation> observations=new ArrayList<>();Map<String,UUID> aggregates=new HashMap<>();Map<UUID,String> logical=new HashMap<>();
        List<Object> proof=new ArrayList<>();
        try(HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build()){
            for(var s:CASES){
                UUID sub=aggregates.computeIfAbsent(s.aggregate(),k->UUID.randomUUID()),op=UUID.randomUUID();logical.put(op,s.id());
                Request r=new Request(sub,op,s.action(),s.plan(),s.days(),s.decline(),s.reject());
                var post=request(http,cfg,"subscription","POST","/operations",r.json());
                if(post.status()!=202||!op.toString().equals(Json.map(post.data()).get("operationId")))throw new IOException("Fixture did not accept "+s.id());
                var operation=awaitOperation(http,cfg,sub,op);
                var repeat=request(http,cfg,"subscription","POST","/operations",r.json());
                Map<String,Object> conflicting=new TreeMap<>(Json.map(r.json()));conflicting.put("remainingDays",s.days()==30?29:s.days()+1);
                var conflict=request(http,cfg,"subscription","POST","/operations",conflicting);
                var finalOp=Json.map(read(http,cfg,"subscription","/operations/"+op));
                if(!Json.equal(operation,finalOp))throw new IllegalStateException("Replay changed operation state");
                observations.add(observation(scenario,s.id()+"-http",Json.obj("createStatus",post.status(),"replayStatus",repeat.status(),"conflictStatus",conflict.status(),"operation",finalOp)));
                for(String role:ROLES){
                    Object rest=normalize(role,read(http,cfg,role,"/state/"+sub),logical);
                    Object db=normalize(role,sql(cfg,role,sub),logical);
                    observations.add(observation(scenario,s.id()+"-"+role,Json.obj("http",rest,"sql",db)));
                }
                Map<String,Object> entry=new TreeMap<>();entry.put("case",s.id());entry.put("subscriptionId",sub.toString());entry.put("operationId",op.toString());
                observations.add(observation(scenario,s.id()+"-events",broker(cfg,sub,op,entry)));proof.add(entry);
                System.out.println("LIVE SUBSCRIPTION CASE "+s.id()+" completed");
            }
        }
        Run run=new Run(UUID.randomUUID().toString(),version,"recorded",scenario.digest(),scenario.seed(),Outcome.COMPLETE,observations,
                scenario.steps().stream().map(Scenario.Step::id).toList(),"Four real service JVMs with service-owned PostgreSQL and a real Kafka broker");
        RecordedCapture.read(scenario,run.json());
        Files.createDirectory(out);write(out.resolve("scenario.json"),scenario.source());write(out.resolve("policy.json"),policy.source());write(out.resolve("run.json"),run.json());write(out.resolve("provenance.json"),Json.obj("observed",proof,"scope","Owned synthetic SubscriptionFlow with independent service databases"));
        Map<String,Object> hashes=new TreeMap<>();for(String n:List.of("scenario.json","policy.json","run.json","provenance.json"))hashes.put(n,Json.sha256(Files.readAllBytes(out.resolve(n))));
        write(out.resolve("manifest.json"),Json.obj("files",hashes));
        System.out.println("CAPTURE "+observations.size()+" actual observations");
    }
    private record Captured(Run run,Object provenance){}
    private static Captured load(Path out,Scenario s,Policy p)throws IOException{
        var manifest=Json.map(Json.need(Json.map(Json.read(out.resolve("manifest.json"))),"files"));
        if(!manifest.keySet().equals(Set.of("scenario.json","policy.json","run.json","provenance.json")))throw new IOException("Invalid capture manifest");
        Map<String,Object> contents=new TreeMap<>();
        for(var e:manifest.entrySet()){
            Path f=out.resolve(e.getKey());if(!Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS)||Files.size(f)>Json.MAX_BYTES)throw new IOException("Capture file invalid");
            byte[] b=Files.readAllBytes(f);if(!Json.sha256(b).equals(e.getValue()))throw new IOException("Capture digest mismatch");
            contents.put(e.getKey(),Json.parse(b));
        }
        if(!Json.equal(contents.get("scenario.json"),s.source())||!Json.equal(contents.get("policy.json"),p.source()))throw new IOException("Capture policy mismatch");
        return new Captured(RecordedCapture.read(s,contents.get("run.json")),contents.get("provenance.json"));
    }
    private static int compare(Path baseline,Path candidate,Path out)throws IOException{
        Scenario s=scenario();Policy p=policy(s);var a=load(baseline,s,p);var b=load(candidate,s,p);
        var store=new EvidenceStore(out);var result=store.save(s,p,a.run(),b.run(),Json.obj("baseline",a.provenance(),"candidate",b.provenance()));
        var reread=store.load(result.id());
        if(!Json.equal(result.comparison().json(),reread.comparison().json()))throw new IOException("Recomputed gate mismatch");
        System.out.println(Json.canonical(Json.obj("id",result.id(),"status",reread.comparison().status().name(),"complete",reread.comparison().complete(),
                "releaseAllowed",reread.comparison().releaseAllowed(),"signatures",reread.comparison().signatures())));
        return reread.comparison().releaseAllowed()?0:reread.comparison().status()==ComparisonEngine.Status.REGRESSION?2:3;
    }
    public static void main(String[] args)throws Exception{
        if(args.length==4&&args[0].equals("compare"))System.exit(compare(Path.of(args[1]),Path.of(args[2]),Path.of(args[3])));
        if(args.length!=9||!args[0].equals("capture"))throw new IllegalArgumentException("capture output revision:variant pg kafka subscription billing entitlement notification");
        Map<String,Integer> ports=new TreeMap<>();for(int i=0;i<ROLES.size();i++)ports.put(ROLES.get(i),Integer.parseInt(args[5+i]));
        Config cfg=new Config(Integer.parseInt(args[3]),Integer.parseInt(args[4]),ports,System.getenv("SUBFLOW_READER_PASSWORD"),System.getenv("SUBFLOW_TEST_TOKEN"));
        capture(cfg,args[2],Path.of(args[1]));
    }
}
