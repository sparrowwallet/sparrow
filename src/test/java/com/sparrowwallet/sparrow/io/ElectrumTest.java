package com.sparrowwallet.sparrow.io;

import com.google.common.io.ByteStreams;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.OutputDescriptor;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.crypto.InvalidPasswordException;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.MnemonicException;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ElectrumTest extends IoTest {
    @Test
    public void testSinglesigImport() throws ImportException {
        Electrum electrum = new Electrum();
        Wallet wallet = electrum.importWallet(getInputStream("electrum-singlesig-wallet.json"), null);

        Assertions.assertEquals(PolicyType.SINGLE_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2SH_P2WPKH, wallet.getScriptType());
        Assertions.assertEquals(1, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("sh(wpkh(trezortest))", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertEquals("ab543c67", wallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/49'/0'/0'", wallet.getKeystores().get(0).getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("xpub6FFEQVG6QR28chQzgSJ7Gjx5j5BGLkCMgZ9bc41YJCXfwYiCKUQdcwm4Fe1stvzRjosz5udMedYZFRL56AeZXCsiVmnVUysio4jkAKTukmN", wallet.getKeystores().get(0).getExtendedPublicKey().toString());
        Assertions.assertTrue(wallet.isValid());
    }

    @Test
    public void testSinglesigExport() throws ImportException, ExportException, IOException {
        Electrum electrum = new Electrum();
        byte[] walletBytes = ByteStreams.toByteArray(getInputStream("electrum-singlesig-wallet.json"));
        Wallet wallet = electrum.importWallet(new ByteArrayInputStream(walletBytes), null);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        electrum.exportWallet(wallet, baos, null);

        wallet = electrum.importWallet(new ByteArrayInputStream(baos.toByteArray()), null);
        Assertions.assertTrue(wallet.isValid());
        Assertions.assertEquals(PolicyType.SINGLE_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2SH_P2WPKH, wallet.getScriptType());
        Assertions.assertEquals(1, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("sh(wpkh(trezortest))", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertEquals("ab543c67", wallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/49'/0'/0'", wallet.getKeystores().get(0).getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("xpub6FFEQVG6QR28chQzgSJ7Gjx5j5BGLkCMgZ9bc41YJCXfwYiCKUQdcwm4Fe1stvzRjosz5udMedYZFRL56AeZXCsiVmnVUysio4jkAKTukmN", wallet.getKeystores().get(0).getExtendedPublicKey().toString());
    }

    @Test
    public void testMultisigImport() throws ImportException {
        Network.set(Network.TESTNET);
        Electrum electrum = new Electrum();
        Wallet wallet = electrum.importWallet(getInputStream("electrum-multisig-wallet.json"), null);

        Assertions.assertEquals(PolicyType.MULTI_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2SH_P2WSH, wallet.getScriptType());
        Assertions.assertEquals(2, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("sh(wsh(sortedmulti(2,coldcard6ba6cfd,coldcard747b698,coldcard7bb026b,coldcard0f05694)))", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertEquals("6ba6cfd0", wallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/48'/1'/0'/1'", wallet.getKeystores().get(0).getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("tpubDFcrvj5n7gyatVbr8dHCUfHT4CGvL8hREBjtxc4ge7HZgqNuPhFimPRtVg6fRRwfXiQthV9EBjNbwbpgV2VoQeL1ZNXoAWXxP2L9vMtRjax", wallet.getKeystores().get(0).getExtendedPublicKey().toString());
        Assertions.assertEquals("7bb026be", wallet.getKeystores().get(2).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/48'/1'/0'/1'", wallet.getKeystores().get(2).getKeyDerivation().getDerivationPath());
        Assertions.assertTrue(wallet.isValid());
    }

    @Test
    public void testMultisigImportMixedScriptTypes() throws IOException {
        Network.set(Network.TESTNET);
        String text = new String(ByteStreams.toByteArray(getInputStream("electrum-multisig-wallet.json")), StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("Upub\\w+").matcher(text);
        Assertions.assertTrue(matcher.find());
        String key = matcher.group();
        String mixed = text.replace(key, ExtendedKey.fromDescriptor(key).toString(ExtendedKey.Header.Vpub));
        Assertions.assertThrows(ImportException.class, () -> new Electrum().importWallet(new ByteArrayInputStream(mixed.getBytes(StandardCharsets.UTF_8)), null));
    }

    @Test
    public void testMultisigImportExtraCosigner() {
        Network.set(Network.TESTNET);
        Electrum electrum = new Electrum();
        Assertions.assertThrows(ImportException.class, () -> electrum.importWallet(getInputStream("electrum-multisig-wallet-extrakey.json"), null));
    }

    @Test
    public void testMultisigExport() throws ImportException, ExportException, IOException {
        Network.set(Network.TESTNET);
        Electrum electrum = new Electrum();
        byte[] walletBytes = ByteStreams.toByteArray(getInputStream("electrum-multisig-wallet.json"));
        Wallet wallet = electrum.importWallet(new ByteArrayInputStream(walletBytes), null);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        electrum.exportWallet(wallet, baos, null);

        wallet = electrum.importWallet(new ByteArrayInputStream(baos.toByteArray()), null);
        Assertions.assertTrue(wallet.isValid());
        Assertions.assertEquals(PolicyType.MULTI_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2SH_P2WSH, wallet.getScriptType());
        Assertions.assertEquals(2, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("sh(wsh(sortedmulti(2,coldcard6ba6cfd,coldcard747b698,coldcard7bb026b,coldcard0f05694)))", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertEquals("6ba6cfd0", wallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/48'/1'/0'/1'", wallet.getKeystores().get(0).getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("tpubDFcrvj5n7gyatVbr8dHCUfHT4CGvL8hREBjtxc4ge7HZgqNuPhFimPRtVg6fRRwfXiQthV9EBjNbwbpgV2VoQeL1ZNXoAWXxP2L9vMtRjax", wallet.getKeystores().get(0).getExtendedPublicKey().toString());
        Assertions.assertEquals("7bb026be", wallet.getKeystores().get(2).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/48'/1'/0'/1'", wallet.getKeystores().get(2).getKeyDerivation().getDerivationPath());
    }

    @Test
    public void testEncryptedImport() throws ImportException, IOException {
        Electrum electrum = new Electrum();
        byte[] walletBytes = ByteStreams.toByteArray(getInputStream("electrum-encrypted"));
        Wallet wallet = electrum.importWallet(new ByteArrayInputStream(walletBytes), "pass");

        Assertions.assertTrue(wallet.isValid());
        Assertions.assertEquals(PolicyType.SINGLE_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2WPKH, wallet.getScriptType());
        Assertions.assertEquals(1, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("wpkh(electrum)", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertEquals("f881eac5", wallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/0'", wallet.getKeystores().get(0).getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("xpub69iSRreMB6fu24sU8Tdxv7yYGqzPkDwPkwqUfKJTxW3p8afW7XvTewVCapuX3dQjdD197iF65WcjYaNpFbwWT3RyuZ1KJ3ToJNVWKWyAJ6f", wallet.getKeystores().get(0).getExtendedPublicKey().toString());
    }

    @Test
    public void testEncryptedImportInvalidPassword() throws IOException {
        Electrum electrum = new Electrum();
        byte[] walletBytes = ByteStreams.toByteArray(getInputStream("electrum-encrypted"));

        ImportException importException = Assertions.assertThrows(ImportException.class, () -> electrum.importWallet(new ByteArrayInputStream(walletBytes), "wrong"));
        //FileImportPane reports "Invalid wallet password" by unwrapping this cause - dropping it degrades the message to a generic import error
        Assertions.assertInstanceOf(InvalidPasswordException.class, importException.getCause());
    }

    @Test
    public void testSinglesigSeedExport() throws ImportException, ExportException, IOException, MnemonicException {
        Electrum electrum = new Electrum();
        byte[] walletBytes = ByteStreams.toByteArray(getInputStream("electrum-singlesig-seed-wallet.json"));
        Wallet wallet = electrum.importWallet(new ByteArrayInputStream(walletBytes), null);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        electrum.exportWallet(wallet, baos, null);
        Assertions.assertEquals("e14c40c638e2c83d1f20e5ee9cd744bc2ba1ef64fa939926f3778fc8735e891f56852f687b32bbd044f272d2831137e3eeba61fd1f285fa73dcc97d9f2be3cd1", Utils.bytesToHex(wallet.getKeystores().get(0).getSeed().getSeedBytes()));

        wallet = electrum.importWallet(new ByteArrayInputStream(baos.toByteArray()), null);
        Assertions.assertTrue(wallet.isValid());
        Assertions.assertEquals(PolicyType.SINGLE_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2WPKH, wallet.getScriptType());
        Assertions.assertEquals(1, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("wpkh(electrum)", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertEquals("59c5474f", wallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/0'", wallet.getKeystores().get(0).getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("xpub68YmVxWbxqjpxbUqqaPrgkBQPBSJuq6gEaL22uuytSEojtS2x5eLPN2uspUuyigtnMkoHrFSF1KwoXPwjzuaUjErUwztxfHquAwuaQhSd9J", wallet.getKeystores().get(0).getExtendedPublicKey().toString());
        Assertions.assertEquals(wallet.getKeystores().get(0).getSeed().getMnemonicString().asString(), "coach fan denial rifle frost rival join install one wasp cool antique");
        Assertions.assertEquals("e14c40c638e2c83d1f20e5ee9cd744bc2ba1ef64fa939926f3778fc8735e891f56852f687b32bbd044f272d2831137e3eeba61fd1f285fa73dcc97d9f2be3cd1", Utils.bytesToHex(wallet.getKeystores().get(0).getSeed().getSeedBytes()));
    }

    @AfterEach
    public void tearDown() throws Exception {
        Network.set(null);
    }

    private static final String XPUB = "xpub6FFEQVG6QR28chQzgSJ7Gjx5j5BGLkCMgZ9bc41YJCXfwYiCKUQdcwm4Fe1stvzRjosz5udMedYZFRL56AeZXCsiVmnVUysio4jkAKTukmN";

    private static JsonObject exportJson(Wallet wallet) throws ExportException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        new Electrum().exportWallet(wallet, baos, null);
        return JsonParser.parseString(baos.toString(StandardCharsets.UTF_8)).getAsJsonObject();
    }

    @Test
    public void testExportKeyOrigins() throws Exception {
        Wallet singlesig = OutputDescriptor.getOutputDescriptor("wpkh([ab543c67/84h/0h/0h]" + XPUB + "/<0;1>/*)").toWallet();
        singlesig.getKeystores().getFirst().setKeyDerivation(new KeyDerivation("ab543c67", "84H/0H/0H"));
        JsonObject keystore = exportJson(singlesig).getAsJsonObject("keystore");
        Assertions.assertEquals("m/84'/0'/0'", keystore.get("derivation").getAsString());
        Assertions.assertTrue(keystore.get("ckcc_xfp").getAsJsonPrimitive().isNumber());
        Assertions.assertEquals(0x673c54abL, keystore.get("ckcc_xfp").getAsLong());

        Network.set(Network.TESTNET);
        Wallet multisig = new Electrum().importWallet(getInputStream("electrum-multisig-wallet.json"), null);
        multisig.getKeystores().get(1).setKeyDerivation(new KeyDerivation("00000000", "m/48h/1h/0h/1h"));
        JsonObject json = exportJson(multisig);
        Assertions.assertEquals("6ba6cfd0", multisig.getKeystores().getFirst().getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(3503269483L, json.getAsJsonObject("x1/").get("ckcc_xfp").getAsLong());
        Assertions.assertNull(json.getAsJsonObject("x2/").get("ckcc_xfp"));
        Assertions.assertEquals("m/48'/1'/0'/1'", json.getAsJsonObject("x2/").get("derivation").getAsString());
    }

    @Test
    public void testExportP2shSeed() throws Exception {
        DeterministicSeed seed = new DeterministicSeed("abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about", "",
                0, DeterministicSeed.Type.BIP39);
        Keystore keystore = Keystore.fromSeed(seed, PolicyType.MULTI_HD, ScriptType.P2SH.getDefaultDerivation());
        Wallet wallet = OutputDescriptor.getOutputDescriptor("sh(sortedmulti(1,[73c5da0a/45h]" + keystore.getExtendedPublicKey()
                + "/<0;1>/*,[ab543c67/45h]" + XPUB + "/<0;1>/*))").toWallet();
        wallet.getKeystores().set(0, keystore);
        String xprv = exportJson(wallet).getAsJsonObject("x1/").get("xprv").getAsString();
        Assertions.assertTrue(xprv.startsWith("xprv"));
        Assertions.assertEquals(keystore.getExtendedPrivateKey(), ExtendedKey.fromDescriptor(xprv));
    }

    @Test
    public void testExportUnsupportedScriptTypes() {
        for(String descriptor : List.of("pk([ab543c67/44h/0h/0h]" + XPUB + "/<0;1>/*)", "tr([ab543c67/86h/0h/0h]" + XPUB + "/<0;1>/*)")) {
            Wallet wallet = OutputDescriptor.getOutputDescriptor(descriptor).toWallet();
            Assertions.assertFalse(new Electrum().isWalletExportSupported(wallet), descriptor);
            Assertions.assertThrows(ExportException.class, () -> exportJson(wallet), descriptor);
        }
    }
}
