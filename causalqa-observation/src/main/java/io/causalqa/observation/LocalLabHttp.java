package io.causalqa.observation;

import io.causalqa.core.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** Bounded, no-redirect HTTP transport for the explicitly selected local synthetic lab. */
final class LocalLabHttp {
    private static final HttpClient CLIENT=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private LocalLabHttp(){}
    record Reply(int status,Object data){}
    static Reply request(int port,String path,String method,Object body,Map<String,String> headers,Duration limit)throws IOException,InterruptedException{
        if(port<1024||port>65535||!path.matches("/[A-Za-z0-9/_-]{1,256}")||
                !Set.of("GET","POST").contains(method)||limit.isNegative()||limit.isZero()||limit.compareTo(Duration.ofSeconds(30))>0)
            throw new IllegalArgumentException("Invalid local lab HTTP request");
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(limit)
                .header("Accept","application/json");
        headers.forEach(builder::header);
        if(method.equals("POST")){
            if(body!=null)builder.header("Content-Type","application/json");
            builder.POST(body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(Json.canonical(body),StandardCharsets.UTF_8));
        }else builder.GET();
        var pending=CLIENT.sendAsync(builder.build(),info->new LimitedBody(2*1024*1024));
        try{
            var response=pending.get(Math.max(1,limit.toMillis()),TimeUnit.MILLISECONDS);
            int status=response.statusCode();
            if(status>=200&&status<300)return new Reply(status,Json.parse(response.body()));
            return new Reply(status,Map.of());
        }catch(TimeoutException e){pending.cancel(true);throw new IOException("Local lab request timed out");}
        catch(ExecutionException e){throw new IOException("Local lab HTTP transport failed",e.getCause());}
        catch(InterruptedException e){pending.cancel(true);Thread.currentThread().interrupt();throw e;}
    }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]>{
        private final CompletableFuture<byte[]> result=new CompletableFuture<>();
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private final int limit;private Flow.Subscription subscription;
        LimitedBody(int limit){this.limit=limit;}
        @Override public CompletionStage<byte[]> getBody(){return result;}
        @Override public void onSubscribe(Flow.Subscription s){subscription=s;s.request(1);}
        @Override public void onNext(List<ByteBuffer> buffers){
            for(var b:buffers){
                if(b.remaining()>limit-bytes.size()){
                    subscription.cancel();result.completeExceptionally(new IOException("Local lab HTTP response exceeds byte budget"));return;
                }
                byte[] chunk=new byte[b.remaining()];b.get(chunk);bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error){result.completeExceptionally(error);}
        @Override public void onComplete(){result.complete(bytes.toByteArray());}
    }
}
