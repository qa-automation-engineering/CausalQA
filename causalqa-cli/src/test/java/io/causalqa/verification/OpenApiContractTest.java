package io.causalqa.verification;

import io.causalqa.core.Json;
import io.causalqa.core.JsonContract;
import io.causalqa.core.OpenApiContract;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpenApiContractTest {
    private static Object document(Object schema){return Json.obj("openapi","3.1.0","servers",List.of(Json.obj("url","https://unused.example.invalid")),"paths",Json.obj("/orders",Json.obj("get",Json.obj("operationId","readOrder","responses",Json.obj("200",Json.obj("content",Json.obj("application/json",Json.obj("schema",schema))))))));}
    @Test void importsOnlyTheSelectedResponseAndNeverAServerDestination(){
        Object result=OpenApiContract.response(document(Json.obj("type","object","required",List.of("amount"),"properties",Json.obj("amount",Json.obj("type","integer","format","int64")))),"readOrder","200");
        assertTrue(JsonContract.compile(result).check(Json.obj("amount",9007199254740993L)).isEmpty());assertFalse(Json.canonical(result).contains("unused.example.invalid"));assertFalse(JsonContract.compile(result).check(Json.obj("amount","wrong")).isEmpty());
    }
    @Test void resolvesOnlyReachableComponentSchemas(){
        var source=new java.util.TreeMap<>(Json.map(document(Json.obj("$ref","#/components/schemas/Money"))));source.put("components",Json.obj("schemas",Json.obj("Money",Json.obj("type","number","minimum",0),"Unused",Json.obj("unsupportedKeyword",true))));
        var contract=JsonContract.compile(OpenApiContract.response(source,"readOrder","200"));assertTrue(contract.check(42).isEmpty());assertFalse(contract.check(-1).isEmpty());
    }
    @Test void refusesRemoteSchemaReferences(){assertThrows(IllegalArgumentException.class,()->OpenApiContract.response(document(Json.obj("$ref","https://unused.example.invalid/schema")),"readOrder","200"));}
    @Test void missingOperationAndUnsupportedRulesAreNotSilentlyAccepted(){
        assertThrows(IllegalArgumentException.class,()->OpenApiContract.response(document(Json.obj("type","string")),"missing","200"));assertThrows(IllegalArgumentException.class,()->OpenApiContract.response(document(Json.obj("pattern",".*")),"readOrder","200"));
    }
    @Test void referenceShapedLiteralDataIsNotTreatedAsASchemaReference(){
        Object literal=Json.obj("$ref","ordinary business data");var contract=JsonContract.compile(OpenApiContract.response(document(Json.obj("const",literal)),"readOrder","200"));assertTrue(contract.check(literal).isEmpty());
    }
    @Test void supportedFormatsRejectActualInvalidValues(){
        var integer=JsonContract.compile(Json.obj("type","integer","format","int32"));assertFalse(integer.check(2147483648L).isEmpty());
        var identifier=JsonContract.compile(Json.obj("type","string","format","uuid"));assertFalse(identifier.check("not-a-uuid").isEmpty());assertTrue(identifier.check("123e4567-e89b-12d3-a456-426614174000").isEmpty());
        var timestamp=JsonContract.compile(Json.obj("type","string","format","date-time"));assertFalse(timestamp.check("tomorrow").isEmpty());assertTrue(timestamp.check("2026-12-11T12:00:00Z").isEmpty());
    }
}
