package io.causalqa.observation;

import io.causalqa.core.Json;
import java.time.Duration;
import java.util.*;

/** Read-only, bounded adapters for an explicitly authorized disposable local OrderFlow lab. */
public interface NativeTransport {
    record Stock(String sku,long available,long reserved,long sold) {
        public Stock {
            Objects.requireNonNull(sku);
            if(!Set.of("SKU-1","SKU-LOW","SKU-EMPTY").contains(sku)||available<0||reserved<0||sold<0)
                throw new IllegalArgumentException("Invalid stock projection");
        }
        public Map<String,Object> json(){return Json.obj("sku",sku,"available",available,"reserved",reserved,"sold",sold);}
    }
    record Events(List<Map<String,Object>> records,Map<String,Object> provenance) {
        public Events {
            records=records.stream().map(x->Json.map(Json.freeze(x))).toList();
            provenance=Json.map(Json.freeze(provenance));
            if(records.isEmpty())throw new IllegalArgumentException("No events observed for the declared aggregate");
        }
        public Map<String,Object> json(){return Json.obj("records",records);}
    }
    Stock stock(int port,String sku,Duration timeout);
    Events events(int port,UUID orderId,UUID correlationId,Duration timeout);

    static NativeTransport load(){
        return ServiceLoader.load(NativeTransport.class).findFirst().orElseThrow(
                ()->new IllegalStateException("Native adapters require the dependency-resolved Maven package"));
    }
    static void bounds(int port,Duration timeout){
        if(port<1024||port>65535||timeout==null||timeout.isZero()||timeout.isNegative()||
                timeout.compareTo(Duration.ofSeconds(60))>0)
            throw new IllegalArgumentException("Expected a local lab port and deadline of at most 60 seconds");
    }
}
