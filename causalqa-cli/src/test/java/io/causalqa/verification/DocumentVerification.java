package io.causalqa.verification;

import io.causalqa.cli.Main;
import io.causalqa.core.Json;
import io.causalqa.core.ScenarioDocument;
import io.causalqa.core.Model.*;
import io.causalqa.classification.Policy;
import io.causalqa.evidence.EvidenceStore;
import io.causalqa.scenario.Compiler;
import java.io.*;
import java.nio.file.*;
import java.util.*;

final class DocumentVerification {
    private DocumentVerification(){}
    private static void require(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    private static void reject(Verification.Check body)throws Exception{
        try{body.run();}catch(IllegalArgumentException ex){return;}
        throw new AssertionError("Invalid input accepted");
    }
    private static void add(List<Verification.Case> c,String id,Verification.Check test){
        c.add(new Verification.Case("document/"+id,"scenario-compiler",false,test));
    }
    private static final String SCENARIO="""
        schemaVersion: 1
        name: yaml-order
        fixture: orders
        seed: 42
        steps:
          - id: create
            op: CREATE
            depends: []
            args:
              units: 1
              price: 5000
            required: true
        """;
    private static final String POLICY="""
        schemaVersion: 1
        normalization: {}
        invariants: []
        """;
    static void addCases(List<Verification.Case> c){
        add(c,"compile-yaml-scenario-and-policy",()->{var s=Compiler.compile(ScenarioDocument.yaml(SCENARIO));require(s.steps().size()==1,"Wrong step count");Policy.compile(s,ScenarioDocument.yaml(POLICY));});
        add(c,"yaml-json-equivalence",()->require(Json.equal(ScenarioDocument.yaml("a:\n  - 1\n  - 2\nb: true\n"),Json.parse("{\"a\":[1,2],\"b\":true}")),"Different document semantics"));
        add(c,"exact-minor-unit-and-decimal",()->require(Json.equal(ScenarioDocument.yaml("v: 9007199254740993.00000000001\n"),Json.parse("{\"v\":9007199254740993.00000000001}")),"Loss of decimal precision"));
        add(c,"quoted-comment",()->require(Json.equal(ScenarioDocument.yaml("a: \"#value\" # comment\nb: 'it''s #fine'\n"),Json.parse("{\"a\":\"#value\",\"b\":\"it's #fine\"}")),"Quoted string corrupted"));
        add(c,"explicit-null",()->require(Json.map(ScenarioDocument.yaml("a: null\n")).containsKey("a")&&Json.at(ScenarioDocument.yaml("a: null\n"),"/a")==null,"Null lost"));
        add(c,"nested-flow-json",()->require(Json.equal(ScenarioDocument.yaml("a: {\"x\":[1,true]}\n"),Json.parse("{\"a\":{\"x\":[1,true]}}")),"Flow value changed"));
        add(c,"sequence-inline-mapping",()->require(Json.equal(ScenarioDocument.yaml("a:\n  - x: 1\n    y:\n      - true\n  - x: 2\n"),Json.parse("{\"a\":[{\"x\":1,\"y\":[true]},{\"x\":2}]}")),"Mapping in sequence changed"));
        add(c,"quoted-observation-key",()->require(Json.map(ScenarioDocument.yaml("\"create:http\": []\n")).containsKey("create:http"),"Observation key lost"));
        Map<String,String> invalid=Map.ofEntries(
            Map.entry("duplicate","a: 1\na: 2\n"),Map.entry("tab","a:\n\tb: 1\n"),
            Map.entry("alias","a: *thing\n"),Map.entry("anchor","a: &thing 1\n"),
            Map.entry("tag","a: !!java/object\n"),Map.entry("merge","<<: {}\n"),
            Map.entry("multidoc","a: 1\n---\nb: 2\n"),Map.entry("missing","a:\n"),
            Map.entry("indent","a:\n   b: 1\n"),Map.entry("scalar-child","a: 1\n  b: 2\n"),
            Map.entry("ambiguous-number","a: 01\n"),Map.entry("nonfinite","a: .inf\n"),
            Map.entry("block-scalar","a: |\n  text\n"),Map.entry("mixed","a:\n  - 1\n  b: 2\n"),
            Map.entry("duplicate-flow","a: {\"x\":1,\"x\":2}\n"),Map.entry("numeric-key","1: value\n"));
        for(var e:new TreeMap<>(invalid).entrySet())add(c,"reject-"+e.getKey(),()->reject(()->ScenarioDocument.yaml(e.getValue())));
        add(c,"cli-yaml-validate",()->withTemp(dir->{Path s=dir.resolve("scenario.yaml"),p=dir.resolve("policy.yml");Files.writeString(s,SCENARIO);Files.writeString(p,POLICY);require(cli("validate","--scenario",s.toString(),"--policy",p.toString())==0,"YAML CLI validation failed");}));
        add(c,"cli-yaml-invalid",()->withTemp(dir->{Path s=dir.resolve("scenario.yaml"),p=dir.resolve("policy.yml");Files.writeString(s,SCENARIO+"fixture: orders\n");Files.writeString(p,POLICY);require(cli("validate","--scenario",s.toString(),"--policy",p.toString())==3,"Duplicate key not blocked");}));
        c.add(new Verification.Case("stability-cli/independent-clean","classification",false,()->withTemp(dir->{var store=new EvidenceStore(dir);var a=bundle(store,1,1);var b=bundle(store,1,1);require(cli("stability","--ids",a.id()+","+b.id(),"--store",dir.toString())==0,"Clean repeated runs blocked");})));
        c.add(new Verification.Case("stability-cli/consistent-regression","classification",false,()->withTemp(dir->{var store=new EvidenceStore(dir);var a=bundle(store,1,2);var b=bundle(store,1,3);require(cli("stability","--ids",a.id()+","+b.id(),"--store",dir.toString())==2,"Reproduced regression not blocked");})));
        c.add(new Verification.Case("stability-cli/mixed-outcomes","classification",false,()->withTemp(dir->{var store=new EvidenceStore(dir);var a=bundle(store,1,1);var b=bundle(store,1,2);require(cli("stability","--ids",a.id()+","+b.id(),"--store",dir.toString())==3,"Flaky results permitted");})));
        c.add(new Verification.Case("stability-cli/reused-run","classification",false,()->withTemp(dir->{var store=new EvidenceStore(dir);var a=bundle(store,1,1);require(cli("stability","--ids",a.id()+","+a.id(),"--store",dir.toString())==3,"Reused evidence permitted");})));
        c.add(new Verification.Case("stability-cli/missing-evidence","classification",false,()->withTemp(dir->{var store=new EvidenceStore(dir);var a=bundle(store,1,1);require(cli("stability","--ids",a.id()+","+UUID.randomUUID(),"--store",dir.toString())==4,"Missing evidence permitted");})));
    }
    @FunctionalInterface interface Work{void run(Path dir)throws Exception;}
    private static void withTemp(Work work)throws Exception{Path dir=Files.createTempDirectory("causalqa-doc-verification-");try{work.run(dir);}finally{try(var files=Files.walk(dir)){for(Path p:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}}
    private static int cli(String...args){try(var out=new PrintStream(OutputStream.nullOutputStream());var err=new PrintStream(OutputStream.nullOutputStream())){return Main.execute(args,out,err);}}
    private static EvidenceStore.Bundle bundle(EvidenceStore store,int before,int after)throws IOException{
        var s=Compiler.compile(Json.obj("schemaVersion",1,"name","stability-check","fixture","recorded","seed",42,"steps",List.of(Json.obj("id","value","op","OBSERVE","depends",List.of(),"args",Json.obj("source","SQL","component","payment"),"required",true))));
        var p=Policy.compile(s,Json.obj("schemaVersion",1,"normalization",Map.of(),"invariants",List.of()));
        var a=new Run(UUID.randomUUID().toString(),"baseline","recorded",s.digest(),s.seed(),Outcome.COMPLETE,List.of(new Observation("value:recorded","value","payment",Kind.SQL,List.of(),Json.obj("amount",before),true)),List.of("value"),"Independent baseline");
        var b=new Run(UUID.randomUUID().toString(),"candidate","recorded",s.digest(),s.seed(),Outcome.COMPLETE,List.of(new Observation("value:recorded","value","payment",Kind.SQL,List.of(),Json.obj("amount",after),true)),List.of("value"),"Independent candidate");
        return store.save(s,p,a,b);
    }
}
