package com.sparrowwallet.sparrow.io.keycard;

/**
 * Parses the response from a SELECT command. If the card has not yet received the INIT command the isInitializedCard
 * will return false and only the getSecureChannelPubKey method will return a valid value.
 */
public class ApplicationInfo {
    private boolean initializedCard;
    private byte[] instanceUID;
    private byte[] secureChannelPubKey;
    private short appVersion;
    private byte freePairingSlots;
    private byte[] keyUID;
    private byte capabilities;
    private byte appStatus;
    private byte[] certData;

    public static final byte TLV_APPLICATION_INFO_TEMPLATE = (byte) 0xA4;
    public static final byte TLV_PUB_KEY = (byte) 0x80;
    public static final byte TLV_UID = (byte) 0x8F;
    public static final byte TLV_KEY_UID = (byte) 0x8E;
    public static final byte TLV_CAPABILITIES = (byte) 0x8D;
    public static final byte TLV_STATUS = (byte) 0x8C;

    static final byte CAPABILITY_SECURE_CHANNEL = (byte) 0x01;
    static final byte CAPABILITY_KEY_MANAGEMENT = (byte) 0x02;
    static final byte CAPABILITY_CREDENTIALS_MANAGEMENT = (byte) 0x04;
    static final byte CAPABILITY_NDEF = (byte) 0x08;
    static final byte CAPABILITY_FACTORY_RESET = (byte) 0x10;

    static final byte CAPABILITIES_ALL = CAPABILITY_SECURE_CHANNEL | CAPABILITY_KEY_MANAGEMENT | CAPABILITY_CREDENTIALS_MANAGEMENT | CAPABILITY_NDEF | CAPABILITY_FACTORY_RESET;

    static final byte APP_STATUS_INITIALIZED = 0x10;
    static final byte APP_STATUS_LEE_MODE = 0x20;

    static final short SECURE_CHANNEL_V2_VERSION = 0x0400;

    /**
     * Constructs an object by parsing the TLV data.
     *
     * @param tlvData the raw response data from the card
     * @throws IllegalArgumentException the TLV does not follow the allowed format
     */
    public ApplicationInfo(byte[] tlvData) throws IllegalArgumentException {
        TinyBERTLV tlv = new TinyBERTLV(tlvData);

        if(tlv.nextTagIs(TLV_PUB_KEY)) {
            secureChannelPubKey = tlv.readPrimitive(TLV_PUB_KEY);
            initializedCard = false;
            capabilities = CAPABILITY_CREDENTIALS_MANAGEMENT;

            if(secureChannelPubKey.length > 0) {
                capabilities |= CAPABILITY_SECURE_CHANNEL;
            }

            return;
        }

        tlv.enterConstructed(TLV_APPLICATION_INFO_TEMPLATE);

        if(tlv.nextTagIs(TLV_UID)) { //removed in version 4
            instanceUID = tlv.readPrimitive(TLV_UID);
        }

        if(tlv.nextTagIs(TLV_PUB_KEY)) { //removed in version 4
            secureChannelPubKey = tlv.readPrimitive(TLV_PUB_KEY);
        }

        appVersion = (short) tlv.readInt();

        if(tlv.nextTagIs(TLV_STATUS)) { //introduced in version 4
            appStatus = tlv.readPrimitive(TLV_STATUS)[0];
            initializedCard = (appStatus & APP_STATUS_INITIALIZED) == APP_STATUS_INITIALIZED;
        } else {
            appStatus = APP_STATUS_INITIALIZED;
            initializedCard = true;
        }

        if(tlv.nextTagIs(TinyBERTLV.TLV_INT)) { //removed in version 4, where pairing is gone
            freePairingSlots = (byte) tlv.readInt();
        }

        keyUID = tlv.readPrimitive(TLV_KEY_UID);

        if(tlv.nextTagIs(TLV_CAPABILITIES)) {
            capabilities = tlv.readPrimitive(TLV_CAPABILITIES)[0];
        } else {
            capabilities = CAPABILITIES_ALL;
        }

        if(tlv.nextTagIs(Certificate.TLV_CERT)) { //introduced in version 4
            certData = tlv.readPrimitive(Certificate.TLV_CERT);
        }
    }

    /**
     * Returns if the card is initialized or not. If this method returns false, only the getSecureChannelPubKey method
     * will return a valid value.
     *
     * @return true if initialized, false otherwise
     */
    public boolean isInitializedCard() {
        return initializedCard;
    }

    /**
     * Utility method to discover if the card has a master key.
     *
     * @return true if the card has a master key, false otherwise
     */
    public boolean hasMasterKey() {
        return (keyUID != null) && (keyUID.length != 0);
    }

    /**
     * The instance UID of the applet. This ID never changes for the lifetime of the applet.
     *
     * @return the instance UID
     */
    public byte[] getInstanceUID() {
        return instanceUID;
    }

    /**
     * The public key to be used for secure channel opening. Usually handled internally by the KeycardCommandSet.
     *
     * @return the public key
     */
    public byte[] getSecureChannelPubKey() {
        return secureChannelPubKey;
    }

    /**
     * The application version, encoded as a short. The msb is the major revision number and the lsb is the minor one.
     *
     * @return the application version
     */
    public short getAppVersion() {
        return appVersion;
    }

    /**
     * A formatted application version.
     *
     * @return the string representation of the application version
     */
    public String getAppVersionString() {
        return getAppVersionString(appVersion);
    }

    /**
     * A formatted application version.
     *
     * @return the string representation of the application version
     */
    static String getAppVersionString(short appVersion) {
        return (appVersion >> 8) + "." + (appVersion & 0xff);
    }

    /**
     * The number of remaining pairing slots. If zero is returned, no further pairing is possible.
     *
     * @return the number of remaining pairing slots
     */
    public byte getFreePairingSlots() {
        return freePairingSlots;
    }

    /**
     * The UID of the master key on this card. Changes every time a different master key is stored. It has zero length if
     * no key is on the card.
     *
     * @return the Key UID.
     */
    public byte[] getKeyUID() {
        return keyUID;
    }

    /**
     * Returns the capability descriptor for the device.
     *
     * @return the capability descriptor for the device.
     */
    public byte getCapabilities() {
        return capabilities;
    }

    /**
     * Returns true if the device supports the Secure Channel capability.
     *
     * @return true or false
     */
    public boolean hasSecureChannelCapability() {
        return (capabilities & CAPABILITY_SECURE_CHANNEL) == CAPABILITY_SECURE_CHANNEL;
    }

    /**
     * Returns true if the device supports the Key Management capability.
     *
     * @return true or false
     */
    public boolean hasKeyManagementCapability() {
        return (capabilities & CAPABILITY_KEY_MANAGEMENT) == CAPABILITY_KEY_MANAGEMENT;
    }

    /**
     * Returns true if the device supports the Credentials Management capability.
     *
     * @return true or false
     */
    public boolean hasCredentialsManagementCapability() {
        return (capabilities & CAPABILITY_CREDENTIALS_MANAGEMENT) == CAPABILITY_CREDENTIALS_MANAGEMENT;
    }

    /**
     * Returns true if the device supports the NDEF capability.
     *
     * @return true or false
     */
    public boolean hasNDEFCapability() {
        return (capabilities & CAPABILITY_NDEF) == CAPABILITY_NDEF;
    }

    /**
     * Returns true if the device supports the Factory Reset capability.
     *
     * @return true or false
     */
    public boolean hasFactoryResetCapability() {
        return (capabilities & CAPABILITY_FACTORY_RESET) == CAPABILITY_FACTORY_RESET;
    }

    /**
     * Returns true if the card has LEE keys loaded, which requires applet version 4 or later.
     *
     * @return true or false
     */
    public boolean isLEEMode() {
        return (appStatus & APP_STATUS_LEE_MODE) == APP_STATUS_LEE_MODE;
    }

    /**
     * Returns the number of remaining PIN retries, which requires applet version 4 or later.
     *
     * @return the remaining PIN retries, or -1 if the card does not report them
     */
    public byte getPINRetries() {
        if(!isSecureChannelV2()) {
            return -1;
        }

        return (byte) (appStatus & 0x0f);
    }

    /**
     * Returns true if the card expects the version 2 secure channel, which replaced pairing with a key exchange
     * authenticated by the card identity certificate. This requires applet version 4 or later.
     *
     * @return true or false
     */
    public boolean isSecureChannelV2() {
        return appVersion >= SECURE_CHANNEL_V2_VERSION;
    }

    /**
     * The raw identity certificate of the card, which requires applet version 4 or later. Used to authenticate the
     * secure channel.
     *
     * @return the certificate data, or null if the card did not provide one
     */
    public byte[] getCertData() {
        return certData;
    }
}
