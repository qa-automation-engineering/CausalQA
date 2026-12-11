package io.causalqa.subscriptionflow;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import io.causalqa.core.Json;
import io.causalqa.subscriptionflow.Domain.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.serialization.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Four separate service roles, each deployed in its own JVM and owning its own database. */
public final class Service implements AutoCloseable {
    private static final String TOPIC="subscriptionflow.lab.v1";
    private enum Role {
        SUBSCRIPTION, BILLING, ENTITLEMENT, NOTIFICATION;
        String label(){return name().toLowerCase(Locale.ROOT);}
    }
    private final Role role;
    private final int httpPort,pgPort,kafkaPort;
    private final String dbPassword,token;
    private final Variant variant;
    private final AtomicBoolean closed=new AtomicBoolean(),ready=new AtomicBoolean();
    private final AtomicReference<String> failure=new AtomicReference<>();
    private final ExecutorService workers=Executors.newFixedThreadPool(2);
    private final ExecutorService httpWorkers=Executors.newFixedThreadPool(4);
    private final KafkaProducer<String,String> producer;
    private HttpServer server;
    private Service(Role role,int httpPort,int pgPort,int kafkaPort,Variant variant){
        this.role=role;this.httpPort=port(httpPort);this.pgPort=port(pgPort);this.kafkaPort=port(kafkaPort);this.variant=variant;
        dbPassword=secret("SUBFLOW_DB_PASSWORD");token=secret("SUBFLOW_TEST_TOKEN");
        Properties p=new Properties();p.put("bootstrap.servers","127.0.0.1:"+kafkaPort);
        p.put("key.serializer",StringSerializer.class.getName());p.put("value.serializer",StringSerializer.class.getName());
        p.put("acks","all");p.put("enable.idempotence","true");p.put("request.timeout.ms","5000");p.put("delivery.timeout.ms","15000");
        p.put("max.block.ms","5000");p.put("linger.ms","0");
        producer=new KafkaProducer<>(p);
    }
    private static int port(int p){if(p<1024||p>65535)throw new IllegalArgumentException("Invalid local port");return p;}
    private static String secret(String key){String v=System.getenv(key);if(v==null||v.length()<16)throw new IllegalArgumentException("Required local fixture secret "+key);return v;}
    private Connection open()throws SQLException{
        var p=new Properties();p.setProperty("user","subflow_"+role.label());p.setProperty("password",dbPassword);
        p.setProperty("connectTimeout","3");p.setProperty("socketTimeout","8");
        return DriverManager.getConnection("jdbc:postgresql://127.0.0.1:"+pgPort+"/subflow_"+role.label(),p);
    }
    @FunctionalInterface private interface Work<T>{T run(Connection c)throws Exception;}
    private <T> T transaction(Work<T> work)throws Exception{
        try(Connection c=open()){c.setAutoCommit(false);try{T v=work.run(c);c.commit();return v;}catch(Exception e){c.rollback();throw e;}}
    }
    private static int update(Connection c,String sql,Object... args)throws SQLException{
        try(PreparedStatement p=c.prepareStatement(sql)){p.setQueryTimeout(5);for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);return p.executeUpdate();}
    }
    private static List<Map<String,Object>> rows(Connection c,String sql,Object... args)throws SQLException{
        try(PreparedStatement p=c.prepareStatement(sql)){p.setQueryTimeout(5);p.setMaxRows(1000);for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);try(ResultSet rs=p.executeQuery()){
            List<Map<String,Object>> values=new ArrayList<>();var md=rs.getMetaData();
            while(rs.next()){Map<String,Object> row=new TreeMap<>();for(int i=1;i<=md.getColumnCount();i++){Object v=rs.getObject(i);row.put(md.getColumnLabel(i),v instanceof UUID?v.toString():v);}values.add(row);}return values;
        }}
    }
    private static Map<String,Object> one(Connection c,String sql,Object... args)throws SQLException{
        var values=rows(c,sql,args);if(values.size()>1)throw new SQLException("Expected unique business row");return values.isEmpty()?Map.of():values.getFirst();
    }
    private void initialize()throws Exception{
        transaction(c->{
            try(Statement st=c.createStatement()){
                st.execute("create table if not exists inbox(event_id uuid primary key,payload text not null)");
                st.execute("create table if not exists outbox(seq bigint generated always as identity primary key,event_id uuid not null unique,aggregate_id uuid not null,payload text not null,sent boolean not null default false)");
                switch(role){
                    case SUBSCRIPTION->{
                        st.execute("create table if not exists subscription(id uuid primary key,plan text not null,status text not null,period integer not null check(period>=0),version bigint not null check(version>=1))");
                        st.execute("create table if not exists operation(id uuid primary key,subscription_id uuid not null references subscription(id),request_hash text not null,intent text not null,phase text not null,result text)");
                    }
                    case BILLING->st.execute("create table if not exists ledger(seq bigint generated always as identity primary key,operation_id uuid not null,subscription_id uuid not null,kind text not null check(kind in ('APPLY','REVERSE')),delta bigint not null,unique(operation_id,kind))");
                    case ENTITLEMENT->st.execute("create table if not exists entitlement(subscription_id uuid primary key,plan text not null,active boolean not null,last_operation uuid not null)");
                    case NOTIFICATION->st.execute("create table if not exists notification(seq bigint generated always as identity primary key,operation_id uuid not null unique,subscription_id uuid not null,status text not null,plan text not null,result text not null)");
                }
            }return null;
        });
    }
    private static void emit(Connection c,Event e,Intent i)throws SQLException{
        Message m=new Message(e,i);update(c,"insert into outbox(event_id,aggregate_id,payload) values(?,?,?)",m.id(),i.request().subscription(),Json.canonical(m.json()));
    }
    private static State state(Map<String,Object> row){
        return new State(Plan.valueOf(Json.str(row.get("plan"))),Status.valueOf(Json.str(row.get("status"))),Json.integer(row.get("period")));
    }
    private Map<String,Object> start(Request r)throws Exception{
        if(role!=Role.SUBSCRIPTION)throw new IllegalStateException();
        return transaction(c->{
            var old=one(c,"select request_hash,phase,result,subscription_id from operation where id=?",r.operation());
            String digest=Json.digest(r.json());
            if(!old.isEmpty()){
                if(!digest.equals(old.get("request_hash"))||!r.subscription().toString().equals(old.get("subscription_id")))throw new IllegalArgumentException("Operation identity reused with different request");
                return Json.obj("operationId",r.operation().toString(),"accepted",true);
            }
            var sub=one(c,"select plan,status,period,version from subscription where id=? for update",r.subscription());
            Intent i=Domain.plan(r,sub.isEmpty()?null:state(sub),variant);
            if(sub.isEmpty())update(c,"insert into subscription(id,plan,status,period,version) values(?,?,?,0,1)",r.subscription(),r.plan().name(),Status.PENDING.name());
            else update(c,"update subscription set status='PENDING',version=version+1 where id=?",r.subscription());
            update(c,"insert into operation(id,subscription_id,request_hash,intent,phase) values(?,?,?,?,'WAIT_BILLING')",
                    r.operation(),r.subscription(),digest,Json.canonical(i.json()));
            emit(c,Event.BILLING_REQUESTED,i);
            return Json.obj("operationId",r.operation().toString(),"accepted",true);
        });
    }
    private boolean handles(Event event){
        return switch(role){
            case SUBSCRIPTION->Set.of(Event.BILLING_APPLIED,Event.BILLING_DECLINED,Event.ENTITLEMENT_APPLIED,Event.ENTITLEMENT_FALLBACK_APPLIED,Event.ENTITLEMENT_REJECTED,Event.BILLING_REVERSED).contains(event);
            case BILLING->Set.of(Event.BILLING_REQUESTED,Event.BILLING_REVERSE).contains(event);
            case ENTITLEMENT->Set.of(Event.ENTITLEMENT_APPLY,Event.ENTITLEMENT_FALLBACK).contains(event);
            case NOTIFICATION->Set.of(Event.FINISHED_APPLIED,Event.FINISHED_DECLINED,Event.FINISHED_COMPENSATED).contains(event);
        };
    }
    private void consume(Message m)throws Exception{
        if(!handles(m.event()))return;
        transaction(c->{
            String payload=Json.canonical(m.json());
            if(update(c,"insert into inbox(event_id,payload) values(?,?) on conflict do nothing",m.id(),payload)==0){
                if(!payload.equals(one(c,"select payload from inbox where event_id=?",m.id()).get("payload")))throw new IllegalStateException("Conflicting event identity");
                return null;
            }
            switch(role){
                case SUBSCRIPTION->subscription(c,m);
                case BILLING->billing(c,m);
                case ENTITLEMENT->entitlement(c,m);
                case NOTIFICATION->notification(c,m);
            }
            return null;
        });
    }
    private static void subscription(Connection c,Message m)throws SQLException{
        Intent i=m.intent();Request r=i.request();
        var op=one(c,"select phase,intent from operation where id=? and subscription_id=? for update",r.operation(),r.subscription());
        if(op.isEmpty()||!Json.canonical(i.json()).equals(op.get("intent")))throw new IllegalStateException("Operation message mismatch");
        String phase=Json.str(op.get("phase"));
        switch(m.event()){
            case BILLING_APPLIED->{require(phase,"WAIT_BILLING");advance(c,r,"WAIT_ENTITLEMENT");emit(c,Event.ENTITLEMENT_APPLY,i);}
            case BILLING_DECLINED->{require(phase,"WAIT_BILLING");advance(c,r,"WAIT_FALLBACK");emit(c,Event.ENTITLEMENT_FALLBACK,i);}
            case ENTITLEMENT_APPLIED->{require(phase,"WAIT_ENTITLEMENT");finish(c,i,i.target(),Event.FINISHED_APPLIED,"APPLIED");}
            case ENTITLEMENT_FALLBACK_APPLIED->{require(phase,"WAIT_FALLBACK");finish(c,i,i.declined(),Event.FINISHED_DECLINED,"DECLINED");}
            case ENTITLEMENT_REJECTED->{require(phase,"WAIT_ENTITLEMENT");advance(c,r,"WAIT_REVERSAL");emit(c,Event.BILLING_REVERSE,i);}
            case BILLING_REVERSED->{require(phase,"WAIT_REVERSAL");finish(c,i,i.compensated(),Event.FINISHED_COMPENSATED,"COMPENSATED");}
            default->throw new IllegalStateException("Unexpected subscription event");
        }
    }
    private static void require(String phase,String expected){if(!expected.equals(phase))throw new IllegalStateException("Unexpected operation phase");}
    private static void advance(Connection c,Request r,String phase)throws SQLException{
        if(update(c,"update operation set phase=? where id=?",phase,r.operation())!=1)throw new SQLException("Missing operation");
    }
    private static void finish(Connection c,Intent i,State s,Event e,String result)throws SQLException{
        Request r=i.request();
        if(update(c,"update subscription set plan=?,status=?,period=?,version=version+1 where id=? and status='PENDING'",s.plan().name(),s.status().name(),s.period(),r.subscription())!=1)
            throw new IllegalStateException("Pending subscription absent");
        if(update(c,"update operation set phase='COMPLETE',result=? where id=?",result,r.operation())!=1)throw new SQLException("Missing operation");
        emit(c,e,i);
    }
    private static void billing(Connection c,Message m)throws SQLException{
        Intent i=m.intent();Request r=i.request();
        if(m.event()==Event.BILLING_REQUESTED&&r.decline()){emit(c,Event.BILLING_DECLINED,i);return;}
        boolean reversal=m.event()==Event.BILLING_REVERSE;
        if(reversal){
            var original=one(c,"select delta from ledger where operation_id=? and subscription_id=? and kind='APPLY'",r.operation(),r.subscription());
            if(original.isEmpty()||!Json.equal(original.get("delta"),i.delta()))throw new IllegalStateException("Reversal has no exact original");
        }
        long delta=reversal?-i.delta():i.delta();
        long net=Json.longValue(one(c,"select coalesce(sum(delta),0) as net from ledger where subscription_id=?",r.subscription()).get("net"));
        if(Math.addExact(net,delta)<0)throw new IllegalStateException("Credit exceeds fixture balance");
        update(c,"insert into ledger(operation_id,subscription_id,kind,delta) values(?,?,?,?)",r.operation(),r.subscription(),reversal?"REVERSE":"APPLY",delta);
        emit(c,reversal?Event.BILLING_REVERSED:Event.BILLING_APPLIED,i);
    }
    private static void entitlement(Connection c,Message m)throws SQLException{
        Intent i=m.intent();Request r=i.request();boolean fallback=m.event()==Event.ENTITLEMENT_FALLBACK;
        if(!fallback&&r.rejectEntitlement()){emit(c,Event.ENTITLEMENT_REJECTED,i);return;}
        State s=fallback?i.declined():i.target();
        update(c,"insert into entitlement(subscription_id,plan,active,last_operation) values(?,?,?,?) on conflict(subscription_id) do update set plan=excluded.plan,active=excluded.active,last_operation=excluded.last_operation",
                r.subscription(),s.plan().name(),s.status()==Status.ACTIVE,r.operation());
        emit(c,fallback?Event.ENTITLEMENT_FALLBACK_APPLIED:Event.ENTITLEMENT_APPLIED,i);
    }
    private static void notification(Connection c,Message m)throws SQLException{
        Intent i=m.intent();Request r=i.request();
        State s=switch(m.event()){case FINISHED_APPLIED->i.target();case FINISHED_DECLINED->i.declined();case FINISHED_COMPENSATED->i.compensated();default->throw new IllegalStateException();};
        update(c,"insert into notification(operation_id,subscription_id,status,plan,result) values(?,?,?,?,?)",r.operation(),r.subscription(),s.status().name(),s.plan().name(),m.event().name().substring("FINISHED_".length()));
    }
    private void relay()throws Exception{
        transaction(c->{
            for(var row:rows(c,"select seq,aggregate_id,payload from outbox where not sent order by seq limit 20 for update")){
                producer.send(new ProducerRecord<>(TOPIC,Json.str(row.get("aggregate_id")),Json.str(row.get("payload")))).get(16,TimeUnit.SECONDS);
                update(c,"update outbox set sent=true where seq=?",row.get("seq"));
            }return null;
        });
    }
    private void consumeLoop()throws Exception{
        Properties p=new Properties();p.put("bootstrap.servers","127.0.0.1:"+kafkaPort);p.put("group.id","subscriptionflow-"+role.label());
        p.put("key.deserializer",StringDeserializer.class.getName());p.put("value.deserializer",StringDeserializer.class.getName());
        p.put("enable.auto.commit","false");p.put("auto.offset.reset","earliest");p.put("isolation.level","read_committed");
        p.put("allow.auto.create.topics","false");p.put("default.api.timeout.ms","5000");p.put("request.timeout.ms","5000");p.put("max.poll.records","20");
        try(KafkaConsumer<String,String> consumer=new KafkaConsumer<>(p)){
            if(consumer.partitionsFor(TOPIC,Duration.ofSeconds(15)).isEmpty())throw new IllegalStateException("Fixture topic absent");
            consumer.subscribe(List.of(TOPIC));
            while(!closed.get()){
                var records=consumer.poll(Duration.ofMillis(200));
                if(!consumer.assignment().isEmpty())ready.set(true);
                for(var row:records){if(row.value()==null||row.value().length()>65536)throw new IllegalArgumentException("Invalid fixture event");consume(Message.from(row.value(),row.key()));}
                if(!records.isEmpty())consumer.commitSync(Duration.ofSeconds(5));
            }
        }
    }
    private void worker(Work<Void> work){try{work.run(null);}catch(Exception ex){if(!closed.get()){failure.compareAndSet(null,ex.getClass().getSimpleName());System.err.println(role+" worker failed: "+ex.getClass().getSimpleName());}}}
    private Object query(String path,UUID id)throws Exception{
        return transaction(c->switch(role){
            case SUBSCRIPTION->path.equals("operations")?
                    one(c,"select phase,result from operation where id=?",id):
                    one(c,"select plan,status,period,version from subscription where id=?",id);
            case BILLING->Json.obj("net",one(c,"select coalesce(sum(delta),0) as net from ledger where subscription_id=?",id).get("net"),
                    "entries",rows(c,"select operation_id,kind,delta from ledger where subscription_id=? order by seq",id));
            case ENTITLEMENT->one(c,"select plan,active,last_operation from entitlement where subscription_id=?",id);
            case NOTIFICATION->rows(c,"select operation_id,status,plan,result from notification where subscription_id=? order by seq",id);
        });
    }
    private void send(HttpExchange x,int status,Object body)throws IOException{
        byte[] bytes=Json.canonical(body).getBytes(StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type","application/json");x.getResponseHeaders().set("Cache-Control","no-store");x.sendResponseHeaders(status,bytes.length);try(OutputStream out=x.getResponseBody()){out.write(bytes);}
    }
    private void handle(HttpExchange x)throws IOException{
        try{
            String path=x.getRequestURI().getRawPath(),method=x.getRequestMethod();
            if(x.getRequestURI().getRawQuery()!=null){send(x,400,Json.obj("error","query not supported"));return;}
            if(method.equals("GET")&&path.equals("/health")){boolean healthy=ready.get()&&failure.get()==null;send(x,healthy?200:503,Json.obj("role",role.label(),"ready",healthy));return;}
            String auth=x.getRequestHeaders().getFirst("Authorization");
            if(auth==null||!MessageDigest.isEqual(auth.getBytes(StandardCharsets.UTF_8),("Bearer "+token).getBytes(StandardCharsets.UTF_8))){send(x,401,Json.obj("error","local fixture token required"));return;}
            if(!ready.get()||failure.get()!=null){send(x,503,Json.obj("error","service not ready"));return;}
            if(role==Role.SUBSCRIPTION&&method.equals("POST")&&path.equals("/operations")){
                byte[] raw=x.getRequestBody().readNBytes(65537);if(raw.length>65536)throw new IllegalArgumentException("Request too large");
                send(x,202,start(Request.from(Json.parse(raw))));return;
            }
            String[] parts=path.split("/");
            if(method.equals("GET")&&parts.length==3&&Set.of("state","operations").contains(parts[1])&&(parts[1].equals("state")||role==Role.SUBSCRIPTION)){
                Object value=query(parts[1],UUID.fromString(parts[2]));
                send(x,200,value);return;
            }
            send(x,404,Json.obj("error","unknown fixture route"));
        }catch(IllegalArgumentException ex){send(x,409,Json.obj("error","invalid fixture operation"));}
        catch(Exception ex){send(x,500,Json.obj("error","service operation failed"));System.err.println(role+" HTTP failure: "+ex.getClass().getSimpleName());}
        finally{x.close();}
    }
    private void run()throws Exception{
        initialize();
        server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),httpPort),32);
        server.createContext("/",this::handle);server.setExecutor(httpWorkers);server.start();
        workers.submit(()->worker(c->{consumeLoop();return null;}));
        workers.submit(()->worker(c->{while(!closed.get()){relay();Thread.sleep(150);}return null;}));
        Runtime.getRuntime().addShutdownHook(new Thread(this::close));
        System.out.println("SubscriptionFlow "+role.label()+" listening on loopback");
        new CountDownLatch(1).await();
    }
    @Override public void close(){
        if(!closed.compareAndSet(false,true))return;
        if(server!=null)server.stop(0);workers.shutdownNow();httpWorkers.shutdownNow();
        try{workers.awaitTermination(5,TimeUnit.SECONDS);}catch(InterruptedException ex){Thread.currentThread().interrupt();}
        producer.close(Duration.ofSeconds(5));
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=4)throw new IllegalArgumentException("role httpPort postgresPort kafkaPort");
        try(var s=new Service(Role.valueOf(args[0]),Integer.parseInt(args[1]),Integer.parseInt(args[2]),Integer.parseInt(args[3]),
                Variant.valueOf(System.getenv().getOrDefault("SUBFLOW_VARIANT","CLEAN")))){s.run();}
    }
}
