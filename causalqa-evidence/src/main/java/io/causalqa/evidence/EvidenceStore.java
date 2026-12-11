package io.causalqa.evidence;

import io.causalqa.core.*;
import io.causalqa.core.Model.Run;
import io.causalqa.scenario.Scenario;
import io.causalqa.scenario.Compiler;
import io.causalqa.classification.Policy;
import io.causalqa.classification.ComparisonEngine;
import io.causalqa.classification.ComparisonEngine.Comparison;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

/** Immutable run-pair bundles. Checksums protect against accidental changes, not malicious authorship. */
public final class EvidenceStore {
    public record Bundle(String id,Scenario scenario,Policy policy,Run baseline,Run candidate,Comparison comparison,Path directory){}
    private final Path root;private final ResultRegistry registry;
    public EvidenceStore(Path root)throws IOException{this.root=root.toAbsolutePath().normalize();Files.createDirectories(this.root);if(Files.isSymbolicLink(this.root))throw new IOException("Symlink evidence root is not supported");registry=new ResultRegistry(this.root);}
    public Bundle save(Scenario scenario,Policy policy,Run baseline,Run candidate)throws IOException{return save(scenario,policy,baseline,candidate,null);}
    public Bundle save(Scenario scenario,Policy policy,Run baseline,Run candidate,Object captureProvenance)throws IOException{
        Comparison result=new ComparisonEngine().compare(scenario,policy,baseline,candidate);String id=UUID.randomUUID().toString();Path dest=root.resolve(id);Path temp=Files.createTempDirectory(root,".staging-");boolean success=false;
        try{
            Map<String,byte[]> files=new TreeMap<>();files.put("scenario.json",encode(scenario.source()));files.put("policy.json",encode(policy.source()));files.put("baseline.json",encode(baseline.json()));files.put("candidate.json",encode(candidate.json()));files.put("comparison.json",encode(result.json()));files.put("report.html",ReportWriter.html(result).getBytes(StandardCharsets.UTF_8));files.put("findings.csv",ReportWriter.csv(result).getBytes(StandardCharsets.UTF_8));files.put("junit.xml",ReportWriter.junit(result).getBytes(StandardCharsets.UTF_8));
            if(captureProvenance!=null)files.put("capture-provenance.json",encode(captureProvenance));
            Map<String,Object> hashes=new TreeMap<>();for(var e:files.entrySet()){if(e.getValue().length>Json.MAX_BYTES)throw new IOException("Evidence output exceeds size limit");Files.write(temp.resolve(e.getKey()),e.getValue(),StandardOpenOption.CREATE_NEW);hashes.put(e.getKey(),Json.sha256(e.getValue()));}
            Files.write(temp.resolve("manifest.json"),encode(Json.obj("schemaVersion",1,"id",id,"createdAt",Instant.now().toString(),"files",hashes)),StandardOpenOption.CREATE_NEW);
            try{Files.move(temp,dest,StandardCopyOption.ATOMIC_MOVE);}catch(AtomicMoveNotSupportedException e){Files.move(temp,dest);}success=true;var bundle=new Bundle(id,scenario,policy,baseline,candidate,result,dest);registry.record(bundle);return bundle;
        }finally{if(!success)deleteTemp(temp);}
    }
    private static byte[] encode(Object v){return (Json.canonical(v)+"\n").getBytes(StandardCharsets.UTF_8);}
    private static void deleteTemp(Path temp)throws IOException {if(Files.exists(temp)){try(Stream<Path> s=Files.walk(temp)){for(Path p:s.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}}
    public Bundle load(String id)throws IOException {
        if(!id.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))throw new IllegalArgumentException("Invalid bundle identifier");Path dir=root.resolve(id);if(!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS))throw new IOException("Evidence bundle not found");
        Path manifest=dir.resolve("manifest.json");if(!Files.isRegularFile(manifest,LinkOption.NOFOLLOW_LINKS))throw new IOException("Evidence manifest missing");var m=Json.map(Json.read(manifest));Json.keys(m,Set.of("schemaVersion","id","createdAt","files"));if(Json.integer(m.get("schemaVersion"))!=1||!id.equals(m.get("id")))throw new IOException("Evidence manifest identity mismatch");var hashes=Json.map(m.get("files"));
        Set<String> required=Set.of("scenario.json","policy.json","baseline.json","candidate.json","comparison.json","report.html","findings.csv","junit.xml");Set<String> optional=new HashSet<>(required);optional.add("capture-provenance.json");
        if(!hashes.keySet().equals(required)&&!hashes.keySet().equals(optional))throw new IOException("Incomplete evidence manifest");
        Map<String,byte[]> files=new HashMap<>();for(var h:hashes.entrySet()){Path f=dir.resolve(h.getKey());if(!Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS)||Files.size(f)>Json.MAX_BYTES)throw new IOException("Invalid evidence file");byte[] bytes=Files.readAllBytes(f);if(!Json.sha256(bytes).equals(h.getValue()))throw new IOException("Evidence digest mismatch: "+h.getKey());files.put(h.getKey(),bytes);}
        Scenario scenario=Compiler.compile(Json.parse(files.get("scenario.json")));Policy policy=Policy.compile(scenario,Json.parse(files.get("policy.json")));Run a=Run.from(Json.parse(files.get("baseline.json"))),b=Run.from(Json.parse(files.get("candidate.json")));Comparison c=new ComparisonEngine().compare(scenario,policy,a,b);if(!Json.equal(c.json(),Json.parse(files.get("comparison.json"))))throw new IOException("Stored decision does not match recomputed evidence");return new Bundle(id,scenario,policy,a,b,c,dir);
    }
    public Object registrySummary()throws IOException{return registry.summary();}
    public List<Object> history()throws IOException{try(var dirs=Files.list(root)){List<Path> candidates=dirs.filter(p->Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)).filter(p->p.getFileName().toString().matches("[a-f0-9-]{36}")).sorted(Comparator.comparingLong((Path p)->p.toFile().lastModified()).reversed()).limit(100).toList();List<Object> out=new ArrayList<>();List<Bundle> verified=new ArrayList<>();for(Path p:candidates){String id=p.getFileName().toString();try{Bundle b=load(id);verified.add(b);out.add(Json.obj("id",id,"fixture",b.scenario().fixture(),"baseline",b.baseline().version(),"candidate",b.candidate().version(),"status",b.comparison().status().name(),"complete",b.comparison().complete()));}catch(IOException|RuntimeException ex){out.add(Json.obj("id",id,"status","INVALID_EVIDENCE"));}}registry.recordAll(verified);return List.copyOf(out);}}
}
