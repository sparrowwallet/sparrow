package com.sparrowwallet.sparrow.io.keycard;

import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.crypto.ECKey;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import java.io.IOException;
import java.util.Arrays;

public class SecureChannelV2Test {
    private static final byte[] CERT = Utils.hexToBytes("0365c18485fe7018e11cb992011426803aa8e843c63aab9657aed7d3ee4b85a62a11188ada267db3312a84e1be27c01c736a89da7a1fe4f7e90ce297e74f00008e2bfdb06058374abfc1c026386d16ead7bbc19bc0645d2e7acf7b953169bbc1ac01");
    private static final byte[] CA_PUB = Utils.hexToBytes("02fc929321aa94fea085b166994aa66590116252cf0235a03accaa2c8ab4595de5");

    private static final byte[] CCM_KEY = Utils.hexToBytes("0f0e0d0c0b0a09080706050403020100");
    private static final byte[] CCM_NONCE = Utils.hexToBytes("000102030405060708090a0b0c");
    private static final byte[] CCM_PLAINTEXT = Utils.hexToBytes("80f2000000");
    private static final byte[] CCM_CIPHERTEXT = Utils.hexToBytes("3824d7c7d05be2d7d82f6f0331");

    private static final byte[] HKDF_SALT = Utils.hexToBytes("7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f");
    private static final byte[] HKDF_SHARED_SECRET = Utils.hexToBytes("0101010101010101010101010101010101010101010101010101010101010101");
    private static final byte[] HKDF_OKM = Utils.hexToBytes("a6ea753649738f7abf235506344608515f6c74d78c82a8fa63b6d2eba626675e");

    private ECKey caKey;
    private MockKeycardV4 card;
    private KeycardCommandSet cmdSet;

    @BeforeEach
    public void setUp() {
        caKey = new ECKey();
        card = new MockKeycardV4(caKey, new ECKey());
        cmdSet = new KeycardCommandSet(card, caKey.getPubKey());
    }

    @Test
    public void testEncryptsAndAuthenticatesLikeTheCard() throws Exception {
        byte[] ciphertext = SecureChannelV2.ccm(Cipher.ENCRYPT_MODE, CCM_KEY, CCM_NONCE, CCM_PLAINTEXT);
        Assertions.assertArrayEquals(CCM_CIPHERTEXT, ciphertext);
        Assertions.assertArrayEquals(CCM_PLAINTEXT, SecureChannelV2.ccm(Cipher.DECRYPT_MODE, CCM_KEY, CCM_NONCE, ciphertext));
    }

    @Test
    public void testDerivesSessionKeysLikeTheCard() throws Exception {
        Assertions.assertArrayEquals(HKDF_OKM, SecureChannelV2.hkdf(HKDF_SALT, HKDF_SHARED_SECRET, SecureChannelV2.PROTOCOL_LABEL));
    }

    @Test
    public void testReadsACardCertificate() throws Exception {
        Certificate cert = Certificate.fromTLV(CERT);
        Assertions.assertArrayEquals(CA_PUB, cert.getCaPub());
        Assertions.assertArrayEquals(Arrays.copyOfRange(CERT, 0, 33), cert.getIdentPub());
    }

    @Test
    public void testOpensASecureChannelAuthenticatedByTheCard() throws Exception {
        cmdSet.select().checkOK();
        cmdSet.autoOpenSecureChannel();

        byte[] status = Utils.hexToBytes("a3090201030201050101ff");
        card.setInnerResponseData(status);

        Assertions.assertArrayEquals(status, cmdSet.getStatus((byte) 0x00).checkOK().getData());
    }

    @Test
    public void testWrapsTheWholeInnerApdu() throws Exception {
        cmdSet.select().checkOK();
        cmdSet.autoOpenSecureChannel();
        cmdSet.getStatus((byte) 0x00);

        APDUCommand secured = card.getSent().get(2);
        Assertions.assertEquals(0x80, secured.getCla());
        Assertions.assertEquals(SecureChannelV2.INS_SECURED_APDU, secured.getIns());
        Assertions.assertEquals(5 + SecureChannelV2.CCM_TAG_SIZE, secured.getData().length);
        Assertions.assertArrayEquals(new byte[]{(byte) 0x80, (byte) 0xF2, 0x00, 0x00, 0x00}, card.getInnerReceived().get(0));
    }

    @Test
    public void testUsesANewNonceForEachExchange() throws Exception {
        cmdSet.select().checkOK();
        cmdSet.autoOpenSecureChannel();

        cmdSet.getStatus((byte) 0x00);
        cmdSet.getStatus((byte) 0x00);

        byte[] nonce = card.getNonce();
        Assertions.assertEquals(2, nonce[nonce.length - 1]);
    }

    @Test
    public void testClosesTheChannelOnAResponseThatDoesNotAuthenticate() throws Exception {
        cmdSet.select().checkOK();
        cmdSet.autoOpenSecureChannel();

        card.setTamperNextResponse(true);
        Assertions.assertThrows(IOException.class, () -> cmdSet.getStatus((byte) 0x00));

        //The channel being closed, the next command is no longer wrapped, so the card can be selected again cleanly
        cmdSet.getStatus((byte) 0x00);
        Assertions.assertEquals(0xF2, card.getSent().get(3).getIns());
    }

    @Test
    public void testRejectsACardCertifiedByAnUnknownCertificateAuthority() throws Exception {
        KeycardCommandSet untrusted = new KeycardCommandSet(card, new ECKey().getPubKey());
        Assertions.assertThrows(IOException.class, untrusted::select);
    }

    @Test
    public void testRejectsACardThatCannotProveItsIdentity() throws Exception {
        card.setTranscriptSigner(new ECKey());
        cmdSet.select().checkOK();

        Assertions.assertThrows(APDUException.class, () -> cmdSet.autoOpenSecureChannel());
    }

    @Test
    public void testDoesNotPair() throws Exception {
        cmdSet.select().checkOK();

        Assertions.assertThrows(UnsupportedOperationException.class, () -> cmdSet.autoPair(new byte[32]));
        Assertions.assertThrows(UnsupportedOperationException.class, () -> cmdSet.autoUnpair());
    }

    @Test
    public void testRejectsACommandLargerThanTheCardBuffer() throws Exception {
        cmdSet.select().checkOK();
        cmdSet.autoOpenSecureChannel();

        Assertions.assertThrows(IllegalArgumentException.class, () -> cmdSet.sign(new byte[SecureChannelV2.PAYLOAD_MAX_SIZE + 1], 0x00));
    }
}
