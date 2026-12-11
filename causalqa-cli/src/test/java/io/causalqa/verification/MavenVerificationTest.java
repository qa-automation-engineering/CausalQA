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
                .map(c->DynamicTest.dynamicTest(c.id(),c.check()::run));
    }
}
