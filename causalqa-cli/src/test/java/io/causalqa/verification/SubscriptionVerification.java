package io.causalqa.verification;

import io.causalqa.application.CausalQA;
import io.causalqa.core.Json;
import io.causalqa.environment.OwnedLab;
import io.causalqa.fixtures.FixtureMode;
import io.causalqa.plans.DemoPlans;
import io.causalqa.scenario.Scenario;
import java.time.Duration;
import java.util.*;

public final class SubscriptionVerification {
    private SubscriptionVerification(){}
    private static void yes(boolean value,String detail){if(!value)throw new AssertionError(detail);}
    private static void same(Object a,Object b){yes(Json.equal(a,b),"Unexpected business value");}
    private static void add(List<Verification.Case> c,String id,Verification.Check check){
        c.add(new Verification.Case("subscriptionflow/"+id,"integration",true,check));
    }
    public static void addCases(List<Verification.Case> c){
        add(c,"four-independent-service-processes-and-cleanup",()->{
            List<Long> pids;
            try(OwnedLab lab=OwnedLab.start("subscriptions",FixtureMode.CLEAN,42)){
                var m=lab.servicePids();yes(m.keySet().equals(Set.of("subscription","billing","entitlement","notification")),"Missing service role");
                pids=List.copyOf(m.values());yes(pids.stream().distinct().count()==4,"Shared service process");
                yes(pids.stream().allMatch(id->ProcessHandle.of(id).map(ProcessHandle::isAlive).orElse(false)),"Service not alive");
            }
            yes(pids.stream().noneMatch(id->ProcessHandle.of(id).map(ProcessHandle::isAlive).orElse(false)),"Owned service process leaked");
        });
        add(c,"complete-repricing-and-restoration-lifecycle",()->{
            var p=DemoPlans.subscriptionLifecycle(42);
            var pair=new CausalQA().compare(p.scenario(),p.policy(),FixtureMode.CLEAN,CausalQA.EnvironmentMode.SEQUENTIAL,Duration.ofSeconds(90));
            yes(pair.comparison().releaseAllowed(),"Clean lifecycle blocked: "+pair.comparison().notes());
            same(540,Json.at(pair.candidate().byId().get("cancelled:ledger").data(),"/refunded"));
        });
        add(c,"plan-recalculation-defect",()->{
            var p=DemoPlans.subscriptionLifecycle(42);var pair=new CausalQA().compare(p.scenario(),p.policy(),FixtureMode.PLAN_CHANGE_SHORT,CausalQA.EnvironmentMode.SEQUENTIAL,Duration.ofSeconds(90));
            yes(!pair.comparison().releaseAllowed()&&pair.comparison().signatures().contains("invariant|plan-upgrade-charge"),"Recalculation defect missed");
        });
        add(c,"restoration-defect",()->{
            var p=DemoPlans.subscriptionLifecycle(42);var pair=new CausalQA().compare(p.scenario(),p.policy(),FixtureMode.RESTORE_NO_ACCESS,CausalQA.EnvironmentMode.SEQUENTIAL,Duration.ofSeconds(90));
            yes(!pair.comparison().releaseAllowed()&&pair.comparison().signatures().contains("invariant|restore-entitlement"),"Restoration defect missed");
        });
        add(c,"declined-plan-change-preserves-paid-state",()->{
            try(OwnedLab lab=OwnedLab.start("subscriptions",FixtureMode.PLAN_CHANGE_DECLINED,42)){
                var created=lab.invoke(Scenario.Op.CREATE,Json.obj("units",2,"price",100));same(200,created.status());String id=Json.str(Json.map(created.body()).get("id"));
                same(200,lab.invoke(Scenario.Op.CONFIRM,Json.obj("id",id)).status());
                var before=lab.invoke(Scenario.Op.SNAPSHOT,Json.obj("id",id));
                var declined=lab.invoke(Scenario.Op.CHANGE_PLAN,Json.obj("id",id,"price",150,"key","declined-change"));
                same(409,declined.status());var after=lab.invoke(Scenario.Op.SNAPSHOT,Json.obj("id",id));
                same(before.body(),after.body());
            }
        });
        add(c,"changed-idempotency-payload-is-rejected",()->{
            try(OwnedLab lab=OwnedLab.start("subscriptions",FixtureMode.CLEAN,42)){
                var created=lab.invoke(Scenario.Op.CREATE,Json.obj("units",2,"price",100));String id=Json.str(Json.map(created.body()).get("id"));
                same(200,lab.invoke(Scenario.Op.CONFIRM,Json.obj("id",id)).status());
                same(200,lab.invoke(Scenario.Op.CHANGE_PLAN,Json.obj("id",id,"price",150,"key","same-key")).status());
                var before=lab.invoke(Scenario.Op.SNAPSHOT,Json.obj("id",id));
                same(409,lab.invoke(Scenario.Op.CHANGE_PLAN,Json.obj("id",id,"price",170,"key","same-key")).status());
                same(before.body(),lab.invoke(Scenario.Op.SNAPSHOT,Json.obj("id",id)).body());
            }
        });
        add(c,"separate-subscription-environments",()->{
            try(OwnedLab a=OwnedLab.start("subscriptions",FixtureMode.CLEAN,42);OwnedLab b=OwnedLab.start("subscriptions",FixtureMode.CLEAN,42)){
                var ids=new HashSet<>(a.servicePids().values());ids.addAll(b.servicePids().values());yes(ids.size()==8,"Service processes shared across environments");
                var created=a.invoke(Scenario.Op.CREATE,Json.obj("units",2,"price",100));String id=Json.str(Json.map(created.body()).get("id"));
                same(409,b.invoke(Scenario.Op.VIEW,Json.obj("id",id)).status());
            }
        });
    }
}
