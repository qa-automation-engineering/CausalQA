package io.causalqa.verification.nativeapi;

import com.google.protobuf.DescriptorProtos;
import com.google.protobuf.Descriptors;
import com.google.protobuf.DynamicMessage;
import io.causalqa.application.HttpWorkflow;
import io.causalqa.classification.ComparisonEngine;
import io.causalqa.core.Json;
import io.causalqa.core.Model;
import io.causalqa.evidence.EvidenceStore;
import io.causalqa.observation.nativeapi.DescriptorRpc;
import io.grpc.Server;
import io.grpc.ServerServiceDefinition;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.ProtoUtils;
import io.grpc.stub.ServerCalls;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DescriptorWorkflowTest {
    @TempDir Path root;
    private static DescriptorProtos.FieldDescriptorProto field(String name,int number,DescriptorProtos.FieldDescriptorProto.Type type){return DescriptorProtos.FieldDescriptorProto.newBuilder().setName(name).setNumber(number).setType(type).setLabel(DescriptorProtos.FieldDescriptorProto.Label.LABEL_OPTIONAL).build();}
    private static DescriptorProtos.FileDescriptorProto definition(boolean extra){
        var response=DescriptorProtos.DescriptorProto.newBuilder().setName("Reply").addField(field("amount",1,DescriptorProtos.FieldDescriptorProto.Type.TYPE_INT64));if(extra)response.addField(field("tax_enabled",2,DescriptorProtos.FieldDescriptorProto.Type.TYPE_BOOL));
        return DescriptorProtos.FileDescriptorProto.newBuilder().setName("ledger.proto").setPackage("lab").setSyntax("proto3")
                .addMessageType(DescriptorProtos.DescriptorProto.newBuilder().setName("Request").addField(field("id",1,DescriptorProtos.FieldDescriptorProto.Type.TYPE_STRING)))
                .addMessageType(response).addService(DescriptorProtos.ServiceDescriptorProto.newBuilder().setName("Ledger")
                        .addMethod(DescriptorProtos.MethodDescriptorProto.newBuilder().setName("Get").setInputType(".lab.Request").setOutputType(".lab.Reply"))
                        .addMethod(DescriptorProtos.MethodDescriptorProto.newBuilder().setName("Stream").setInputType(".lab.Request").setOutputType(".lab.Reply").setServerStreaming(true))).build();
    }
    private final class Lab implements AutoCloseable {
        final Server server;final Path descriptor;final AtomicInteger calls=new AtomicInteger();
        Lab(String name,long amount,boolean extra,boolean hang)throws Exception{
            var proto=definition(extra);descriptor=root.resolve(name+".pb");Files.write(descriptor,DescriptorProtos.FileDescriptorSet.newBuilder().addFile(proto).build().toByteArray());
            var file=Descriptors.FileDescriptor.buildFrom(proto,new Descriptors.FileDescriptor[0]);var request=file.findMessageTypeByName("Request");var response=file.findMessageTypeByName("Reply");
            var method=io.grpc.MethodDescriptor.<DynamicMessage,DynamicMessage>newBuilder().setType(io.grpc.MethodDescriptor.MethodType.UNARY).setFullMethodName("lab.Ledger/Get").setRequestMarshaller(ProtoUtils.marshaller(DynamicMessage.getDefaultInstance(request))).setResponseMarshaller(ProtoUtils.marshaller(DynamicMessage.getDefaultInstance(response))).build();
            var service=ServerServiceDefinition.builder("lab.Ledger").addMethod(method,ServerCalls.asyncUnaryCall((DynamicMessage input,io.grpc.stub.StreamObserver<DynamicMessage> output)->{
                calls.incrementAndGet();if(hang)return;var builder=DynamicMessage.newBuilder(response).setField(response.findFieldByName("amount"),amount);if(extra)builder.setField(response.findFieldByName("tax_enabled"),true);output.onNext(builder.build());output.onCompleted();
            })).build();server=NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1",0)).addService(service).build().start();
        }
        Object config(String version){return Json.obj("version",version,"connections",Json.obj("ledger",Json.obj("protocol","GRPC","port",server.getPort(),"descriptor",descriptor.toString())));}
        @Override public void close(){server.shutdownNow();try{assertTrue(server.awaitTermination(5,TimeUnit.SECONDS));}catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IllegalStateException(ex);}}
    }
    private static Object source(String method,Object request){return Json.obj("schemaVersion",2,"name","approved-rpc","seed",42,"steps",List.of(Json.obj("id","rpc","component","ledger","depends",List.of(),"protocol","GRPC","connection","ledger","operation",Json.obj("service","lab.Ledger","method",method,"request",request))));}
    private static Object policy(){return Json.obj("schemaVersion",1,"normalization",Map.of(),"invariants",List.of());}
    @Test void realUnaryRpcPreservesIntegersBeyondJavascriptPrecision()throws Exception{
        try(var a=new Lab("baseline",9007199254740993L,false,false);var b=new Lab("candidate",9007199254740994L,false,false)){
            var bundle=HttpWorkflow.compare(new EvidenceStore(root.resolve("evidence")),source("Get",Json.obj("id","owned-order")),policy(),a.config("baseline"),b.config("candidate"),Duration.ofSeconds(10));
            assertEquals(ComparisonEngine.Status.REGRESSION,bundle.comparison().status());assertTrue(bundle.comparison().complete());
            assertEquals(new BigDecimal("9007199254740993"),Json.at(bundle.baseline().byId().get("rpc:recorded").data(),"/body/amount"));assertEquals(1,a.calls.get());assertEquals(1,b.calls.get());
        }
    }
    @Test void approvedCompatibleSchemaAdditionCanBeAllowedExplicitly()throws Exception{
        try(var a=new Lab("baseline",100,false,false);var b=new Lab("candidate",100,true,false)){
            Object rules=Json.obj("schemaVersion",1,"normalization",Json.obj("rpc:recorded",List.of(Json.obj("path","/body/tax_enabled","mode","ALLOW_ADDED"))),"invariants",List.of());
            var bundle=HttpWorkflow.compare(new EvidenceStore(root.resolve("evidence")),source("Get",Json.obj("id","owned-order")),rules,a.config("baseline"),b.config("candidate"),Duration.ofSeconds(10));
            assertEquals(ComparisonEngine.Status.EXPECTED_CHANGE,bundle.comparison().status());assertTrue(bundle.comparison().releaseAllowed());
        }
    }
    @Test void streamingIsRejectedBeforeTheRpcRuns()throws Exception{
        try(var a=new Lab("baseline",100,false,false);var b=new Lab("candidate",100,false,false)){
            assertThrows(IllegalArgumentException.class,()->HttpWorkflow.compare(new EvidenceStore(root.resolve("evidence")),source("Stream",Json.obj("id","owned-order")),policy(),a.config("baseline"),b.config("candidate"),Duration.ofSeconds(5)));assertEquals(0,a.calls.get());assertEquals(0,b.calls.get());
        }
    }
    @Test void malformedTypedRequestDoesNotReachTheServer()throws Exception{
        try(var a=new Lab("baseline",100,false,false)){
            var plan=HttpWorkflow.compile(source("Get",Json.obj("id",123)));var result=HttpWorkflow.execute(plan,HttpWorkflow.Environment.compile(a.config("baseline")),Duration.ofSeconds(5));assertEquals(Model.Outcome.INCOMPLETE,result.run().outcome());assertEquals(0,a.calls.get());
        }
    }
    @Test void changedApprovedDescriptorIsRejected()throws Exception{
        try(var a=new Lab("baseline",100,false,false)){
            var environment=HttpWorkflow.Environment.compile(a.config("baseline"));Files.write(a.descriptor,DescriptorProtos.FileDescriptorSet.newBuilder().addFile(definition(true)).build().toByteArray());
            var result=HttpWorkflow.execute(HttpWorkflow.compile(source("Get",Json.obj("id","owned-order"))),environment,Duration.ofSeconds(5));assertEquals(Model.Outcome.INFRA_ERROR,result.run().outcome());assertEquals(0,a.calls.get());
        }
    }
    @Test void expiredRpcDeadlineIsAnIncompleteObservation()throws Exception{
        try(var a=new Lab("baseline",100,false,true)){
            var configured=Json.map(Json.map(Json.at(a.config("baseline"),"/connections")).get("ledger"));var reply=DescriptorRpc.invoke(configured,Json.obj("service","lab.Ledger","method","Get","request",Json.obj("id","owned-order")),Duration.ofMillis(100));
            assertEquals(4,Json.integer(Json.at(reply,"/status")));assertEquals(false,Json.at(reply,"/observationComplete"));
        }
    }
    @Test void nestedUnknownProtobufFieldsAreReportedInsteadOfSilentlyDiscarded()throws Exception{
        var nested=DescriptorProtos.DescriptorProto.newBuilder().setName("Nested").addField(field("known",1,DescriptorProtos.FieldDescriptorProto.Type.TYPE_STRING));
        var root=DescriptorProtos.DescriptorProto.newBuilder().setName("Root").addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("nested").setNumber(1).setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_MESSAGE).setTypeName(".Nested"));
        var proto=DescriptorProtos.FileDescriptorProto.newBuilder().setName("unknown.proto").addMessageType(nested).addMessageType(root).build();var file=Descriptors.FileDescriptor.buildFrom(proto,new Descriptors.FileDescriptor[0]);
        var unknown=com.google.protobuf.UnknownFieldSet.newBuilder().addField(99,com.google.protobuf.UnknownFieldSet.Field.newBuilder().addVarint(1).build()).build();
        var child=DynamicMessage.newBuilder(file.findMessageTypeByName("Nested")).setUnknownFields(unknown).build();var parent=DynamicMessage.newBuilder(file.findMessageTypeByName("Root")).setField(file.findMessageTypeByName("Root").findFieldByName("nested"),child).build();
        var method=DescriptorRpc.class.getDeclaredMethod("unknownFields",DynamicMessage.class,String.class,Map.class);method.setAccessible(true);var evidence=new java.util.TreeMap<String,Object>();method.invoke(null,parent,"",evidence);assertEquals(java.util.Set.of("/nested"),evidence.keySet());assertEquals(java.util.Set.of(99),evidence.get("/nested"));
    }

}
