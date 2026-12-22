package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.OutputDescriptor;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class WalletFormatsTest {
    private static final String KEY1 = "tpubDFH9dgzveyD8zTbPUFuLrGmCydNvxehyNdUXKJAQN8x4aZ4j6UZqGfnqFrD4NqyaTVGKbvEW54tsvPTK2UoSbCC1PJY8iCNiwTL3RWZEheQ";
    private static final String KEY2 = "tpubDFPtPArj4GzBEFHohegg1Xatrc1Fi9oSox5LzuSRX91miwQxuUrEpBxpvDRsmZYJKYFhgdK3UStsjC8JKXfUbMinjFqiEM4uNwzVaCaHpys";
    private static final String KEY3 = "tpubDEfobrrtptRTbKf4gysDhoabneABDTAcdj3Vbn4XwPsLE2pmqpizSPRG6zHsbAMuiSgWmWPsYCLHTKTPpyrGJ5rAoTpKoQNZcxodiPf2tSJ";
    private static final String MULTISIG = getMultisig("48h/1h/0h/2h", "/<0;1>/*");

    private static String getMultisig(String path, String chain) {
        return "wsh(sortedmulti(2,[73c5da0a/" + path + "]" + KEY1 + chain + ",[3f635a63/" + path + "]" + KEY2 + chain + ",[b8688df1/" + path + "]" + KEY3 + chain + "))";
    }

    private static String getSinglesig(String path) {
        return "[73c5da0a/" + path + "]" + KEY1 + "/<0;1>/*";
    }

    @BeforeEach
    public void setUp() {
        Network.set(Network.TESTNET);
    }

    @AfterEach
    public void tearDown() {
        Network.set(null);
    }

    private static Wallet importText(WalletImport walletImport, String text) throws ImportException {
        return walletImport.importWallet(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), null);
    }

    private static void assertSameWallet(Wallet expected, Wallet wallet, String message) {
        Assertions.assertEquals(OutputDescriptor.getOutputDescriptor(expected).toString(), OutputDescriptor.getOutputDescriptor(wallet).toString(), message);
        Assertions.assertEquals(getFirstAddress(expected), getFirstAddress(wallet), message);
    }

    private static String getFirstAddress(Wallet wallet) {
        return wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator().next().getAddress().toString();
    }

    @Test
    public void exportImport() throws Exception {
        for(String descriptor : List.of(MULTISIG, "sh(" + getMultisig("48h/1h/0h/1h", "/<0;1>/*") + ")", getMultisig("45h", "/<0;1>/*").substring(1),
                MULTISIG.replace("3f635a63/48h/1h/0h", "3f635a63/48h/1h/7h"), "wpkh(" + getSinglesig("84h/1h/0h") + ")", "sh(wpkh(" + getSinglesig("49h/1h/0h") + "))",
                "pkh(" + getSinglesig("44h/1h/0h") + ")", "tr(" + getSinglesig("86h/1h/0h") + ")")) {
            Wallet wallet = OutputDescriptor.getOutputDescriptor(descriptor).toWallet();
            for(String name : List.of("Vault", "Vault: 2 of 3 #1", "\u91D1\u5EAB", "wsh(old): x")) {
                wallet.setName(name);
                List<WalletExport> formats = wallet.getPolicyType() == PolicyType.MULTI_HD ? List.of(new Descriptor(), new SpecterDesktop(), new Bip129(), new ColdcardMultisig(),
                        new PassportMultisig(), new KeystoneMultisig(), new JadeMultisig(), new BlueWalletMultisig(), new CoboVaultMultisig(),
                        new CaravanMultisig(), new Electrum()) :
                        List.of(new Descriptor(), new SpecterDesktop(), new Electrum());
                for(WalletExport format : formats) {
                    String message = format.getName() + " " + wallet.getScriptType() + " " + name;
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    if(format instanceof Electrum && wallet.getScriptType() == ScriptType.P2TR) {
                        Assertions.assertThrows(ExportException.class, () -> format.exportWallet(wallet, baos, null), message);
                        continue;
                    }
                    format.exportWallet(wallet, baos, null);
                    assertSameWallet(wallet, ((WalletImport)format).importWallet(new ByteArrayInputStream(baos.toByteArray()), null), message);
                }
            }
        }
    }

    @Test
    public void importSetupFiles() throws Exception {
        Wallet expected = OutputDescriptor.getOutputDescriptor(MULTISIG).toWallet();
        String path = "m/48'/1'/0'/2'";
        String keys = "73C5DA0A: " + KEY1 + "\n3F635A63: " + KEY2 + "\nB8688DF1: " + KEY3 + "\n";
        String keysWithPaths = "Derivation: " + path + "\n73c5da0a: " + KEY1 + "\n\nDerivation: " + path + "\n3f635a63: " + KEY2 + "\n\nDerivation: " + path +
                "\nb8688df1: " + KEY3 + "\n";
        for(String text : List.of(
                "# Coldcard Multisig setup file (exported from 73C5DA0A)\n#\nName: Test\nPolicy: 2 of 3\nFormat: P2WSH\n\nDerivation: " + path + "\n\n" + keys,
                "# Exported from Nunchuk\nName: Test\nPolicy: 2 of 3\nFormat: P2WSH\n\n" + keysWithPaths,
                "# Coldcard Multisig setup file (exported from @caravan/wallets)\n# https://github.com/caravan-bitcoin/caravan/packages/caravan-wallets\n" +
                        "# v1.0.0\n#\nName: Test\nPolicy: 2 of 3\nFormat: P2WSH\n\n" + keysWithPaths,
                "# BlueWallet Multisig setup file\n# this file contains only public keys and is safe to\n# distribute among cosigners\n" +
                        "#\nName: Test\nPolicy: 2 of 3\nFormat: P2WSH\n\n" + keysWithPaths.replace("Derivation", "# derivation"),
                "# Exported by Blockstream Jade\nName: Test\nPolicy: 2 of 3\nFormat: P2WSH\nDerivation: " + path + "\n" + keys,
                "Name: Test\nPolicy: 2 of 3\nFormat: P2WSH\nSorted: True\nDerivation: " + path + "\n" + keys)) {
            assertSameWallet(expected, importText(new ColdcardMultisig(), text), text);
        }
    }

    @Test
    public void importDescriptorFiles() throws Exception {
        Wallet expected = OutputDescriptor.getOutputDescriptor(MULTISIG).toWallet();
        String receive = getMultisig("48h/1h/0h/2h", "/0/*");
        String change = getMultisig("48h/1h/0h/2h", "/1/*");
        String indented = receive.replace("sortedmulti(2,", "sortedmulti(\n\t# 2 of 3 (threshold)\n\t2,\n\t# 73C5DA0A (m/48h/1h/0h/2h)\n\t")
                .replace(",[", ",\n\t[").replace("))", "\n))");
        for(String text : List.of("# Coldcard descriptor export\n# order of keys in the descriptor does not matter, will be sorted before creating script (BIP-67)\n" +
                        "# native segwit - p2wsh\n" + indented,
                "External: " + receive + "\n\nInternal: " + change, receive.replace("sortedmulti", "multi") + "\n" + change)) {
            assertSameWallet(expected, importText(new Descriptor(), text), text);
        }

        String address = getFirstAddress(expected);
        assertSameWallet(expected, importText(new Bip129(), "BSMS 1.0\n" + receive.replace("/0/*", "/**") + "\nNo path restrictions\n" + address), "Nunchuk");
    }
}
