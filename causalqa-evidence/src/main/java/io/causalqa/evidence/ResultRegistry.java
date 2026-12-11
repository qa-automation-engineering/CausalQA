package io.causalqa.evidence;

import io.causalqa.core.Json;
import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** SQLite result catalog. Immutable manifests and recomputed observations remain the gate authority. */
public final class ResultRegistry {
    private final String url;
    private final boolean available;
    public ResultRegistry(Path root)throws IOException{
        boolean driver;
        try{Class.forName("org.sqlite.JDBC");driver=true;}catch(ClassNotFoundException ex){driver=false;}
        available=driver;Path database=root.resolve("results.sqlite");url="jdbc:sqlite:"+database.toAbsolutePath().normalize();
        if(!available)return;
        if(Files.isSymbolicLink(database))throw new IOException("Result registry cannot be a symbolic link");
        try(var connection=open();var statement=connection.createStatement()){
            int version;try(var result=statement.executeQuery("PRAGMA user_version")){if(!result.next())throw new IOException("Result registry version is unavailable");version=result.getInt(1);}if(version>1)throw new IOException("Result registry schema is newer than this application");
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("CREATE TABLE IF NOT EXISTS run_index (id TEXT PRIMARY KEY,fixture TEXT NOT NULL,baseline_version TEXT NOT NULL,candidate_version TEXT NOT NULL,status TEXT NOT NULL,scenario_digest TEXT NOT NULL,policy_digest TEXT NOT NULL,comparison_json TEXT NOT NULL)");
            statement.execute("CREATE INDEX IF NOT EXISTS run_index_status ON run_index(status)");statement.execute("PRAGMA user_version=1");
        }catch(SQLException ex){throw failure(ex);}
    }
    private Connection open()throws SQLException{var connection=DriverManager.getConnection(url);boolean ready=false;try{try(var statement=connection.createStatement()){statement.execute("PRAGMA busy_timeout=5000");}ready=true;return connection;}finally{if(!ready)connection.close();}}
    private static IOException failure(SQLException ex){return new IOException("SQLite result registry unavailable (code "+ex.getErrorCode()+"); immutable evidence files remain available",ex);}
    public boolean available(){return available;}
    public void record(EvidenceStore.Bundle bundle)throws IOException{recordAll(List.of(bundle));}
    public void recordAll(List<EvidenceStore.Bundle> bundles)throws IOException{
        if(!available||bundles.isEmpty())return;
        try(var connection=open()){
            connection.setAutoCommit(false);
            try(var statement=connection.prepareStatement("INSERT INTO run_index(id,fixture,baseline_version,candidate_version,status,scenario_digest,policy_digest,comparison_json) VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET fixture=excluded.fixture,baseline_version=excluded.baseline_version,candidate_version=excluded.candidate_version,status=excluded.status,scenario_digest=excluded.scenario_digest,policy_digest=excluded.policy_digest,comparison_json=excluded.comparison_json")){
                for(var bundle:bundles){statement.setString(1,bundle.id());statement.setString(2,bundle.scenario().fixture());statement.setString(3,bundle.baseline().version());statement.setString(4,bundle.candidate().version());statement.setString(5,bundle.comparison().status().name());statement.setString(6,bundle.scenario().digest());statement.setString(7,bundle.policy().digest());statement.setString(8,Json.canonical(bundle.comparison().json()));statement.addBatch();}
                statement.executeBatch();connection.commit();
            }catch(SQLException ex){connection.rollback();throw ex;}
        }catch(SQLException ex){throw failure(ex);}
    }
    public Map<String,Object> summary()throws IOException{
        if(!available)return Json.obj("engine","offline-file-verifier","indexedRuns",0,"statuses",Map.of());
        try(var connection=open();var statement=connection.prepareStatement("SELECT status,COUNT(*) AS total FROM run_index GROUP BY status ORDER BY status");var result=statement.executeQuery()){
            var statuses=new TreeMap<String,Object>();long total=0;while(result.next()){long count=result.getLong("total");total+=count;statuses.put(result.getString("status"),count);}return Json.obj("engine","SQLite","indexedRuns",total,"statuses",statuses);
        }catch(SQLException ex){throw failure(ex);}
    }
}
