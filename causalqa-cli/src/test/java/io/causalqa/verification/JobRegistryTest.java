package io.causalqa.verification;

import io.causalqa.core.Json;
import io.causalqa.server.JobRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class JobRegistryTest {
    @TempDir Path root;
    private static String id(Object job){return Json.str(Json.at(job,"/id"));}
    private static String status(JobRegistry jobs,String id){return Json.str(Json.at(jobs.get(id),"/status"));}
    private static void terminal(JobRegistry jobs,String id)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(java.util.Set.of("QUEUED","RUNNING","CANCELLING").contains(status(jobs,id))&&System.nanoTime()<end)Thread.sleep(10);
        assertFalse(java.util.Set.of("QUEUED","RUNNING","CANCELLING").contains(status(jobs,id)));
    }
    @Test void savesResultAndReopensAfterRestart()throws Exception{
        String id;
        try(var jobs=new JobRegistry(root)){id=id(jobs.submit(()->Json.obj("value",42),()->{}));terminal(jobs,id);assertEquals("COMPLETED",status(jobs,id));}
        try(var jobs=new JobRegistry(root)){assertEquals("COMPLETED",status(jobs,id));assertEquals(42,Json.integer(Json.at(jobs.get(id),"/result/value")));}
    }
    @Test void interruptionCannotBecomeSuccessfulExecution()throws Exception{
        String id=UUID.randomUUID().toString();
        Files.writeString(root.resolve(id+".json"),Json.canonical(Json.obj("id",id,"created","2026-01-01T00:00:00Z","status","RUNNING","detail","running","result",null)));
        try(var jobs=new JobRegistry(root)){assertEquals("INTERRUPTED",status(jobs,id));}
    }
    @Test void cancellationReleasesExactlyOnce()throws Exception{
        var entered=new CountDownLatch(1);var released=new CountDownLatch(1);var calls=new AtomicInteger();
        try(var jobs=new JobRegistry(root)){
            String id=id(jobs.submit(()->{entered.countDown();new CountDownLatch(1).await();return null;},()->{calls.incrementAndGet();released.countDown();}));
            assertTrue(entered.await(2,TimeUnit.SECONDS));jobs.cancel(id);assertTrue(released.await(2,TimeUnit.SECONDS));terminal(jobs,id);
            assertEquals("CANCELLED",status(jobs,id),Json.canonical(jobs.get(id)));jobs.cancel(id);assertEquals(1,calls.get());
        }
    }
    @Test void overlappingExecutionIsRejected()throws Exception{
        var entered=new CountDownLatch(1);
        try(var jobs=new JobRegistry(root)){
            String id=id(jobs.submit(()->{entered.countDown();new CountDownLatch(1).await();return null;},()->{}));
            assertTrue(entered.await(2,TimeUnit.SECONDS));assertThrows(IllegalStateException.class,()->jobs.submit(()->null,()->{}));jobs.cancel(id);terminal(jobs,id);
        }
    }
    @Test void corruptedRecordRemainsInvalid()throws Exception{
        String id=UUID.randomUUID().toString();Files.writeString(root.resolve(id+".json"),"broken");
        try(var jobs=new JobRegistry(root)){assertEquals("INVALID",status(jobs,id));}
    }
}
