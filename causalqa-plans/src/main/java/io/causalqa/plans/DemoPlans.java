package io.causalqa.plans;

import io.causalqa.core.Json;
import io.causalqa.scenario.Scenario;
import io.causalqa.scenario.Compiler;
import io.causalqa.classification.Policy;
import io.causalqa.invariants.InvariantEngine;
import io.causalqa.fixtures.FixtureMode;
import java.util.*;
import static io.causalqa.invariants.InvariantEngine.*;
import static io.causalqa.fixtures.FixtureMode.*;

/** Explicit scenario and oracle catalogue for both owned demonstration domains. */
public final class DemoPlans {
    private DemoPlans(){}
    public record Plan(Scenario scenario,Policy policy){}
    public record Experiment(String id,String fixture,FixtureMode mode,String expectedSignature,String category){public Object json(){return Json.obj("id",id,"fixture",fixture,"mode",mode.name(),"expectedSignature",expectedSignature,"category",category);}}
    private static Map<String,Object> refId(String create){return Json.obj("id",Json.obj("ref",create+".id"));}
    private static Object step(String id,String op,List<String> deps,Map<String,Object> args,boolean required){return Json.obj("id",id,"op",op,"depends",deps,"args",args,"required",required);}
    public static Plan standard(String fixture,long seed){boolean subscription=fixture.equals("subscriptions");List<Object> steps=new ArrayList<>();
        int units=2+(int)(seed%3);int price=101+(int)(seed%71);int adjusted=units+2;
        steps.add(step("create","CREATE",List.of(),Json.obj("units",units,"price",price),true));
        steps.add(step("reserved","SNAPSHOT",List.of("create"),refId("create"),false));
        steps.add(step("initialView","VIEW",List.of("create"),refId("create"),false));
        steps.add(step("adjust","ADJUST",List.of("reserved","initialView"),Json.obj("id",Json.obj("ref","create.id"),"units",adjusted),false));
        steps.add(step("adjusted","SNAPSHOT",List.of("adjust"),refId("create"),false));
        steps.add(step("confirm","CONFIRM",List.of("adjusted"),refId("create"),false));
        steps.add(step("active","SNAPSHOT",List.of("confirm"),refId("create"),false));
        steps.add(step("confirmAgain","CONFIRM",List.of("active"),refId("create"),false));
        steps.add(step("repeatCapture","SNAPSHOT",List.of("confirmAgain"),refId("create"),false));
        String last="repeatCapture";
        if(subscription){steps.add(step("renew","RENEW",List.of(last),Json.obj("id",Json.obj("ref","create.id"),"key","period-two"),false));steps.add(step("renewed","SNAPSHOT",List.of("renew"),refId("create"),false));steps.add(step("renewAgain","RENEW",List.of("renewed"),Json.obj("id",Json.obj("ref","create.id"),"key","period-two"),false));steps.add(step("repeatRenew","SNAPSHOT",List.of("renewAgain"),refId("create"),false));last="repeatRenew";}
        steps.add(step("cancel","CANCEL",List.of(last),refId("create"),false));
        steps.add(step("cancelled","SNAPSHOT",List.of("cancel"),refId("create"),false));
        steps.add(step("cancelAgain","CANCEL",List.of("cancelled"),refId("create"),false));
        steps.add(step("repeatRefund","SNAPSHOT",List.of("cancelAgain"),refId("create"),false));
        steps.add(step("lateConfirm","CONFIRM",List.of("repeatRefund"),refId("create"),false));
        steps.add(step("view","VIEW",List.of("lateConfirm"),refId("create"),false));
        steps.add(step("events","EVENTS",List.of("view"),refId("create"),false));
        // A separate business aggregate exercises cancellation before payment.
        steps.add(step("earlyCreate","CREATE",List.of("events"),Json.obj("units",1,"price",price),false));
        steps.add(step("earlyCancel","CANCEL",List.of("earlyCreate"),refId("earlyCreate"),false));
        steps.add(step("earlySnapshot","SNAPSHOT",List.of("earlyCancel"),refId("earlyCreate"),false));
        steps.add(step("catalog","CATALOG",List.of(),Json.obj(),false));
        var scenario=Compiler.compile(Json.obj("schemaVersion",1,"name",fixture+"-journey","fixture",fixture,"seed",seed,"steps",steps));
        Map<String,Object> norms=new TreeMap<>();for(var s:scenario.steps()){
            if(Set.of(Scenario.Op.CREATE,Scenario.Op.ADJUST,Scenario.Op.CONFIRM,Scenario.Op.RENEW,Scenario.Op.CANCEL,Scenario.Op.VIEW).contains(s.op()))norms.put(s.id()+":http",List.of(Json.obj("path","/body/id","mode","UUID")));
            if(s.op()==Scenario.Op.SNAPSHOT)norms.put(s.id()+":aggregate",List.of(Json.obj("path","/id","mode","UUID")));
        }
        norms.put("catalog:http",List.of(Json.obj("path","/body/items","mode","KEYED","argument","sku"),Json.obj("path","/body/label","mode","ALLOW_VALUE","argument","Catalog","candidate","Plans and products"),Json.obj("path","/body/metadata","mode","ALLOW_ADDED"),Json.obj("path","/body/generatedAt","mode","TIME","argument",60)));
        List<InvariantEngine.Rule> rules=new ArrayList<>();
        add(rules,"create-total",op("eq",ref("create:http","/body/total"),op("mul",ref("create:http","/body/units"),ref("create:http","/body/price"))));
        add(rules,"reserve-quantity",op("eq",ref("reserved:resource","/held"),ref("reserved:aggregate","/units")));
        add(rules,"adjust-total",op("eq",ref("adjusted:aggregate","/total"),op("mul",ref("adjusted:aggregate","/price"),ref("adjusted:aggregate","/units"))));
        add(rules,"adjust-reservation",op("eq",ref("adjusted:resource","/held"),ref("adjusted:aggregate","/units")));
        add(rules,"confirm-state",op("eq",ref("active:aggregate","/state"),lit("ACTIVE")));
        add(rules,"active-resource",op("eq",ref("active:resource","/active"),ref("active:aggregate","/units")));
        add(rules,"captured-total",op("eq",ref("active:ledger","/captured"),ref("active:aggregate","/total")));
        add(rules,"capture-once",op("eq",ref("repeatCapture:ledger","/captureCount"),lit(1)));
        add(rules,"confirm-notification",op("eq",ref("active:notification","/sent"),lit(1)));
        if(subscription){add(rules,"renewed-charge",op("eq",ref("renewed:ledger","/captured"),op("mul",ref("renewed:aggregate","/total"),lit(2))));add(rules,"renewed-active",op("eq",ref("renewed:aggregate","/state"),lit("ACTIVE")));add(rules,"renewed-period",op("eq",ref("renewed:resource","/period"),ref("renewed:aggregate","/period")));add(rules,"renew-once",op("eq",ref("repeatRenew:ledger","/captureCount"),lit(2)));add(rules,"renew-event",op("contains",ref("events:events",""),lit("RENEWED")));}
        add(rules,"cancel-state",op("eq",ref("cancelled:aggregate","/state"),lit("CANCELLED")));
        add(rules,"compensated-money",op("eq",ref("cancelled:ledger","/captured"),ref("cancelled:ledger","/refunded")));
        add(rules,"compensated-stock",op("eq",op("add",ref("cancelled:resource","/held"),ref("cancelled:resource","/active")),lit(0)));
        add(rules,"refund-once",op("eq",ref("repeatRefund:ledger","/refundCount"),lit(1)));
        add(rules,"late-confirm-no-reopen",op("eq",ref("view:http","/body/state"),lit("CANCELLED")));
        add(rules,"no-negative-net",op("ge",op("sub",ref("repeatRefund:ledger","/captured"),ref("repeatRefund:ledger","/refunded")),lit(0)));
        add(rules,"confirm-event",op("contains",ref("events:events",""),lit("CONFIRMED")));
        add(rules,"refund-before-cancel",op("before",ref("events:events",""),lit("REFUNDED"),lit("CANCELLED")));
        add(rules,"unique-notifications",op("eq",ref("cancelled:notification","/sent"),ref("cancelled:notification","/unique")));
        add(rules,"early-state",op("eq",ref("earlySnapshot:aggregate","/state"),lit("CANCELLED")));
        add(rules,"early-release",op("eq",ref("earlySnapshot:resource","/held"),lit(0)));
        add(rules,"early-no-capture",op("eq",ref("earlySnapshot:ledger","/captured"),lit(0)));
        return new Plan(scenario,Policy.compile(scenario,Json.obj("schemaVersion",1,"normalization",norms,"invariants",rules.stream().map(InvariantEngine.Rule::json).toList())));
    }
    /** A separate SubscriptionFlow journey: current-period repricing, paid access and renewal. */
    public static Plan subscriptionLifecycle(long seed){
        List<Object> steps=new ArrayList<>();String ref="create";
        steps.add(step("create","CREATE",List.of(),Json.obj("units",2,"price",100),true));
        steps.add(step("confirm","CONFIRM",List.of("create"),refId(ref),true));
        steps.add(step("initial","SNAPSHOT",List.of("confirm"),refId(ref),true));
        steps.add(step("upgrade","CHANGE_PLAN",List.of("initial"),Json.obj("id",Json.obj("ref","create.id"),"price",150,"key","upgrade-one"),true));
        steps.add(step("upgraded","SNAPSHOT",List.of("upgrade"),refId(ref),true));
        steps.add(step("upgradeAgain","CHANGE_PLAN",List.of("upgraded"),Json.obj("id",Json.obj("ref","create.id"),"price",150,"key","upgrade-one"),true));
        steps.add(step("repeated","SNAPSHOT",List.of("upgradeAgain"),refId(ref),true));
        steps.add(step("downgrade","CHANGE_PLAN",List.of("repeated"),Json.obj("id",Json.obj("ref","create.id"),"price",120,"key","downgrade-one"),true));
        steps.add(step("downgraded","SNAPSHOT",List.of("downgrade"),refId(ref),true));
        steps.add(step("suspend","SUSPEND",List.of("downgraded"),refId(ref),true));
        steps.add(step("suspended","SNAPSHOT",List.of("suspend"),refId(ref),true));
        steps.add(step("restore","RESTORE",List.of("suspended"),refId(ref),true));
        steps.add(step("restored","SNAPSHOT",List.of("restore"),refId(ref),true));
        steps.add(step("renew","RENEW",List.of("restored"),Json.obj("id",Json.obj("ref","create.id"),"key","period-two"),true));
        steps.add(step("renewed","SNAPSHOT",List.of("renew"),refId(ref),true));
        steps.add(step("cancel","CANCEL",List.of("renewed"),refId(ref),true));
        steps.add(step("cancelled","SNAPSHOT",List.of("cancel"),refId(ref),true));
        steps.add(step("events","EVENTS",List.of("cancelled"),refId(ref),true));
        var scenario=Compiler.compile(Json.obj("schemaVersion",1,"name","subscriptionflow-lifecycle","fixture","subscriptions","seed",seed,"steps",steps));
        Map<String,Object> norms=new TreeMap<>();
        for(var s:scenario.steps()){
            if(Set.of(Scenario.Op.CREATE,Scenario.Op.CONFIRM,Scenario.Op.CHANGE_PLAN,Scenario.Op.SUSPEND,Scenario.Op.RESTORE,Scenario.Op.RENEW,Scenario.Op.CANCEL).contains(s.op()))
                norms.put(s.id()+":http",List.of(Json.obj("path","/body/id","mode","UUID")));
            if(s.op()==Scenario.Op.SNAPSHOT)norms.put(s.id()+":aggregate",List.of(Json.obj("path","/id","mode","UUID")));
        }
        List<InvariantEngine.Rule> rules=new ArrayList<>();
        add(rules,"initial-charge",op("eq",ref("initial:ledger","/captured"),lit(200)));
        add(rules,"plan-upgrade-charge",op("eq",ref("upgraded:ledger","/captured"),lit(300)));
        add(rules,"plan-upgrade-price",op("eq",ref("upgraded:aggregate","/price"),lit(150)));
        add(rules,"plan-change-idempotent",op("eq",ref("repeated:ledger","/captureCount"),lit(2)));
        add(rules,"plan-downgrade-credit",op("eq",ref("downgraded:ledger","/refunded"),lit(60)));
        add(rules,"plan-downgrade-total",op("eq",ref("downgraded:aggregate","/total"),lit(240)));
        add(rules,"suspend-state",op("eq",ref("suspended:aggregate","/state"),lit("SUSPENDED")));
        add(rules,"suspend-access",op("eq",ref("suspended:resource","/active"),lit(0)));
        add(rules,"restore-state",op("eq",ref("restored:aggregate","/state"),lit("ACTIVE")));
        add(rules,"restore-entitlement",op("eq",ref("restored:resource","/active"),lit(2)));
        add(rules,"restore-no-new-charge",op("eq",ref("restored:ledger","/captured"),lit(300)));
        add(rules,"renew-current-plan",op("eq",ref("renewed:ledger","/captured"),lit(540)));
        add(rules,"renew-entitlement-period",op("eq",ref("renewed:resource","/period"),lit(2)));
        add(rules,"cancel-state",op("eq",ref("cancelled:aggregate","/state"),lit("CANCELLED")));
        add(rules,"cancel-full-compensation",op("eq",ref("cancelled:ledger","/captured"),ref("cancelled:ledger","/refunded")));
        add(rules,"cancel-access",op("eq",ref("cancelled:resource","/active"),lit(0)));
        add(rules,"restore-after-suspend",op("before",ref("events:events",""),lit("SUSPENDED"),lit("RESTORED")));
        add(rules,"renew-after-restore",op("before",ref("events:events",""),lit("RESTORED"),lit("RENEWED")));
        return new Plan(scenario,Policy.compile(scenario,Json.obj("schemaVersion",1,"normalization",norms,"invariants",rules.stream().map(InvariantEngine.Rule::json).toList())));
    }
    public static Plan choose(String fixture,long seed,String journey){
        if(journey.equals("standard"))return standard(fixture,seed);
        if(journey.equals("lifecycle")&&fixture.equals("subscriptions"))return subscriptionLifecycle(seed);
        throw new IllegalArgumentException("Lifecycle journey requires subscriptions");
    }
    private static void add(List<InvariantEngine.Rule> rules,String id,Object expr){rules.add(new InvariantEngine.Rule(id,expr,List.of()));}
    private static Experiment e(String id,String fixture,FixtureMode mode,String signature,String category){return new Experiment(id,fixture,mode,signature,category);}
    public static List<Experiment> defects(){return List.of(
        e("D01","orders",TOTAL_LOST_UNIT,"invariant|create-total","financial"),e("D02","orders",ADJUST_STALE_TOTAL,"invariant|adjust-total","financial"),e("D03","orders",CAPTURE_SHORT,"invariant|captured-total","financial"),e("D04","orders",REFUND_SHORT,"invariant|compensated-money","financial"),e("D05","orders",REFUND_OVER,"invariant|compensated-money","financial"),e("D06","subscriptions",RENEW_SHORT,"invariant|renewed-charge","financial"),
        e("D07","orders",CONFIRM_STATE,"invariant|confirm-state","state"),e("D08","orders",CANCEL_STATE,"invariant|cancel-state","state"),e("D09","orders",REOPEN_CANCELLED,"invariant|late-confirm-no-reopen","state"),e("D10","orders",CANCEL_CREATED_STATE,"invariant|early-state","state"),e("D11","subscriptions",RENEW_STATE,"invariant|renewed-active","state"),
        e("D12","orders",RESERVE_SHORT,"invariant|reserve-quantity","consistency"),e("D13","orders",ADJUST_RESOURCE,"invariant|adjust-reservation","consistency"),e("D14","orders",ACTIVATE_SHORT,"invariant|active-resource","consistency"),e("D15","orders",SNAPSHOT_STALE,"reserved:aggregate|VALUE|/units","consistency"),e("D16","subscriptions",ENTITLEMENT_PERIOD,"invariant|renewed-period","consistency"),
        e("D17","orders",DUP_CAPTURE,"invariant|capture-once","duplicate-effect"),e("D18","orders",DUP_REFUND,"invariant|refund-once","duplicate-effect"),e("D19","orders",DUP_NOTIFICATION,"invariant|confirm-notification","duplicate-effect"),e("D20","subscriptions",DUP_RENEW,"invariant|renew-once","duplicate-effect"),
        e("D21","orders",RELEASE_LEAK,"invariant|compensated-stock","compensation"),e("D22","orders",CANCEL_NO_REFUND,"invariant|compensated-money","compensation"),e("D23","orders",RELEASE_UNCONFIRMED,"invariant|early-release","compensation"),e("D24","subscriptions",CANCEL_AFTER_RENEW_REFUND,"invariant|compensated-money","compensation"),
        e("D25","orders",MISSING_EVENT,"invariant|confirm-event","event-order"),e("D26","orders",ORDER_EVENT_SWAP,"invariant|refund-before-cancel","event-order"),e("D27","subscriptions",RENEW_EVENT_MISSING,"invariant|renew-event","event-order"),
        e("D28","orders",CONTRACT_MISSING_TOTAL,"view:http|MISSING|/body/total","contract"),e("D29","orders",CONTRACT_TYPE_AMOUNT,"view:http|TYPE|/body/total","contract"),e("D30","orders",CONTRACT_STATE_TYPE,"view:http|TYPE|/body/state","contract")
    );}
    public static List<FixtureMode> benign(){return List.of(CLEAN,CATALOG_REORDER,CATALOG_LABEL,ADD_METADATA,DECIMAL_SCALE,TIMESTAMP_SHIFT);}
}
