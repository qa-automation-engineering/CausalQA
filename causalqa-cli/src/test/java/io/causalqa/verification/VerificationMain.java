package io.causalqa.verification;

import io.causalqa.core.Json;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Actual executable results, with no automatic retries or skipped failure counting. */
public final class VerificationMain {
    private record Result(String id,String category,boolean live,long millis,String error,String evidence,String evidenceSha) {
        boolean passed(){return error==null;}
        Object json(){return Json.obj("id",id,"category",category,"live",live,"milliseconds",millis,"status",passed()?"PASS":"FAIL","failure",error,"evidence",evidence,"evidenceSha256",evidenceSha);}
    }
    public static void main(String[] args)throws Exception {
        if(args.length!=3||!Set.of("unit","live","full").contains(args[0]))throw new IllegalArgumentException("Expected profile, output-directory, source-fingerprint");
        Path out=Path.of(args[1]).toAbsolutePath();Files.createDirectory(out);Files.createDirectory(out.resolve("evidence"));String profile=args[0],fingerprint=args[2];if(!fingerprint.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Expected source fingerprint");
        Instant started=Instant.now();long begin=System.nanoTime();List<Verification.Case> all=Verification.cases().stream().filter(c->profile.equals("full")||(profile.equals("live")==c.live())).toList();List<Result> results=new ArrayList<>();
        for(var c:all)if(!c.live())results.add(run(c,out));
        try(ExecutorService pool=Executors.newFixedThreadPool(3)){List<Future<Result>> futures=new ArrayList<>();for(var c:all)if(c.live())futures.add(pool.submit(()->run(c,out)));for(var f:futures)results.add(f.get());}
        results.sort(Comparator.comparing(Result::id));long passed=results.stream().filter(Result::passed).count();Map<String,Object> summary=Json.obj("profile",profile,"sourceFingerprint",fingerprint,"startedAt",started.toString(),"finishedAt",Instant.now().toString(),"durationMillis",(System.nanoTime()-begin)/1000000,"executed",results.size(),"passed",passed,"failed",results.size()-passed,"skipped",0,"results",results.stream().map(Result::json).toList());
        Files.writeString(out.resolve("results.json"),Json.canonical(summary)+"\n",StandardCharsets.UTF_8);
        StringBuilder xml=new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<testsuite name=\"CausalQA\" tests=\"").append(results.size()).append("\" failures=\"").append(results.size()-passed).append("\" errors=\"0\" skipped=\"0\">\n");
        for(Result r:results){xml.append("<testcase classname=\"").append(escape(r.category())).append("\" name=\"").append(escape(r.id())).append("\" time=\"").append(r.millis()/1000.0).append("\">");if(!r.passed())xml.append("<failure message=\"").append(escape(r.error())).append("\"/>");xml.append("</testcase>\n");}xml.append("</testsuite>\n");Files.writeString(out.resolve("junit.xml"),xml,StandardCharsets.UTF_8);
        System.out.printf("RESULT %s: %d executed, %d passed, %d failed, 0 skipped%n",profile,results.size(),passed,results.size()-passed);if(passed!=results.size())System.exit(1);
    }
    private static Result run(Verification.Case c,Path out){long start=System.nanoTime();String failure=null,rel=null,sha=null;Verification.takeEvidence();try{c.check().run();}catch(Throwable e){failure=e.getClass().getSimpleName()+": "+String.valueOf(e.getMessage());if(failure.length()>1800)failure=failure.substring(0,1800);}Object evidence=Verification.takeEvidence();if(evidence!=null){try{rel="evidence/"+Json.sha256(c.id().getBytes(StandardCharsets.UTF_8)).substring(0,20)+".json";byte[] data=(Json.canonical(evidence)+"\n").getBytes(StandardCharsets.UTF_8);Files.write(out.resolve(rel),data,StandardOpenOption.CREATE_NEW);sha=Json.sha256(data);}catch(Exception e){failure="Evidence write failed: "+e.getClass().getSimpleName();}}
        System.out.println((failure==null?"PASS ":"FAIL ")+c.id()+(failure==null?"":" — "+failure));return new Result(c.id(),c.category(),c.live(),(System.nanoTime()-start)/1000000,failure,rel,sha);
    }
    private static String escape(String text){return text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;").replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", "?");}
}
