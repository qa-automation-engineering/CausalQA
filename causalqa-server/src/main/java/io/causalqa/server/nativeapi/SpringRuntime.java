package io.causalqa.server.nativeapi;

import com.sun.net.httpserver.*;
import io.causalqa.server.HttpRuntime;
import io.causalqa.server.HttpRuntimeFactory;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Actual embedded Spring Boot/Tomcat transport; business API handlers remain transport-independent. */
public final class SpringRuntime implements HttpRuntimeFactory {
    @Override public HttpRuntime open(int port,boolean containerMode) throws IOException {
        var handler=new AtomicReference<HttpRuntime.Handler>();
        var app=new SpringApplication(WebConfiguration.class);
        app.setBannerMode(Banner.Mode.OFF);app.setLogStartupInfo(false);app.setRegisterShutdownHook(false);
        app.setDefaultProperties(Map.of("server.port",port,"server.address",containerMode?"0.0.0.0":"127.0.0.1","logging.level.root","ERROR"));
        app.addInitializers(context->{
            context.getBeanFactory().registerSingleton("causalqaHttpHandler",handler);
            WebServerFactoryCustomizer<TomcatServletWebServerFactory> binding=factory->{
                try{factory.setAddress(java.net.InetAddress.getByName(containerMode?"0.0.0.0":"127.0.0.1"));}
                catch(java.net.UnknownHostException ex){throw new IllegalStateException(ex);}
                factory.setPort(port);
                factory.addConnectorCustomizers(connector->{connector.setProperty("maxThreads","16");connector.setProperty("maxConnections","32");connector.setProperty("connectionTimeout","10000");});
            };
            context.getBeanFactory().registerSingleton("causalqaLocalBinding",binding);
        });
        final ServletWebServerApplicationContext context;
        try{context=(ServletWebServerApplicationContext)app.run();}
        catch(RuntimeException ex){throw new IOException("Spring web runtime failed to start",ex);}
        return new HttpRuntime(){
            @Override public int port(){return context.getWebServer().getPort();}
            @Override public void start(Handler target){handler.set(target);}
            @Override public void close(){handler.set(null);context.close();}
        };
    }
    @Configuration(proxyBeanMethods=false)
    @EnableAutoConfiguration
    public static class WebConfiguration {
        @Bean public ServletRegistrationBean<HttpServlet> causalqaServlet(AtomicReference<HttpRuntime.Handler> handler){
            HttpServlet servlet=new HttpServlet(){
                private static final long serialVersionUID=1L;
                @Override protected void service(HttpServletRequest request,HttpServletResponse response)throws IOException{
                    var target=handler.get();if(target==null){response.sendError(503);return;}
                    target.handle(new ServletExchange(request,response));
                }
            };
            var registration=new ServletRegistrationBean<>(servlet,"/*");
            registration.setName("causalqa-api");registration.setLoadOnStartup(1);return registration;
        }
    }
    private static final class ServletExchange extends HttpExchange {
        private final HttpServletRequest request;
        private final HttpServletResponse response;
        private final Headers incoming=new Headers(),outgoing=new Headers();
        private InputStream input;
        private OutputStream output;
        private int code=-1;
        ServletExchange(HttpServletRequest request,HttpServletResponse response)throws IOException{
            this.request=request;this.response=response;input=request.getInputStream();output=response.getOutputStream();
            for(String name:Collections.list(request.getHeaderNames()))incoming.put(name,Collections.list(request.getHeaders(name)));
        }
        @Override public Headers getRequestHeaders(){return incoming;}
        @Override public Headers getResponseHeaders(){return outgoing;}
        @Override public URI getRequestURI(){return URI.create(request.getRequestURI()+(request.getQueryString()==null?"":"?"+request.getQueryString()));}
        @Override public String getRequestMethod(){return request.getMethod();}
        @Override public HttpContext getHttpContext(){return null;}
        @Override public void close(){try{output.flush();}catch(IOException ignored){}}
        @Override public InputStream getRequestBody(){return input;}
        @Override public OutputStream getResponseBody(){return output;}
        @Override public void sendResponseHeaders(int status,long length){code=status;response.setStatus(status);outgoing.forEach((key,values)->values.forEach(value->response.addHeader(key,value)));if(length>=0)response.setContentLengthLong(length);}
        @Override public InetSocketAddress getRemoteAddress(){return new InetSocketAddress(request.getRemoteAddr(),request.getRemotePort());}
        @Override public InetSocketAddress getLocalAddress(){return new InetSocketAddress(request.getLocalAddr(),request.getLocalPort());}
        @Override public String getProtocol(){return request.getProtocol();}
        @Override public Object getAttribute(String name){return request.getAttribute(name);}
        @Override public void setAttribute(String name,Object value){request.setAttribute(name,value);}
        @Override public void setStreams(InputStream input,OutputStream output){if(input!=null)this.input=input;if(output!=null)this.output=output;}
        @Override public HttpPrincipal getPrincipal(){return null;}
        @Override public int getResponseCode(){return code;}
    }
}
