package com.sparrowwallet.sparrow.io.keycard;

import java.io.IOException;

/**
 * A secure channel session with the card. Version 1 ({@link SecureChannelV1}) authenticates the client by pairing.
 * Version 2 ({@link SecureChannelV2}) authenticates the card instead, so pairing, unpairing and mutual authentication
 * are not available and throw {@link UnsupportedOperationException}.
 */
public interface SecureChannel {
    /**
     * Establishes a secure channel, including any authentication the protocol performs as part of the handshake.
     *
     * @param apduChannel the apdu channel
     * @throws IOException communication error
     * @throws APDUException secure channel error
     */
    void autoOpenSecureChannel(CardChannel apduChannel) throws IOException, APDUException;

    /**
     * Runs the pairing procedure with the given shared secret.
     *
     * @param apduChannel the apdu channel
     * @param sharedSecret the pairing secret
     * @throws IOException communication error
     * @throws APDUException pairing error
     */
    void autoPair(CardChannel apduChannel, byte[] sharedSecret) throws IOException, APDUException;

    /**
     * Removes the current pairing.
     *
     * @param apduChannel the apdu channel
     * @throws IOException communication error
     * @throws APDUException unpairing error
     */
    void autoUnpair(CardChannel apduChannel) throws IOException, APDUException;

    /**
     * Removes every pairing except the current one.
     *
     * @param apduChannel the apdu channel
     * @throws IOException communication error
     * @throws APDUException unpairing error
     */
    void unpairOthers(CardChannel apduChannel) throws IOException, APDUException;

    /**
     * Sends an OPEN SECURE CHANNEL APDU.
     *
     * @param apduChannel the apdu channel
     * @param index the P1 parameter, the pairing index in version 1 and ignored in version 2
     * @param data the data
     * @return the raw card response
     * @throws IOException communication error
     */
    APDUResponse openSecureChannel(CardChannel apduChannel, byte index, byte[] data) throws IOException;

    /**
     * Sends a MUTUALLY AUTHENTICATE APDU with generated data.
     *
     * @param apduChannel the apdu channel
     * @return the raw card response
     * @throws IOException communication error
     */
    APDUResponse mutuallyAuthenticate(CardChannel apduChannel) throws IOException;

    /**
     * Sends a MUTUALLY AUTHENTICATE APDU.
     *
     * @param apduChannel the apdu channel
     * @param data the data
     * @return the raw card response
     * @throws IOException communication error
     */
    APDUResponse mutuallyAuthenticate(CardChannel apduChannel, byte[] data) throws IOException;

    /**
     * Sends a PAIR APDU.
     *
     * @param apduChannel the apdu channel
     * @param p1 the P1 parameter
     * @param data the data
     * @return the raw card response
     * @throws IOException communication error
     */
    APDUResponse pair(CardChannel apduChannel, byte p1, byte[] data) throws IOException;

    /**
     * Sends an UNPAIR APDU.
     *
     * @param apduChannel the apdu channel
     * @param p1 the P1 parameter
     * @return the raw card response
     * @throws IOException communication error
     */
    APDUResponse unpair(CardChannel apduChannel, byte p1) throws IOException;

    /**
     * Returns a command APDU with the secure channel applied to it, or the command itself if the channel is not open.
     *
     * @param cla the CLA byte
     * @param ins the INS byte
     * @param p1 the P1 byte
     * @param p2 the P2 byte
     * @param data the data, can be an empty array but not null
     * @return the command APDU
     */
    APDUCommand protectedCommand(int cla, int ins, int p1, int p2, byte[] data);

    /**
     * Transmits a command APDU built by {@link #protectedCommand(int, int, int, int, byte[])} and unwraps the response.
     *
     * @param apduChannel the apdu channel
     * @param apdu the apdu to send
     * @return the unwrapped response apdu
     * @throws IOException communication error or failed authentication of the response
     */
    APDUResponse transmit(CardChannel apduChannel, APDUCommand apdu) throws IOException;

    /**
     * The current pairing information, if any.
     *
     * @return the pairing information
     */
    Pairing getPairing();

    /**
     * Sets the pairing information needed to open a secure channel.
     *
     * @param pairing the pairing information
     */
    void setPairing(Pairing pairing);

    /**
     * Closes the secure channel, invalidating the current session.
     */
    void reset();
}
