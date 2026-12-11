package io.causalqa.core;

import java.io.*;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Strict, bounded JSON values. Exact numbers; null is distinct from an absent path. */
public final class Json {
    public static final Object MISSING = new Object();
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_DEPTH=96, MAX_NODES=2_000_000;
    private Json() {}
    public static Object read(Path file) throws IOException {
        try (InputStream in=Files.newInputStream(file)) {return parse(in.readNBytes(MAX_BYTES+1));}
    }
    public static Object parse(byte[] bytes) {
        if(bytes.length>MAX_BYTES) throw new IllegalArgumentException("JSON byte limit exceeded");
        try {return parse(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString());}
        catch(CharacterCodingException ex){throw new IllegalArgumentException("Invalid UTF-8",ex);}
    }
    public static Object parse(String text) {
        if(text==null || text.length()>MAX_BYTES) throw new IllegalArgumentException("JSON size limit exceeded");
        return new Parser(text).parse();
    }
    public static Map<String,Object> obj(Object... pairs){
        if(pairs.length%2!=0) throw new IllegalArgumentException("Key/value pairs required");
        Map<String,Object> out=new TreeMap<>();
        for(int i=0;i<pairs.length;i+=2){String key=str(pairs[i]);if(out.containsKey(key))throw new IllegalArgumentException("Duplicate key");out.put(key,freeze(pairs[i+1]));}
        return Collections.unmodifiableMap(out);
    }
    public static List<Object> arr(Object... values){return Arrays.stream(values).map(Json::freeze).toList();}
    public static Object freeze(Object v){return freeze(v,0,new int[]{0});}
    private static Object freeze(Object v,int depth,int[] nodes){
        if(depth>MAX_DEPTH || ++nodes[0]>MAX_NODES)throw new IllegalArgumentException("JSON complexity limit");
        if(v==null||v instanceof String||v instanceof Boolean)return v;
        if(v instanceof Number n){BigDecimal d;
            try{d=n instanceof BigDecimal x?x:new BigDecimal(n.toString());}catch(NumberFormatException e){throw new IllegalArgumentException("Non-finite number",e);}
            if(d.precision()>1000||Math.abs((long)d.scale())>1000)throw new IllegalArgumentException("Number exceeds precision/scale bounds");return d;}
        if(v instanceof Map<?,?> m){Map<String,Object> out=new TreeMap<>();for(var e:m.entrySet())out.put(str(e.getKey()),freeze(e.getValue(),depth+1,nodes));return Collections.unmodifiableMap(out);}
        if(v instanceof Collection<?> l){List<Object> out=new ArrayList<>(l.size());for(Object x:l)out.add(freeze(x,depth+1,nodes));if(v instanceof Set<?>)out.sort(Comparator.comparing(x->{StringBuilder b=new StringBuilder();write(x,b);return b.toString();}));return Collections.unmodifiableList(out);}
        throw new IllegalArgumentException("Not a JSON value: "+v.getClass().getSimpleName());
    }
    @SuppressWarnings("unchecked") public static Map<String,Object> map(Object v){if(!(v instanceof Map<?,?> m)||m.keySet().stream().anyMatch(x->!(x instanceof String)))throw new IllegalArgumentException("Expected object");return (Map<String,Object>)m;}
    @SuppressWarnings("unchecked") public static List<Object> list(Object v){if(!(v instanceof List<?> l))throw new IllegalArgumentException("Expected array");return (List<Object>)l;}
    public static String str(Object v){if(!(v instanceof String s))throw new IllegalArgumentException("Expected string");return s;}
    public static BigDecimal num(Object v){if(!(v instanceof Number n))throw new IllegalArgumentException("Expected number");return (BigDecimal)freeze(n);}
    public static int integer(Object v){try{return num(v).intValueExact();}catch(ArithmeticException e){throw new IllegalArgumentException("Expected bounded integer",e);}}
    public static long longValue(Object v){try{return num(v).longValueExact();}catch(ArithmeticException e){throw new IllegalArgumentException("Expected bounded integer",e);}}
    public static boolean bool(Object v){if(!(v instanceof Boolean b))throw new IllegalArgumentException("Expected boolean");return b;}
    public static Object need(Map<String,Object> m,String k){if(!m.containsKey(k))throw new IllegalArgumentException("Missing field: "+k);return m.get(k);}
    public static void keys(Map<String,Object> m, Set<String> allowed){for(String k:m.keySet())if(!allowed.contains(k))throw new IllegalArgumentException("Unknown field: "+k);}
    public static String esc(String s){return s.replace("~","~0").replace("/","~1");}
    public static List<String> pointer(String path){
        if(path.isEmpty())return List.of();if(!path.startsWith("/")||path.length()>2048)throw new IllegalArgumentException("Invalid JSON pointer");
        List<String> result=new ArrayList<>();for(String p:path.substring(1).split("/",-1)){if(p.matches("(?s).*~(?:[^01]|$).*"))throw new IllegalArgumentException("Invalid pointer escape");result.add(p.replace("~1","/").replace("~0","~"));}return List.copyOf(result);
    }
    public static Object at(Object value,String path){for(String token:pointer(path)){
        if(value instanceof Map<?,?> m){value=m.containsKey(token)?m.get(token):MISSING;}
        else if(value instanceof List<?> l){if(!token.matches("0|[1-9][0-9]{0,8}"))return MISSING;int i=Integer.parseInt(token);value=i<l.size()?l.get(i):MISSING;}
        else return MISSING;
    }return value;}
    public static boolean equal(Object a,Object b){
        if(a instanceof Number&&b instanceof Number)return num(a).compareTo(num(b))==0;
        if(a instanceof Map<?,?> am&&b instanceof Map<?,?> bm){return am.keySet().equals(bm.keySet())&&am.keySet().stream().allMatch(k->equal(am.get(k),bm.get(k)));}
        if(a instanceof List<?> al&&b instanceof List<?> bl){if(al.size()!=bl.size())return false;for(int i=0;i<al.size();i++)if(!equal(al.get(i),bl.get(i)))return false;return true;}
        return Objects.equals(a,b);
    }
    public static String canonical(Object v){StringBuilder b=new StringBuilder();write(freeze(v),b);return b.toString();}
    public static String wire(Object v){StringBuilder b=new StringBuilder();write(freeze(v),b,false);return b.toString();}
    private static void write(Object v,StringBuilder b){write(v,b,true);}
    private static void write(Object v,StringBuilder b,boolean canonicalNumbers){
        if(v==null){b.append("null");return;}if(v instanceof Boolean){b.append(v);return;}
        if(v instanceof BigDecimal d){b.append((canonicalNumbers?d.stripTrailingZeros():d).toPlainString());return;}
        if(v instanceof String s){b.append('"');for(int i=0;i<s.length();i++){char c=s.charAt(i);switch(c){case '"'->b.append("\\\"");case '\\'->b.append("\\\\");case '\b'->b.append("\\b");case '\f'->b.append("\\f");case '\n'->b.append("\\n");case '\r'->b.append("\\r");case '\t'->b.append("\\t");default->{if(c<32 || Character.isSurrogate(c))b.append(String.format(Locale.ROOT,"\\u%04x",(int)c));else b.append(c);}}}b.append('"');return;}
        if(v instanceof Map<?,?> m){b.append('{');boolean first=true;for(var e:m.entrySet()){if(!first)b.append(',');first=false;write(e.getKey(),b,canonicalNumbers);b.append(':');write(e.getValue(),b,canonicalNumbers);}b.append('}');return;}
        if(v instanceof List<?> l){b.append('[');boolean first=true;for(Object x:l){if(!first)b.append(',');first=false;write(x,b,canonicalNumbers);}b.append(']');return;}
        throw new IllegalArgumentException("Cannot write JSON");
    }
    public static String sha256(byte[] b){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    public static String digest(Object v){return sha256(canonical(v).getBytes(StandardCharsets.UTF_8));}
    private static final class Parser {
        final String s; int p,nodes;
        Parser(String s){this.s=s;}
        IllegalArgumentException error(String detail){return new IllegalArgumentException(detail+" at offset "+p);}
        void ws(){while(p<s.length()&&" \r\n\t".indexOf(s.charAt(p))>=0)p++;}
        boolean eat(char c){ws();if(p<s.length()&&s.charAt(p)==c){p++;return true;}return false;}
        void require(char c){if(!eat(c))throw error("Expected "+c);}
        Object parse(){Object v=value(0);ws();if(p!=s.length())throw error("Trailing input");return v;}
        Object value(int depth){if(depth>MAX_DEPTH||++nodes>MAX_NODES)throw error("JSON complexity limit");ws();if(p==s.length())throw error("Unexpected EOF");char c=s.charAt(p);
            if(c=='{'){p++;Map<String,Object> m=new TreeMap<>();if(eat('}'))return Collections.unmodifiableMap(m);do{ws();String key=string();require(':');if(m.containsKey(key))throw error("Duplicate key");m.put(key,value(depth+1));}while(eat(','));require('}');return Collections.unmodifiableMap(m);}
            if(c=='['){p++;List<Object> l=new ArrayList<>();if(eat(']'))return Collections.unmodifiableList(l);do{l.add(value(depth+1));}while(eat(','));require(']');return Collections.unmodifiableList(l);}
            if(c=='"')return string();if(s.startsWith("true",p)){p+=4;return true;}if(s.startsWith("false",p)){p+=5;return false;}if(s.startsWith("null",p)){p+=4;return null;}return number();}
        String string(){if(p>=s.length()||s.charAt(p++)!='"')throw error("Expected string");StringBuilder b=new StringBuilder();while(p<s.length()){char c=s.charAt(p++);if(c=='"'){String result=b.toString();for(int i=0;i<result.length();i++){char x=result.charAt(i);if(Character.isHighSurrogate(x)){if(++i>=result.length()||!Character.isLowSurrogate(result.charAt(i)))throw error("Unpaired surrogate");}else if(Character.isLowSurrogate(x))throw error("Unpaired surrogate");}return result;}if(c<32)throw error("Unescaped control character");if(c=='\\'){if(p>=s.length())throw error("Bad escape");char e=s.charAt(p++);c=switch(e){case '"','\\','/'->e;case 'b'->'\b';case 'f'->'\f';case 'n'->'\n';case 'r'->'\r';case 't'->'\t';case 'u'->{if(p+4>s.length())throw error("Short unicode escape");String x=s.substring(p,p+4);if(!x.matches("[0-9a-fA-F]{4}"))throw error("Bad unicode escape");p+=4;yield (char)Integer.parseInt(x,16);}default->throw error("Unknown escape");};}b.append(c);}throw error("Unterminated string");}
        boolean digit(){return p<s.length()&&s.charAt(p)>='0'&&s.charAt(p)<='9';}
        BigDecimal number(){int start=p;if(p<s.length()&&s.charAt(p)=='-')p++;if(!digit())throw error("Expected JSON value");if(s.charAt(p)=='0')p++;else while(digit())p++;if(p<s.length()&&s.charAt(p)=='.'){p++;if(!digit())throw error("Invalid fraction");while(digit())p++;}if(p<s.length()&&(s.charAt(p)=='e'||s.charAt(p)=='E')){p++;if(p<s.length()&&(s.charAt(p)=='+'||s.charAt(p)=='-'))p++;if(!digit())throw error("Invalid exponent");while(digit())p++;}if(p-start>2048)throw error("Number too long");try{return (BigDecimal)freeze(new BigDecimal(s.substring(start,p)));}catch(IllegalArgumentException ex){throw error("Number outside limits");}}
    }
}
