package io.causalqa.causality;

import io.causalqa.core.Model.*;
import io.causalqa.core.Json;
import java.util.*;

/** Uses only explicit observation parent edges. Correlation/time proximity alone is not causation. */
public final class CausalGraph {
    public record Edge(String from,String to){public Object json(){return Json.obj("from",from,"to",to,"basis","explicit-parent");}}
    public record Result(List<String> order,List<Edge> edges,List<String> frontier,List<String> missing,boolean complete) {
        public Object json(){return Json.obj("order",order,"edges",edges.stream().map(Edge::json).toList(),"frontier",frontier,"missing",missing,"complete",complete);}
    }
    public static Result analyze(List<Observation> observations,Set<String> divergent){
        Map<String,Observation> nodes=new TreeMap<>();for(var o:observations)if(nodes.putIfAbsent(o.id(),o)!=null)throw new IllegalArgumentException("Duplicate graph node");
        Map<String,Integer> degree=new HashMap<>();Map<String,List<String>> children=new HashMap<>();List<Edge> edges=new ArrayList<>();Set<String> missing=new TreeSet<>();
        nodes.forEach((id,o)->{degree.put(id,0);for(String p:o.parents()){if(!nodes.containsKey(p)){missing.add(p);continue;}degree.merge(id,1,Integer::sum);children.computeIfAbsent(p,x->new ArrayList<>()).add(id);edges.add(new Edge(p,id));}});
        for(String id:divergent)if(!nodes.containsKey(id))missing.add(id);
        var q=new PriorityQueue<String>();degree.forEach((k,v)->{if(v==0)q.add(k);});List<String> order=new ArrayList<>(),frontier=new ArrayList<>();Set<String> affected=new HashSet<>();
        while(!q.isEmpty()){String id=q.remove();order.add(id);boolean hasAncestor=nodes.get(id).parents().stream().anyMatch(affected::contains);if(divergent.contains(id)&&!hasAncestor)frontier.add(id);if(hasAncestor||divergent.contains(id))affected.add(id);for(String child:children.getOrDefault(id,List.of()))if(degree.merge(child,-1,Integer::sum)==0)q.add(child);}
        if(order.size()!=nodes.size())missing.add("CYCLIC_GRAPH");boolean complete=missing.isEmpty()&&nodes.values().stream().allMatch(Observation::complete);return new Result(List.copyOf(order),List.copyOf(edges),List.copyOf(frontier),List.copyOf(missing),complete);
    }
}
