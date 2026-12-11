package io.causalqa.verification;

import io.causalqa.plans.DemoPlans;
import io.causalqa.server.ProjectStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProjectStoreTest {
    @TempDir Path directory;

    @Test void survivesApplicationRestart() throws Exception {
        var plan=DemoPlans.choose("orders",42L,"standard");
        var saved=new ProjectStore(directory).save("Refund review",plan.scenario().source(),plan.policy().source());
        var reopened=new ProjectStore(directory);
        assertEquals(saved,reopened.load((String)saved.get("id")));
        assertEquals(1,reopened.list().size());
    }

    @Test void persistsUserDefinedHttpWorkflow()throws Exception{
        Object workflow=io.causalqa.core.Json.obj("schemaVersion",2,"name","saved-http","seed",42,"steps",java.util.List.of(io.causalqa.core.Json.obj("id","read","component","orders","depends",java.util.List.of(),"method","GET","path","/orders")));
        Object policy=io.causalqa.core.Json.obj("schemaVersion",1,"normalization",java.util.Map.of(),"invariants",java.util.List.of());
        var store=new ProjectStore(directory);var saved=store.save("HTTP application",workflow,policy);
        var reopened=new ProjectStore(directory);assertEquals(saved,reopened.load((String)saved.get("id")));assertEquals("user-http",io.causalqa.core.Json.at(reopened.list().getFirst(),"/fixture"));
    }

    @Test void detectsCorruptedStoredContent() throws Exception {
        var plan=DemoPlans.choose("orders",42L,"standard");
        var store=new ProjectStore(directory);
        var saved=store.save("Review",plan.scenario().source(),plan.policy().source());
        String id=(String)saved.get("id");
        Path file=directory.resolve(id+".json");
        Files.writeString(file,Files.readString(file).replace((String)saved.get("scenarioDigest"),"invalid"));
        assertThrows(java.io.IOException.class,()->store.load(id));
        assertEquals(1,store.list().size());
    }

    @Test void rejectsInvalidProjectWithoutPersistingIt() throws Exception {
        var plan=DemoPlans.choose("orders",42L,"standard");
        var store=new ProjectStore(directory);
        assertThrows(IllegalArgumentException.class,()->store.save(" ",plan.scenario().source(),plan.policy().source()));
        assertTrue(store.list().isEmpty());
    }

    @Test void rejectsIdentifiersOutsideProjectStore() throws Exception {
        var store=new ProjectStore(directory);
        assertThrows(IllegalArgumentException.class,()->store.load("../other"));
    }
}
