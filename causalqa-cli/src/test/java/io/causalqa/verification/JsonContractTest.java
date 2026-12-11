package io.causalqa.verification;

import io.causalqa.core.Json;
import io.causalqa.core.JsonContract;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JsonContractTest {
    @Test void monetaryStateContractRejectsInvalidBusinessShape(){
        Object schema=Json.obj("type","object","required",List.of("amount","state"),"properties",Json.obj("amount",Json.obj("type","number","minimum",0,"multipleOf",new BigDecimal("0.01")),"state",Json.obj("enum",List.of("PAID","REFUNDED"))),"additionalProperties",false);
        var contract=JsonContract.compile(schema);
        assertTrue(contract.check(Json.obj("amount",new BigDecimal("12.50"),"state","PAID")).isEmpty());
        assertFalse(contract.check(Json.obj("amount",new BigDecimal("-0.01"),"state","UNKNOWN")).isEmpty());
        assertFalse(contract.check(Json.obj("amount",new BigDecimal("12.501"),"state","PAID")).isEmpty());
        assertFalse(contract.check(Json.obj("state","PAID")).isEmpty());
    }
    @Test void documentLocalReferencesAreResolved(){
        var contract=JsonContract.compile(Json.obj("$defs",Json.obj("money",Json.obj("type","number","minimum",0)),"$ref","#/$defs/money"));
        assertTrue(contract.check(42).isEmpty());assertFalse(contract.check(-1).isEmpty());
    }
    @Test void remoteReferencesAndUnknownValidationRulesAreRejected(){
        assertThrows(IllegalArgumentException.class,()->JsonContract.compile(Json.obj("$ref","https://example.com/schema")));
        assertThrows(IllegalArgumentException.class,()->JsonContract.compile(Json.obj("pattern",".*")));
    }
    @Test void recursiveReferencesAreRejectedBeforeExecution(){
        assertThrows(IllegalArgumentException.class,()->JsonContract.compile(Json.obj("$defs",Json.obj("self",Json.obj("$ref","#/$defs/self")),"$ref","#/$defs/self")));
    }
    @Test void decimalEquivalentArrayItemsAreNotUnique(){
        var contract=JsonContract.compile(Json.obj("type","array","uniqueItems",true));
        assertFalse(contract.check(List.of(1,new BigDecimal("1.0"))).isEmpty());assertTrue(contract.check(List.of(1,2)).isEmpty());
    }
    @Test void oneOfRequiresExactlyOneMatchingBranch(){
        var contract=JsonContract.compile(Json.obj("oneOf",List.of(Json.obj("type","integer"),Json.obj("minimum",0))));
        assertFalse(contract.check(1).isEmpty());assertTrue(contract.check(-1).isEmpty());
    }
    @Test void nullableFieldsAndUnicodeLengthArePreserved(){
        var contract=JsonContract.compile(Json.obj("type",List.of("string","null"),"maxLength",1));
        assertTrue(contract.check(null).isEmpty());assertTrue(contract.check("\uD83D\uDE00").isEmpty());assertFalse(contract.check("ab").isEmpty());
    }
}
