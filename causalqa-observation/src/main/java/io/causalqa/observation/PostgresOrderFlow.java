package io.causalqa.observation;

import java.sql.*;
import java.time.Instant;
import java.util.*;

/** Fixed, read-only projections of the owned OrderFlow local test databases. */
public final class PostgresOrderFlow {
    private PostgresOrderFlow() {}

    public enum Service {
        ORDER("order", "select status,reservation,payment,delivery,version from orders where id=?", "status", "reservation", "payment", "delivery", "version"),
        INVENTORY("inventory", "select sku,quantity,status from reservations where order_id=?", "sku", "quantity", "status"),
        PAYMENT("payment", "select requested,captured,refunded,status from payments where order_id=?", "requested", "captured", "refunded", "status"),
        DELIVERY("delivery", "select status from deliveries where order_id=?", "status"),
        NOTIFICATION("notification", "select count(*) as count,count(distinct event_id) as distinct_count from notifications where order_id=?", "count", "distinct_count");
        private final String label, query;
        private final List<String> columns;
        Service(String label,String query,String... columns){this.label=label;this.query=query;this.columns=List.of(columns);}
        public String label(){return label;}
    }

    /** Credentials are supplied only by the operator's process, never imported from a capture. */
    @FunctionalInterface public interface Connections { Connection open(Service service) throws SQLException; }
    public static Connections localReaders(int port,String password){
        if(port<1024||port>65535||password==null||password.isBlank())throw new IllegalArgumentException("Local reader configuration is incomplete");
        return service->{var properties=new Properties();properties.setProperty("user",service.label+"_reader");properties.setProperty("password",password);
            properties.setProperty("connectTimeout","3");properties.setProperty("socketTimeout","5");properties.setProperty("readOnly","true");properties.setProperty("ApplicationName","CausalQA-observer");
            return DriverManager.getConnection("jdbc:postgresql://127.0.0.1:"+port+"/"+service.label+"_db",properties);};
    }

    public record Snapshot(Map<String,Map<String,Object>> first,Map<String,Map<String,Object>> second,
                           Instant startedAt,Instant finishedAt,Set<String> stableServices){
        public Snapshot{first=freeze(first);second=freeze(second);stableServices=Set.copyOf(stableServices);Objects.requireNonNull(startedAt);Objects.requireNonNull(finishedAt);}
        private static Map<String,Map<String,Object>> freeze(Map<String,Map<String,Object>> data){var out=new TreeMap<String,Map<String,Object>>();data.forEach((k,v)->out.put(k,Collections.unmodifiableMap(new TreeMap<>(v))));return Collections.unmodifiableMap(out);}
        public boolean stable(){return stableServices.size()==Service.values().length;}
    }

    /** Two separate read-only rounds. Equality establishes an observed stable snapshot,
     * not a cross-database atomic transaction or a guarantee of quiescence. */
    public static Snapshot capture(Connections connections,UUID orderId)throws SQLException {
        Objects.requireNonNull(connections);Objects.requireNonNull(orderId);Instant started=Instant.now();
        Map<String,Map<String,Object>> first=round(connections,orderId),second=round(connections,orderId);Set<String> stable=new TreeSet<>();
        for(Service s:Service.values())if(first.get(s.label).equals(second.get(s.label)))stable.add(s.label);
        return new Snapshot(first,second,started,Instant.now(),stable);
    }
    private static Map<String,Map<String,Object>> round(Connections source,UUID id)throws SQLException {
        Map<String,Map<String,Object>> rows=new TreeMap<>();
        for(Service s:Service.values())rows.put(s.label,read(source,s,id));return rows;
    }
    private static Map<String,Object> read(Connections source,Service service,UUID id)throws SQLException {
        try(Connection c=source.open(service)){
            c.setReadOnly(true);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);c.setAutoCommit(false);
            try{
                try(Statement st=c.createStatement()){
                    st.setQueryTimeout(5);
                    try(ResultSet rs=st.executeQuery("show transaction_read_only")){
                        if(!rs.next()||!"on".equalsIgnoreCase(rs.getString(1)))throw new SQLException("Server did not establish a read-only transaction");
                    }
                }
                try(PreparedStatement p=c.prepareStatement(service.query)){
                    p.setObject(1,id);p.setQueryTimeout(5);p.setMaxRows(2);
                    try(ResultSet rs=p.executeQuery()){
                        ResultSetMetaData md=rs.getMetaData();if(md.getColumnCount()!=service.columns.size())throw new SQLException("Unexpected projection shape");
                        for(int i=1;i<=md.getColumnCount();i++)if(!service.columns.get(i-1).equals(md.getColumnLabel(i)))throw new SQLException("Unexpected projection column");
                        if(!rs.next())return Map.of();
                        Map<String,Object> row=new TreeMap<>();
                        for(int i=1;i<=md.getColumnCount();i++){
                            Object v=rs.getObject(i);if(!(v instanceof String)&&!(v instanceof Number)&&!(v instanceof Boolean))throw new SQLException("Unexpected null or unsupported projection value");
                            row.put(md.getColumnLabel(i),v);
                        }
                        if(rs.next())throw new SQLException("Duplicate business projection");
                        return Collections.unmodifiableMap(row);
                    }
                }
            }finally{c.rollback();}
        }catch(SQLException ex){throw new SQLException("Read-only OrderFlow projection failed: "+service.label,ex.getSQLState(),ex);}
    }
}
