package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.KeystoreSource;
import com.sparrowwallet.drongo.wallet.WalletModel;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class GoldfishTest extends IoTest {
    @Test
    public void testImportSinglesig() throws ImportException {
        Goldfish goldfish = new Goldfish();
        Keystore keystore = goldfish.getKeystore(PolicyType.SINGLE_HD, ScriptType.P2WPKH, getInputStream("goldfish-keystore.txt"), null);

        Assertions.assertEquals("Goldfish", keystore.getLabel());
        Assertions.assertEquals(WalletModel.GOLDFISH, keystore.getWalletModel());
        Assertions.assertEquals(KeystoreSource.HW_AIRGAPPED, keystore.getSource());
        Assertions.assertEquals("m/84'/0'/0'", keystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("73c5da0a", keystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(ExtendedKey.fromDescriptor("zpub6rFR7y4Q2AijBEqTUquhVz398htDFrtymD9xYYfG1m4wAcvPhXNfE3EfH1r1ADqtfSdVCToUG868RvUUkgDKf31mGDtKsAYz2oz2AGutZYs"), keystore.getExtendedPublicKey());
        Assertions.assertTrue(keystore.isValid());
    }

    @Test
    public void testImportMultisigTestnet() throws ImportException {
        Network.set(Network.TESTNET);
        Goldfish goldfish = new Goldfish();
        Keystore keystore = goldfish.getKeystore(PolicyType.MULTI_HD, ScriptType.P2WSH, getInputStream("goldfish-multisig-keystore.txt"), null);

        Assertions.assertEquals(WalletModel.GOLDFISH, keystore.getWalletModel());
        Assertions.assertEquals("m/48'/1'/0'/2'", keystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("73c5da0a", keystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertTrue(keystore.isValid());
        Network.set(Network.MAINNET);
    }

    @Test
    public void testModelFlags() {
        //Goldfish refuses a PSBT with more than one input unless every input carries its previous transaction
        Assertions.assertTrue(WalletModel.GOLDFISH.includeNonWitnessUtxoForQR());
        //It rejects BBQr
        Assertions.assertFalse(WalletModel.GOLDFISH.showBbqr());
        Assertions.assertEquals("goldfish", WalletModel.GOLDFISH.getType());
        Assertions.assertEquals("Goldfish", WalletModel.GOLDFISH.toDisplayString());
        Assertions.assertFalse(WalletModel.GOLDFISH.hasUsb());
    }
}
