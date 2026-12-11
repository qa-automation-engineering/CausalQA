package io.causalqa.environment;

import io.causalqa.core.Json;
import io.causalqa.fixtures.FixtureMode;
import io.causalqa.fixtures.FixtureMain;
import io.causalqa.fixtures.FixtureProtocol;
import io.causalqa.scenario.Scenario;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Owns only the child processes it creates. SubscriptionFlow uses four independent service JVMs. */
public final class OwnedLab implements AutoCloseable {
    private static final SecureRandom TOKENS = new SecureRandom();
    private record Child(String role,Process process,BufferedWriter control,int port){}
    private final List<Child> children;
    private final Child gateway;
    private final String token;
    private final HttpClient client=FixtureProtocol.client();
    private boolean closed;
    private OwnedLab(List<Child> children,Child gateway,String token){
        this.children=List.copyOf(children);this.gateway=gateway;this.token=token;
    }
    private static Child launch(String fixture,FixtureMode mode,long seed,String token,String role,int resource,int billing,int notification,long startupDeadline)
            throws IOException,InterruptedException{
        if(System.nanoTime()>=startupDeadline)throw new IOException("Owned environment startup budget exhausted");
        String java=Path.of(System.getProperty("java.home"),"bin",System.getProperty("os.name").startsWith("Windows")?"java.exe":"java").toString();
        Process p=new ProcessBuilder(java,"-Xms12m","-Xmx96m","-Dsun.net.httpserver.nodelay=true","-cp",System.getProperty("java.class.path"),
                FixtureMain.class.getName(),fixture,mode.name(),Long.toString(seed),role,
                Integer.toString(resource),Integer.toString(billing),Integer.toString(notification))
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        BufferedWriter writer=new BufferedWriter(new OutputStreamWriter(p.getOutputStream(),StandardCharsets.UTF_8));
        try{
            writer.write(token);writer.newLine();writer.flush();
            try(ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor()){
                Future<String> ready=executor.submit(()->{try(var input=new BufferedReader(new InputStreamReader(p.getInputStream(),StandardCharsets.UTF_8))){return input.readLine();}});
                String line;
                try{line=ready.get(Math.max(1,Math.min(TimeUnit.SECONDS.toNanos(30),startupDeadline-System.nanoTime())),TimeUnit.NANOSECONDS);}
                catch(ExecutionException|TimeoutException e){p.destroyForcibly();throw new IOException("Owned service readiness failed: "+role,e);}
                if(line==null||line.length()>4096)throw new IOException("Service did not report readiness");
                var info=Json.map(Json.parse(line));
                if(!fixture.equals(info.get("fixture"))||!mode.name().equals(info.get("mode"))||!role.equals(info.get("role"))
                        ||Json.longValue(info.get("pid"))!=p.pid())throw new IOException("Owned service identity mismatch");
                int port=Json.integer(info.get("port"));
                if(port<1||port>65535||!p.isAlive())throw new IOException("Service not ready: "+role);
                return new Child(role,p,writer,port);
            }
        }catch(IOException|RuntimeException|InterruptedException e){try{writer.close();}catch(IOException ignored){}p.destroyForcibly();throw e;}
    }
    public static OwnedLab start(String fixture,FixtureMode mode,long seed)throws IOException,InterruptedException{
        if(!Set.of("orders","subscriptions").contains(fixture)||seed<0)throw new IllegalArgumentException("Unsupported owned fixture");
        byte[] random=new byte[32];TOKENS.nextBytes(random);String token=HexFormat.of().formatHex(random);
        long startupDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);
        List<Child> started=new ArrayList<>();
        try{
            Child gateway;
            if(fixture.equals("subscriptions")){
                Child resource=launch(fixture,mode,seed,token,"entitlement",0,0,0,startupDeadline);started.add(resource);
                Child billing=launch(fixture,mode,seed,token,"billing",0,0,0,startupDeadline);started.add(billing);
                Child notification=launch(fixture,mode,seed,token,"notification",0,0,0,startupDeadline);started.add(notification);
                gateway=launch(fixture,mode,seed,token,"subscription",resource.port(),billing.port(),notification.port(),startupDeadline);
            }else gateway=launch(fixture,mode,seed,token,"bundled",0,0,0,startupDeadline);
            started.add(gateway);
            if(started.stream().map(Child::port).distinct().count()!=started.size())throw new IOException("Duplicate service port");
            return new OwnedLab(started,gateway,token);
        }catch(IOException|RuntimeException|InterruptedException e){
            for(var c:started.reversed())stop(c);
            throw e;
        }
    }
    public long pid(){return gateway.process().pid();}
    public Map<String,Long> servicePids(){
        Map<String,Long> result=new TreeMap<>();for(var c:children)result.put(c.role(),c.process().pid());return Collections.unmodifiableMap(result);
    }
    public FixtureProtocol.Reply invoke(Scenario.Op op,Map<String,Object> args)throws IOException,InterruptedException{
        if(closed||children.stream().anyMatch(c->!c.process().isAlive()))throw new IOException("Owned service stopped");
        URI uri=URI.create("http://127.0.0.1:"+gateway.port()+"/"+op.name().toLowerCase(Locale.ROOT));
        var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(12)).header(FixtureProtocol.HEADER,token)
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(Json.canonical(args))).build();
        var response=client.send(request,HttpResponse.BodyHandlers.ofInputStream());
        try(var in=response.body()){
            byte[] bytes=in.readNBytes(1024*1024+1);if(bytes.length>1024*1024)throw new IOException("Fixture response budget exceeded");
            return new FixtureProtocol.Reply(response.statusCode(),Json.parse(bytes));
        }
    }
    private static void stop(Child c){
        Process process=c.process();try{c.control().close();}catch(IOException ignored){}
        try{
            if(!process.waitFor(3,TimeUnit.SECONDS)){
                process.destroy();if(!process.waitFor(2,TimeUnit.SECONDS)){process.destroyForcibly();process.waitFor(2,TimeUnit.SECONDS);}
            }
        }catch(InterruptedException e){process.destroyForcibly();Thread.currentThread().interrupt();}
    }
    @Override public synchronized void close(){
        if(closed)return;closed=true;for(var c:children.reversed())stop(c);client.close();
        if(children.stream().anyMatch(c->c.process().isAlive()))throw new IllegalStateException("Owned service did not stop");
    }
}
