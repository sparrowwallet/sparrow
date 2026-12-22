package com.sparrowwallet.sparrow.io.keycard;

import com.sparrowwallet.drongo.protocol.Sha256Hash;

import java.util.Arrays;

/**
 * The identity certificate an applet version 4 or later returns in its SELECT response, which binds the card identity
 * key that authenticates the secure channel to the CA key that issued it.
 */
public class Certificate {
    public static final byte TLV_CERT = (byte) 0x8A;

    private static final int PUBKEY_LENGTH = 33;
    static final int CERT_LENGTH = 98;

    private final byte[] identPub;
    private final byte[] caPub;

    private Certificate(byte[] identPub, byte[] caPub) {
        this.identPub = identPub;
        this.caPub = caPub;
    }

    /**
     * Parses the certificate, recovering the public key of the CA which signed it.
     *
     * @param certData the identity public key, followed by the r and s values of the CA signature and its recovery id
     * @return the certificate
     * @throws IllegalArgumentException if the certificate is malformed or the CA public key cannot be recovered
     */
    public static Certificate fromTLV(byte[] certData) {
        if(certData.length != CERT_LENGTH) {
            throw new IllegalArgumentException("Certificate is " + certData.length + " bytes, expected " + CERT_LENGTH);
        }

        int recId = certData[CERT_LENGTH - 1];

        if(recId < 0 || recId > 3) {
            throw new IllegalArgumentException("Invalid certificate recovery id " + recId);
        }

        byte[] identPub = Arrays.copyOfRange(certData, 0, PUBKEY_LENGTH);
        byte[] r = Arrays.copyOfRange(certData, PUBKEY_LENGTH, PUBKEY_LENGTH + 32);
        byte[] s = Arrays.copyOfRange(certData, PUBKEY_LENGTH + 32, PUBKEY_LENGTH + 64);
        byte[] caPub = RecoverableSignature.recoverFromSignature(recId, Sha256Hash.hash(identPub), r, s, true);

        if(caPub == null) {
            throw new IllegalArgumentException("Cannot recover the CA public key from the certificate signature");
        }

        return new Certificate(identPub, caPub);
    }

    /**
     * The card identity public key, which signs the secure channel handshake.
     *
     * @return the compressed identity public key
     */
    public byte[] getIdentPub() {
        return identPub;
    }

    /**
     * The public key which signed the identity public key.
     *
     * @return the compressed CA public key
     */
    public byte[] getCaPub() {
        return caPub;
    }
}
