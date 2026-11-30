package com.sparrowwallet.sparrow.io.ckcard;

import co.nstant.in.cbor.model.SimpleValue;
import com.sparrowwallet.drongo.Utils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

public class CardTransportTest {
    @AfterEach
    public void tearDown() {
        SimpleValue.TRUE.removeTag();
        SimpleValue.FALSE.removeTag();
    }

    @Test
    public void testBooleansInRequests() throws Exception {
        Map<String, Object> args = Map.of("master", true, "other", false, "list", List.of(true, false));
        byte[] before = CardTransport.serialiseRequest("xpub", args);
        Assertions.assertEquals("a463636d646478707562646c69737482f5f4656f74686572f4666d6173746572f5", Utils.bytesToHex(before));

        SimpleValue.TRUE.setTag(1);
        SimpleValue.FALSE.setTag(1);
        Assertions.assertArrayEquals(before, CardTransport.serialiseRequest("xpub", args));
    }
}
