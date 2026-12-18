package com.sparrowwallet.sparrow.io.keycard;

import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.crypto.ECKey;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class KeycardCommandSetTest {
    private static final byte[] HASH = Utils.hexToBytes("0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20");
    private static final byte[] TWEAK = Utils.hexToBytes("2122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f40");

    @Test
    public void testInitOfAVersion4CardCarriesJustThePinAndPuk() throws Exception {
        ECKey caKey = new ECKey();
        MockKeycardV4 card = new MockKeycardV4(caKey, new ECKey());
        KeycardCommandSet cmdSet = new KeycardCommandSet(card, caKey.getPubKey());

        cmdSet.select().checkOK();
        cmdSet.init("123456", "123456789012", "KeycardDefaultPairing").checkOK();

        byte[] inner = card.getInnerReceived().get(0);
        Assertions.assertEquals(0x80, inner[0] & 0xff);
        Assertions.assertEquals(KeycardCommandSet.INS_INIT & 0xff, inner[1] & 0xff);
        Assertions.assertEquals(18, inner[4]);
        Assertions.assertArrayEquals("123456123456789012".getBytes(), Arrays.copyOfRange(inner, 5, inner.length));
    }

    @Test
    public void testSchnorrSignCarriesHashAndTweakBeforePath() throws Exception {
        ECKey caKey = new ECKey();
        MockKeycardV4 card = new MockKeycardV4(caKey, new ECKey());
        KeycardCommandSet cmdSet = new KeycardCommandSet(card, caKey.getPubKey());

        cmdSet.select().checkOK();
        cmdSet.autoOpenSecureChannel();
        cmdSet.signWithPath(HASH, "m/0", KeycardCommandSet.SIGN_P2_BIP340_SCHNORR, false, TWEAK).checkOK();

        byte[] inner = card.getInnerReceived().get(0);
        Assertions.assertEquals(0x80, inner[0] & 0xff);
        Assertions.assertEquals(KeycardCommandSet.INS_SIGN & 0xff, inner[1] & 0xff);
        Assertions.assertEquals(KeycardCommandSet.SIGN_P1_DERIVE, inner[2]);
        Assertions.assertEquals(KeycardCommandSet.SIGN_P2_BIP340_SCHNORR, inner[3]);
        Assertions.assertEquals(HASH.length + TWEAK.length + 4, inner[4]);
        Assertions.assertArrayEquals(HASH, Arrays.copyOfRange(inner, 5, 5 + HASH.length));
        Assertions.assertArrayEquals(TWEAK, Arrays.copyOfRange(inner, 5 + HASH.length, 5 + HASH.length + TWEAK.length));
        Assertions.assertArrayEquals(new byte[]{0, 0, 0, 0}, Arrays.copyOfRange(inner, 5 + HASH.length + TWEAK.length, inner.length));
    }

    @Test
    public void testSchnorrSignWithoutATweaksWithZero() throws Exception {
        ECKey caKey = new ECKey();
        MockKeycardV4 card = new MockKeycardV4(caKey, new ECKey());
        KeycardCommandSet cmdSet = new KeycardCommandSet(card, caKey.getPubKey());

        cmdSet.select().checkOK();
        cmdSet.autoOpenSecureChannel();
        cmdSet.signWithPath(HASH, "m", KeycardCommandSet.SIGN_P2_BIP340_SCHNORR, false, null).checkOK();

        byte[] inner = card.getInnerReceived().get(0);
        Assertions.assertEquals(HASH.length + 32, inner[4]);
        Assertions.assertArrayEquals(new byte[32], Arrays.copyOfRange(inner, 5 + HASH.length, inner.length));
    }

    @Test
    public void testEcdsaSignCarriesHashBeforePath() throws Exception {
        ECKey caKey = new ECKey();
        MockKeycardV4 card = new MockKeycardV4(caKey, new ECKey());
        KeycardCommandSet cmdSet = new KeycardCommandSet(card, caKey.getPubKey());

        cmdSet.select().checkOK();
        cmdSet.autoOpenSecureChannel();
        cmdSet.signWithPath(HASH, "m/0", false).checkOK();

        byte[] inner = card.getInnerReceived().get(0);
        Assertions.assertEquals(KeycardCommandSet.SIGN_P2_ECDSA, inner[3]);
        Assertions.assertEquals(HASH.length + 4, inner[4]);
        Assertions.assertArrayEquals(HASH, Arrays.copyOfRange(inner, 5, 5 + HASH.length));
    }

    @Test
    public void testAVersion3CardUsesTheVersion1SecureChannel() throws Exception {
        ECKey cardKey = new ECKey();
        LegacyCard card = new LegacyCard(selectResponse(cardKey.getPubKey(false)));
        KeycardCommandSet cmdSet = new KeycardCommandSet(card);

        cmdSet.select().checkOK();

        Assertions.assertFalse(cmdSet.getApplicationInfo().isSecureChannelV2());
        Assertions.assertEquals("3.2", cmdSet.getApplicationInfo().getAppVersionString());
        Assertions.assertEquals((byte) -1, cmdSet.getApplicationInfo().getPINRetries());

        cmdSet.signWithPath(HASH, "m", false);

        APDUCommand sign = card.getSent().getLast();
        Assertions.assertEquals(KeycardCommandSet.INS_SIGN & 0xff, sign.getIns());
        Assertions.assertEquals(KeycardCommandSet.SIGN_P2_ECDSA, sign.getP2());
        Assertions.assertArrayEquals(HASH, Arrays.copyOfRange(sign.getData(), 0, HASH.length));
    }
    private static byte[] selectResponse(byte[] secureChannelPubKey) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(ApplicationInfo.TLV_UID);
        body.write(16);
        body.writeBytes(new byte[16]);
        body.write(ApplicationInfo.TLV_PUB_KEY);
        body.write(secureChannelPubKey.length);
        body.writeBytes(secureChannelPubKey);
        body.write(TinyBERTLV.TLV_INT);
        body.write(2);
        body.writeBytes(new byte[]{0x03, 0x02});
        body.write(TinyBERTLV.TLV_INT);
        body.write(1);
        body.write(5);
        body.write(ApplicationInfo.TLV_KEY_UID);
        body.write(0);
        body.write(ApplicationInfo.TLV_CAPABILITIES);
        body.write(1);
        body.write(0x1f);

        ByteArrayOutputStream response = new ByteArrayOutputStream();
        response.write(ApplicationInfo.TLV_APPLICATION_INFO_TEMPLATE);
        TinyBERTLV.writeNum(response, body.size());
        response.writeBytes(body.toByteArray());

        return response.toByteArray();
    }

    /**
     * A card which answers every command in the clear, enough to check the apdu a version 1 secure channel sends when
     * it is not open.
     */
    private static class LegacyCard implements CardChannel {
        private final byte[] selectResponse;
        private final List<APDUCommand> sent = new ArrayList<>();

        LegacyCard(byte[] selectResponse) {
            this.selectResponse = selectResponse;
        }

        List<APDUCommand> getSent() {
            return sent;
        }

        @Override
        public APDUResponse send(APDUCommand cmd) throws IOException {
            sent.add(cmd);

            byte[] data = cmd.getIns() == 0xA4 ? selectResponse : new byte[0];
            byte[] response = Arrays.copyOf(data, data.length + 2);
            response[response.length - 2] = (byte) 0x90;

            return new APDUResponse(response);
        }

        @Override
        public boolean isConnected() {
            return true;
        }
    }
}
