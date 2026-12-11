package io.causalqa.core;

import java.util.*;

/** Extracts an explicitly selected OpenAPI 3.1 JSON response contract without using server URLs. */
public final class OpenApiContract {
    private OpenApiContract(){}
    private static final Set<String> METHODS=Set.of("get","post","put","patch","delete","head","options","trace");
    public static Object response(Object source,String operationId,String status){
        var document=Json.map(Json.freeze(source));String version=Json.str(Json.need(document,"openapi"));
        if(!version.matches("3\\.1\\.[0-9]+")||operationId.isBlank()||!status.matches("[1-5][0-9]{2}"))throw new IllegalArgumentException("An OpenAPI 3.1 operation ID and explicit HTTP status are required");
        Map<String,Object> selected=null;
        for(Object path:Json.map(Json.need(document,"paths")).values())for(var entry:Json.map(path).entrySet())if(METHODS.contains(entry.getKey())){
            var operation=Json.map(entry.getValue());if(operationId.equals(operation.get("operationId"))){if(selected!=null)throw new IllegalArgumentException("Ambiguous OpenAPI operation ID");selected=operation;}
        }
        if(selected==null)throw new IllegalArgumentException("Operation is absent from the approved OpenAPI document");
        var responses=Json.map(Json.need(selected,"responses"));Object response=responses.getOrDefault(status,responses.getOrDefault(status.charAt(0)+"XX",responses.get("default")));
        if(response==null)throw new IllegalArgumentException("No declared response for the selected HTTP status");
        var visited=new HashSet<String>();
        while(Json.map(response).containsKey("$ref")){String pointer=Json.str(Json.map(response).get("$ref"));if(!pointer.startsWith("#/")||!visited.add(pointer)||visited.size()>32)throw new IllegalArgumentException("Only finite document-local response references are supported");response=Json.at(document,pointer.substring(1));if(response==Json.MISSING)throw new IllegalArgumentException("OpenAPI response reference is absent");}
        var content=Json.map(Json.need(Json.map(response),"content"));var media=Json.map(Json.need(content,"application/json"));Object schema=Json.need(media,"schema");
        var required=new LinkedHashSet<String>();Object normalized=normalize(schema,required,0);var definitions=new TreeMap<String,Object>();var completed=new HashSet<String>();
        while(!completed.containsAll(required)){
            String name=required.stream().filter(n->!completed.contains(n)).findFirst().orElseThrow();Object raw=Json.at(document,"/components/schemas/"+Json.esc(name));if(raw==Json.MISSING)throw new IllegalArgumentException("OpenAPI component schema is absent: "+name);
            definitions.put("openapi_"+name,normalize(raw,required,0));completed.add(name);if(completed.size()>1000)throw new IllegalArgumentException("OpenAPI contract component budget exceeded");
        }
        var output=new TreeMap<String,Object>();if(normalized instanceof Boolean)output.put("allOf",List.of(normalized));else output.putAll(Json.map(normalized));
        if(!definitions.isEmpty()){if(output.containsKey("$defs"))throw new IllegalArgumentException("Mixed OpenAPI and local definition namespaces are not supported");output.put("$defs",definitions);}
        output.put("$schema","https://json-schema.org/draft/2020-12/schema");output.put("$comment","OpenAPI source SHA-256 "+Json.digest(document)+"; operation "+operationId+"; HTTP "+status);
        JsonContract.compile(output);return Json.freeze(output);
    }
    private static Object normalize(Object value,Set<String> required,int depth){
        if(depth>64)throw new IllegalArgumentException("OpenAPI schema depth budget exceeded");
        if(value instanceof Map<?,?>){var output=new TreeMap<String,Object>();for(var entry:Json.map(value).entrySet()){
            if(entry.getKey().equals("$ref")){
                String reference=Json.str(entry.getValue());if(!reference.startsWith("#/components/schemas/"))throw new IllegalArgumentException("Only document-local component schema references are imported");
                var tokens=Json.pointer(reference.substring(1));String name=tokens.get(2);required.add(name);String suffix=tokens.size()>3?"/"+String.join("/",tokens.subList(3,tokens.size()).stream().map(Json::esc).toList()):"";output.put("$ref","#/$defs/"+Json.esc("openapi_"+name)+suffix);
            }else if(Set.of("properties","$defs").contains(entry.getKey())){var children=new TreeMap<String,Object>();for(var child:Json.map(entry.getValue()).entrySet())children.put(child.getKey(),normalize(child.getValue(),required,depth+1));output.put(entry.getKey(),children);}
            else if(Set.of("items","additionalProperties","not").contains(entry.getKey()))output.put(entry.getKey(),normalize(entry.getValue(),required,depth+1));
            else if(Set.of("allOf","anyOf","oneOf","prefixItems").contains(entry.getKey()))output.put(entry.getKey(),Json.list(entry.getValue()).stream().map(child->normalize(child,required,depth+1)).toList());
            else output.put(entry.getKey(),entry.getValue());
        }return output;}
        if(value instanceof List<?> list)return list.stream().map(v->normalize(v,required,depth+1)).toList();return value;
    }
}
