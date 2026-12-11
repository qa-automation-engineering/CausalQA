package io.causalqa.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ServiceLoader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** HTTP lifecycle shared by the Maven Spring runtime and the dependency-free CLI build. */
public interface HttpRuntime extends AutoCloseable {
    @FunctionalInterface interface Handler { void handle(HttpExchange exchange) throws IOException; }
    int port();
    void start(Handler handler);
    @Override void close();
    static HttpRuntime create(int port) throws IOException {return create(port,false);}
    static HttpRuntime create(int port,boolean containerMode) throws IOException {
        var providers=ServiceLoader.load(HttpRuntimeFactory.class).stream().toList();
        if(providers.size()>1)throw new IOException("Ambiguous HTTP runtime providers");
        if(!providers.isEmpty())return providers.getFirst().get().open(port,containerMode);
        return new JdkRuntime(port,containerMode);
    }
    final class JdkRuntime implements HttpRuntime {
        private final HttpServer server;
        private final ExecutorService executor=Executors.newFixedThreadPool(8);
        JdkRuntime(int port,boolean containerMode) throws IOException {
            server=HttpServer.create(new InetSocketAddress(InetAddress.getByName(containerMode?"0.0.0.0":"127.0.0.1"),port),32);
            server.setExecutor(executor);
        }
        @Override public int port(){return server.getAddress().getPort();}
        @Override public void start(Handler handler){server.createContext("/",handler::handle);server.start();}
        @Override public void close(){server.stop(0);executor.shutdownNow();}
    }
}
