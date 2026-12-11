package io.causalqa.verification;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import java.util.stream.Stream;

/** Maven executes the same independently runnable catalogue as the offline verifier. */
public class MavenVerificationTest {
    @TestFactory
    Stream<DynamicTest> verificationCases() {
        String profile=System.getProperty("causalqa.test.profile","unit");
        if(!java.util.Set.of("unit","live","full").contains(profile))throw new IllegalArgumentException("Invalid test profile");
        return Verification.cases().stream()
                .filter(c->profile.equals("full")||(profile.equals("live")==c.live()))
                .map(c->DynamicTest.dynamicTest(c.id(),()->{
                    try{c.check().run();}
                    catch(Exception|AssertionError failure){
                        Object evidence=Verification.takeEvidence();
                        System.err.println("FAILED CASE "+c.id()+" baseline="+io.causalqa.core.Json.at(evidence,"/baseline/detail")+" candidate="+io.causalqa.core.Json.at(evidence,"/candidate/detail"));
                        try{
                            var directory=java.nio.file.Path.of("target","verification-failures");java.nio.file.Files.createDirectories(directory);
                            java.nio.file.Files.writeString(directory.resolve(java.util.UUID.randomUUID()+".json"),io.causalqa.core.Json.canonical(io.causalqa.core.Json.obj("case",c.id(),"failureType",failure.getClass().getName(),"message",failure.getMessage(),"evidence",evidence))+"\n",java.nio.charset.StandardCharsets.UTF_8);
                        }catch(java.io.IOException diagnosticFailure){failure.addSuppressed(diagnosticFailure);}
                        throw failure;
                    }finally{Verification.takeEvidence();}
                }));
    }
}
