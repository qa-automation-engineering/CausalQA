package io.causalqa.observation.nativeapi;

import io.causalqa.core.Json;
import io.causalqa.observation.WorkflowTransport;
import io.causalqa.observation.JaegerTrace;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;

/** Read-only SQL and Kafka observations, descriptor-bound unary gRPC and observed trace references. */
public final class NativeWorkflowTransport implements WorkflowTransport {
    @Override public void validate(Map<String,Object> connection,Map<String,Object> operation)throws IOException{
        String protocol=Json.str(Json.need(connection,"protocol"));int port=Json.integer(Json.need(connection,"port"));if(port<1||port>65535)throw new IllegalArgumentException("Invalid owned local transport port");
        switch(protocol){
            case "GRPC"->{Json.keys(connection,Set.of("protocol","port","descriptor","descriptorSha256"));Json.keys(operation,Set.of("service","method","request"));DescriptorRpc.bind(connection,operation);}
            case "SQL"->{
                Json.keys(connection,Set.of("protocol","port","database","user","passwordEnv","queries","maxRows"));
                String database=Json.str(Json.need(connection,"database")),user=Json.str(Json.need(connection,"user"));if(!database.matches("[A-Za-z0-9_-]{1,63}")||!user.matches("[A-Za-z0-9_-]{1,63}"))throw new IllegalArgumentException("Invalid approved SQL identity");
                String variable=Json.str(Json.need(connection,"passwordEnv"));if(!variable.matches("[A-Za-z_][A-Za-z0-9_]{0,127}"))throw new IllegalArgumentException("Invalid SQL credential reference");
                Json.keys(operation,Set.of("query","parameters"));String query=Json.str(Json.need(operation,"query"));
                var queries=Json.map(Json.need(connection,"queries"));for(Object configured:queries.values())select(Json.str(configured));
                if(!queries.containsKey(query))throw new IllegalArgumentException("SQL projection is not explicitly approved");int max=Json.integer(connection.getOrDefault("maxRows",1000));if(max<1||max>10000)throw new IllegalArgumentException("Invalid SQL row budget");
            }
            case "KAFKA"->{
                Json.keys(connection,Set.of("protocol","port","topic","maxRecords","normalizeOffsets"));String topic=Json.str(Json.need(connection,"topic"));if(!topic.matches("[A-Za-z0-9._-]{1,249}")||Set.of(".","..").contains(topic))throw new IllegalArgumentException("Invalid approved Kafka topic");
                Json.keys(operation,Set.of("key","correlationField","correlation","minRecords"));if(operation.containsKey("correlationField")){Json.pointer(Json.str(operation.get("correlationField")));Json.need(operation,"correlation");}
                int max=Json.integer(connection.getOrDefault("maxRecords",1000)),min=Json.integer(operation.getOrDefault("minRecords",1));if(max<1||max>10000||min<0||min>max)throw new IllegalArgumentException("Invalid Kafka observation budget");Json.bool(connection.getOrDefault("normalizeOffsets",false));
            }
            case "TRACE"->{
                Json.keys(connection,Set.of("protocol","port","projection"));if(!Set.of("raw","service-edges").contains(Json.str(connection.getOrDefault("projection","raw"))))throw new IllegalArgumentException("Unknown approved trace projection");
                Json.keys(operation,Set.of("traceId","parentSpan","entryService"));for(String key:List.of("traceId","parentSpan","entryService"))Json.need(operation,key);
            }
            default->throw new IllegalArgumentException("Unsupported native workflow protocol");
        }
    }
    private static String select(String sql){
        if(sql.length()>8192||!sql.stripLeading().toUpperCase(Locale.ROOT).startsWith("SELECT ")||sql.contains(";")||sql.contains("--")||sql.contains("/*")||java.util.regex.Pattern.compile("(?i)\\b(INTO|FOR\\s+UPDATE|FOR\\s+SHARE)\\b").matcher(sql).find())throw new IllegalArgumentException("Only one approved read-only SELECT projection is supported");return sql;
    }
    @Override public Object invoke(Map<String,Object> connection,Map<String,Object> operation,Duration budget)throws IOException,InterruptedException{
        validate(connection,operation);if(budget.isNegative()||budget.isZero()||budget.compareTo(Duration.ofSeconds(60))>0)throw new IllegalArgumentException("Invalid native operation deadline");
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        return switch(Json.str(connection.get("protocol"))){case "GRPC"->DescriptorRpc.invoke(connection,operation,budget);case "SQL"->sql(connection,operation,budget);case "KAFKA"->kafka(connection,operation,budget);case "TRACE"->trace(connection,operation,budget);default->throw new IllegalArgumentException("Unsupported native protocol");};
    }
    private static Object sqlValue(Object value,String type){
        if(value==null||value instanceof String||value instanceof Number||value instanceof Boolean)return value;
        if(Set.of("json","jsonb").contains(type.toLowerCase(Locale.ROOT)))return Json.parse(value.toString());
        if(value instanceof byte[] bytes)return Base64.getEncoder().encodeToString(bytes);
        return value.toString();
    }
    private static Object sql(Map<String,Object> connection,Map<String,Object> operation,Duration budget)throws IOException{
        String password=System.getenv(Json.str(connection.get("passwordEnv")));if(password==null)throw new IllegalArgumentException("Required SQL reader credential is unavailable");
        String query=select(Json.str(Json.map(connection.get("queries")).get(Json.str(operation.get("query")))));int max=Json.integer(connection.getOrDefault("maxRows",1000));
        int seconds=Math.max(1,(int)Math.min(10,(budget.toMillis()+999)/1000));var properties=new Properties();properties.setProperty("user",Json.str(connection.get("user")));properties.setProperty("password",password);properties.setProperty("connectTimeout",Integer.toString(seconds));properties.setProperty("socketTimeout",Integer.toString(seconds));properties.setProperty("ApplicationName","CausalQA-owned-workflow");properties.setProperty("maxResultBuffer","8M");
        String url="jdbc:postgresql://127.0.0.1:"+Json.integer(connection.get("port"))+"/"+Json.str(connection.get("database"));var rows=new ArrayList<Object>();boolean complete=true;int resultBytes=0;
        try(var database=DriverManager.getConnection(url,properties)){
            database.setReadOnly(true);database.setAutoCommit(false);
            try(var statement=database.prepareStatement(query)){
                statement.setQueryTimeout(seconds);statement.setMaxRows(max+1);statement.setFetchSize(Math.min(max,100));var parameters=Json.list(operation.getOrDefault("parameters",List.of()));if(parameters.size()>32)throw new IllegalArgumentException("SQL parameter budget exceeded");
                for(int i=0;i<parameters.size();i++){Object value=parameters.get(i);if(value!=null&&!(value instanceof String||value instanceof Number||value instanceof Boolean))throw new IllegalArgumentException("SQL projection parameters must be scalar");statement.setObject(i+1,value);}
                try(var result=statement.executeQuery()){
                    var metadata=result.getMetaData();if(metadata.getColumnCount()>100)throw new IOException("SQL projection column budget exceeded");
                    while(result.next()){
                        if(rows.size()>=max){complete=false;break;}var row=new TreeMap<String,Object>();for(int column=1;column<=metadata.getColumnCount();column++){String label=metadata.getColumnLabel(column);if(row.containsKey(label))throw new IOException("SQL projection has duplicate column labels");row.put(label,sqlValue(result.getObject(column),metadata.getColumnTypeName(column)));}resultBytes+=Json.canonical(row).getBytes(StandardCharsets.UTF_8).length;if(resultBytes>4*1024*1024){complete=false;break;}rows.add(row);
                    }
                }
            }finally{database.rollback();}
        }catch(SQLException ex){throw new IOException("Approved read-only SQL projection failed",ex);}
        return Json.obj("status",200,"body",Json.obj("rows",rows),"observationComplete",complete,"operationValid",true,"evidence",Json.obj("query",operation.get("query"),"querySha256",Json.sha256(query.getBytes(StandardCharsets.UTF_8)),"readOnlyTransaction",true,"rows",rows.size(),"complete",complete));
    }
    private static Object kafka(Map<String,Object> connection,Map<String,Object> operation,Duration budget)throws InterruptedException{
        String topic=Json.str(connection.get("topic"));int max=Json.integer(connection.getOrDefault("maxRecords",1000)),minimum=Json.integer(operation.getOrDefault("minRecords",1));boolean normalize=Json.bool(connection.getOrDefault("normalizeOffsets",false));
        var properties=new Properties();properties.setProperty(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,"127.0.0.1:"+Json.integer(connection.get("port")));properties.setProperty(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,StringDeserializer.class.getName());properties.setProperty(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,StringDeserializer.class.getName());properties.setProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG,"false");properties.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,"earliest");properties.setProperty(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG,"false");properties.setProperty(ConsumerConfig.MAX_POLL_RECORDS_CONFIG,"500");properties.setProperty(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG,"5000");properties.setProperty(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG,Long.toString(Math.max(1000,budget.toMillis())));properties.setProperty(ConsumerConfig.CLIENT_ID_CONFIG,"causalqa-workflow-"+UUID.randomUUID());
        long end=System.nanoTime()+budget.toNanos();var records=new ArrayList<Object>();var raw=new ArrayList<Object>();var ranges=new ArrayList<Object>();boolean complete=false,formatValid=true;String sourceFailure="";int observed=0;long bytes=0;
        var consumer=new KafkaConsumer<String,String>(properties);
        try{
            var infos=consumer.partitionsFor(topic,budget);if(infos==null||infos.isEmpty()||infos.size()>32)throw new IllegalArgumentException("Approved Kafka topic metadata is unavailable or exceeds budget");
            var partitions=infos.stream().map(p->new TopicPartition(topic,p.partition())).toList();consumer.assign(partitions);var beginnings=consumer.beginningOffsets(partitions,budget);var targets=consumer.endOffsets(partitions,budget);for(var partition:partitions)consumer.seek(partition,beginnings.get(partition));
            while(System.nanoTime()<end){
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                var batch=consumer.poll(Duration.ofNanos(Math.min(Duration.ofMillis(200).toNanos(),Math.max(1,end-System.nanoTime()))));
                for(var record:batch){
                    observed++;bytes+=(record.key()==null?0:record.key().length())+(record.value()==null?0:record.value().length());if(observed>max||bytes>4*1024*1024)break;
                    Object payload;boolean parsed=true;try{payload=record.value()==null?null:Json.parse(record.value());}catch(IllegalArgumentException ex){payload=record.value();parsed=false;}
                    boolean selected=(!operation.containsKey("key")||Objects.equals(operation.get("key"),record.key()))&&(!operation.containsKey("correlationField")||parsed&&Json.equal(Json.at(payload,Json.str(operation.get("correlationField"))),operation.get("correlation")));
                    if(selected){var value=Json.obj("key",record.key(),"value",payload);if(!normalize){value=new TreeMap<>(value);value.put("partition",record.partition());value.put("offset",record.offset());}records.add(value);raw.add(Json.obj("partition",record.partition(),"offset",record.offset(),"key",record.key(),"value",payload));formatValid&=parsed;}
                }
                if(observed>max||bytes>4*1024*1024)break;
                boolean reached=true;for(var partition:partitions)if(consumer.position(partition)<targets.get(partition))reached=false;
                if(reached&&records.size()>=minimum){complete=true;break;}
                if(reached)targets=consumer.endOffsets(partitions,Duration.ofNanos(Math.max(1,end-System.nanoTime())));
            }
            for(var partition:partitions)ranges.add(Json.obj("partition",partition.partition(),"begin",beginnings.get(partition),"end",targets.get(partition),"position",consumer.position(partition)));
        }catch(org.apache.kafka.common.KafkaException ex){complete=false;sourceFailure=ex.getClass().getSimpleName();}
        finally{try{consumer.close(Duration.ofSeconds(2));}catch(org.apache.kafka.common.KafkaException ex){complete=false;sourceFailure=ex.getClass().getSimpleName();}}
        return Json.obj("status",200,"body",Json.obj("records",records,"minimumSatisfied",records.size()>=minimum,"formatValid",formatValid),"observationComplete",complete,"operationValid",formatValid,"transportFailure",!sourceFailure.isEmpty(),"evidence",Json.obj("topic",topic,"sourceFailure",sourceFailure,"ranges",ranges,"records",raw,"observedRecords",observed,"complete",complete,"normalization",normalize?"Explicit omission of technical partition/offset fields from compared records; originals retained here":"No offset normalization"));
    }
    private static Object trace(Map<String,Object> connection,Map<String,Object> operation,Duration budget)throws IOException,InterruptedException{
        var capture=JaegerTrace.await(Json.integer(connection.get("port")),Json.str(operation.get("traceId")),Json.str(operation.get("parentSpan")),Json.str(operation.get("entryService")),budget);Object body=capture.provenance();
        if("service-edges".equals(connection.get("projection"))){
            var services=new TreeMap<String,Integer>();var byId=new HashMap<String,String>();for(Object item:capture.spans()){var span=Json.map(item);String service=Json.str(span.get("service"));services.merge(service,1,Integer::sum);byId.put(Json.str(span.get("id")),service);}byId.put(capture.clientParent(),"client");
            var edges=new ArrayList<Object>();for(Object item:capture.edges()){var edge=Json.map(item);String from=byId.get(Json.str(edge.get("from"))),to=byId.get(Json.str(edge.get("to")));if(from!=null&&to!=null)edges.add(Json.obj("fromService",from,"toService",to,"kind",edge.get("type")));}edges.sort(Comparator.comparing(Json::canonical));body=Json.obj("services",services,"relationships",edges,"entryService",capture.entryService(),"observed",capture.complete());
        }
        return Json.obj("status",200,"body",body,"observationComplete",capture.complete(),"operationValid",true,"evidence",Json.obj("trace",capture.provenance(),"projection",connection.getOrDefault("projection","raw"),"scope","service-edges is an explicitly selected service/reference multiset, not a proof of span-level graph equivalence"));
    }
}
