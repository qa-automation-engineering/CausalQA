package io.causalqa.environment;

import io.causalqa.core.Json;
import io.causalqa.fixtures.FixtureMode;
import io.causalqa.fixtures.FixtureMain;
import io.causalqa.fixtures.FixtureProtocol;
import io.causalqa.scenario.Scenario;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Launches only our bundled fixture JVM. No imported targets, shell commands or external addresses. */
public final class OwnedLab implements AutoCloseable {
    private final Process process;
    private final BufferedWriter control;
    private final String token;
    private final int port;
    private final HttpClient client=FixtureProtocol.client();
    private boolean closed;
    private OwnedLab(Process p,BufferedWriter control,String token,int port){this.process=p;this.control=control;this.token=token;this.port=port;}
    public static OwnedLab start(String fixture,FixtureMode mode,long seed)throws IOException,InterruptedException {
        if(!Set.of("orders","subscriptions").contains(fixture)||seed<0)throw new IllegalArgumentException("Unsupported owned fixture");
        byte[] random=new byte[32];new SecureRandom().nextBytes(random);String token=HexFormat.of().formatHex(random);
        String java=Path.of(System.getProperty("java.home"),"bin",System.getProperty("os.name").startsWith("Windows")?"java.exe":"java").toString();
        Process p=new ProcessBuilder(java,"-Xms16m","-Xmx96m","-cp",System.getProperty("java.class.path"),FixtureMain.class.getName(),fixture,mode.name(),Long.toString(seed)).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        BufferedWriter writer=new BufferedWriter(new OutputStreamWriter(p.getOutputStream(),StandardCharsets.UTF_8));
        try{
            writer.write(token);writer.newLine();writer.flush();
            try(ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor()){
                Future<String> ready=executor.submit(()->{try(var input=new BufferedReader(new InputStreamReader(p.getInputStream(),StandardCharsets.UTF_8))){return input.readLine();}});
                String line;try{line=ready.get(12,TimeUnit.SECONDS);}catch(ExecutionException|TimeoutException e){p.destroyForcibly();throw new IOException("Fixture readiness failed",e);}
                if(line==null||line.length()>4096)throw new IOException("Fixture did not report readiness");var info=Json.map(Json.parse(line));if(!fixture.equals(info.get("fixture"))||!mode.name().equals(info.get("mode")))throw new IOException("Fixture identity mismatch");int port=Json.integer(info.get("port"));if(port<1||port>65535||!p.isAlive())throw new IOException("Fixture not ready");return new OwnedLab(p,writer,token,port);
            }
        }catch(IOException|RuntimeException|InterruptedException e){try{writer.close();}catch(IOException ignored){}p.destroyForcibly();throw e;}
    }
    public long pid(){return process.pid();}
    public FixtureProtocol.Reply invoke(Scenario.Op op,Map<String,Object> args)throws IOException,InterruptedException {
        if(closed||!process.isAlive())throw new IOException("Owned fixture stopped");
        URI uri=URI.create("http://127.0.0.1:"+port+"/"+op.name().toLowerCase(Locale.ROOT));
        var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(12)).header(FixtureProtocol.HEADER,token).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(Json.canonical(args))).build();
        var response=client.send(request,HttpResponse.BodyHandlers.ofInputStream());try(var in=response.body()){byte[] bytes=in.readNBytes(1024*1024+1);if(bytes.length>1024*1024)throw new IOException("Fixture response budget exceeded");return new FixtureProtocol.Reply(response.statusCode(),Json.parse(bytes));}
    }
    @Override public synchronized void close(){if(closed)return;closed=true;try{control.close();}catch(IOException ignored){}try{if(!process.waitFor(3,TimeUnit.SECONDS)){process.destroy();if(!process.waitFor(2,TimeUnit.SECONDS)){process.destroyForcibly();process.waitFor(2,TimeUnit.SECONDS);}}}catch(InterruptedException e){process.destroyForcibly();Thread.currentThread().interrupt();}client.close();if(process.isAlive())throw new IllegalStateException("Owned fixture did not stop");}
}
