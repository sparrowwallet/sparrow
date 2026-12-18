package com.sparrowwallet.sparrow.io.keycard;

import com.sparrowwallet.drongo.Drongo;
import com.sparrowwallet.drongo.bip47.SecretPoint;
import com.sparrowwallet.drongo.crypto.ECDSASignature;
import com.sparrowwallet.drongo.crypto.ECKey;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Handles a version 2 secure channel session with the card. The session keys come from an elliptic curve key exchange
 * on secp256k1, expanded with HKDF-SHA256. The card authenticates itself with a signature over the handshake made by
 * the identity key its certificate binds to a trusted CA, which replaces the pairing of version 1. Every command
 * after the handshake is sent as a single secured apdu which contains the whole inner apdu, encrypted and
 * authenticated with AES-128-CCM.
 */
public class SecureChannelV2 implements SecureChannel {
    static final short HKDF_SALT_SIZE = 32;
    static final short PUBKEY_SIZE = 65;
    static final short OKM_SIZE = 32;
    static final short AES_KEY_SIZE = 16;
    static final short CCM_TAG_SIZE = 8;
    static final short CCM_NONCE_SIZE = 13;

    /**
     * The largest data field the card accepts in an inner apdu, since the apdu buffer holding it is limited.
     */
    public static final int PAYLOAD_MAX_SIZE = 242;

    public static final byte INS_OPEN_SECURE_CHANNEL = (byte) 0x10;
    public static final byte INS_SECURED_APDU = (byte) 0x18;

    static final byte[] PROTOCOL_LABEL = {'s', 'c', '_', 'v', '2', '_', 'c', 'c', 'm'};

    private final byte[] caPub;
    private final SecureRandom random;

    private byte[] keyH2C;
    private byte[] keyC2H;
    private byte[] nonce;
    private byte[] cardIdentPub;
    private boolean open;

    /**
     * Constructs a version 2 secure channel session on the client, which will accept cards certified by the given CA.
     *
     * @param caPub the compressed public key of the certificate authority
     */
    public SecureChannelV2(byte[] caPub) {
        this.caPub = caPub;
        this.random = new SecureRandom();
        this.nonce = new byte[CCM_NONCE_SIZE];
    }

    /**
     * Sets and verifies the certificate returned by the card in response to the SELECT command. The handshake cannot
     * be authenticated without it.
     *
     * @param certData the raw certificate data from the application info
     * @throws IOException if the certificate is malformed or was not issued by the trusted CA
     */
    public void setCardCertificate(byte[] certData) throws IOException {
        if(certData == null) {
            throw new IOException("The card did not provide an identity certificate");
        }

        Certificate cert = Certificate.fromTLV(certData);

        if(!Arrays.equals(cert.getCaPub(), caPub)) {
            throw new IOException("The card identity certificate was not issued by the expected certificate authority");
        }

        cardIdentPub = cert.getIdentPub();
    }

    @Override
    public void autoOpenSecureChannel(CardChannel apduChannel) throws IOException, APDUException {
        open = false;

        byte[] salt = new byte[HKDF_SALT_SIZE];
        random.nextBytes(salt);

        ECKey ephKey = new ECKey();
        byte[] ephPub = ephKey.getPubKey(false);

        byte[] data = new byte[HKDF_SALT_SIZE + PUBKEY_SIZE];
        System.arraycopy(salt, 0, data, 0, HKDF_SALT_SIZE);
        System.arraycopy(ephPub, 0, data, HKDF_SALT_SIZE, PUBKEY_SIZE);

        APDUResponse response = openSecureChannel(apduChannel, (byte) 0, data);
        response.checkOK("OPEN SECURE CHANNEL failed");

        processHandshakeResponse(salt, ephKey, response.getData());
    }

    /**
     * Derives the session keys from the card response and verifies that the card holds the identity key its
     * certificate binds to the trusted CA.
     *
     * @param salt the salt sent to the card
     * @param ephKey the ephemeral key pair sent to the card
     * @param cardResponse the card ephemeral public key, followed by its signature over the handshake
     * @throws APDUException if the response is malformed or the card cannot be authenticated
     */
    private void processHandshakeResponse(byte[] salt, ECKey ephKey, byte[] cardResponse) throws APDUException {
        if(cardResponse.length < PUBKEY_SIZE + 2) {
            throw new APDUException("Invalid handshake response length of " + cardResponse.length + " bytes");
        }

        byte[] cardEphPub = Arrays.copyOfRange(cardResponse, 0, PUBKEY_SIZE);
        byte[] signature = Arrays.copyOfRange(cardResponse, PUBKEY_SIZE, cardResponse.length);

        if(cardEphPub[0] != 0x04) {
            throw new APDUException("The card ephemeral public key is not uncompressed");
        }

        try {
            byte[] sharedSecret = new SecretPoint(ephKey.getPrivKeyBytes(), cardEphPub).ECDHSecretAsBytes();
            byte[] okm = hkdf(salt, sharedSecret, PROTOCOL_LABEL);

            keyH2C = Arrays.copyOfRange(okm, 0, AES_KEY_SIZE);
            keyC2H = Arrays.copyOfRange(okm, AES_KEY_SIZE, OKM_SIZE);
            Arrays.fill(okm, (byte) 0);

            verifyCardSignature(salt, ephKey.getPubKey(false), cardEphPub, signature);
        } catch(Exception e) {
            reset();
            throw new APDUException("Secure channel handshake failed: " + e.getMessage());
        }

        Arrays.fill(nonce, (byte) 0);
        open = true;
    }

    /**
     * Verifies the ECDSA signature the card makes over the handshake transcript with its identity key.
     *
     * @param salt the salt sent to the card
     * @param ephPub the client ephemeral public key sent to the card
     * @param cardEphPub the card ephemeral public key
     * @param signature the DER encoded signature to verify
     * @throws Exception if the signature does not verify
     */
    private void verifyCardSignature(byte[] salt, byte[] ephPub, byte[] cardEphPub, byte[] signature) throws Exception {
        if(cardIdentPub == null) {
            throw new APDUException("The card identity certificate has not been set");
        }

        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(PROTOCOL_LABEL);
        md.update(salt);
        md.update(ephPub);
        md.update(cardEphPub);

        if(!ECDSASignature.decodeFromDER(signature).verify(md.digest(), cardIdentPub)) {
            throw new APDUException("Card authentication failed");
        }
    }

    /**
     * Derives the output keying material of the handshake with HKDF-SHA256 as defined in RFC 5869, for the single block
     * the protocol asks for.
     *
     * @param salt the salt sent to the card
     * @param sharedSecret the x coordinate of the elliptic curve diffie-hellman shared point
     * @param info the protocol label
     * @return the output keying material
     * @throws Exception if the hmac cannot be calculated
     */
    static byte[] hkdf(byte[] salt, byte[] sharedSecret, byte[] info) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = mac.doFinal(sharedSecret);

        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info);
        mac.update((byte) 0x01);
        return mac.doFinal();
    }

    @Override
    public void autoPair(CardChannel apduChannel, byte[] sharedSecret) {
        throw new UnsupportedOperationException("Secure channel version 2 does not use pairing");
    }

    @Override
    public void autoUnpair(CardChannel apduChannel) {
        throw new UnsupportedOperationException("Secure channel version 2 does not use pairing");
    }

    @Override
    public void unpairOthers(CardChannel apduChannel) {
        throw new UnsupportedOperationException("Secure channel version 2 does not use pairing");
    }

    @Override
    public APDUResponse mutuallyAuthenticate(CardChannel apduChannel) {
        throw new UnsupportedOperationException("Secure channel version 2 authenticates the card during the handshake");
    }

    @Override
    public APDUResponse mutuallyAuthenticate(CardChannel apduChannel, byte[] data) {
        throw new UnsupportedOperationException("Secure channel version 2 authenticates the card during the handshake");
    }

    @Override
    public APDUResponse pair(CardChannel apduChannel, byte p1, byte[] data) {
        throw new UnsupportedOperationException("Secure channel version 2 does not use pairing");
    }

    @Override
    public APDUResponse unpair(CardChannel apduChannel, byte p1) {
        throw new UnsupportedOperationException("Secure channel version 2 does not use pairing");
    }

    @Override
    public Pairing getPairing() {
        return null;
    }

    @Override
    public void setPairing(Pairing pairing) {
        //Nothing to set, secure channel version 2 does not use pairing
    }

    @Override
    public APDUResponse openSecureChannel(CardChannel apduChannel, byte index, byte[] data) throws IOException {
        open = false;
        return apduChannel.send(new APDUCommand(0x80, INS_OPEN_SECURE_CHANNEL, 0, 0, data));
    }

    @Override
    public APDUCommand protectedCommand(int cla, int ins, int p1, int p2, byte[] data) {
        if(!open) {
            return new APDUCommand(cla, ins, p1, p2, data);
        }

        if(data.length > PAYLOAD_MAX_SIZE) {
            throw new IllegalArgumentException("Cannot send " + data.length + " bytes in a secured apdu");
        }

        ByteArrayOutputStream inner = new ByteArrayOutputStream(5 + data.length);
        inner.write(cla & 0xff);
        inner.write(ins & 0xff);
        inner.write(p1 & 0xff);
        inner.write(p2 & 0xff);
        inner.write(data.length & 0xff);
        inner.write(data, 0, data.length);

        return new APDUCommand(0x80, INS_SECURED_APDU, 0, 0, encrypt(inner.toByteArray()));
    }

    @Override
    public APDUResponse transmit(CardChannel apduChannel, APDUCommand apdu) throws IOException {
        APDUResponse response = apduChannel.send(apdu);

        if(response.getSw() != APDUResponse.SW_OK) {
            reset();
            return response;
        }

        if(!open) {
            return response;
        }

        byte[] plaintext = decrypt(response.getData());
        incrementNonce();

        return new APDUResponse(plaintext);
    }

    @Override
    public void reset() {
        open = false;

        if(keyH2C != null) {
            Arrays.fill(keyH2C, (byte) 0);
        }

        if(keyC2H != null) {
            Arrays.fill(keyC2H, (byte) 0);
        }

        keyH2C = null;
        keyC2H = null;
        Arrays.fill(nonce, (byte) 0);
    }

    private byte[] encrypt(byte[] plaintext) {
        try {
            return ccm(Cipher.ENCRYPT_MODE, keyH2C, nonce, plaintext);
        } catch(GeneralSecurityException e) {
            reset();
            throw new IllegalStateException("Failed to encrypt the command", e);
        }
    }

    private byte[] decrypt(byte[] ciphertext) throws IOException {
        try {
            return ccm(Cipher.DECRYPT_MODE, keyC2H, nonce, ciphertext);
        } catch(GeneralSecurityException e) {
            reset();
            throw new IOException("Failed to decrypt the card response", e);
        }
    }

    /**
     * Encrypts or decrypts data with the session key of the given direction. The card reads and writes with the same
     * nonce, which is incremented once the response to a command has been decrypted.
     *
     * @param mode the cipher mode
     * @param key the 16 byte session key
     * @param nonce the nonce of the current exchange
     * @param data the data to encrypt or decrypt
     * @return the ciphertext with its appended tag, or the plaintext
     * @throws GeneralSecurityException if the data cannot be processed or authenticated
     */
    static byte[] ccm(int mode, byte[] key, byte[] nonce, byte[] data) throws GeneralSecurityException {
        if(key == null) {
            throw new IllegalStateException("The secure channel is not open");
        }

        Cipher cipher = Cipher.getInstance("AES/CCM/NoPadding", Drongo.getProvider());
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(CCM_TAG_SIZE * 8, nonce));
        return cipher.doFinal(data);
    }

    /**
     * Increments the nonce as a big-endian number. Once it wraps around the session must be reopened, since a nonce
     * reuse would leak the XOR of two plaintexts encrypted under the same key and nonce.
     */
    private void incrementNonce() {
        for(int i = nonce.length - 1; i >= 0; i--) {
            nonce[i]++;

            if(nonce[i] != 0) {
                return;
            }
        }

        reset();
        throw new IllegalStateException("The secure channel nonce is exhausted, the card must be selected again");
    }
}
