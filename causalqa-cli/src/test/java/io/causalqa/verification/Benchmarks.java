package io.causalqa.verification;

import io.causalqa.core.Json;
import io.causalqa.core.Model.*;
import io.causalqa.diff.SemanticDiff;
import io.causalqa.causality.CausalGraph;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;

/** Measured synthetic algorithm workloads; no assertion of production throughput or peak RSS. */
public final class Benchmarks {
    private static long used(){Runtime r=Runtime.getRuntime();return r.totalMemory()-r.freeMemory();}
    private static Object measure(String name,int size,Supplier<Object> task){
        task.get();task.get();List<Double> samples=new ArrayList<>();List<Long> memory=new ArrayList<>();
        for(int i=0;i<5;i++){long start=System.nanoTime();Object result=task.get();samples.add((System.nanoTime()-start)/1e6);memory.add(used());if(result==null)throw new AssertionError("Missing benchmark result");}
        var sorted=samples.stream().sorted().toList();return Json.obj("algorithm",name,"records",size,"samplesMs",samples,"p50Ms",sorted.get(2),"p95Ms",sorted.get(4),"usedHeapAfterSamplesBytes",memory,"maxHeapBytes",Runtime.getRuntime().maxMemory(),"warmup",2,"repetitions",5);
    }
    public static void main(String[] args)throws Exception {if(args.length!=2)throw new IllegalArgumentException("Expected output and source fingerprint");List<Object> results=new ArrayList<>();
        for(int n:new int[]{1000,10000,100000}){
            List<Object>a=new ArrayList<>(n),b=new ArrayList<>(n);List<Observation> graph=new ArrayList<>(n);
            for(int i=0;i<n;i++){a.add(Json.obj("key",i,"value",i*3L));b.add(Json.obj("key",i,"value",i*3L+(i==n/2?1:0)));graph.add(new Observation("n"+i,"n"+i,"fixture",Kind.TRACE,i==0?List.of():i%5==0?List.of("n"+(i-1),"n"+(i-3)):List.of("n"+(i-1)),Json.obj(),true));}
            Collections.reverse(b);var diff=new SemanticDiff(List.of(new SemanticDiff.Rule("",SemanticDiff.Mode.KEYED,"key",null)));
            results.add(measure("keyed semantic comparison",n,()->{var r=diff.compare(a,b);if(!r.complete()||r.differences().stream().filter(x->!x.allowed()).count()!=1)throw new AssertionError("Unexpected comparison");return r;}));
            results.add(measure("causal frontier",n,()->{var r=CausalGraph.analyze(graph,Set.of("n"+n/2,"n"+(n-1)));if(!r.complete()||!r.frontier().equals(List.of("n"+n/2)))throw new AssertionError("Unexpected frontier");return r;}));
            System.out.println("Measured "+n+" records");
        }
        Files.writeString(Path.of(args[0]),Json.canonical(Json.obj("scope","Synthetic in-process algorithms; heap snapshots are not peak memory; p95 is nearest rank over five samples","sourceFingerprint",args[1],"results",results))+"\n",StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);
    }
}
