package io.causalqa.verification.nativeapi;

import io.causalqa.core.Json;
import io.causalqa.evidence.EvidenceStore;
import io.causalqa.evidence.ResultRegistry;
import io.causalqa.plans.DemoPlans;
import io.causalqa.core.Model;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SQLiteRegistryTest {
    @TempDir Path root;
    @Test void metadataAndExactDecisionArePersistedInRealSqlite()throws Exception{
        var plan=DemoPlans.standard("orders",42);var store=new EvidenceStore(root);var registry=new ResultRegistry(root);assertTrue(registry.available());
        var a=new Model.Run(UUID.randomUUID().toString(),"baseline","orders",plan.scenario().digest(),42,Model.Outcome.BLOCKED,List.of(),List.of(),"Deliberately incomplete input");
        var b=new Model.Run(UUID.randomUUID().toString(),"candidate","orders",plan.scenario().digest(),42,Model.Outcome.BLOCKED,List.of(),List.of(),"Deliberately incomplete input");
        var saved=store.save(plan.scenario(),plan.policy(),a,b);
        try(var connection=DriverManager.getConnection("jdbc:sqlite:"+root.resolve("results.sqlite"));var statement=connection.prepareStatement("SELECT comparison_json,status FROM run_index WHERE id=?")){
            statement.setString(1,saved.id());try(var result=statement.executeQuery()){assertTrue(result.next());assertEquals("BLOCKED",result.getString("status"));assertTrue(Json.equal(saved.comparison().json(),Json.parse(result.getString("comparison_json"))));}
        }
        assertEquals(1,Json.integer(Json.at(new EvidenceStore(root).registrySummary(),"/indexedRuns")));
    }
    @Test void corruptedRegistryCannotSilentlyApproveOrDiscardEvidence()throws Exception{
        Files.writeString(root.resolve("results.sqlite"),"not a SQLite database");assertThrows(java.io.IOException.class,()->new EvidenceStore(root));assertEquals("not a SQLite database",Files.readString(root.resolve("results.sqlite")));
    }
}
