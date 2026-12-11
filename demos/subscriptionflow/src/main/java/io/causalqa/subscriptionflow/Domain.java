package io.causalqa.subscriptionflow;

import io.causalqa.core.Json;
import java.util.*;

/** Deterministic minor-unit subscription business rules; no real payment provider. */
public final class Domain {
    private Domain(){}
    public enum Plan {
        BASIC(1000),PRO(2500);
        public final long price;
        Plan(long price){this.price=price;}
    }
    public enum Status { NONE,PENDING,ACTIVE,SUSPENDED,FAILED,CANCELLED }
    public enum Action { CREATE,RENEW,CHANGE,RECOVER,CANCEL }
    public enum Variant { CLEAN,PRORATION_SHORT }
    public enum Event {
        BILLING_REQUESTED,BILLING_APPLIED,BILLING_DECLINED,
        ENTITLEMENT_APPLY,ENTITLEMENT_FALLBACK,ENTITLEMENT_APPLIED,ENTITLEMENT_FALLBACK_APPLIED,
        ENTITLEMENT_REJECTED,BILLING_REVERSE,BILLING_REVERSED,
        FINISHED_APPLIED,FINISHED_DECLINED,FINISHED_COMPENSATED
    }
    public record State(Plan plan,Status status,int period){
        public State{Objects.requireNonNull(plan);Objects.requireNonNull(status);if(period<0||period>1200)throw new IllegalArgumentException("Invalid period");}
        public Object json(){return Json.obj("plan",plan.name(),"status",status.name(),"period",period);}
        public static State from(Object raw){var m=Json.map(raw);Json.keys(m,Set.of("plan","status","period"));return new State(Plan.valueOf(Json.str(Json.need(m,"plan"))),Status.valueOf(Json.str(Json.need(m,"status"))),Json.integer(Json.need(m,"period")));}
    }
    public record Request(UUID subscription,UUID operation,Action action,Plan plan,int days,boolean decline,boolean rejectEntitlement){
        public Request{
            Objects.requireNonNull(subscription);Objects.requireNonNull(operation);Objects.requireNonNull(action);Objects.requireNonNull(plan);
            if(days<0||days>30||decline&&rejectEntitlement)throw new IllegalArgumentException("Invalid synthetic operation controls");
        }
        public Object json(){return Json.obj("subscriptionId",subscription.toString(),"operationId",operation.toString(),"action",action.name(),"plan",plan.name(),"remainingDays",days,"decline",decline,"rejectEntitlement",rejectEntitlement);}
        public static Request from(Object raw){
            var m=Json.map(raw);Json.keys(m,Set.of("subscriptionId","operationId","action","plan","remainingDays","decline","rejectEntitlement"));
            return new Request(UUID.fromString(Json.str(Json.need(m,"subscriptionId"))),UUID.fromString(Json.str(Json.need(m,"operationId"))),
                    Action.valueOf(Json.str(Json.need(m,"action"))),Plan.valueOf(Json.str(Json.need(m,"plan"))),Json.integer(Json.need(m,"remainingDays")),
                    Json.bool(Json.need(m,"decline")),Json.bool(Json.need(m,"rejectEntitlement")));
        }
    }
    public record Intent(Request request,State before,State target,long delta){
        public Intent{
            Objects.requireNonNull(request);Objects.requireNonNull(before);Objects.requireNonNull(target);
            if(delta < -2500 || delta>2500)throw new IllegalArgumentException("Invalid fixture delta");
        }
        public State declined(){
            return switch(request.action()){
                case CREATE->new State(request.plan(),Status.FAILED,0);
                case RENEW->new State(before.plan(),Status.SUSPENDED,before.period());
                default->before;
            };
        }
        public State compensated(){return request.action()==Action.CREATE?new State(request.plan(),Status.FAILED,0):before;}
        public Object json(){return Json.obj("request",request.json(),"before",before.json(),"target",target.json(),"delta",delta);}
        public static Intent from(Object raw){
            var m=Json.map(raw);Json.keys(m,Set.of("request","before","target","delta"));
            return new Intent(Request.from(Json.need(m,"request")),State.from(Json.need(m,"before")),State.from(Json.need(m,"target")),Json.longValue(Json.need(m,"delta")));
        }
    }
    public static Intent plan(Request r,State existing,Variant variant){
        State before=existing==null?new State(r.plan(),Status.NONE,0):existing;
        if(before.status()==Status.PENDING)throw new IllegalArgumentException("Operation already pending");
        if(r.action()!=Action.CHANGE&&r.action()!=Action.CREATE&&r.plan()!=before.plan())throw new IllegalArgumentException("Current plan required");
        State after;long amount;
        switch(r.action()){
            case CREATE->{require(existing==null,"Subscription already exists");require(r.days()==30,"Full initial period required");after=new State(r.plan(),Status.ACTIVE,1);amount=r.plan().price;}
            case RENEW->{require(before.status()==Status.ACTIVE&&r.days()==30,"Active full-period renewal required");after=new State(before.plan(),Status.ACTIVE,before.period()+1);amount=before.plan().price;}
            case CHANGE->{require(before.status()==Status.ACTIVE&&r.plan()!=before.plan(),"Different active plan required");after=new State(r.plan(),Status.ACTIVE,before.period());amount=(r.plan().price-before.plan().price)*r.days()/30;
                if(variant==Variant.PRORATION_SHORT&&amount>0)amount--;}
            case RECOVER->{require(before.status()==Status.SUSPENDED&&r.days()==30,"Suspended full-period recovery required");after=new State(before.plan(),Status.ACTIVE,before.period()+1);amount=before.plan().price;}
            case CANCEL->{require(before.status()==Status.ACTIVE||before.status()==Status.SUSPENDED,"Cancellable subscription required");after=new State(before.plan(),Status.CANCELLED,before.period());amount=before.status()==Status.ACTIVE?-before.plan().price*r.days()/30:0;}
            default->throw new IllegalStateException();
        }
        if(r.rejectEntitlement()&&after.status()!=Status.ACTIVE)throw new IllegalArgumentException("Only a grant can be rejected in this fixture");
        return new Intent(r,before,after,amount);
    }
    private static void require(boolean value,String detail){if(!value)throw new IllegalArgumentException(detail);}
    public record Message(Event event,Intent intent){
        public UUID id(){return UUID.nameUUIDFromBytes((intent.request().operation()+":"+event.name()).getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        public String key(){return intent.request().subscription().toString();}
        public Object json(){return Json.obj("eventId",id().toString(),"event",event.name(),"intent",intent.json());}
        public static Message from(String raw,String key){
            var m=Json.map(Json.parse(raw));Json.keys(m,Set.of("eventId","event","intent"));
            var result=new Message(Event.valueOf(Json.str(Json.need(m,"event"))),Intent.from(Json.need(m,"intent")));
            if(!result.id().toString().equals(m.get("eventId"))||!result.key().equals(key))throw new IllegalArgumentException("Event identity mismatch");
            return result;
        }
    }
}
