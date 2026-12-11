package io.causalqa.verification.nativeapi;

import io.causalqa.core.Json;
import io.causalqa.fixtures.FixtureMain;
import io.causalqa.fixtures.FixtureMode;
import io.causalqa.fixtures.FixtureProtocol;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FixtureConnectionTest {
    @Test void ownedGatewayServesRepeatedRequestsOnTheSameConnection()throws Exception{
        String token="a".repeat(64);
        try(var fixture=new FixtureMain("orders",FixtureMode.CLEAN,42,token);var socket=new Socket("127.0.0.1",fixture.port())){
            socket.setSoTimeout(5000);var input=new BufferedInputStream(socket.getInputStream());var output=socket.getOutputStream();
            for(int request=0;request<20;request++){
                String headers="POST /catalog HTTP/1.1\r\nHost: 127.0.0.1:"+fixture.port()+"\r\n"+FixtureProtocol.HEADER+": "+token+"\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}";
                output.write(headers.getBytes(StandardCharsets.US_ASCII));output.flush();
                var captured=new ByteArrayOutputStream();int previous=0,current=0;boolean complete=false;
                for(int n=0;n<8192;n++){int next=input.read();assertTrue(next>=0,"Gateway closed a reusable connection after request "+request);captured.write(next);previous=current;current=((current<<8)|next)&0x00ffffff;if(previous==0x000d0a0d&&next==10){complete=true;break;}}
                assertTrue(complete,"HTTP header budget exhausted");String response=captured.toString(StandardCharsets.US_ASCII);assertTrue(response.startsWith("HTTP/1.1 200"));
                int length=-1;for(String line:response.split("\r\n"))if(line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:"))length=Integer.parseInt(line.substring(line.indexOf(':')+1).trim());assertTrue(length>=0&&length<65536);
                byte[] body=input.readNBytes(length);assertEquals(length,body.length);assertEquals(2,Json.list(Json.at(Json.parse(body),"/items")).size());
            }
        }
    }
}
