package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.OutputDescriptor;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The keystore read from a descriptor or key scanned with the button beside the xpub field.
 */
public class KeystoreControllerTest {
    private static final String XPUB = "xpub6BosfCnifzxcFwrSzQiqu2DBVTshkCXacvNsWGYJVVhhawA7d4R5WSWGFNbi8Aw6ZRc1brxMyWMzG3DSSSSoekkudhUd9yLb6qx39T9nMdj";
    private static final String OTHER_XPUB = "xpub6FMGmJccz6dqLo9TMmXYPpZ7HUDm71RHHSTXqTUgkyP9TZmF2uexoB7qttEBtHaotopPwfAVfKfwmdEjCGabVpND1m7ix2AW2LxPuNfLZhi";
    private static final String KEY = "[73c5da0a/84h/0h/0h]" + XPUB;
    private static final String OTHER_KEY = "[3f635a63/84h/0h/0h]" + OTHER_XPUB;

    @Test
    public void keysHaveNoScriptType() {
        for(String children : List.of("", "/0/*", "/<0;1>/*")) {
            for(ScriptType scriptType : List.of(ScriptType.P2PKH, ScriptType.P2SH_P2WPKH, ScriptType.P2WPKH, ScriptType.P2TR)) {
                assertScanned(KEY + children, PolicyType.SINGLE_HD, scriptType);
            }
            for(ScriptType scriptType : List.of(ScriptType.P2SH, ScriptType.P2SH_P2WSH, ScriptType.P2WSH)) {
                assertScanned(KEY + children, PolicyType.MULTI_HD, scriptType);
            }
        }
    }

    @Test
    public void keyWithoutOrigin() {
        Keystore keystore = scan(XPUB, PolicyType.SINGLE_HD, ScriptType.P2WPKH);
        assertEquals(ExtendedKey.fromDescriptor(XPUB), keystore.getExtendedPublicKey());
        assertNull(keystore.getKeyDerivation().getMasterFingerprint());
        assertNull(keystore.getKeyDerivation().getDerivationPath());
    }

    @Test
    public void scannedDescriptorWithoutOrigin() {
        Wallet wallet = new Wallet();
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        ExtendedKey extendedKey = ExtendedKey.fromDescriptor(XPUB);
        Keystore keystore = KeystoreController.getScannedKeystore(new OutputDescriptor(ScriptType.P2WPKH, extendedKey, null), wallet);
        assertEquals(extendedKey, keystore.getExtendedPublicKey());
        assertNull(keystore.getKeyDerivation());
    }

    @Test
    public void singlesigDescriptor() {
        assertScanned("pkh(" + KEY + "/<0;1>/*)", PolicyType.SINGLE_HD, ScriptType.P2PKH);
        assertScanned("sh(wpkh(" + KEY + "/<0;1>/*))", PolicyType.SINGLE_HD, ScriptType.P2SH_P2WPKH);
        assertScanned("wpkh(" + KEY + "/<0;1>/*)", PolicyType.SINGLE_HD, ScriptType.P2WPKH);
        assertScanned(" wpkh(" + KEY + "/0/*)\n", PolicyType.SINGLE_HD, ScriptType.P2WPKH);
        assertScanned("tr(" + KEY + ")", PolicyType.SINGLE_HD, ScriptType.P2TR);
    }

    @Test
    public void singlesigDescriptorOfAnotherScriptType() {
        assertRefused("tr(" + KEY + "/<0;1>/*)", PolicyType.SINGLE_HD, ScriptType.P2WPKH, "Taproot");
        assertRefused("pkh(" + KEY + "/<0;1>/*)", PolicyType.SINGLE_HD, ScriptType.P2WPKH, "Legacy");
        assertRefused("wsh(" + KEY + ")", PolicyType.SINGLE_HD, ScriptType.P2WPKH, "P2WSH");
    }

    @Test
    public void cosignerInAnyDescriptor() {
        assertScanned("wsh(" + KEY + "/<0;1>/*)", PolicyType.MULTI_HD, ScriptType.P2WSH);
        assertScanned("sh(wsh(" + KEY + "/<0;1>/*))", PolicyType.MULTI_HD, ScriptType.P2WSH);
        assertScanned("wpkh(" + KEY + "/<0;1>/*)", PolicyType.MULTI_HD, ScriptType.P2WSH);
    }

    @Test
    public void multisigDescriptor() {
        String multisig = "sortedmulti(2," + KEY + "/<0;1>/*," + OTHER_KEY + "/<0;1>/*)";
        for(String descriptor : List.of("wsh(" + multisig + ")", "sh(wsh(" + multisig + "))", "sh(" + multisig + ")", multisig)) {
            assertRefused(descriptor, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "2 keys");
            assertRefused(descriptor, PolicyType.MULTI_HD, ScriptType.P2WSH, "2 keys");
        }
    }

    @Test
    public void otherChains() {
        assertRefused(KEY + "/<2;3>/*", PolicyType.SINGLE_HD, ScriptType.P2WPKH, "standard receive and change chains");
        assertRefused("wpkh(" + KEY + "/*)", PolicyType.SINGLE_HD, ScriptType.P2WPKH, "standard receive and change chains");
        assertRefused("wsh(" + KEY + "/7/*)", PolicyType.MULTI_HD, ScriptType.P2WSH, "standard receive and change chains");
    }

    private static void assertScanned(String text, PolicyType policyType, ScriptType scriptType) {
        Keystore keystore = scan(text, policyType, scriptType);
        assertEquals(ExtendedKey.fromDescriptor(XPUB), keystore.getExtendedPublicKey(), text);
        assertEquals("73c5da0a", keystore.getKeyDerivation().getMasterFingerprint(), text);
        assertEquals("m/84'/0'/0'", keystore.getKeyDerivation().getDerivationPath(), text);
    }

    private static void assertRefused(String text, PolicyType policyType, ScriptType scriptType, String reason) {
        String message = assertThrows(RuntimeException.class, () -> scan(text, policyType, scriptType), text).getMessage();
        assertTrue(message.contains(reason), message);
    }

    private static Keystore scan(String text, PolicyType policyType, ScriptType scriptType) {
        Wallet wallet = new Wallet();
        wallet.setPolicyType(policyType);
        wallet.setScriptType(scriptType);
        OutputDescriptor outputDescriptor = KeystoreController.getScannedDescriptor(text, scriptType);

        return KeystoreController.getScannedKeystore(outputDescriptor, wallet);
    }
}
