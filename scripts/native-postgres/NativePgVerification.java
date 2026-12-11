package io.causalqa.verification;

import io.causalqa.observation.PostgresOrderFlow;
import java.sql.*;
import java.util.*;

public final class NativePgVerification {
    private static void require(boolean value,String name){if(!value)throw new AssertionError(name);}
    private static String json(Object value){
        if(value==null)return "null";
        if(value instanceof Number||value instanceof Boolean)return value.toString();
        if(value instanceof Map<?,?> m){var entries=new ArrayList<String>();m.forEach((k,v)->entries.add(json(k)+":"+json(v)));return "{"+String.join(",",entries)+"}";}
        if(value instanceof Collection<?> c)return "["+String.join(",",c.stream().map(NativePgVerification::json).toList())+"]";
        String s=value.toString();return "\""+s.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\r","\\r")+"\"";
    }
    private static Map<String,Object> snapshot(PostgresOrderFlow.Snapshot s){
        return Map.of("first",s.first(),"second",s.second(),"stableServices",new TreeSet<>(s.stableServices()),"startedAt",s.startedAt().toString(),"finishedAt",s.finishedAt().toString(),"stable",s.stable());
    }
    public static void main(String[] args)throws Exception{
        int port=Integer.parseInt(args[0]);UUID good=UUID.fromString(args[1]),bad=UUID.fromString(args[2]);
        var readers=PostgresOrderFlow.localReaders(port,System.getenv("CAUSALQA_NATIVE_READER_PASSWORD"));
        List<String> checks=new ArrayList<>();
        var a=PostgresOrderFlow.capture(readers,good);var b=PostgresOrderFlow.capture(readers,bad);
        require(a.stable()&&b.stable(),"Two stable snapshots");checks.add("stable-snapshots");
        require(a.first().size()==5&&b.first().size()==5,"All service projections");checks.add("five-services");
        require(a.first().get("order").get("status").equals("CANCELLED"),"Cancelled order");checks.add("order-state");
        require(a.first().get("inventory").get("status").equals("RELEASED"),"Released reservation");checks.add("inventory-state");
        require(a.first().get("delivery").get("status").equals("CANCELLED"),"Cancelled delivery");checks.add("delivery-state");
        require(((Number)a.first().get("payment").get("captured")).longValue()==100,"Captured amount");checks.add("captured-amount");
        require(((Number)a.first().get("payment").get("refunded")).longValue()==100,"Full refund");checks.add("baseline-full-refund");
        require(((Number)b.first().get("payment").get("refunded")).longValue()==99,"Controlled incomplete refund");checks.add("candidate-short-refund");
        require(((Number)a.first().get("notification").get("count")).longValue()==2,"Notification count");checks.add("notification-count");
        require(a.first().get("notification").get("count").equals(a.first().get("notification").get("distinct_count")),"Notification uniqueness");checks.add("notification-uniqueness");
        var missing=PostgresOrderFlow.capture(readers,UUID.randomUUID());
        require(missing.first().get("order").isEmpty()&&missing.first().get("payment").isEmpty(),"Missing aggregate remains absent");checks.add("missing-aggregate");
        String driver="",server="";
        for(var service:PostgresOrderFlow.Service.values()){
            try(var c=readers.open(service);var st=c.createStatement()){
                require(c.getMetaData().getUserName().equals(service.label()+"_reader"),"Service reader identity");
                driver=c.getMetaData().getDriverVersion();server=c.getMetaData().getDatabaseProductVersion();
                String table=switch(service){case ORDER->"orders";case INVENTORY->"reservations";case PAYMENT->"payments";case DELIVERY->"deliveries";case NOTIFICATION->"notifications";};
                try(var rs=st.executeQuery("select has_table_privilege(current_user,'"+table+"','SELECT'),has_table_privilege(current_user,'"+table+"','INSERT'),has_table_privilege(current_user,'"+table+"','UPDATE'),has_table_privilege(current_user,'"+table+"','DELETE')")){
                    require(rs.next()&&rs.getBoolean(1)&&!rs.getBoolean(2)&&!rs.getBoolean(3)&&!rs.getBoolean(4),"Reader privilege restriction");
                }
            }
            checks.add("reader-privileges-"+service.label());
        }
        try{PostgresOrderFlow.localReaders(0,"fixture");throw new AssertionError("Invalid port accepted");}catch(IllegalArgumentException expected){checks.add("invalid-port");}
        try{PostgresOrderFlow.localReaders(port,"");throw new AssertionError("Empty password accepted");}catch(IllegalArgumentException expected){checks.add("empty-password");}
        System.out.println(json(Map.of("status","PASS","checks",checks,"postgresVersion",server,"jdbcVersion",driver,"baseline",snapshot(a),"candidate",snapshot(b),"missing",snapshot(missing))));
    }
}
