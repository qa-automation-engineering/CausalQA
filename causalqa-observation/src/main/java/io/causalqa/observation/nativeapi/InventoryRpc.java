package io.causalqa.observation.nativeapi;

import com.google.protobuf.DescriptorProtos;
import com.google.protobuf.Descriptors;
import com.google.protobuf.DynamicMessage;
import io.grpc.MethodDescriptor;
import io.grpc.protobuf.ProtoUtils;

/** Exact wire descriptor of the pinned OrderFlow InventoryQuery unary RPC. */
public final class InventoryRpc {
    private InventoryRpc(){}
    private static DescriptorProtos.FieldDescriptorProto field(String name,int number,DescriptorProtos.FieldDescriptorProto.Type type){
        return DescriptorProtos.FieldDescriptorProto.newBuilder().setName(name).setNumber(number)
                .setLabel(DescriptorProtos.FieldDescriptorProto.Label.LABEL_OPTIONAL).setType(type).build();
    }
    private static Descriptors.FileDescriptor descriptor(){
        var type=DescriptorProtos.FieldDescriptorProto.Type.TYPE_STRING;
        var count=DescriptorProtos.FieldDescriptorProto.Type.TYPE_INT64;
        var req=DescriptorProtos.DescriptorProto.newBuilder().setName("StockRequest").addField(field("sku",1,type));
        var rep=DescriptorProtos.DescriptorProto.newBuilder().setName("StockReply").addField(field("sku",1,type))
                .addField(field("available",2,count)).addField(field("reserved",3,count)).addField(field("sold",4,count));
        var rpc=DescriptorProtos.MethodDescriptorProto.newBuilder().setName("GetStock")
                .setInputType(".orderflow.inventory.v1.StockRequest").setOutputType(".orderflow.inventory.v1.StockReply");
        var svc=DescriptorProtos.ServiceDescriptorProto.newBuilder().setName("InventoryQuery").addMethod(rpc);
        try{return Descriptors.FileDescriptor.buildFrom(DescriptorProtos.FileDescriptorProto.newBuilder()
                .setName("inventory.proto").setSyntax("proto3").setPackage("orderflow.inventory.v1")
                .addMessageType(req).addMessageType(rep).addService(svc).build(),new Descriptors.FileDescriptor[0]);}
        catch(Descriptors.DescriptorValidationException ex){throw new ExceptionInInitializerError(ex);}
    }
    private static final Descriptors.FileDescriptor FILE=descriptor();
    public static final Descriptors.Descriptor REQUEST=FILE.findMessageTypeByName("StockRequest");
    public static final Descriptors.Descriptor REPLY=FILE.findMessageTypeByName("StockReply");
    public static final String SERVICE="orderflow.inventory.v1.InventoryQuery";
    public static final MethodDescriptor<DynamicMessage,DynamicMessage> GET_STOCK=MethodDescriptor
            .<DynamicMessage,DynamicMessage>newBuilder().setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE,"GetStock"))
            .setRequestMarshaller(ProtoUtils.marshaller(DynamicMessage.getDefaultInstance(REQUEST)))
            .setResponseMarshaller(ProtoUtils.marshaller(DynamicMessage.getDefaultInstance(REPLY))).build();
    public static DynamicMessage request(String sku){
        return DynamicMessage.newBuilder(REQUEST).setField(REQUEST.findFieldByName("sku"),sku).build();
    }
    public static DynamicMessage reply(String sku,long available,long reserved,long sold){
        return DynamicMessage.newBuilder(REPLY).setField(REPLY.findFieldByName("sku"),sku)
                .setField(REPLY.findFieldByName("available"),available).setField(REPLY.findFieldByName("reserved"),reserved)
                .setField(REPLY.findFieldByName("sold"),sold).build();
    }
}
