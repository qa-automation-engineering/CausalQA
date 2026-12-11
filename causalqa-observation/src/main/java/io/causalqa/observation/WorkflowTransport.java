package io.causalqa.observation;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.ServiceLoader;

/** Approved local native connections are supplied separately from imported workflow documents. */
public interface WorkflowTransport {
    void validate(Map<String,Object> connection,Map<String,Object> operation)throws IOException;
    Object invoke(Map<String,Object> connection,Map<String,Object> operation,Duration budget)throws IOException,InterruptedException;
    static WorkflowTransport load(){
        var providers=ServiceLoader.load(WorkflowTransport.class).stream().toList();
        if(providers.size()!=1)throw new IllegalStateException("Native workflow transports require the full Maven distribution");
        return providers.getFirst().get();
    }
}
