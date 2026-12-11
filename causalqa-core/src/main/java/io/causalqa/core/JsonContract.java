package io.causalqa.core;

import java.util.*;

/** Bounded JSON Schema core. Unsupported keywords and remote references are rejected before execution. */
public final class JsonContract {
    private static final Set<String> KEYS=Set.of("$schema","$comment","format","$defs","$ref","type","enum","const","properties","required","additionalProperties","items","prefixItems","minItems","maxItems","uniqueItems","minLength","maxLength","minimum","maximum","exclusiveMinimum","exclusiveMaximum","multipleOf","allOf","anyOf","oneOf","not","title","description","default","examples");
    private static final Set<String> TYPES=Set.of("null","boolean","object","array","number","integer","string");
    private final Object root;
    private JsonContract(Object root){this.root=Json.freeze(root);validateSchema(this.root,0,new HashSet<>(),new int[]{0});}
    public static JsonContract compile(Object source){return new JsonContract(source);}
    private Object reference(String pointer){if(!pointer.startsWith("#/"))throw new IllegalArgumentException("Only document-local contract references are supported");Object target=Json.at(root,pointer.substring(1));if(target==Json.MISSING)throw new IllegalArgumentException("Contract reference is absent");return target;}
    private void validateSchema(Object source,int depth,Set<String> active,int[] nodes){
        if(depth>48||++nodes[0]>4096)throw new IllegalArgumentException("Contract structure budget exceeded");if(source instanceof Boolean)return;
        var schema=Json.map(source);Json.keys(schema,KEYS);
        if(schema.containsKey("$schema")&&!Set.of("https://json-schema.org/draft/2020-12/schema").contains(Json.str(schema.get("$schema"))))throw new IllegalArgumentException("Unsupported contract dialect");
        if(schema.containsKey("$ref")){String pointer=Json.str(schema.get("$ref"));if(!active.add(pointer))throw new IllegalArgumentException("Recursive contract references exceed the supported finite schema model");validateSchema(reference(pointer),depth+1,active,nodes);active.remove(pointer);}
        if(schema.containsKey("type")){Object type=schema.get("type");var names=type instanceof String?List.of(Json.str(type)):Json.list(type).stream().map(Json::str).toList();if(names.isEmpty()||new HashSet<>(names).size()!=names.size()||!TYPES.containsAll(names))throw new IllegalArgumentException("Invalid contract type");}
        if(schema.containsKey("enum")&&(Json.list(schema.get("enum")).isEmpty()||Json.list(schema.get("enum")).size()>1000))throw new IllegalArgumentException("Invalid contract enum");
        for(String key:List.of("properties","$defs"))if(schema.containsKey(key))for(Object child:Json.map(schema.get(key)).values())validateSchema(child,depth+1,active,nodes);
        for(String key:List.of("items","additionalProperties","not"))if(schema.containsKey(key))validateSchema(schema.get(key),depth+1,active,nodes);
        for(String key:List.of("prefixItems","allOf","anyOf","oneOf"))if(schema.containsKey(key)){var values=Json.list(schema.get(key));if(!key.equals("prefixItems")&&values.isEmpty())throw new IllegalArgumentException("Empty contract composition");for(Object child:values)validateSchema(child,depth+1,active,nodes);}
        if(schema.containsKey("required")){var values=Json.list(schema.get("required")).stream().map(Json::str).toList();if(values.size()!=new HashSet<>(values).size())throw new IllegalArgumentException("Duplicate required property");}
        for(String key:List.of("minItems","maxItems","minLength","maxLength"))if(schema.containsKey(key)){int n=Json.integer(schema.get(key));if(n<0||n>1000000)throw new IllegalArgumentException("Invalid contract bound");}
        for(String key:List.of("minimum","maximum","exclusiveMinimum","exclusiveMaximum","multipleOf"))if(schema.containsKey(key)){var n=Json.num(schema.get(key));if(key.equals("multipleOf")&&n.signum()<=0)throw new IllegalArgumentException("Invalid numeric divisor");}
        if(schema.containsKey("uniqueItems"))Json.bool(schema.get("uniqueItems"));
        if(schema.containsKey("format")&&!Set.of("uuid","date-time","date","time","uri","email","ipv4","int32","int64","float","double","byte","binary","password").contains(Json.str(schema.get("format"))))throw new IllegalArgumentException("Unsupported contract format");
    }
    public List<Object> check(Object value){var errors=new ArrayList<Object>();int[] work={0};check(root,Json.freeze(value),"",0,errors,work);if(work[0]>2000000)error(errors,"","Contract evaluation work budget exceeded");return List.copyOf(errors);}
    private static void error(List<Object> errors,String path,String message){if(errors.size()<64)errors.add(Json.obj("path",path,"message",message));}
    private static boolean type(String expected,Object value){return switch(expected){case "null"->value==null;case "boolean"->value instanceof Boolean;case "object"->value instanceof Map<?,?>;case "array"->value instanceof List<?>;case "number"->value instanceof Number;case "integer"->value instanceof Number&&Json.num(value).stripTrailingZeros().scale()<=0;case "string"->value instanceof String;default->false;};}
    private static boolean format(String format,Object value){
        try{
            if(value instanceof Number){var n=Json.num(value);return switch(format){case "int32"->{n.intValueExact();yield true;}case "int64"->{n.longValueExact();yield true;}case "float"->Float.isFinite(n.floatValue());case "double"->Double.isFinite(n.doubleValue());default->true;};}
            if(!(value instanceof String text))return true;
            return switch(format){
                case "uuid"->java.util.UUID.fromString(text).toString().equalsIgnoreCase(text);
                case "date-time"->{java.time.OffsetDateTime.parse(text);yield true;}
                case "date"->{java.time.LocalDate.parse(text);yield true;}
                case "time"->{java.time.OffsetTime.parse(text);yield true;}
                case "uri"->java.net.URI.create(text).isAbsolute();
                case "email"->text.length()<=254&&text.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
                case "ipv4"->{String[] parts=text.split("\\.",-1);boolean valid=parts.length==4;for(String part:parts)valid&=part.matches("0|[1-9][0-9]{0,2}")&&Integer.parseInt(part)<=255;yield valid;}
                case "byte"->{java.util.Base64.getDecoder().decode(text);yield true;}
                default->true;
            };
        }catch(IllegalArgumentException|java.time.DateTimeException|ArithmeticException ex){return false;}
    }
    private boolean matches(Object schema,Object value,int depth,int[] work){var errors=new ArrayList<Object>();check(schema,value,"",depth+1,errors,work);return errors.isEmpty();}
    private void check(Object source,Object value,String path,int depth,List<Object> errors,int[] work){
        if(errors.size()>=64)return;work[0]+=value instanceof String text?text.length()+1:1;if(work[0]>2000000){error(errors,path,"Contract evaluation work budget exceeded");return;}if(depth>64){error(errors,path,"Contract evaluation budget exceeded");return;}if(source instanceof Boolean b){if(!b)error(errors,path,"Value is forbidden by the contract");return;}
        var schema=Json.map(source);
        if(schema.containsKey("$ref"))check(reference(Json.str(schema.get("$ref"))),value,path,depth+1,errors,work);
        if(schema.containsKey("type")){Object expected=schema.get("type");boolean valid=expected instanceof String?type(Json.str(expected),value):Json.list(expected).stream().map(Json::str).anyMatch(t->type(t,value));if(!valid)error(errors,path,"Unexpected JSON value type");}
        if(schema.containsKey("const")&&!Json.equal(schema.get("const"),value))error(errors,path,"Value differs from the declared constant");
        if(schema.containsKey("enum")&&Json.list(schema.get("enum")).stream().noneMatch(v->Json.equal(v,value)))error(errors,path,"Value is outside the declared enum");
        if(schema.containsKey("format")&&!format(Json.str(schema.get("format")),value))error(errors,path,"Declared value format violated");
        if(value instanceof Number){var n=Json.num(value);for(String key:List.of("minimum","maximum","exclusiveMinimum","exclusiveMaximum"))if(schema.containsKey(key)){int sign=n.compareTo(Json.num(schema.get(key)));boolean invalid=switch(key){case "minimum"->sign<0;case "maximum"->sign>0;case "exclusiveMinimum"->sign<=0;default->sign>=0;};if(invalid)error(errors,path,"Numeric bound violated: "+key);}if(schema.containsKey("multipleOf")&&n.remainder(Json.num(schema.get("multipleOf"))).signum()!=0)error(errors,path,"Numeric multiple violated");}
        if(value instanceof String text){int length=text.codePointCount(0,text.length());if(schema.containsKey("minLength")&&length<Json.integer(schema.get("minLength")))error(errors,path,"String is shorter than minLength");if(schema.containsKey("maxLength")&&length>Json.integer(schema.get("maxLength")))error(errors,path,"String is longer than maxLength");}
        if(value instanceof Map<?,?>){var object=Json.map(value);var properties=Json.map(schema.getOrDefault("properties",Map.of()));for(Object key:Json.list(schema.getOrDefault("required",List.of())))if(!object.containsKey(Json.str(key)))error(errors,path+"/"+Json.esc(Json.str(key)),"Required property is absent");for(var entry:object.entrySet()){String child=path+"/"+Json.esc(entry.getKey());if(properties.containsKey(entry.getKey()))check(properties.get(entry.getKey()),entry.getValue(),child,depth+1,errors,work);else if(schema.containsKey("additionalProperties"))check(schema.get("additionalProperties"),entry.getValue(),child,depth+1,errors,work);}}
        if(value instanceof List<?> array){if(schema.containsKey("minItems")&&array.size()<Json.integer(schema.get("minItems")))error(errors,path,"Array is shorter than minItems");if(schema.containsKey("maxItems")&&array.size()>Json.integer(schema.get("maxItems")))error(errors,path,"Array is longer than maxItems");if(Json.bool(schema.getOrDefault("uniqueItems",false))&&array.stream().map(Json::canonical).distinct().count()!=array.size())error(errors,path,"Array items are not unique");var prefix=Json.list(schema.getOrDefault("prefixItems",List.of()));for(int i=0;i<array.size();i++){Object itemSchema=i<prefix.size()?prefix.get(i):schema.getOrDefault("items",true);check(itemSchema,array.get(i),path+"/"+i,depth+1,errors,work);}}
        if(schema.containsKey("allOf"))for(Object part:Json.list(schema.get("allOf")))check(part,value,path,depth+1,errors,work);
        for(String key:List.of("anyOf","oneOf"))if(schema.containsKey(key)){long count=Json.list(schema.get(key)).stream().filter(part->matches(part,value,depth,work)).count();if(key.equals("anyOf")?count==0:count!=1)error(errors,path,"Contract composition violated: "+key);}
        if(schema.containsKey("not")&&matches(schema.get("not"),value,depth,work))error(errors,path,"Value matches a forbidden contract");
    }
}
