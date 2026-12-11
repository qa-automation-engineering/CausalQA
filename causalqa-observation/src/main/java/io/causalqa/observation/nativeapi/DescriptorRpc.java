package io.causalqa.observation.nativeapi;

import com.google.protobuf.*;
import com.google.protobuf.Descriptors.*;
import io.causalqa.core.Json;
import io.grpc.CallOptions;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.protobuf.ProtoUtils;
import io.grpc.stub.ClientCalls;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Dynamic unary RPC binding from an explicit, dependency-complete approved descriptor set. */
public final class DescriptorRpc {
    private DescriptorRpc(){}
    public record Binding(io.grpc.MethodDescriptor<DynamicMessage,DynamicMessage> method,Descriptor input,Descriptor output,String digest){}
    public static Binding bind(Map<String,Object> connection,Map<String,Object> operation)throws IOException{
        String service=Json.str(Json.need(operation,"service")),method=Json.str(Json.need(operation,"method"));
        if(!service.matches("[A-Za-z_][A-Za-z0-9_.]{0,255}")||!method.matches("[A-Za-z_][A-Za-z0-9_]{0,127}"))throw new IllegalArgumentException("Invalid approved RPC name");
        Path file=Path.of(Json.str(Json.need(connection,"descriptor")));
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>2*1024*1024)throw new IOException("Approved descriptor set unavailable");
        byte[] bytes=Files.readAllBytes(file);String digest=Json.sha256(bytes);
        if(connection.containsKey("descriptorSha256")&&!digest.equals(connection.get("descriptorSha256")))throw new IOException("Approved protobuf descriptor digest changed");
        var set=DescriptorProtos.FileDescriptorSet.parseFrom(bytes);if(set.getFileCount()<1||set.getFileCount()>128)throw new IllegalArgumentException("Descriptor set size budget exceeded");
        var pending=new LinkedHashMap<String,DescriptorProtos.FileDescriptorProto>();for(var item:set.getFileList())if(pending.putIfAbsent(item.getName(),item)!=null)throw new IllegalArgumentException("Duplicate protobuf file");
        var compiled=new LinkedHashMap<String,FileDescriptor>();
        while(!pending.isEmpty()){
            boolean progress=false;
            for(var item:new ArrayList<>(pending.values()))if(compiled.keySet().containsAll(item.getDependencyList())){
                try{var dependencies=item.getDependencyList().stream().map(compiled::get).toArray(FileDescriptor[]::new);compiled.put(item.getName(),FileDescriptor.buildFrom(item,dependencies));}
                catch(DescriptorValidationException ex){throw new IllegalArgumentException("Invalid approved protobuf definitions",ex);}
                pending.remove(item.getName());progress=true;
            }
            if(!progress)throw new IllegalArgumentException("Descriptor set must include acyclic imports");
        }
        ServiceDescriptor found=null;for(var descriptor:compiled.values())for(var candidate:descriptor.getServices())if(candidate.getFullName().equals(service)){if(found!=null)throw new IllegalArgumentException("Ambiguous protobuf service");found=candidate;}
        var rpc=found==null?null:found.findMethodByName(method);if(rpc==null)throw new IllegalArgumentException("RPC is absent from the approved descriptor set");
        if(rpc.isClientStreaming()||rpc.isServerStreaming())throw new IllegalArgumentException("Only unary RPC is in this release scope");
        var request=DynamicMessage.getDefaultInstance(rpc.getInputType());var response=DynamicMessage.getDefaultInstance(rpc.getOutputType());
        var binding=io.grpc.MethodDescriptor.<DynamicMessage,DynamicMessage>newBuilder().setType(io.grpc.MethodDescriptor.MethodType.UNARY).setFullMethodName(io.grpc.MethodDescriptor.generateFullMethodName(service,method)).setRequestMarshaller(ProtoUtils.marshaller(request)).setResponseMarshaller(ProtoUtils.marshaller(response)).build();
        return new Binding(binding,rpc.getInputType(),rpc.getOutputType(),digest);
    }
    private static Object scalar(FieldDescriptor field,Object value,int depth){
        return switch(field.getJavaType()){
            case INT->{var number=Json.num(value).toBigIntegerExact();if(Set.of(FieldDescriptor.Type.UINT32,FieldDescriptor.Type.FIXED32).contains(field.getType())){if(number.signum()<0||number.bitLength()>32)throw new IllegalArgumentException("Unsigned protobuf integer is out of range");yield number.intValue();}yield number.intValueExact();}
            case LONG->{var number=value instanceof String text?new BigInteger(text):Json.num(value).toBigIntegerExact();if(Set.of(FieldDescriptor.Type.UINT64,FieldDescriptor.Type.FIXED64).contains(field.getType())){if(number.signum()<0||number.bitLength()>64)throw new IllegalArgumentException("Unsigned protobuf integer is out of range");yield number.longValue();}yield number.longValueExact();}
            case FLOAT->{float number=Json.num(value).floatValue();if(!Float.isFinite(number))throw new IllegalArgumentException("Nonfinite protobuf value");yield number;}
            case DOUBLE->{double number=Json.num(value).doubleValue();if(!Double.isFinite(number))throw new IllegalArgumentException("Nonfinite protobuf value");yield number;}
            case BOOLEAN->Json.bool(value);
            case STRING->Json.str(value);
            case BYTE_STRING->ByteString.copyFrom(Base64.getDecoder().decode(Json.str(value)));
            case ENUM->{EnumValueDescriptor item=value instanceof String text?field.getEnumType().findValueByName(text):field.getEnumType().findValueByNumber(Json.integer(value));if(item==null)throw new IllegalArgumentException("Unknown approved protobuf enum");yield item;}
            case MESSAGE->message(field.getMessageType(),value,depth+1);
        };
    }
    public static DynamicMessage message(Descriptor descriptor,Object value,int depth){
        if(depth>32)throw new IllegalArgumentException("Protobuf message depth exceeded");var input=Json.map(value);var builder=DynamicMessage.newBuilder(descriptor);var seen=new HashSet<FieldDescriptor>();var oneofs=new HashSet<OneofDescriptor>();
        for(var entry:input.entrySet()){
            var field=descriptor.findFieldByName(entry.getKey());if(field==null)for(var candidate:descriptor.getFields())if(candidate.getJsonName().equals(entry.getKey()))field=candidate;
            if(field==null||!seen.add(field))throw new IllegalArgumentException("Unknown or duplicate protobuf field: "+entry.getKey());
            if(field.getContainingOneof()!=null&&!oneofs.add(field.getContainingOneof()))throw new IllegalArgumentException("Multiple values in one protobuf oneof");
            if(field.isMapField()){
                var keyField=field.getMessageType().findFieldByName("key");var valueField=field.getMessageType().findFieldByName("value");
                for(var mapEntry:Json.map(entry.getValue()).entrySet()){
                    Object key=switch(keyField.getJavaType()){case STRING->mapEntry.getKey();case BOOLEAN->{if(!Set.of("true","false").contains(mapEntry.getKey()))throw new IllegalArgumentException("Invalid protobuf map key");yield Boolean.valueOf(mapEntry.getKey());}default->new java.math.BigDecimal(mapEntry.getKey());};
                    var record=DynamicMessage.newBuilder(field.getMessageType()).setField(keyField,scalar(keyField,key,depth)).setField(valueField,scalar(valueField,mapEntry.getValue(),depth)).build();builder.addRepeatedField(field,record);
                }
            }else if(field.isRepeated()){for(Object item:Json.list(entry.getValue()))builder.addRepeatedField(field,scalar(field,item,depth));}
            else builder.setField(field,scalar(field,entry.getValue(),depth));
        }
        if(!builder.isInitialized())throw new IllegalArgumentException("Required protobuf fields are absent");return builder.build();
    }
    private static Object jsonValue(FieldDescriptor field,Object value){
        return switch(field.getJavaType()){
            case INT->Set.of(FieldDescriptor.Type.UINT32,FieldDescriptor.Type.FIXED32).contains(field.getType())?Integer.toUnsignedLong((Integer)value):value;
            case LONG->Set.of(FieldDescriptor.Type.UINT64,FieldDescriptor.Type.FIXED64).contains(field.getType())?new java.math.BigDecimal(Long.toUnsignedString((Long)value)):java.math.BigDecimal.valueOf((Long)value);
            case MESSAGE->json((DynamicMessage)value);
            case ENUM->((EnumValueDescriptor)value).getName();
            case BYTE_STRING->Base64.getEncoder().encodeToString(((ByteString)value).toByteArray());
            default->value;
        };
    }
    private static void unknownFields(DynamicMessage message,String path,Map<String,Object> output){
        if(!message.getUnknownFields().asMap().isEmpty())output.put(path,new TreeSet<>(message.getUnknownFields().asMap().keySet()));
        for(var field:message.getAllFields().entrySet()){
            String child=path+"/"+field.getKey().getName();Object value=field.getValue();
            if(value instanceof DynamicMessage nested)unknownFields(nested,child,output);
            else if(value instanceof List<?> values){for(int i=0;i<values.size();i++)if(values.get(i) instanceof DynamicMessage nested)unknownFields(nested,child+"/"+i,output);}
        }
    }
    public static Object json(DynamicMessage message){
        var out=new TreeMap<String,Object>();for(var entry:message.getAllFields().entrySet()){
            var field=entry.getKey();Object value=entry.getValue();
            if(field.isMapField()){
                var map=new TreeMap<String,Object>();var key=field.getMessageType().findFieldByName("key");var val=field.getMessageType().findFieldByName("value");
                for(Object item:(List<?>)value){var pair=(DynamicMessage)item;map.put(String.valueOf(jsonValue(key,pair.getField(key))),jsonValue(val,pair.getField(val)));}out.put(field.getName(),map);
            }else if(field.isRepeated())out.put(field.getName(),((List<?>)value).stream().map(v->jsonValue(field,v)).toList());
            else out.put(field.getName(),jsonValue(field,value));
        }return out;
    }
    public static Object invoke(Map<String,Object> connection,Map<String,Object> operation,Duration timeout)throws IOException,InterruptedException{
        Binding binding=bind(connection,operation);DynamicMessage request=message(binding.input(),operation.getOrDefault("request",Map.of()),0);
        int port=Json.integer(Json.need(connection,"port"));var channel=NettyChannelBuilder.forAddress("127.0.0.1",port).usePlaintext().maxInboundMessageSize(1024*1024).disableRetry().build();
        try{
            var response=ClientCalls.blockingUnaryCall(channel,binding.method(),CallOptions.DEFAULT.withDeadlineAfter(timeout.toNanos(),TimeUnit.NANOSECONDS),request);
            var unknown=new TreeMap<String,Object>();unknownFields(response,"",unknown);boolean known=unknown.isEmpty();
            return Json.obj("status",0,"body",json(response),"operationValid",known,"observationComplete",true,"evidence",Json.obj("descriptorSha256",binding.digest(),"service",operation.get("service"),"method",operation.get("method"),"unknownFieldsByPath",unknown));
        }catch(StatusRuntimeException ex){int code=ex.getStatus().getCode().value();boolean complete=!Set.of(Status.Code.UNAVAILABLE,Status.Code.DEADLINE_EXCEEDED,Status.Code.CANCELLED,Status.Code.RESOURCE_EXHAUSTED).contains(ex.getStatus().getCode());return Json.obj("status",code,"body",null,"grpcStatus",ex.getStatus().getCode().name(),"operationValid",true,"observationComplete",complete,"transportFailure",!complete,"evidence",Json.obj("descriptorSha256",binding.digest(),"service",operation.get("service"),"method",operation.get("method")));}
        finally{channel.shutdownNow();if(!channel.awaitTermination(5,TimeUnit.SECONDS))throw new IOException("Owned gRPC channel did not stop");}
    }
}
