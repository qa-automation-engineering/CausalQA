package io.causalqa.verification.nativeapi;

import io.causalqa.application.HttpWorkflow;
import io.causalqa.classification.ComparisonEngine;
import io.causalqa.core.Json;
import io.causalqa.core.Model;
import io.causalqa.evidence.EvidenceStore;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit integration suite for fresh owned PostgreSQL/Kafka services; never skipped into a green run. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NativeWorkflowIT {
    @TempDir Path evidence;
    private int sqlPort,kafkaPort;
    private String adminPassword,readerPassword,reader,baseline,candidate;
    private final List<String> databases=new ArrayList<>(),topics=new ArrayList<>();
    private boolean roleCreated;private Path persistentEvidence;
    private Path evidenceFor(String category){return (persistentEvidence==null?evidence:persistentEvidence).resolve(category);}
    private Connection admin(String database)throws SQLException{
        var properties=new Properties();properties.setProperty("user","postgres");properties.setProperty("password",adminPassword);properties.setProperty("connectTimeout","5");properties.setProperty("socketTimeout","5");return DriverManager.getConnection("jdbc:postgresql://127.0.0.1:"+sqlPort+"/"+database,properties);
    }
    private Properties kafkaProperties(){var properties=new Properties();properties.setProperty("bootstrap.servers","127.0.0.1:"+kafkaPort);properties.setProperty("request.timeout.ms","5000");properties.setProperty("default.api.timeout.ms","15000");return properties;}
    @BeforeAll void initializeOwnedLab()throws Exception{
        assertEquals("owned-ephemeral",System.getenv("CAUSALQA_NATIVE_TEST_LAB"),"Explicit ephemeral-lab authorization is required");
        String output=System.getenv("CAUSALQA_NATIVE_EVIDENCE_OUT");if(output!=null){persistentEvidence=Path.of(output);java.nio.file.Files.createDirectories(persistentEvidence.toAbsolutePath().getParent());java.nio.file.Files.createDirectory(persistentEvidence);}
        sqlPort=Integer.parseInt(Objects.requireNonNull(System.getenv("CAUSALQA_NATIVE_SQL_PORT")));kafkaPort=Integer.parseInt(Objects.requireNonNull(System.getenv("CAUSALQA_NATIVE_KAFKA_PORT")));
        assertTrue(sqlPort>0&&sqlPort<65536&&kafkaPort>0&&kafkaPort<65536);
        adminPassword=Objects.requireNonNull(System.getenv("CAUSALQA_NATIVE_SQL_ADMIN_PASSWORD"));readerPassword=Objects.requireNonNull(System.getenv("CAUSALQA_WORKFLOW_READER_PASSWORD"));assertTrue(readerPassword.matches("[A-Za-z0-9_-]{8,80}"));
        String suffix=UUID.randomUUID().toString().replace("-","").substring(0,10);reader="cq_reader_"+suffix;baseline="cq_base_"+suffix;candidate="cq_candidate_"+suffix;
        try(var connection=admin("postgres");var statement=connection.createStatement()){
            statement.execute("CREATE ROLE "+reader+" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION PASSWORD '"+readerPassword+"'");roleCreated=true;
            for(String database:List.of(baseline,candidate)){statement.execute("CREATE DATABASE "+database);databases.add(database);}
        }
        for(String database:databases)try(var connection=admin(database);var statement=connection.createStatement()){
            statement.execute("CREATE TABLE refunds(order_id TEXT PRIMARY KEY,amount NUMERIC(20,2) NOT NULL,state TEXT NOT NULL)");
            try(var insert=connection.prepareStatement("INSERT INTO refunds VALUES(?,?,?)")){insert.setString(1,"owned-order");insert.setBigDecimal(2,new BigDecimal(database.equals(baseline)?"9007199254740993.01":"9007199254740993.02"));insert.setString(3,"REFUNDED");insert.executeUpdate();}
            statement.execute("GRANT USAGE ON SCHEMA public TO "+reader);statement.execute("GRANT SELECT ON refunds TO "+reader);
            statement.execute("CREATE FUNCTION readonly_probe() RETURNS INTEGER LANGUAGE plpgsql SECURITY DEFINER AS $$ BEGIN INSERT INTO refunds VALUES('probe',1,'INVALID'); RETURN 1; END $$");
        }
        topics.add("causalqa-base-"+suffix);topics.add("causalqa-candidate-"+suffix);topics.add("causalqa-clean-"+suffix);
        try(var client=AdminClient.create(kafkaProperties())){client.createTopics(topics.stream().map(t->new NewTopic(t,1,(short)1)).toList()).all().get(15,TimeUnit.SECONDS);}
        var producerProperties=kafkaProperties();producerProperties.setProperty("key.serializer",StringSerializer.class.getName());producerProperties.setProperty("value.serializer",StringSerializer.class.getName());producerProperties.setProperty("acks","all");
        try(var producer=new KafkaProducer<String,String>(producerProperties)){
            for(int i=0;i<topics.size();i++){Object event=Json.obj("orderId","owned-order","amount",new BigDecimal(i==1?"9007199254740993.02":"9007199254740993.01"));producer.send(new ProducerRecord<>(topics.get(i),"owned-order",Json.canonical(event))).get(15,TimeUnit.SECONDS);}
        }
    }
    private Object source(String protocol,Object operation){return Json.obj("schemaVersion",2,"name","native-owned-workflow","seed",42,"steps",List.of(Json.obj("id","observe","component",protocol.equals("SQL")?"ledger":"event-bus","depends",List.of(),"protocol",protocol,"connection","source","operation",operation)));}
    private Object policy(){return Json.obj("schemaVersion",1,"normalization",Map.of(),"invariants",List.of());}
    private Object sqlEnvironment(String database,String query){return Json.obj("version",database,"connections",Json.obj("source",Json.obj("protocol","SQL","port",sqlPort,"database",database,"user",reader,"passwordEnv","CAUSALQA_WORKFLOW_READER_PASSWORD","queries",Json.obj("approved",query))));}
    private Object kafkaEnvironment(String topic){return Json.obj("version",topic,"connections",Json.obj("source",Json.obj("protocol","KAFKA","port",kafkaPort,"topic",topic,"normalizeOffsets",true,"maxRecords",100)));}
    @Test void nativeSqlProjectionDetectsTheExactDecimalDifference()throws Exception{
        Object workflow=source("SQL",Json.obj("query","approved","parameters",List.of("owned-order")));String query="SELECT amount,state FROM refunds WHERE order_id = ?";
        var bundle=HttpWorkflow.compare(new EvidenceStore(evidenceFor("sql")),workflow,policy(),sqlEnvironment(baseline,query),sqlEnvironment(candidate,query),Duration.ofSeconds(15));
        assertEquals(ComparisonEngine.Status.REGRESSION,bundle.comparison().status());assertTrue(bundle.comparison().complete());assertEquals(0,Json.num(Json.at(bundle.baseline().byId().get("observe:recorded").data(),"/body/rows/0/amount")).compareTo(new BigDecimal("9007199254740993.01")));
    }
    @Test void nativeSqlRunsInsideAReadOnlyTransaction()throws Exception{
        String query="SELECT current_setting('transaction_read_only') AS readonly";Object workflow=source("SQL",Json.obj("query","approved"));
        var bundle=HttpWorkflow.compare(new EvidenceStore(evidenceFor("readonly")),workflow,policy(),sqlEnvironment(baseline,query),sqlEnvironment(candidate,query),Duration.ofSeconds(15));
        assertTrue(bundle.comparison().releaseAllowed());assertEquals("on",Json.at(bundle.baseline().byId().get("observe:recorded").data(),"/body/rows/0/readonly"));
    }
    @Test void readOnlyTransactionRejectsPersistentWritesFromAProjectionFunction()throws Exception{
        var plan=HttpWorkflow.compile(source("SQL",Json.obj("query","approved")));var capture=HttpWorkflow.execute(plan,HttpWorkflow.Environment.compile(sqlEnvironment(baseline,"SELECT readonly_probe() AS value")),Duration.ofSeconds(10));assertEquals(Model.Outcome.INFRA_ERROR,capture.run().outcome());
        try(var connection=admin(baseline);var statement=connection.prepareStatement("SELECT COUNT(*) FROM refunds WHERE order_id='probe'");var result=statement.executeQuery()){assertTrue(result.next());assertEquals(0,result.getInt(1));}
    }
    @Test void nativeKafkaDetectsAChangedBusinessEvent()throws Exception{
        Object workflow=source("KAFKA",Json.obj("key","owned-order","minRecords",1));var bundle=HttpWorkflow.compare(new EvidenceStore(evidenceFor("kafka-regression")),workflow,policy(),kafkaEnvironment(topics.get(0)),kafkaEnvironment(topics.get(1)),Duration.ofSeconds(15));
        assertEquals(ComparisonEngine.Status.REGRESSION,bundle.comparison().status());assertTrue(bundle.comparison().complete());
    }
    @Test void separateTopicsWithTheSameEventDoNotCauseAFalseBlock()throws Exception{
        Object workflow=source("KAFKA",Json.obj("key","owned-order","minRecords",1));var bundle=HttpWorkflow.compare(new EvidenceStore(evidenceFor("kafka-control")),workflow,policy(),kafkaEnvironment(topics.get(0)),kafkaEnvironment(topics.get(2)),Duration.ofSeconds(15));
        assertEquals(ComparisonEngine.Status.PASS,bundle.comparison().status());assertTrue(bundle.comparison().releaseAllowed());
    }
    @AfterAll void removeOnlyTheCreatedLabResources()throws Exception{
        Exception failure=null;
        if(!topics.isEmpty())try(var client=AdminClient.create(kafkaProperties())){client.deleteTopics(topics).all().get(15,TimeUnit.SECONDS);}catch(Exception ex){failure=ex;}
        if(adminPassword!=null)try(var connection=admin("postgres");var statement=connection.createStatement()){
            for(String database:databases)statement.execute("DROP DATABASE "+database);if(roleCreated)statement.execute("DROP ROLE "+reader);
        }catch(SQLException ex){if(failure==null)failure=ex;else failure.addSuppressed(ex);}
        if(failure!=null)throw failure;
    }
}
