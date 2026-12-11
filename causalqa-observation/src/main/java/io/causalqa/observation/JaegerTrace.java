package io.causalqa.observation;

import io.causalqa.core.Json;
import java.io.IOException;
import java.time.Duration;
import java.util.*;

/** Reads traces exported by the owned OpenTelemetry-instrumented lab through Jaeger's query API.
 * Trace identity and explicit parent references, not timestamp proximity, establish relationships. */
public final class JaegerTrace {
    private JaegerTrace(){}
    public record Capture(String traceId,String clientParent,String entryService,List<Object> spans,List<Object> edges,
                          List<String> unresolved,boolean complete){
        public Capture{spans=List.copyOf(spans);edges=List.copyOf(edges);unresolved=List.copyOf(unresolved);}
        public Map<String,Object> summary(){return Json.obj("entryService",entryService,"observed",complete);}
        public Map<String,Object> provenance(){return Json.obj("traceId",traceId,"clientParent",clientParent,"entryService",entryService,
                "spans",spans,"explicitReferences",edges,"unresolved",unresolved,"complete",complete,
                "scope","Observed exported spans; no claim that unobserved work did not occur");}
    }
    private static String hex(Object raw,int length){
        String s=Json.str(raw);
        if(!s.matches("[a-f0-9]{"+length+"}")||s.chars().allMatch(c->c=='0'))throw new IllegalArgumentException("Invalid trace or span identifier");
        return s;
    }
    private record Node(String id,String service,List<String> parents){}
    public static Capture parse(Object input,String traceId,String clientParent,String entryService){
        hex(traceId,32);hex(clientParent,16);
        if(!entryService.matches("[A-Za-z0-9_.-]{1,96}"))throw new IllegalArgumentException("Invalid expected service");
        var doc=Json.map(input);var data=Json.list(Json.need(doc,"data"));
        if(data.isEmpty())return new Capture(traceId,clientParent,entryService,List.of(),List.of(),List.of("TRACE_NOT_EXPORTED"),false);
        if(data.size()!=1)throw new IllegalArgumentException("Expected one requested trace");
        var tr=Json.map(data.getFirst());
        if(!traceId.equals(hex(Json.need(tr,"traceID"),32)))throw new IllegalArgumentException("Trace identity mismatch");
        var processes=Json.map(Json.need(tr,"processes"));
        var raw=Json.list(Json.need(tr,"spans"));
        if(raw.size()>1000||processes.size()>100)throw new IllegalArgumentException("Trace observation budget exceeded");
        Map<String,Node> nodes=new TreeMap<>();List<Object> spans=new ArrayList<>(),edges=new ArrayList<>();
        for(var item:raw){
            var s=Json.map(item);String id=hex(Json.need(s,"spanID"),16);
            if(id.equals(clientParent)||!traceId.equals(hex(Json.need(s,"traceID"),32)))throw new IllegalArgumentException("Unexpected span identity");
            String process=Json.str(Json.need(s,"processID"));
            String service=Json.str(Json.need(Json.map(Json.need(processes,process)),"serviceName"));
            if(!service.matches("[A-Za-z0-9_.-]{1,96}"))throw new IllegalArgumentException("Invalid span service identity");
            var references=Json.list(Json.need(s,"references"));
            if(references.size()>32)throw new IllegalArgumentException("Span reference budget exceeded");
            List<String> parents=new ArrayList<>();
            Set<String> unique=new HashSet<>();
            for(var x:references){
                var ref=Json.map(x);String type=Json.str(Json.need(ref,"refType"));
                if(!Set.of("CHILD_OF","FOLLOWS_FROM").contains(type))throw new IllegalArgumentException("Unknown trace reference kind");
                String rt=hex(Json.need(ref,"traceID"),32),parent=hex(Json.need(ref,"spanID"),16);
                if(!unique.add(type+":"+rt+":"+parent))throw new IllegalArgumentException("Duplicate trace reference");
                if(type.equals("CHILD_OF")){
                    if(!traceId.equals(rt)||parent.equals(id))throw new IllegalArgumentException("Invalid parent reference");
                    parents.add(parent);
                }
                edges.add(Json.obj("fromTrace",rt,"from",parent,"to",id,"type",type));
            }
            if(parents.size()>1)throw new IllegalArgumentException("Ambiguous parent reference");
            if(nodes.putIfAbsent(id,new Node(id,service,List.copyOf(parents)))!=null)throw new IllegalArgumentException("Duplicate span");
            // Do not retain URL, headers, tags, baggage, log attributes, or user data.
            spans.add(Json.obj("id",id,"service",service,"parents",parents));
        }
        Map<String,Integer> degree=new HashMap<>();Map<String,List<String>> children=new HashMap<>();
        Set<String> missing=new TreeSet<>(),reachable=new HashSet<>();
        boolean entry=false;
        for(var n:nodes.values()){
            degree.put(n.id(),0);
            if(n.parents().isEmpty())missing.add("unlinked:"+n.id());
            for(String parent:n.parents()){
                if(parent.equals(clientParent)){reachable.add(n.id());if(n.service().equals(entryService))entry=true;}
                else if(!nodes.containsKey(parent))missing.add("missing:"+parent);
                else{degree.merge(n.id(),1,Integer::sum);children.computeIfAbsent(parent,k->new ArrayList<>()).add(n.id());}
            }
        }
        PriorityQueue<String> q=new PriorityQueue<>();degree.forEach((id,n)->{if(n==0)q.add(id);});int visited=0;
        while(!q.isEmpty()){
            String id=q.remove();visited++;
            for(String child:children.getOrDefault(id,List.of())){
                if(reachable.contains(id))reachable.add(child);
                if(degree.merge(child,-1,Integer::sum)==0)q.add(child);
            }
        }
        if(visited!=nodes.size())throw new IllegalArgumentException("Cyclic span parent graph");
        for(String id:nodes.keySet())if(!reachable.contains(id))missing.add("unreachable:"+id);
        if(!entry)missing.add("ENTRY_SPAN_NOT_OBSERVED");
        spans.sort(Comparator.comparing(Json::canonical));edges.sort(Comparator.comparing(Json::canonical));
        return new Capture(traceId,clientParent,entryService,spans,edges,new ArrayList<>(missing),missing.isEmpty()&&!nodes.isEmpty());
    }
    public static Capture await(int port,String traceId,String parent,String service,Duration timeout)throws IOException,InterruptedException{
        hex(traceId,32);hex(parent,16);
        if(timeout==null||timeout.isZero()||timeout.isNegative()||timeout.compareTo(Duration.ofSeconds(60))>0)
            throw new IllegalArgumentException("Invalid trace deadline");
        long deadline=System.nanoTime()+timeout.toNanos();
        Capture last=null;
        do{
            long remaining=deadline-System.nanoTime();if(remaining<=0)break;
            var reply=LocalLabHttp.request(port,"/api/traces/"+traceId,"GET",null,Map.of(),Duration.ofNanos(Math.min(remaining,Duration.ofSeconds(5).toNanos())));
            if(reply.status()==200){last=parse(reply.data(),traceId,parent,service);if(last.complete())return last;}
            else if(reply.status()!=404)throw new IOException("Trace query returned HTTP "+reply.status());
            if(System.nanoTime()<deadline)Thread.sleep(250);
        }while(System.nanoTime()<deadline);
        throw new IOException("Required exported trace is incomplete"+(last==null?"":": "+last.unresolved().size()+" unresolved relationships"));
    }
}
