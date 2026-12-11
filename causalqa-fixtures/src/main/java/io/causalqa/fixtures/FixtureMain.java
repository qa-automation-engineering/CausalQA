package io.causalqa.fixtures;

import com.sun.net.httpserver.*;
import io.causalqa.core.Json;
import java.io.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static io.causalqa.fixtures.FixtureMode.*;

/** Isolated demo JVM: gateway plus three service-owned stores, connected over real HTTP.
 * These are deliberately synthetic in-memory services, not OrderFlow's production-like Docker lab. */
public final class FixtureMain implements AutoCloseable {
    private static final String LOOPBACK="127.0.0.1";
    private final String fixture,token;
    private final FixtureMode mode;
    private final long seed;
    private final HttpClient http=FixtureProtocol.client();
    private final ExecutorService executor=Executors.newFixedThreadPool(12,Thread.ofPlatform().name("fixture-",0).factory());
    private final List<HttpServer> servers=new ArrayList<>();
    private final Map<String,Aggregate> aggregates=new HashMap<>();
    private final Map<String,Resource> resources=new HashMap<>();
    private final Map<String,Ledger> ledgers=new HashMap<>();
    private final Map<String,List<String>> notifications=new HashMap<>();
    private final Map<String,List<String>> events=new HashMap<>();
    private final int resourcePort,billingPort,notificationPort,gatewayPort;
    private int sequence;
    private static class Aggregate {final String id;int price;int units,period=1;long total;String state="CREATED";final Set<String> renewals=new HashSet<>();final Map<String,Integer> planChanges=new HashMap<>();Aggregate(String id,int units,int price,long total){this.id=id;this.units=units;this.price=price;this.total=total;}}
    private static class Resource {int held,active,period=1;Resource(int held){this.held=held;}}
    private static class Ledger {long captured,refunded;int captureCount,refundCount;}
    private record Response(int status,Object body){}
    @FunctionalInterface interface Operation {Object run(Map<String,Object> input) throws Exception;}
    public FixtureMain(String fixture,FixtureMode mode,long seed,String token) throws IOException {
        this(fixture,mode,seed,token,"bundled",0,0,0);
    }
    private FixtureMain(String fixture,FixtureMode mode,long seed,String token,String role,int resource,int billing,int notification)throws IOException {
        if(!Set.of("orders","subscriptions").contains(fixture)||seed<0||!token.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid fixture launch");
        if(!role.equals("bundled")&&!fixture.equals("subscriptions"))throw new IllegalArgumentException("Service roles belong to SubscriptionFlow");
        this.fixture=fixture;this.mode=Objects.requireNonNull(mode);this.seed=seed;this.token=token;
        try{
            switch(role){
                case "bundled"->{
                    resourcePort=serve(resourceOperations());billingPort=serve(billingOperations());
                    notificationPort=serve(notificationOperations());gatewayPort=serve(gatewayOperations());
                }
                case "entitlement"->{resourcePort=serve(resourceOperations());billingPort=0;notificationPort=0;gatewayPort=resourcePort;}
                case "billing"->{resourcePort=0;billingPort=serve(billingOperations());notificationPort=0;gatewayPort=billingPort;}
                case "notification"->{resourcePort=0;billingPort=0;notificationPort=serve(notificationOperations());gatewayPort=notificationPort;}
                case "subscription"->{
                    if(List.of(resource,billing,notification).stream().anyMatch(p->p<1||p>65535)||
                            new HashSet<>(List.of(resource,billing,notification)).size()!=3)throw new IllegalArgumentException("Invalid owned service endpoints");
                    resourcePort=resource;billingPort=billing;notificationPort=notification;gatewayPort=serve(gatewayOperations());
                }
                default->throw new IllegalArgumentException("Unknown service role");
            }
        }catch(IOException|RuntimeException e){close();throw e;}
    }
    private Map<String,Operation> resourceOperations(){
        return Map.of("reserve",this::reserve,"adjust",this::adjustResource,"activate",this::activate,
                "release",this::release,"renew",this::renewResource,"view",this::resourceView,
                "suspend",this::suspendResource,"restore",this::restoreResource);
    }
    private Map<String,Operation> billingOperations(){return Map.of("capture",this::capture,"refund",this::refund,"view",this::ledgerView);}
    private Map<String,Operation> notificationOperations(){return Map.of("send",this::notify,"view",this::notificationView);}
    private Map<String,Operation> gatewayOperations(){
        return Map.ofEntries(Map.entry("create",this::create),Map.entry("adjust",this::adjust),
                Map.entry("confirm",this::confirm),Map.entry("renew",this::renew),Map.entry("cancel",this::cancel),
                Map.entry("view",this::view),Map.entry("snapshot",this::snapshot),Map.entry("events",this::eventView),
                Map.entry("catalog",this::catalog),Map.entry("change_plan",this::changePlan),
                Map.entry("suspend",this::suspend),Map.entry("restore",this::restore));
    }
    public int port(){return gatewayPort;}
    private int serve(Map<String,Operation> operations) throws IOException {
        HttpServer server=HttpServer.create(new InetSocketAddress(InetAddress.getByName(LOOPBACK),0),32);servers.add(server);server.setExecutor(executor);
        server.createContext("/",ex->{try{Response reply=handle(ex,operations);byte[] data=Json.wire(reply.body()).getBytes(StandardCharsets.UTF_8);ex.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");ex.getResponseHeaders().set("Cache-Control","no-store");ex.getResponseHeaders().set("Connection","close");ex.sendResponseHeaders(reply.status(),data.length);ex.getResponseBody().write(data);}catch(IOException ignored){}finally{ex.close();}});server.start();return server.getAddress().getPort();
    }
    private Response handle(HttpExchange ex,Map<String,Operation> ops){
        if(!ex.getRemoteAddress().getAddress().isLoopbackAddress()||!token.equals(ex.getRequestHeaders().getFirst(FixtureProtocol.HEADER)))return new Response(403,Json.obj("error","lab session required"));
        if(!ex.getRequestMethod().equals("POST")||ex.getRequestURI().getRawQuery()!=null)return new Response(405,Json.obj("error","unsupported operation"));
        String path=ex.getRequestURI().getRawPath();Operation op=ops.get(path.startsWith("/")?path.substring(1):"");if(op==null)return new Response(404,Json.obj("error","unknown fixture operation"));
        try(var in=ex.getRequestBody()){byte[] bytes=in.readNBytes(65537);if(bytes.length>65536)return new Response(413,Json.obj("error","input limit"));return new Response(200,op.run(Json.map(Json.parse(bytes))));}
        catch(IllegalArgumentException exn){return new Response(400,Json.obj("error","invalid fixture input"));}
        catch(IllegalStateException exn){return new Response(409,Json.obj("error","invalid business transition"));}
        catch(InterruptedException exn){Thread.currentThread().interrupt();return new Response(503,Json.obj("error","interrupted"));}
        catch(Exception exn){return new Response(503,Json.obj("error","fixture dependency unavailable"));}
    }
    private static String id(Map<String,Object> m){String id=Json.str(Json.need(m,"id"));if(!UUID.fromString(id).toString().equals(id))throw new IllegalArgumentException("Invalid fixture ID");return id;}
    private static int quantity(Map<String,Object> m){int n=Json.integer(Json.need(m,"units"));if(n<1||n>1000)throw new IllegalArgumentException("Invalid units");return n;}
    private static int price(Map<String,Object> m){int n=Json.integer(Json.need(m,"price"));if(n<1||n>1_000_000)throw new IllegalArgumentException("Invalid price");return n;}
    private static long amount(Map<String,Object> m){long n=Json.longValue(Json.need(m,"amount"));if(n<0||n>10_000_000_000_000L)throw new IllegalArgumentException("Invalid amount");return n;}
    private static <T> T require(Map<String,T> map,String key){T v=map.get(key);if(v==null)throw new IllegalStateException("Unknown aggregate");return v;}
    // Services use separate locks and never call back into the gateway.
    private Object reserve(Map<String,Object> m){synchronized(resources){String id=id(m);int units=quantity(m);if(mode==RESERVE_SHORT)units=Math.max(0,units-1);if(resources.putIfAbsent(id,new Resource(units))!=null)throw new IllegalStateException("Already reserved");return Json.obj("reserved",units);}}
    private Object adjustResource(Map<String,Object> m){synchronized(resources){Resource r=require(resources,id(m));if(mode!=ADJUST_RESOURCE)r.held=quantity(m);return Json.obj("held",r.held);}}
    private Object activate(Map<String,Object> m){synchronized(resources){Resource r=require(resources,id(m));if(r.held>0){r.active=mode==ACTIVATE_SHORT?Math.max(0,r.held-1):r.held;r.held=0;}return Json.obj("active",r.active);}}
    private Object release(Map<String,Object> m){synchronized(resources){Resource r=require(resources,id(m));if(mode!=RELEASE_LEAK&&!(mode==RELEASE_UNCONFIRMED&&r.active==0)){r.held=0;r.active=0;}return Json.obj("held",r.held,"active",r.active);}}
    private Object renewResource(Map<String,Object> m){synchronized(resources){Resource r=require(resources,id(m));if(mode!=ENTITLEMENT_PERIOD)r.period++;return Json.obj("period",r.period);}}
    private Object suspendResource(Map<String,Object> m){synchronized(resources){Resource r=require(resources,id(m));r.active=0;return Json.obj("active",r.active);}}
    private Object restoreResource(Map<String,Object> m){synchronized(resources){Resource r=require(resources,id(m));r.active=mode==RESTORE_NO_ACCESS?0:quantity(m);return Json.obj("active",r.active);}}
    private Object resourceView(Map<String,Object> m){synchronized(resources){Resource r=require(resources,id(m));return Json.obj("held",r.held,"active",r.active,"period",r.period);}}
    private Object capture(Map<String,Object> m){synchronized(ledgers){if(mode==PLAN_CHANGE_DECLINED&&Boolean.TRUE.equals(m.get("planChange")))throw new IllegalStateException("Synthetic declined charge");Ledger l=ledgers.computeIfAbsent(id(m),x->new Ledger());long n=amount(m);boolean renewal=Boolean.TRUE.equals(m.get("renewal"));if(mode==CAPTURE_SHORT&&!renewal||mode==RENEW_SHORT&&renewal||mode==PLAN_CHANGE_SHORT&&Boolean.TRUE.equals(m.get("planChange")))n=Math.max(0,n-1);l.captured=Math.addExact(l.captured,n);l.captureCount++;return Json.obj("captured",l.captured);}}
    private Object refund(Map<String,Object> m){synchronized(ledgers){Ledger l=ledgers.computeIfAbsent(id(m),x->new Ledger());long n=amount(m);if(mode==REFUND_SHORT)n=Math.max(0,n-1);if(mode==REFUND_OVER)n=Math.addExact(n,1);if(mode==CANCEL_AFTER_RENEW_REFUND)n=Json.longValue(Json.need(m,"original"));l.refunded=Math.addExact(l.refunded,n);l.refundCount++;return Json.obj("refunded",l.refunded);}}
    private Object ledgerView(Map<String,Object> m){synchronized(ledgers){Ledger l=ledgers.computeIfAbsent(id(m),x->new Ledger());return Json.obj("captured",l.captured,"refunded",l.refunded,"captureCount",l.captureCount,"refundCount",l.refundCount);}}
    private Object notify(Map<String,Object> m){synchronized(notifications){var list=notifications.computeIfAbsent(id(m),x->new ArrayList<>());String type=Json.str(Json.need(m,"type"));list.add(type);if(mode==DUP_NOTIFICATION&&type.equals("CONFIRMED"))list.add(type);return Json.obj("count",list.size());}}
    private Object notificationView(Map<String,Object> m){synchronized(notifications){var list=notifications.getOrDefault(id(m),List.of());return Json.obj("sent",list.size(),"unique",new HashSet<>(list).size(),"types",list);}}
    private Map<String,Object> call(int port,String action,Object body) throws IOException,InterruptedException {var reply=FixtureProtocol.invoke(http,port,"/"+action,token,body);if(reply.status()!=200)throw new IOException("Owned fixture service rejected operation");return Json.map(reply.body());}
    private void event(Aggregate a,String event){if(mode==MISSING_EVENT&&event.equals("CONFIRMED")||mode==RENEW_EVENT_MISSING&&event.equals("RENEWED"))return;events.get(a.id).add(event);}
    private void notification(Aggregate a,String type)throws IOException,InterruptedException{call(notificationPort,"send",Json.obj("id",a.id,"type",type));}
    private Object projection(Aggregate a){Map<String,Object> value=new TreeMap<>(Json.obj("id",a.id,"state",a.state,"units",a.units,"price",a.price,"total",a.total,"period",a.period,"fixture",fixture));return value;}
    private synchronized Object create(Map<String,Object> m)throws Exception {int units=quantity(m),price=price(m);long total=(long)units*price;if(mode==TOTAL_LOST_UNIT)total-=price;String id=UUID.randomUUID().toString();Aggregate a=new Aggregate(id,units,price,total);call(resourcePort,"reserve",Json.obj("id",id,"units",units));aggregates.put(id,a);events.put(id,new ArrayList<>());event(a,"CREATED");sequence++;return projection(a);}
    private synchronized Object adjust(Map<String,Object> m)throws Exception {Aggregate a=require(aggregates,id(m));if(!a.state.equals("CREATED"))throw new IllegalStateException("Adjustment after confirm");a.units=quantity(m);if(mode!=ADJUST_STALE_TOTAL)a.total=(long)a.units*a.price;call(resourcePort,"adjust",Json.obj("id",a.id,"units",a.units));event(a,"ADJUSTED");return projection(a);}
    private synchronized Object confirm(Map<String,Object> m)throws Exception {Aggregate a=require(aggregates,id(m));if(a.state.equals("CANCELLED")){if(mode==REOPEN_CANCELLED)a.state="ACTIVE";return projection(a);}if(a.state.equals("ACTIVE")){if(mode==DUP_CAPTURE)call(billingPort,"capture",Json.obj("id",a.id,"amount",a.total,"renewal",false));return projection(a);}if(!a.state.equals("CREATED"))throw new IllegalStateException("Cannot confirm");call(billingPort,"capture",Json.obj("id",a.id,"amount",a.total,"renewal",false));call(resourcePort,"activate",Json.obj("id",a.id));if(mode!=CONFIRM_STATE)a.state="ACTIVE";event(a,"CAPTURED");event(a,"CONFIRMED");notification(a,"CONFIRMED");return projection(a);}
    private synchronized Object renew(Map<String,Object> m)throws Exception {if(!fixture.equals("subscriptions"))throw new IllegalArgumentException("Renew unsupported");Aggregate a=require(aggregates,id(m));if(!a.state.equals("ACTIVE"))throw new IllegalStateException("Subscription not active");String key=Json.str(Json.need(m,"key"));if(!key.matches("[A-Za-z0-9_-]{1,80}"))throw new IllegalArgumentException("Invalid renewal key");if(!a.renewals.add(key)&&mode!=DUP_RENEW)return projection(a);call(billingPort,"capture",Json.obj("id",a.id,"amount",a.total,"renewal",true));call(resourcePort,"renew",Json.obj("id",a.id));a.period++;if(mode==RENEW_STATE)a.state="EXPIRED";event(a,"RENEWED");notification(a,"RENEWED");return projection(a);}
    /** Synthetic fixed-price current-period recalculation, with a stable idempotency key. */
    private synchronized Object changePlan(Map<String,Object> m)throws Exception {
        if(!fixture.equals("subscriptions"))throw new IllegalArgumentException("Plan change requires subscriptions");
        Aggregate a=require(aggregates,id(m));int nextPrice=price(m);String key=Json.str(Json.need(m,"key"));
        if(!key.matches("[A-Za-z0-9_-]{1,80}"))throw new IllegalArgumentException("Invalid plan-change key");
        Integer prior=a.planChanges.get(key);
        if(prior!=null){if(prior!=nextPrice)throw new IllegalStateException("Plan-change key conflict");return projection(a);}
        if(!a.state.equals("ACTIVE"))throw new IllegalStateException("Subscription must be active");
        long nextTotal=Math.multiplyExact((long)a.units,nextPrice),delta=Math.subtractExact(nextTotal,a.total);
        if(delta>0){
            var reply=FixtureProtocol.invoke(http,billingPort,"/capture",token,Json.obj("id",a.id,"amount",delta,"renewal",false,"planChange",true));
            if(reply.status()==409)throw new IllegalStateException("Synthetic billing declined plan change");
            if(reply.status()!=200)throw new IOException("Billing did not complete plan change");
        }else if(delta<0)call(billingPort,"refund",Json.obj("id",a.id,"amount",-delta,"original",a.total));
        a.price=nextPrice;a.total=nextTotal;a.planChanges.put(key,nextPrice);
        event(a,"PLAN_CHANGED");notification(a,"PLAN_CHANGED");return projection(a);
    }
    private synchronized Object suspend(Map<String,Object> m)throws Exception {
        if(!fixture.equals("subscriptions"))throw new IllegalArgumentException("Suspend requires subscriptions");
        Aggregate a=require(aggregates,id(m));if(a.state.equals("SUSPENDED"))return projection(a);
        if(!a.state.equals("ACTIVE"))throw new IllegalStateException("Subscription not active");
        call(resourcePort,"suspend",Json.obj("id",a.id));a.state="SUSPENDED";event(a,"SUSPENDED");notification(a,"SUSPENDED");return projection(a);
    }
    private synchronized Object restore(Map<String,Object> m)throws Exception {
        if(!fixture.equals("subscriptions"))throw new IllegalArgumentException("Restore requires subscriptions");
        Aggregate a=require(aggregates,id(m));if(a.state.equals("ACTIVE"))return projection(a);
        if(!a.state.equals("SUSPENDED"))throw new IllegalStateException("Subscription not suspended");
        call(resourcePort,"restore",Json.obj("id",a.id,"units",a.units));a.state="ACTIVE";event(a,"RESTORED");notification(a,"RESTORED");return projection(a);
    }
    private synchronized Object cancel(Map<String,Object> m)throws Exception {Aggregate a=require(aggregates,id(m));if(a.state.equals("CANCELLED")){if(mode==DUP_REFUND)call(billingPort,"refund",Json.obj("id",a.id,"amount",a.total,"original",a.total));return projection(a);}boolean active=a.state.equals("ACTIVE")||a.state.equals("EXPIRED")||a.state.equals("SUSPENDED");if(mode==ORDER_EVENT_SWAP)event(a,"CANCELLED");if(active){var l=call(billingPort,"view",Json.obj("id",a.id));long captured=Json.longValue(l.get("captured")),refunded=Json.longValue(l.get("refunded"));if(mode!=CANCEL_NO_REFUND){call(billingPort,"refund",Json.obj("id",a.id,"amount",Math.max(0,captured-refunded),"original",a.total));event(a,"REFUNDED");}}
        call(resourcePort,"release",Json.obj("id",a.id));if(mode==CANCEL_CREATED_STATE&&!active)a.state="FAILED";else if(mode!=CANCEL_STATE)a.state="CANCELLED";if(mode!=ORDER_EVENT_SWAP)event(a,"CANCELLED");notification(a,"CANCELLED");return projection(a);}
    private synchronized Object view(Map<String,Object> m){Aggregate a=require(aggregates,id(m));Map<String,Object> value=Json.map(projection(a));if(mode==CONTRACT_MISSING_TOTAL)value.remove("total");if(mode==CONTRACT_TYPE_AMOUNT)value.put("total",Long.toString(a.total));if(mode==CONTRACT_STATE_TYPE)value.put("state",Json.obj("value",a.state));if(mode==DECIMAL_SCALE)value.put("total",new java.math.BigDecimal(a.total+".00"));return value;}
    private synchronized Object snapshot(Map<String,Object> m)throws Exception {Aggregate a=require(aggregates,id(m));Map<String,Object> projection=Json.map(projection(a));if(mode==SNAPSHOT_STALE)projection.put("units",a.units+1);return Json.obj("aggregate",projection,"resource",call(resourcePort,"view",Json.obj("id",a.id)),"ledger",call(billingPort,"view",Json.obj("id",a.id)),"notification",call(notificationPort,"view",Json.obj("id",a.id)));}
    private synchronized Object eventView(Map<String,Object> m){return Json.obj("types",List.copyOf(require(events,id(m))));}
    private synchronized Object catalog(Map<String,Object> m){List<Object> items=new ArrayList<>(List.of(Json.obj("sku","basic","price",100),Json.obj("sku","premium","price",250)));if(mode==CATALOG_REORDER)Collections.reverse(items);Map<String,Object> value=new TreeMap<>(Json.obj("items",items,"label",mode==CATALOG_LABEL?"Plans and products":"Catalog","generatedAt",Instant.ofEpochSecond(1_700_000_000L+seed%100000+(mode==TIMESTAMP_SHIFT?30:0)).toString()));if(mode==ADD_METADATA)value.put("metadata","v2");return value;}
    @Override public void close(){for(HttpServer s:servers)s.stop(0);executor.shutdownNow();http.close();}
    public static void main(String[] args)throws Exception {
        if(args.length!=3&&args.length!=7)throw new IllegalArgumentException("Expected fixture, mode, seed and optional owned service role");
        String role=args.length==3?"bundled":args[3];
        int resource=args.length==3?0:Integer.parseInt(args[4]),billing=args.length==3?0:Integer.parseInt(args[5]),notification=args.length==3?0:Integer.parseInt(args[6]);
        try(var input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8))){
            String token=input.readLine();if(token==null)return;
            try(FixtureMain app=new FixtureMain(args[0],FixtureMode.valueOf(args[1]),Long.parseLong(args[2]),token,role,resource,billing,notification)){
                System.out.println(Json.canonical(Json.obj("port",app.port(),"fixture",args[0],"mode",args[1],"role",role,"pid",ProcessHandle.current().pid())));System.out.flush();input.readLine();
            }
        }
    }
}
