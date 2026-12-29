package com.sparrowwallet.sparrow.io.keycard;

import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.crypto.ECDSASignature;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.bip47.SecretPoint;
import com.sparrowwallet.drongo.protocol.Sha256Hash;

import javax.crypto.Cipher;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A card which speaks the version 4 protocol, enough of it to exercise the client side of the secure channel and of
 * the commands sent through it. Behaves as the applet does: it derives the same session keys, signs the handshake with
 * the identity key its certificate binds to the given CA, and answers every secured apdu with the payload the test
 * asked for.
 */
class MockKeycardV4 implements CardChannel {
    private final ECKey identKey;
    private final byte[] certData;

    private short version = (short) 0x0400;
    private byte appStatus = 0x13;
    private byte[] keyUid = Utils.hexToBytes("00112233445566778899aabbccddeeff");

    private final List<APDUCommand> sent = new ArrayList<>();
    private final List<byte[]> innerReceived = new ArrayList<>();

    private ECKey transcriptSigner;
    private byte[] innerResponseData = new byte[]{};
    private boolean tamperNextResponse;

    private byte[] keyH2C;
    private byte[] keyC2H;
    private final byte[] nonce = new byte[SecureChannelV2.CCM_NONCE_SIZE];

    MockKeycardV4(ECKey caKey, ECKey identKey) {
        this.identKey = identKey;
        this.transcriptSigner = identKey;
        this.certData = certificate(caKey, identKey);
    }

    void setInnerResponseData(byte[] innerResponseData) {
        this.innerResponseData = innerResponseData;
    }

    /**
     * Makes the card sign the handshake with a key other than the one its certificate names.
     */
    void setTranscriptSigner(ECKey transcriptSigner) {
        this.transcriptSigner = transcriptSigner;
    }

    void setTamperNextResponse(boolean tamperNextResponse) {
        this.tamperNextResponse = tamperNextResponse;
    }

    List<APDUCommand> getSent() {
        return sent;
    }

    /**
     * The inner apdus received so far, once the secure channel stripped them away.
     */
    List<byte[]> getInnerReceived() {
        return innerReceived;
    }

    byte[] getNonce() {
        return nonce;
    }

    void setSelect(short version, byte appStatus, byte[] keyUid) {
        this.version = version;
        this.appStatus = appStatus;
        this.keyUid = keyUid;
    }

    byte[] getSelectResponse() {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(TinyBERTLV.TLV_INT);
        body.write(2);
        body.write((version >> 8) & 0xff);
        body.write(version & 0xff);
        body.write(ApplicationInfo.TLV_STATUS);
        body.write(1);
        body.write(appStatus);
        body.write(ApplicationInfo.TLV_KEY_UID);
        body.write(keyUid.length);
        body.writeBytes(keyUid);
        body.write(ApplicationInfo.TLV_CAPABILITIES);
        body.write(1);
        body.write(0x1f);
        body.write(Certificate.TLV_CERT);
        body.write(certData.length);
        body.writeBytes(certData);

        ByteArrayOutputStream response = new ByteArrayOutputStream();
        response.write(ApplicationInfo.TLV_APPLICATION_INFO_TEMPLATE);
        TinyBERTLV.writeNum(response, body.size());
        response.writeBytes(body.toByteArray());

        return response.toByteArray();
    }

    @Override
    public APDUResponse send(APDUCommand cmd) throws IOException {
        sent.add(cmd);

        try {
            if(cmd.getIns() == 0xA4) {
                return response(getSelectResponse(), APDUResponse.SW_OK);
            }

            if(cmd.getIns() == SecureChannelV2.INS_OPEN_SECURE_CHANNEL) {
                return openSecureChannel(cmd.getData());
            }

            if(cmd.getIns() == SecureChannelV2.INS_SECURED_APDU) {
                return securedApdu(cmd.getData());
            }

            return response(new byte[]{}, APDUResponse.SW_OK);
        } catch(IOException e) {
            throw e;
        } catch(Exception e) {
            throw new IOException(e);
        }
    }

    @Override
    public boolean isConnected() {
        return true;
    }

    private APDUResponse openSecureChannel(byte[] data) throws Exception {
        byte[] salt = Arrays.copyOfRange(data, 0, SecureChannelV2.HKDF_SALT_SIZE);
        byte[] clientEphPub = Arrays.copyOfRange(data, SecureChannelV2.HKDF_SALT_SIZE, data.length);

        ECKey ephKey = new ECKey();
        byte[] cardEphPub = ephKey.getPubKey(false);

        byte[] sharedSecret = new SecretPoint(ephKey.getPrivKeyBytes(), clientEphPub).ECDHSecretAsBytes();
        byte[] okm = SecureChannelV2.hkdf(salt, sharedSecret, SecureChannelV2.PROTOCOL_LABEL);
        keyH2C = Arrays.copyOfRange(okm, 0, SecureChannelV2.AES_KEY_SIZE);
        keyC2H = Arrays.copyOfRange(okm, SecureChannelV2.AES_KEY_SIZE, SecureChannelV2.OKM_SIZE);

        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(SecureChannelV2.PROTOCOL_LABEL);
        md.update(salt);
        md.update(clientEphPub);
        md.update(cardEphPub);

        ECDSASignature signature = transcriptSigner.signEcdsa(Sha256Hash.wrap(md.digest()));

        ByteArrayOutputStream response = new ByteArrayOutputStream();
        response.writeBytes(cardEphPub);
        response.writeBytes(signature.encodeToDER());

        Arrays.fill(nonce, (byte) 0);

        return response(response.toByteArray(), APDUResponse.SW_OK);
    }

    private APDUResponse securedApdu(byte[] ciphertext) throws Exception {
        byte[] inner = SecureChannelV2.ccm(Cipher.DECRYPT_MODE, keyH2C, nonce, ciphertext);
        innerReceived.add(inner);

        byte[] plaintext = Arrays.copyOf(innerResponseData, innerResponseData.length + 2);
        plaintext[plaintext.length - 2] = (byte) 0x90;
        plaintext[plaintext.length - 1] = (byte) 0x00;

        byte[] encrypted = SecureChannelV2.ccm(Cipher.ENCRYPT_MODE, keyC2H, nonce, plaintext);

        if(tamperNextResponse) {
            encrypted[encrypted.length - 1] ^= 0x01;
            tamperNextResponse = false;
        }

        incrementNonce();

        return response(encrypted, APDUResponse.SW_OK);
    }

    private void incrementNonce() {
        for(int i = nonce.length - 1; i >= 0; i--) {
            nonce[i]++;

            if(nonce[i] != 0) {
                return;
            }
        }
    }

    private static APDUResponse response(byte[] data, int sw) {
        byte[] apdu = Arrays.copyOf(data, data.length + 2);
        apdu[apdu.length - 2] = (byte) (sw >> 8);
        apdu[apdu.length - 1] = (byte) sw;

        return new APDUResponse(apdu);
    }

    static byte[] certificate(ECKey caKey, ECKey identKey) {
        byte[] identPub = identKey.getPubKey(true);
        byte[] hash = Sha256Hash.hash(identPub);
        ECDSASignature signature = caKey.signEcdsa(Sha256Hash.wrap(hash));
        byte[] r = Utils.bigIntegerToBytes(signature.r, 32);
        byte[] s = Utils.bigIntegerToBytes(signature.s, 32);

        for(int recId = 0; recId < 4; recId++) {
            if(Arrays.equals(RecoverableSignature.recoverFromSignature(recId, hash, r, s, true), caKey.getPubKey())) {
                byte[] cert = new byte[Certificate.CERT_LENGTH];
                System.arraycopy(identPub, 0, cert, 0, identPub.length);
                System.arraycopy(r, 0, cert, identPub.length, 32);
                System.arraycopy(s, 0, cert, identPub.length + 32, 32);
                cert[cert.length - 1] = (byte) recId;

                return cert;
            }
        }

        throw new IllegalStateException("The certificate signature is not recoverable");
    }
}
