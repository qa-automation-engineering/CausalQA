package io.causalqa.verification;

import io.causalqa.classification.ComparisonEngine;
import io.causalqa.core.Json;
import io.causalqa.evidence.EvidenceStore;
import io.causalqa.observation.*;
import io.causalqa.observation.nativeapi.InventoryRpc;
import io.grpc.*;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.ServerCalls;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.serialization.StringSerializer;
import java.net.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Real protocol acceptance on a fresh broker, five seeded PostgreSQL databases, and a loopback protobuf server. */
public final class NativeTransportVerification {
    private static final String TOPIC="orderflow.events.v1";
    private static final String COMMIT="34e256f0830dfabd531586fa3ba5e1fe5c1ced03";
    private static final List<String> checks=new ArrayList<>();
    private static void check(boolean value,String name){if(!value)throw new AssertionError(name);checks.add(name);}
    private static void reject(Runnable test,String name){try{test.run();}catch(RuntimeException expected){checks.add(name);return;}throw new AssertionError(name);}
    private static Properties broker(int port){
        var p=new Properties();p.put("bootstrap.servers","127.0.0.1:"+port);p.put("request.timeout.ms","5000");p.put("default.api.timeout.ms","15000");return p;
    }
    private static void topic(int port)throws Exception{
        try(Admin admin=Admin.create(broker(port))){
            admin.createTopics(List.of(new NewTopic(TOPIC,3,(short)1))).all().get(30,TimeUnit.SECONDS);
            check(admin.describeTopics(List.of(TOPIC)).allTopicNames().get(15,TimeUnit.SECONDS).get(TOPIC).partitions().size()==3,"real-broker-three-partitions");
        }
    }
    private static void event(KafkaProducer<String,String> p,UUID id,UUID order,UUID corr,int partition,String type,long amount)throws Exception{
        String value=Json.canonical(Json.obj("id",id.toString(),"orderId",order.toString(),"correlationId",corr.toString(),"type",type,"sku","SKU-1","quantity",1,"amount",amount,"schemaVersion",1));
        p.send(new ProducerRecord<>(TOPIC,partition,order.toString(),value)).get(15,TimeUnit.SECONDS);
    }
    private static void lifecycle(KafkaProducer<String,String> p,UUID order,UUID corr)throws Exception{
        for(String type:List.of("ORDER_STATUS_CREATED","RESERVED","PAYMENT_CAPTURED","DELIVERY_READY","PAYMENT_REFUNDED","ORDER_STATUS_CANCELLED"))
            event(p,UUID.randomUUID(),order,corr,0,type,100);
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=5)throw new IllegalArgumentException("Expected broker port, PostgreSQL port, baseline UUID, candidate UUID, output directory");
        int kafkaPort=Integer.parseInt(args[0]),pgPort=Integer.parseInt(args[1]);
        UUID baseline=UUID.fromString(args[2]),candidate=UUID.fromString(args[3]);
        UUID correlationA=UUID.randomUUID(),correlationB=UUID.randomUUID(),repeated=UUID.randomUUID(),bad=UUID.randomUUID(),cross=UUID.randomUUID();
        UUID repeatedCorr=UUID.randomUUID(),badCorr=UUID.randomUUID(),crossCorr=UUID.randomUUID();
        Path out=Path.of(args[4]);Files.createDirectory(out);
        topic(kafkaPort);
        var p=broker(kafkaPort);p.put("key.serializer",StringSerializer.class.getName());p.put("value.serializer",StringSerializer.class.getName());p.put("acks","all");p.put("delivery.timeout.ms","15000");p.put("linger.ms","0");
        try(KafkaProducer<String,String> producer=new KafkaProducer<>(p)){
            lifecycle(producer,baseline,correlationA);lifecycle(producer,candidate,correlationB);
            event(producer,repeated,repeated,repeatedCorr,0,"RESERVED",100);
            event(producer,repeated,repeated,repeatedCorr,0,"RESERVED",100);
            event(producer,UUID.randomUUID(),bad,badCorr,0,"RESERVED",100);
            event(producer,UUID.randomUUID(),bad,UUID.randomUUID(),0,"PAYMENT_CAPTURED",100);
            event(producer,UUID.randomUUID(),cross,crossCorr,0,"RESERVED",100);
            event(producer,UUID.randomUUID(),cross,crossCorr,1,"PAYMENT_CAPTURED",100);
        }
        var service=ServerServiceDefinition.builder(InventoryRpc.SERVICE)
                .addMethod(InventoryRpc.GET_STOCK,ServerCalls.asyncUnaryCall((request,observer)->{
                    String sku=(String)request.getField(InventoryRpc.REQUEST.findFieldByName("sku"));
                    if(sku.equals("SKU-EMPTY")){observer.onError(Status.NOT_FOUND.asRuntimeException());return;}
                    if(sku.equals("SKU-LOW")){observer.onNext(InventoryRpc.reply(sku,-1,0,0));observer.onCompleted();return;}
                    observer.onNext(InventoryRpc.reply(sku,1000,0,0));observer.onCompleted();
                })).build();
        Server server=NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1",0)).addService(service).build().start();
        try{
            NativeTransport access=NativeTransport.load();
            var stock=access.stock(server.getPort(),"SKU-1",Duration.ofSeconds(5));
            check(Json.equal(stock.json(),Json.obj("sku","SKU-1","available",1000,"reserved",0,"sold",0)),"grpc-protobuf-real-reply");
            reject(()->access.stock(server.getPort(),"SKU-LOW",Duration.ofSeconds(5)),"grpc-negative-stock-rejected");
            try{access.stock(server.getPort(),"SKU-EMPTY",Duration.ofSeconds(5));throw new AssertionError("gRPC status not propagated");}
            catch(StatusRuntimeException ex){check(ex.getStatus().getCode()==Status.Code.NOT_FOUND,"grpc-not-found-status");}
            var a=access.events(kafkaPort,baseline,correlationA,Duration.ofSeconds(25));
            var b=access.events(kafkaPort,candidate,correlationB,Duration.ofSeconds(25));
            check(a.records().size()==6&&b.records().size()==6,"kafka-aggregate-filter");
            check(Json.equal(a.json(),b.json()),"kafka-normalized-equal-lifecycle");
            check(Json.equal(a.records().getFirst().get("type"),"ORDER_STATUS_CREATED")&&Json.equal(a.records().getLast().get("type"),"ORDER_STATUS_CANCELLED"),"kafka-partition-order");
            var dup=access.events(kafkaPort,repeated,repeatedCorr,Duration.ofSeconds(25));
            check(dup.records().size()==2&&Json.equal(dup.records().getFirst(),dup.records().getLast()),"kafka-redelivery-identity-retained");
            reject(()->access.events(kafkaPort,bad,badCorr,Duration.ofSeconds(25)),"kafka-conflicting-correlation-rejected");
            reject(()->access.events(kafkaPort,cross,crossCorr,Duration.ofSeconds(25)),"kafka-cross-partition-order-rejected");
            reject(()->access.events(kafkaPort,UUID.randomUUID(),UUID.randomUUID(),Duration.ofSeconds(25)),"kafka-missing-aggregate-rejected");
            var readers=PostgresOrderFlow.localReaders(pgPort,System.getenv("CAUSALQA_NATIVE_READER_PASSWORD"));
            var sqlA=PostgresOrderFlow.capture(readers,baseline);var sqlB=PostgresOrderFlow.capture(readers,candidate);
            var first=NativeOrderFlowCapture.from(sqlA,stock,a,COMMIT);var second=NativeOrderFlowCapture.from(sqlB,stock,b,COMMIT);
            check(first.run().outcome()==io.causalqa.core.Model.Outcome.COMPLETE&&second.run().outcome()==io.causalqa.core.Model.Outcome.COMPLETE,"native-seven-observations-complete");
            var engine=new ComparisonEngine();
            var control=engine.compare(first.scenario(),first.policy(),first.run(),NativeOrderFlowCapture.from(sqlA,stock,a,COMMIT).run());
            check(control.status()==ComparisonEngine.Status.PASS&&control.releaseAllowed(),"native-clean-control-pass");
            var store=new EvidenceStore(out.resolve("comparisons"));
            var bundle=store.save(first.scenario(),first.policy(),first.run(),second.run(),Json.obj("baseline",first.provenance(),"candidate",second.provenance()));
            check(bundle.comparison().status()==ComparisonEngine.Status.REGRESSION&&!bundle.comparison().releaseAllowed(),"native-refund-regression-blocked");
            check(bundle.comparison().signatures().contains("invariant|full-refund"),"native-money-invariant-detected");
            check(store.load(bundle.id()).comparison().status()==ComparisonEngine.Status.REGRESSION,"native-evidence-recomputed");
            Files.writeString(out.resolve("results.json"),Json.canonical(Json.obj("status","PASS","checks",checks,
                    "sourceRevision",COMMIT,"scope","Actual PostgreSQL, Kafka, and gRPC transports on synthetic records; not the complete running OrderFlow application",
                    "baseline",first.run().json(),"candidate",second.run().json(),"comparison",bundle.comparison().json(),"bundle",bundle.id()))+"\n");
        }finally{
            server.shutdownNow();if(!server.awaitTermination(5,TimeUnit.SECONDS))throw new IllegalStateException("gRPC server failed to stop");
        }
        System.out.println("NATIVE TRANSPORT PASS "+checks.size()+" checks");
    }
}
