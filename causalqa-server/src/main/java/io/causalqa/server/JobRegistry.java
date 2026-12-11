package io.causalqa.server;

import io.causalqa.core.Json;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bounded asynchronous jobs. Recovery never promotes an interrupted execution to success. */
public final class JobRegistry implements AutoCloseable {
    private final Path root;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Map<String,Job> jobs=new LinkedHashMap<>();
    private static final Set<String> ACTIVE=Set.of("QUEUED","RUNNING","CANCELLING");
    private static final class Job {
        final String id,created;
        String status,detail;
        Object result;
        FutureTask<Void> task;
        boolean started;
        Runnable cleanup;
        final AtomicBoolean released=new AtomicBoolean();
        Job(String id,String created,String status,String detail,Object result){this.id=id;this.created=created;this.status=status;this.detail=detail;this.result=result;}
        synchronized Map<String,Object> json(){return Json.obj("id",id,"created",created,"status",status,"detail",detail,"result",result);}
    }
    public JobRegistry(Path root)throws IOException {
        this.root=root.toAbsolutePath().normalize();Files.createDirectories(this.root);
        if(Files.isSymbolicLink(this.root))throw new IOException("Job directory cannot be a symbolic link");
        try(var stream=Files.list(this.root)){
            for(Path file:stream.filter(p->p.getFileName().toString().matches("[a-f0-9-]{36}\\.json")).sorted().limit(100).toList()){
                String id=file.getFileName().toString().substring(0,36);
                if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>Json.MAX_BYTES)continue;
                try{
                    var data=Json.map(Json.read(file));
                    if(!id.equals(data.get("id")))continue;
                    String status=Json.str(data.get("status"));
                    Job job=new Job(id,Json.str(data.get("created")),ACTIVE.contains(status)?"INTERRUPTED":status,
                            ACTIVE.contains(status)?"Server stopped before execution was completed":Json.str(data.get("detail")),status.equals("COMPLETED")?data.get("result"):null);
                    jobs.put(id,job);persist(job);
                }catch(RuntimeException ex){jobs.put(id,new Job(id,"","INVALID","Stored job record is unreadable",null));}
            }
        }
    }
    private static String identifier(String id){if(!id.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))throw new IllegalArgumentException("Invalid job identifier");return id;}
    private synchronized void persist(Job job)throws IOException {
        Path temporary=Files.createTempFile(root,".job-",".tmp");
        try{
            Files.writeString(temporary,Json.canonical(job.json())+"\n");
            try{Files.move(temporary,root.resolve(job.id+".json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException ex){Files.move(temporary,root.resolve(job.id+".json"),StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(temporary);}
    }
    private static void release(Job job,Runnable cleanup){if(job.released.compareAndSet(false,true))cleanup.run();}
    public synchronized Object submit(Callable<Object> action,Runnable cleanup)throws IOException {
        if(jobs.values().stream().anyMatch(j->ACTIVE.contains(j.json().get("status"))))throw new IllegalStateException("A job is already running");
        if(jobs.size()>=100){var oldest=jobs.keySet().iterator().next();jobs.remove(oldest);Files.deleteIfExists(root.resolve(oldest+".json"));}
        Job job=new Job(UUID.randomUUID().toString(),Instant.now().toString(),"QUEUED","Waiting for execution",null);
        job.cleanup=cleanup;
        job.task=new FutureTask<>(()->{
            synchronized(job){if(job.status.equals("CANCELLED"))return null;job.started=true;job.status="RUNNING";job.detail="Executing independent baseline and candidate";}
            try{
                persist(job);Object result=action.call();
                synchronized(job){job.status=Thread.currentThread().isInterrupted()||job.status.equals("CANCELLING")?"CANCELLED":"COMPLETED";job.result=job.status.equals("COMPLETED")?result:null;job.detail=job.status.equals("COMPLETED")?"Evidence saved; inspect the release decision":"Execution cancelled; no release approval";}
            }catch(Exception ex){synchronized(job){job.status=ex instanceof InterruptedException||Thread.currentThread().isInterrupted()||job.status.equals("CANCELLING")?"CANCELLED":"FAILED";job.detail=job.status.equals("CANCELLED")?"Execution cancelled; no release approval":"Execution or evidence storage failed";}}
            finally{
                boolean interrupted=Thread.interrupted();
                try{persist(job);}catch(IOException ex){synchronized(job){job.status="FAILED";job.detail="Unable to persist final execution status: "+ex.getClass().getSimpleName();}}
                finally{release(job,cleanup);if(interrupted)Thread.currentThread().interrupt();}
            }
            return null;
        });
        persist(job);jobs.put(job.id,job);
        try{worker.execute(job.task);}catch(RejectedExecutionException ex){jobs.remove(job.id);release(job,cleanup);throw ex;}
        return job.json();
    }
    public synchronized Object get(String id){Job job=jobs.get(identifier(id));if(job==null)throw new IllegalArgumentException("Unknown job");return job.json();}
    public synchronized List<Object> list(){return jobs.values().stream().map(j->(Object)j.json()).toList().reversed();}
    public synchronized Object cancel(String id)throws IOException {
        Job job=jobs.get(identifier(id));if(job==null)throw new IllegalArgumentException("Unknown job");
        synchronized(job){if(!ACTIVE.contains(job.status))return job.json();job.status=job.started?"CANCELLING":"CANCELLED";job.detail="Cancellation requested; cleaning up owned processes";job.task.cancel(true);if(!job.started)release(job,job.cleanup);}
        persist(job);return job.json();
    }
    @Override public void close(){worker.shutdownNow();try{worker.awaitTermination(15,TimeUnit.SECONDS);}catch(InterruptedException ex){Thread.currentThread().interrupt();}}
}
