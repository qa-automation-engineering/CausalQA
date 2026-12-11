package io.causalqa.observation.nativeapi;

import io.causalqa.core.Json;
import io.causalqa.observation.NativeTransport;
import io.grpc.CallOptions;
import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCalls;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Network destinations are fixed to loopback; no imported destination, topic or RPC is executed. */
public final class NativeOrderFlowTransport implements NativeTransport {
    private static final String TOPIC="orderflow.events.v1";
    private static final long MAX_OFFSETS=20000;
    private static final long MAX_BYTES=8L*1024*1024;
    private static final Set<String> FIELDS=Set.of("id","orderId","correlationId","type","sku","quantity","amount","schemaVersion");

    @Override public Stock stock(int port,String sku,Duration timeout){
        NativeTransport.bounds(port,timeout);
        if(!Set.of("SKU-1","SKU-LOW","SKU-EMPTY").contains(sku))throw new IllegalArgumentException("Unknown lab SKU");
        ManagedChannel channel=NettyChannelBuilder.forAddress("127.0.0.1",port).usePlaintext()
                .maxInboundMessageSize(65536).disableRetry().build();
        try{
            var response=ClientCalls.blockingUnaryCall(channel,InventoryRpc.GET_STOCK,
                    CallOptions.DEFAULT.withDeadlineAfter(timeout.toNanos(),TimeUnit.NANOSECONDS),InventoryRpc.request(sku));
            var d=InventoryRpc.REPLY;
            String observed=(String)response.getField(d.findFieldByName("sku"));
            if(!observed.equals(sku))throw new IllegalStateException("Inventory reply is for another SKU");
            return new Stock(observed,(Long)response.getField(d.findFieldByName("available")),
                    (Long)response.getField(d.findFieldByName("reserved")),(Long)response.getField(d.findFieldByName("sold")));
        }finally{
            channel.shutdownNow();
            try{if(!channel.awaitTermination(5,TimeUnit.SECONDS))throw new IllegalStateException("gRPC channel did not stop");}
            catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IllegalStateException("Interrupted closing gRPC channel",ex);}
        }
    }

    private static Duration remaining(long end){
        long left=end-System.nanoTime();
        if(left<=0)throw new IllegalStateException("Kafka snapshot deadline elapsed");
        return Duration.ofNanos(left);
    }

    @Override public Events events(int port,UUID orderId,UUID correlationId,Duration timeout){
        NativeTransport.bounds(port,timeout);Objects.requireNonNull(orderId);Objects.requireNonNull(correlationId);
        long deadline=System.nanoTime()+timeout.toNanos();
        Properties p=new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,"127.0.0.1:"+port);
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,StringDeserializer.class.getName());
        p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG,"false");
        p.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG,"false");
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,"none");
        p.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG,"read_committed");
        p.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG,"5000");
        p.put(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG,"5000");
        p.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG,"100");
        p.put(ConsumerConfig.FETCH_MAX_BYTES_CONFIG,"1048576");
        p.put(ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG,"262144");
        p.put(ConsumerConfig.CLIENT_ID_CONFIG,"causalqa-readonly-"+UUID.randomUUID());
        try(KafkaConsumer<String,String> consumer=new KafkaConsumer<>(p)){
            List<TopicPartition> partitions=consumer.partitionsFor(TOPIC,remaining(deadline)).stream()
                    .map(x->new TopicPartition(TOPIC,x.partition())).sorted(Comparator.comparingInt(TopicPartition::partition)).toList();
            if(partitions.isEmpty()||partitions.size()>16)throw new IllegalStateException("Unexpected lab topic partition count");
            consumer.assign(partitions);
            var begin=consumer.beginningOffsets(partitions,remaining(deadline));
            var end=consumer.endOffsets(partitions,remaining(deadline));
            long total=0;
            for(var tp:partitions){
                long n=end.get(tp)-begin.get(tp);
                if(n<0||n>MAX_OFFSETS||(total+=n)>MAX_OFFSETS)throw new IllegalStateException("Kafka capture window exceeds budget");
                consumer.seek(tp,begin.get(tp));
            }
            List<Map<String,Object>> records=new ArrayList<>();
            Map<UUID,Integer> identities=new LinkedHashMap<>();
            Map<UUID,Map<String,Object>> seen=new HashMap<>();
            Integer aggregatePartition=null;long bytes=0,last=-1;List<Object> coordinates=new ArrayList<>();
            while(true){
                boolean done=true;
                for(var tp:partitions)if(consumer.position(tp,remaining(deadline))<end.get(tp)){done=false;break;}
                if(done)break;
                Duration left=remaining(deadline);
                for(var r:consumer.poll(left.compareTo(Duration.ofMillis(200))>0?Duration.ofMillis(200):left)){
                    var tp=new TopicPartition(TOPIC,r.partition());
                    if(r.offset()>=end.get(tp))continue;
                    if(r.offset()<begin.get(tp))throw new IllegalStateException("Record before capture window");
                    if(!orderId.toString().equals(r.key()))continue;
                    if(r.value()==null)throw new IllegalStateException("Unexpected aggregate tombstone");
                    bytes+=r.value().getBytes(StandardCharsets.UTF_8).length;
                    if(bytes>MAX_BYTES||r.value().length()>65536||records.size()>=2000)
                        throw new IllegalStateException("Aggregate event budget exceeded");
                    if(aggregatePartition!=null&&aggregatePartition!=r.partition())throw new IllegalStateException("Aggregate spans multiple partitions");
                    aggregatePartition=r.partition();
                    if(r.offset()<=last)throw new IllegalStateException("Non-monotonic aggregate event offset");
                    last=r.offset();
                    var m=Json.map(Json.parse(r.value()));Json.keys(m,FIELDS);
                    if(!m.keySet().equals(FIELDS)||!orderId.equals(UUID.fromString(Json.str(Json.need(m,"orderId"))))||
                            !correlationId.equals(UUID.fromString(Json.str(Json.need(m,"correlationId")))))
                        throw new IllegalStateException("Unexpected aggregate or correlation identity");
                    UUID id=UUID.fromString(Json.str(Json.need(m,"id")));
                    String type=Json.str(Json.need(m,"type")),sku=Json.str(Json.need(m,"sku"));
                    int qty=Json.integer(Json.need(m,"quantity")),schema=Json.integer(Json.need(m,"schemaVersion"));
                    long amount=Json.longValue(Json.need(m,"amount"));
                    if(schema!=1||qty<1||amount<1||!type.matches("[A-Z_]{1,64}")||!sku.matches("[A-Z0-9_-]{1,64}"))
                        throw new IllegalStateException("Unsupported event envelope");
                    var value=Json.obj("eventIdentity",identities.computeIfAbsent(id,k->identities.size()+1),
                            "type",type,"sku",sku,"quantity",qty,"amount",amount,"schemaVersion",schema);
                    var prior=seen.putIfAbsent(id,value);
                    if(prior!=null&&!Json.equal(prior,value))throw new IllegalStateException("Logical event identity has inconsistent payload");
                    records.add(value);
                    coordinates.add(Json.obj("partition",r.partition(),"offset",r.offset(),"eventId",id.toString()));
                }
            }
            var beginAfter=consumer.beginningOffsets(partitions,remaining(deadline));
            if(!begin.equals(beginAfter))throw new IllegalStateException("Retention changed during capture");
            List<Object> windows=partitions.stream().map(tp->(Object)Json.obj("partition",tp.partition(),
                    "begin",begin.get(tp),"endExclusive",end.get(tp))).toList();
            return new Events(records,Json.obj("topic",TOPIC,"isolation","read_committed","window",windows,
                    "coordinates",coordinates,"orderId",orderId.toString(),"correlationId",correlationId.toString(),
                    "scope","Bounded broker snapshot; not proof of future quiescence"));
        }
    }
}
