package io.causalqa.core;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

/**
 * JSON and a deliberately finite YAML 1.2-style JSON-data subset for scenario/policy documents.
 * No object construction, tags, anchors, aliases, directives, merges, implicit dates, or block scalars.
 * Block indentation is two spaces; flow values use JSON syntax. Evidence remains strict JSON.
 */
public final class ScenarioDocument {
    private static final int MAX_DEPTH=64, MAX_LINES=100000;
    private ScenarioDocument(){}
    public static Object read(Path path)throws IOException{
        String name=path.getFileName().toString().toLowerCase(Locale.ROOT);
        if(!name.endsWith(".yaml")&&!name.endsWith(".yml"))return Json.read(path);
        byte[] bytes;
        try(InputStream in=Files.newInputStream(path)){bytes=in.readNBytes(Json.MAX_BYTES+1);}
        if(bytes.length>Json.MAX_BYTES)throw new IllegalArgumentException("YAML byte limit exceeded");
        try{return yaml(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString());}
        catch(CharacterCodingException e){throw new IllegalArgumentException("Invalid YAML UTF-8",e);}
    }
    public static Object yaml(String text){
        if(text==null||text.length()>Json.MAX_BYTES)throw new IllegalArgumentException("YAML size limit exceeded");
        if(text.stripLeading().startsWith("{")||text.stripLeading().startsWith("["))return Json.parse(text);
        List<Line> lines=new ArrayList<>();String[] raw=text.split("\\r\\n|\\n|\\r",-1);
        if(raw.length>MAX_LINES)throw new IllegalArgumentException("YAML line budget exceeded");
        for(int i=0;i<raw.length;i++){
            String line=raw[i];if(line.indexOf('\t')>=0)throw error(i+1,"Tabs are not supported");
            int indent=0;while(indent<line.length()&&line.charAt(indent)==' ')indent++;
            String content=withoutComment(line.substring(indent)).stripTrailing();
            if(content.isEmpty())continue;
            if(indent%2!=0||indent>2*MAX_DEPTH)throw error(i+1,"Use two-space block indentation");
            if(content.startsWith("---")||content.startsWith("...")||content.startsWith("%"))throw error(i+1,"Only one implicit YAML document is supported");
            lines.add(new Line(indent,content,i+1));
        }
        if(lines.isEmpty()||lines.getFirst().indent()!=0)throw new IllegalArgumentException("Expected nonempty YAML document at indentation zero");
        Parser p=new Parser(lines);Object value=p.block(0,0);
        if(p.index!=lines.size())throw error(lines.get(p.index).number(),"Unexpected indentation");
        return Json.freeze(value);
    }
    private record Line(int indent,String content,int number){}
    private static IllegalArgumentException error(int line,String reason){return new IllegalArgumentException("YAML line "+line+": "+reason);}
    private static String withoutComment(String s){
        boolean single=false,dbl=false,escape=false;
        for(int i=0;i<s.length();i++){
            char c=s.charAt(i);
            if(dbl){if(escape){escape=false;continue;}if(c=='\\'){escape=true;continue;}if(c=='"')dbl=false;continue;}
            if(single){if(c=='\''&&i+1<s.length()&&s.charAt(i+1)=='\''){i++;continue;}if(c=='\'')single=false;continue;}
            if(c=='"'){dbl=true;continue;}if(c=='\''){single=true;continue;}
            if(c=='#'&&(i==0||Character.isWhitespace(s.charAt(i-1))))return s.substring(0,i);
        }
        return s;
    }
    private static boolean listItem(String s){return s.equals("-")||s.startsWith("- ");}
    /** A mapping delimiter is a colon outside quotes/flow values, followed by space or end. */
    private static int colon(String s){
        boolean single=false,dbl=false,escape=false;int flow=0;
        for(int i=0;i<s.length();i++){
            char c=s.charAt(i);
            if(dbl){if(escape){escape=false;continue;}if(c=='\\'){escape=true;continue;}if(c=='"')dbl=false;continue;}
            if(single){if(c=='\''&&i+1<s.length()&&s.charAt(i+1)=='\''){i++;continue;}if(c=='\'')single=false;continue;}
            if(c=='"')dbl=true;else if(c=='\'')single=true;
            else if(c=='{'||c=='[')flow++;else if(c=='}'||c==']')flow--;
            else if(c==':'&&flow==0&&(i+1==s.length()||s.charAt(i+1)==' '))return i;
        }
        return -1;
    }
    private static Object scalar(String s,int line){
        if(s.isEmpty())throw error(line,"Explicit value required");
        if(s.startsWith("{")||s.startsWith("[")||s.startsWith("\""))return Json.parse(s);
        if(s.startsWith("'")){
            if(s.length()<2||!s.endsWith("'"))throw error(line,"Unterminated single-quoted string");
            StringBuilder b=new StringBuilder();
            for(int i=1;i<s.length()-1;i++){
                char c=s.charAt(i);
                if(c=='\''){if(i+1>=s.length()-1||s.charAt(i+1)!='\'')throw error(line,"Invalid single-quoted string");i++;}
                if(c<32)throw error(line,"Control character in scalar");b.append(c);
            }
            return b.toString();
        }
        if(s.equals("true"))return true;if(s.equals("false"))return false;if(s.equals("null"))return null;
        if(s.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?"))return Json.parse(s);
        if(s.matches("[+-]?[0-9].*")||Set.of("~",".nan",".inf","-.inf","+.inf").contains(s.toLowerCase(Locale.ROOT)))
            throw error(line,"Use JSON numeric and null spelling or quote the string");
        if(s.startsWith("-")||s.startsWith("?")||s.startsWith(":")||s.startsWith("<<")||
           s.chars().anyMatch(c->c<32||"&*!|>@\u0060%{}[]'\"".indexOf(c)>=0)||colon(s)>=0)
            throw error(line,"Unsupported YAML construct; use a quoted scalar or JSON flow value");
        return s;
    }
    private static final class Parser{
        final List<Line> lines;int index;
        Parser(List<Line> lines){this.lines=lines;}
        Object block(int indent,int depth){
            if(depth>MAX_DEPTH||index>=lines.size())throw new IllegalArgumentException("Missing YAML block or depth limit");
            Line line=lines.get(index);
            if(line.indent()!=indent)throw error(line.number(),"Unexpected indentation");
            return listItem(line.content())?sequence(indent,depth):mapping(indent,depth,null);
        }
        List<Object> sequence(int indent,int depth){
            List<Object> result=new ArrayList<>();
            while(index<lines.size()){
                Line line=lines.get(index);if(line.indent()<indent)break;
                if(line.indent()!=indent||!listItem(line.content()))throw error(line.number(),"Mixed or misindented sequence");
                index++;String rest=line.content().substring(1).stripLeading();
                if(rest.isEmpty())result.add(nested(indent+2,depth+1,line.number()));
                else if(colon(rest)>=0)result.add(mapping(indent+2,depth+1,new Line(indent+2,rest,line.number())));
                else{result.add(scalar(rest,line.number()));if(index<lines.size()&&lines.get(index).indent()>indent)throw error(lines.get(index).number(),"Scalar sequence item cannot have children");}
            }
            return result;
        }
        Map<String,Object> mapping(int indent,int depth,Line first){
            if(depth>MAX_DEPTH)throw new IllegalArgumentException("YAML depth limit");
            Map<String,Object> result=new LinkedHashMap<>();
            if(first!=null)entry(result,first,indent,depth);
            while(index<lines.size()){
                Line line=lines.get(index);if(line.indent()<indent)break;
                if(line.indent()!=indent||listItem(line.content()))throw error(line.number(),"Mixed or misindented mapping");
                index++;entry(result,line,indent,depth);
            }
            return result;
        }
        void entry(Map<String,Object> result,Line line,int indent,int depth){
            int c=colon(line.content());if(c<1)throw error(line.number(),"Expected mapping key and colon");
            Object key=scalar(line.content().substring(0,c).stripTrailing(),line.number());
            if(!(key instanceof String k)||k.isEmpty()||k.equals("<<"))throw error(line.number(),"Expected string mapping key");
            if(result.containsKey(k))throw error(line.number(),"Duplicate mapping key");
            String rest=line.content().substring(c+1).stripLeading();
            Object value=rest.isEmpty()?nested(indent+2,depth+1,line.number()):scalar(rest,line.number());
            result.put(k,value);
            if(!rest.isEmpty()&&index<lines.size()&&lines.get(index).indent()>indent)throw error(lines.get(index).number(),"Scalar mapping value cannot have children");
        }
        Object nested(int indent,int depth,int line){
            if(index>=lines.size()||lines.get(index).indent()!=indent)throw error(line,"Expected nested value at next two-space indentation");
            return block(indent,depth);
        }
    }
}
