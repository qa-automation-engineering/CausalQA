package io.causalqa.server;

import io.causalqa.classification.Policy;
import io.causalqa.core.Json;
import io.causalqa.scenario.Compiler;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** A local library of immutable, validated scenario/policy snapshots. */
public final class ProjectStore {
    private final Path root;
    public ProjectStore(Path root)throws IOException{
        this.root=root.toAbsolutePath().normalize();Files.createDirectories(this.root);
        if(Files.isSymbolicLink(this.root))throw new IOException("Project directory cannot be a symbolic link");
    }
    private static io.causalqa.scenario.Scenario compile(Object source){
        return Json.equal(Json.at(source,"/schemaVersion"),2)?io.causalqa.application.HttpWorkflow.compile(source).scenario():Compiler.compile(source);
    }
    private static String label(Object value){
        String name=Json.str(value).strip();
        if(name.isEmpty()||name.length()>80||name.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Project name must contain 1 to 80 printable characters");
        return name;
    }
    private static String identifier(String id){
        if(!id.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))throw new IllegalArgumentException("Invalid project identifier");
        return id;
    }
    public Map<String,Object> save(Object name,Object scenario,Object policy)throws IOException{
        String title=label(name);
        var s=compile(scenario);var p=Policy.compile(s,policy);String id=UUID.randomUUID().toString();
        var data=Json.obj("schemaVersion",1,"id",id,"name",title,"scenario",Json.freeze(scenario),"policy",p.source(),
                "scenarioDigest",s.digest(),"policyDigest",p.digest());
        Path tmp=Files.createTempFile(root,".project-",".tmp");
        try{
            byte[] bytes=(Json.canonical(data)+"\n").getBytes(StandardCharsets.UTF_8);
            if(bytes.length>Json.MAX_BYTES)throw new IOException("Project exceeds storage budget");
            Files.write(tmp,bytes);
            try{Files.move(tmp,root.resolve(id+".json"),StandardCopyOption.ATOMIC_MOVE);}
            catch(AtomicMoveNotSupportedException ex){Files.move(tmp,root.resolve(id+".json"));}
        }finally{Files.deleteIfExists(tmp);}
        return load(id);
    }
    public Map<String,Object> load(String id)throws IOException{
        Path file=root.resolve(identifier(id)+".json");
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>Json.MAX_BYTES)throw new IOException("Project unavailable");
        var data=Json.map(Json.read(file));
        Json.keys(data,Set.of("schemaVersion","id","name","scenario","policy","scenarioDigest","policyDigest"));
        if(Json.integer(Json.need(data,"schemaVersion"))!=1||!id.equals(data.get("id")))throw new IOException("Project identity mismatch");
        label(Json.need(data,"name"));var s=compile(Json.need(data,"scenario"));var p=Policy.compile(s,Json.need(data,"policy"));
        if(!s.digest().equals(data.get("scenarioDigest"))||!p.digest().equals(data.get("policyDigest")))throw new IOException("Project content does not match stored digests");
        return data;
    }
    public List<Object> list()throws IOException{
        try(var stream=Files.list(root)){
            List<Path> entries=stream.filter(x->x.getFileName().toString().matches("[a-f0-9-]{36}\\.json")).sorted().limit(100).toList();
            List<Object> results=new ArrayList<>();
            for(Path file:entries){
                String id=file.getFileName().toString().substring(0,36);
                try{var data=load(id);results.add(Json.obj("id",id,"name",data.get("name"),"fixture",Json.equal(Json.at(data,"/scenario/schemaVersion"),2)?"user-http":Json.at(data,"/scenario/fixture"),"valid",true));}
                catch(IOException|RuntimeException ex){results.add(Json.obj("id",id,"name","Unreadable project","valid",false));}
            }
            return List.copyOf(results);
        }
    }
}
