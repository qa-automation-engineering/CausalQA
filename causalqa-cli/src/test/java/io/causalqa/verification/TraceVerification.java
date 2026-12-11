package io.causalqa.verification;

import com.sun.net.httpserver.HttpServer;
import io.causalqa.core.Json;
import io.causalqa.observation.JaegerTrace;
import io.causalqa.observation.LiveOrderFlowJourney;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class TraceVerification {
    private static final String T="1234567890abcdef1234567890abcdef", OTHER="2234567890abcdef1234567890abcdef";
    private static final String P="1111111111111111", A="2222222222222222", B="3333333333333333", C="4444444444444444";
    private TraceVerification(){}
    private static void yes(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    private static void add(List<Verification.Case> c,String id,Verification.Check check){
        c.add(new Verification.Case("trace/"+id,"observation",false,check));
    }
    private static void reject(Verification.Check test)throws Exception{
        try{test.run();}catch(IllegalArgumentException ex){return;}
        throw new AssertionError("Expected malformed trace rejection");
    }
    private static Object reference(String type,String trace,String id){return Json.obj("refType",type,"traceID",trace,"spanID",id);}
    private static Object span(String id,String process,Object... refs){
        return Json.obj("traceID",T,"spanID",id,"processID",process,"references",List.of(refs),
                "tags",List.of(Json.obj("key","sensitive-example","value","do-not-retain")));
    }
    private static Object doc(String trace,Object... spans){
        return Json.obj("data",List.of(Json.obj("traceID",trace,"spans",List.of(spans),
                "processes",Json.obj("p1",Json.obj("serviceName","order-service"),"p2",Json.obj("serviceName","inventory-service")))));
    }
    private static Object valid(){return doc(T,span(B,"p2",reference("CHILD_OF",T,A)),span(A,"p1",reference("CHILD_OF",T,P)));}
    public static void addCases(List<Verification.Case> c){
        add(c,"explicit-parent-and-child",()->{var v=JaegerTrace.parse(valid(),T,P,"order-service");yes(v.complete()&&v.spans().size()==2&&v.edges().size()==2,"Complete trace graph missing");});
        add(c,"empty-trace-is-incomplete",()->yes(!JaegerTrace.parse(Json.obj("data",List.of()),T,P,"order-service").complete(),"Empty trace permitted"));
        add(c,"wrong-trace-id-rejected",()->reject(()->JaegerTrace.parse(doc(OTHER,span(A,"p1",reference("CHILD_OF",T,P))),T,P,"order-service")));
        add(c,"invalid-expected-id-rejected",()->reject(()->JaegerTrace.parse(valid(),"0".repeat(32),P,"order-service")));
        add(c,"duplicate-span-rejected",()->reject(()->JaegerTrace.parse(doc(T,span(A,"p1",reference("CHILD_OF",T,P)),span(A,"p2",reference("CHILD_OF",T,P))),T,P,"order-service")));
        add(c,"unknown-process-rejected",()->reject(()->JaegerTrace.parse(doc(T,span(A,"absent",reference("CHILD_OF",T,P))),T,P,"order-service")));
        add(c,"foreign-child-parent-rejected",()->reject(()->JaegerTrace.parse(doc(T,span(A,"p1",reference("CHILD_OF",OTHER,P))),T,P,"order-service")));
        add(c,"duplicate-parent-reference-rejected",()->reject(()->JaegerTrace.parse(doc(T,span(A,"p1",reference("CHILD_OF",T,P),reference("CHILD_OF",T,P))),T,P,"order-service")));
        add(c,"multiple-parents-rejected",()->reject(()->JaegerTrace.parse(doc(T,span(A,"p1",reference("CHILD_OF",T,P),reference("CHILD_OF",T,B))),T,P,"order-service")));
        add(c,"self-parent-rejected",()->reject(()->JaegerTrace.parse(doc(T,span(A,"p1",reference("CHILD_OF",T,A))),T,P,"order-service")));
        add(c,"cyclic-parent-graph-rejected",()->reject(()->JaegerTrace.parse(doc(T,span(A,"p1",reference("CHILD_OF",T,B)),span(B,"p2",reference("CHILD_OF",T,A))),T,P,"order-service")));
        add(c,"missing-parent-incomplete",()->yes(!JaegerTrace.parse(doc(T,span(A,"p1",reference("CHILD_OF",T,P)),span(B,"p2",reference("CHILD_OF",T,C))),T,P,"order-service").complete(),"Missing parent permitted"));
        add(c,"disconnected-root-incomplete",()->yes(!JaegerTrace.parse(doc(T,span(A,"p1",reference("CHILD_OF",T,P)),span(B,"p2")),T,P,"order-service").complete(),"Disconnected root permitted"));
        add(c,"wrong-entry-service-incomplete",()->yes(!JaegerTrace.parse(valid(),T,P,"payment-service").complete(),"Wrong service accepted"));
        add(c,"follows-from-is-not-parent-proof",()->yes(!JaegerTrace.parse(doc(T,span(A,"p1",reference("FOLLOWS_FROM",T,P))),T,P,"order-service").complete(),"Temporal link was treated as parent"));
        add(c,"external-link-retained-not-parent",()->yes(JaegerTrace.parse(doc(T,span(A,"p1",reference("CHILD_OF",T,P),reference("FOLLOWS_FROM",OTHER,C))),T,P,"order-service").complete(),"External correlation reference incorrectly rejected"));
        add(c,"attributes-excluded-from-provenance",()->yes(!Json.canonical(JaegerTrace.parse(valid(),T,P,"order-service").provenance()).contains("do-not-retain"),"Raw attributes retained"));
        add(c,"graph-independent-of-export-order",()->yes(Json.equal(JaegerTrace.parse(valid(),T,P,"order-service").provenance(),
                JaegerTrace.parse(doc(T,span(A,"p1",reference("CHILD_OF",T,P)),span(B,"p2",reference("CHILD_OF",T,A))),T,P,"order-service").provenance()),"Span list order changed result"));
        add(c,"live-journey-policy-covers-required-observations",()->{
            var s=LiveOrderFlowJourney.scenario();var p=LiveOrderFlowJourney.policy(s);
            yes(s.steps().size()==15&&s.byId().containsKey("trace-cancel")&&p.invariants().size()>=30,"Live journey schema incomplete");
        });
        c.add(new Verification.Case("trace/loopback-query-with-delayed-export","observation",true,()->{
            HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            AtomicInteger requests=new AtomicInteger();
            server.createContext("/api/traces/"+T,exchange->{
                int n=requests.incrementAndGet();
                byte[] body=(n==1?"":Json.canonical(valid())).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(n==1?404:200,body.length);
                try(var out=exchange.getResponseBody()){out.write(body);}
            });
            server.start();
            try{
                var result=JaegerTrace.await(server.getAddress().getPort(),T,P,"order-service",Duration.ofSeconds(5));
                yes(result.complete()&&requests.get()==2,"Expected delayed export to be observed");
            }finally{server.stop(0);}
        }));
    }
}
