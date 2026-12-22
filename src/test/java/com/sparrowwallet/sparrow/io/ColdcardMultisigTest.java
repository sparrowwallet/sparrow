package com.sparrowwallet.sparrow.io;

import com.google.common.io.ByteStreams;
import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public class ColdcardMultisigTest extends IoTest {
    @Test
    public void importKeystore1() throws ImportException {
        Network.set(Network.TESTNET);
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        Keystore keystore = ccMultisig.getKeystore(PolicyType.MULTI_HD, ScriptType.P2SH_P2WSH, getInputStream("cc-multisig-keystore-1.json"), null);
        Assertions.assertEquals("Coldcard", keystore.getLabel());
        Assertions.assertEquals("m/48'/1'/0'/1'", keystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("0f056943", keystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(ExtendedKey.fromDescriptor("Upub5T4XUooQzDXL58NCHk8ZCw9BsRSLCtnyHeZEExAq1XdnBFXiXVrHFuvvmh3TnCR7XmKHxkwqdACv68z7QKT1vwru9L1SZSsw8B2fuBvtSa6"), keystore.getExtendedPublicKey());
        Assertions.assertTrue(keystore.isValid());
    }

    @Test
    public void importKeystore1IncorrectScriptType() throws ImportException {
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        Assertions.assertThrows(ImportException.class, () -> ccMultisig.getKeystore(PolicyType.MULTI_HD, ScriptType.P2SH_P2WPKH, getInputStream("cc-multisig-keystore-1.json"), null));
    }

    @Test
    public void importKeystore2() throws ImportException {
        Network.set(Network.TESTNET);
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        Keystore keystore = ccMultisig.getKeystore(PolicyType.MULTI_HD, ScriptType.P2SH, getInputStream("cc-multisig-keystore-2.json"), null);
        Assertions.assertEquals("Coldcard", keystore.getLabel());
        Assertions.assertEquals("m/45'", keystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("6ba6cfd0", keystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(ExtendedKey.fromDescriptor("tpubD9429UXFGCTKJ9NdiNK4rC5ygqSUkginycYHccqSg5gkmyQ7PZRHNjk99M6a6Y3NY8ctEUUJvCu6iCCui8Ju3xrHRu3Ez1CKB4ZFoRZDdP9"), keystore.getExtendedPublicKey());
        Assertions.assertTrue(keystore.isValid());
    }

    @Test
    public void importKeystore2b() throws ImportException {
        Network.set(Network.TESTNET);
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        Keystore keystore = ccMultisig.getKeystore(PolicyType.MULTI_HD, ScriptType.P2WSH, getInputStream("cc-multisig-keystore-2.json"), null);
        Assertions.assertEquals("Coldcard", keystore.getLabel());
        Assertions.assertEquals("m/48'/1'/0'/2'", keystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("6ba6cfd0", keystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(ExtendedKey.fromDescriptor("Vpub5nUnvPehg1VYQh13dGznx1P9moac3SNUrn3qhU9r85RhXabYbSSBNsNNwyR7akozAZJw1SZmRRjry1zY8PWMuw8Ga1vQZ5qzPjKyTDQwtzs"), keystore.getExtendedPublicKey());
        Assertions.assertTrue(keystore.isValid());
    }

    @Test
    public void importKeystoreWrongNetwork() {
        Network.set(Network.MAINNET);
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        ImportException e = Assertions.assertThrows(ImportException.class, () -> ccMultisig.getKeystore(PolicyType.MULTI_HD, ScriptType.P2WSH, getInputStream("cc-multisig-keystore-2.json"), null));
        Assertions.assertTrue(e.getCause().getMessage().contains("mainnet"));
    }

    @Test
    public void importWallet1() throws ImportException {
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        Wallet wallet = ccMultisig.importWallet(getInputStream("cc-multisig-export-1.txt"), null);
        Assertions.assertEquals("CC-2-of-4", wallet.getName());
        Assertions.assertEquals(PolicyType.MULTI_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2WSH, wallet.getScriptType());
        Assertions.assertEquals(2, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("wsh(sortedmulti(2,coldcard1,coldcard2,coldcard3,coldcard4))", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertTrue(wallet.isValid());
    }

    private Wallet importEdited(String find, String replace) throws Exception {
        return importEdited("cc-multisig-export-1.txt", find, replace);
    }

    private Wallet importEdited(String resource, String find, String replace) throws Exception {
        String original = new String(ByteStreams.toByteArray(getInputStream(resource)), StandardCharsets.UTF_8);
        Assertions.assertTrue(original.contains(find));
        return new ColdcardMultisig().importWallet(new ByteArrayInputStream(original.replace(find, replace).getBytes(StandardCharsets.UTF_8)), null);
    }

    @Test
    public void importWalletPolicyVariants() throws Exception {
        Assertions.assertEquals(2, importEdited("Policy: 2 of 4", "policy: 2 of 4").getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals(2, importEdited("\n", "\r\n").getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertThrows(ImportException.class, () -> importEdited("Policy: 2 of 4", "Policy: 1 of 4\npolicy: 2 of 4"));
        Assertions.assertThrows(ImportException.class, () -> importEdited("Policy: 2 of 4", "Policy: 2 of 4\n# note\rPolicy: 1 of 4"));
        Assertions.assertThrows(ImportException.class, () -> importEdited("Policy: 2 of 4", "Policy: 1 2of 4"));
        Assertions.assertThrows(ImportException.class, () -> importEdited("Policy: 2 of 4", "Policy: \uFF11 of 4"));
        Assertions.assertThrows(ImportException.class, () -> importEdited("Format: P2WSH", "Format: P2WSH\nFormat: P2SH"));
    }

    @Test
    public void importWalletRefusesExtendedPrivateKey() {
        String xpub = "xpub6FMGmJccz6dqLo9TMmXYPpZ7HUDm71RHHSTXqTUgkyP9TZmF2uexoB7qttEBtHaotopPwfAVfKfwmdEjCGabVpND1m7ix2AW2LxPuNfLZhi";
        String xprv = "xprv9uHRZZhk6KAJC1avXpDAp4MDc3sQKNxDiPvvkX8Br5ngLNv1TxvUxt4cV1rGL5hj6KCesnDYUhd7oWgT11eZG7XnxHrnYeSvkzY7d2bhkJ7";
        ImportException e = Assertions.assertThrows(ImportException.class, () -> importEdited(xpub, xprv));
        Throwable cause = e.getCause() == null ? e : e.getCause();
        Assertions.assertTrue(cause.getMessage().contains("extended private key"));
    }

    @Test
    public void importWallet2() throws ImportException {
        Network.set(Network.TESTNET);
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        Wallet wallet = ccMultisig.importWallet(getInputStream("cc-multisig-export-2.txt"), null);
        Assertions.assertEquals("CC-2-of-4", wallet.getName());
        Assertions.assertEquals(PolicyType.MULTI_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2SH_P2WSH, wallet.getScriptType());
        Assertions.assertEquals(2, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("sh(wsh(sortedmulti(2,coldcard1,coldcard2,coldcard3,coldcard4)))", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertTrue(wallet.isValid());
    }

    @Test
    public void importWallet2FormatVariants() throws Exception {
        Network.set(Network.TESTNET);
        for(String format : new String[] {"P2SH-P2WSH", "p2sh-p2wsh", "p2wsh-p2sh"}) {
            Wallet wallet = importEdited("cc-multisig-export-2.txt", "Format: P2WSH-P2SH", "Format: " + format);
            Assertions.assertEquals(ScriptType.P2SH_P2WSH, wallet.getScriptType());
            Assertions.assertTrue(wallet.isValid());
        }

        Assertions.assertThrows(ImportException.class, () -> importEdited("cc-multisig-export-2.txt", "Format: P2WSH-P2SH", "Format: P2SH-P2WPKH"));
    }

    @Test
    public void importWalletMultiDeriv() throws ImportException {
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        Wallet wallet = ccMultisig.importWallet(getInputStream("cc-multisig-export-multideriv.txt"), null);
        Assertions.assertEquals("el-CC-3-of-3-sb-2", wallet.getName());
        Assertions.assertEquals(PolicyType.MULTI_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2WSH, wallet.getScriptType());
        Assertions.assertEquals(3, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("wsh(sortedmulti(3,coldcard1,coldcard2,coldcard3))", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertEquals("06b57041", wallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/48'/0'/0'/2'", wallet.getKeystores().get(0).getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("xpub6EfEGa5isJbQFSswM5Uptw5BSq2Td1ZDJr3QUNUcMySpC7itZ3ccypVHtLPnvMzKQ2qxrAgH49vhVxRcaQLFbixAVRR8RACrYTp88Uv9h8Z", wallet.getKeystores().get(0).getExtendedPublicKey().toString());
        Assertions.assertEquals("ca9a2b19", wallet.getKeystores().get(2).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/47'/0'/0'/1'", wallet.getKeystores().get(2).getKeyDerivation().getDerivationPath());
        Assertions.assertTrue(wallet.isValid());
    }

    @Test
    public void importWalletMissingPolicy() {
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        Assertions.assertThrows(ImportException.class, () -> ccMultisig.importWallet(getInputStream("cc-multisig-export-nopolicy.txt"), null));
    }

    @Test
    public void importWalletMissingCosigner() {
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        Assertions.assertThrows(ImportException.class, () -> ccMultisig.importWallet(getInputStream("cc-multisig-export-missingkey.txt"), null));
    }

    @Test
    public void exportWallet1() throws ImportException, ExportException, IOException {
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        byte[] walletBytes = ByteStreams.toByteArray(getInputStream("cc-multisig-export-1.txt"));
        Wallet wallet = ccMultisig.importWallet(new ByteArrayInputStream(walletBytes), null);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ccMultisig.exportWallet(wallet, baos, null);
        byte[] exportedBytes = baos.toByteArray();
        String original = new String(walletBytes);
        String exported = new String(exportedBytes);
        Assertions.assertEquals(original.replaceAll("created on [0-9A-F]+", ""), exported.replace("created by Sparrow", ""));
    }

    @Test
    public void exportWalletMultiDeriv() throws ImportException, ExportException, IOException {
        ColdcardMultisig ccMultisig = new ColdcardMultisig();
        byte[] walletBytes = ByteStreams.toByteArray(getInputStream("cc-multisig-export-multideriv.txt"));
        Wallet wallet = ccMultisig.importWallet(new ByteArrayInputStream(walletBytes), null);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ccMultisig.exportWallet(wallet, baos, null);
        byte[] exportedBytes = baos.toByteArray();
        String original = new String(walletBytes);
        String exported = new String(exportedBytes);
        Assertions.assertEquals(original.replaceAll("Exported from Electrum", ""), exported.replace("Coldcard Multisig setup file (created by Sparrow)\n#", ""));
    }

    private static final String XPUB = "xpub6FMGmJccz6dqLo9TMmXYPpZ7HUDm71RHHSTXqTUgkyP9TZmF2uexoB7qttEBtHaotopPwfAVfKfwmdEjCGabVpND1m7ix2AW2LxPuNfLZhi";

    @Test
    public void importWalletLabels() throws Exception {
        for(String label : new String[] {"Policy : 2 of 4", "Policy\t: 2 of 4", "Policy\u00A0: 2 of 4", "Policy: 2 of 4\nCreated : today", "Policy: 2 of 4\n0F056943 : " + XPUB,
                "Policy: 2 of 4\n# derivation : m/48'/0'/7'/2'", "Policy: 2 of 4\n# Derivation\u00A0: m/48'/0'/7'/2'"}) {
            ImportException e = Assertions.assertThrows(ImportException.class, () -> importEdited("Policy: 2 of 4", label), label);
            Assertions.assertTrue(e.getCause().getMessage().contains("space before the colon"), e.getCause().getMessage());
        }
        for(String line : new String[] {XPUB, "Key: " + XPUB, "0F05694: " + XPUB, XPUB + " # note: x"}) {
            ImportException e = Assertions.assertThrows(ImportException.class, () -> importEdited("Policy: 2 of 4", "Policy: 2 of 4\n" + line), line);
            Assertions.assertTrue(e.getCause().getMessage().contains("not labelled with a master fingerprint"), e.getCause().getMessage());
            Assertions.assertFalse(e.getCause().getMessage().contains(XPUB));
        }
        for(String line : new String[] {"-----", "Created: 2026-01-01", "# note : x", "# 0F056943: " + XPUB, "Sorted: True", "seed: abandon abandon about", "Kept in the safe"}) {
            Wallet wallet = importEdited("Policy: 2 of 4", "Policy: 2 of 4\n" + line);
            Assertions.assertEquals(2, wallet.getDefaultPolicy().getNumSignaturesRequired(), line);
            Assertions.assertEquals(4, wallet.getKeystores().size(), line);
        }
        Assertions.assertEquals(4, importEdited("# Coldcard", "\uFEFF# Coldcard").getKeystores().size());
    }

    @Test
    public void importWalletUnsorted() {
        ImportException e = Assertions.assertThrows(ImportException.class, () -> importEdited("Policy: 2 of 4", "Policy: 2 of 4\nSorted: False"));
        Assertions.assertTrue(e.getCause().getMessage().contains("does not sort its keys"));
    }

    @Test
    public void importWalletCommentedDerivation() throws Exception {
        String original = new String(ByteStreams.toByteArray(getInputStream("cc-multisig-export-multideriv.txt")), StandardCharsets.UTF_8);
        Wallet wallet = importEdited("cc-multisig-export-multideriv.txt", "Derivation:", "# derivation:");
        Wallet expected = new ColdcardMultisig().importWallet(new ByteArrayInputStream(original.getBytes(StandardCharsets.UTF_8)), null);
        for(int i = 0; i < expected.getKeystores().size(); i++) {
            Assertions.assertEquals(expected.getKeystores().get(i).getKeyDerivation(), wallet.getKeystores().get(i).getKeyDerivation());
        }
    }

    @AfterEach
    public void tearDown() throws Exception {
        Network.set(null);
    }
}
