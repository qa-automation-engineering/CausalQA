package io.causalqa.fixtures;

import io.causalqa.core.Json;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

/** Loopback-only protocol for newly created owned fixture servers. */
public final class FixtureProtocol {
    public static final String HEADER="X-CausalQA-Lab";
    private FixtureProtocol(){}
    public static HttpClient client(){return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).proxy(new ProxySelector(){@Override public List<Proxy> select(URI uri){return List.of(Proxy.NO_PROXY);}@Override public void connectFailed(URI uri,SocketAddress a,IOException e){}}).build();}
    public record Reply(int status,Object body){}
    static Reply invoke(HttpClient client,int port,String path,String token,Object body) throws IOException,InterruptedException {
        if(port<1||port>65535||!path.matches("/[a-zA-Z0-9_-]+"))throw new IllegalArgumentException("Invalid owned fixture address");
        URI uri=URI.create("http://127.0.0.1:"+port+path);
        var req=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(6)).header(HEADER,token).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(Json.canonical(body))).build();
        var response=client.send(req,HttpResponse.BodyHandlers.ofInputStream());
        try(var in=response.body()){byte[] raw=in.readNBytes(1024*1024+1);if(raw.length>1024*1024)throw new IOException("Fixture response too large");return new Reply(response.statusCode(),Json.parse(raw));}
    }
}
