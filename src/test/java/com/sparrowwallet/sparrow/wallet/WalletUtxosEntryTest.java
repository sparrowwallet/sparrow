package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.TestHome;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static com.sparrowwallet.sparrow.net.NestedWalletHistoryTest.nestedWallet;
import static com.sparrowwallet.sparrow.net.NestedWalletHistoryTest.softwareWallet;
import static com.sparrowwallet.sparrow.wallet.WalletTransactionsEntryTest.receive;
import static com.sparrowwallet.sparrow.wallet.WalletTransactionsEntryTest.receiveNode;
import static com.sparrowwallet.sparrow.wallet.WalletTransactionsEntryTest.testWallet;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Whether a utxo's address public key is already onchain. A hashed output script hides the key until the address is first spent from,
 * while a taproot output script holds the key from the start.
 */
public class WalletUtxosEntryTest {
    private static final Sha256Hash SPENDING_TXID = Sha256Hash.wrap("0000000000000000000000000000000000000000000000000000000000000002");
    private static final int HEIGHT = 850000;

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    @BeforeAll
    public static void setup() {
        //Isolate Config.get(), which the dust calculation reads, from the developer's config
        testHome = TestHome.use(tempHome);
        Network.set(Network.MAINNET);
    }

    @AfterAll
    public static void tearDown() {
        testHome.restore();
        Network.set(null);
    }

    @Test
    public void addressNeverSpentFromIsHidden() {
        Wallet wallet = testWallet();
        receive(wallet, 0, 100000L);

        WalletUtxosEntry walletUtxosEntry = new WalletUtxosEntry(wallet);
        assertEquals(UtxoEntry.PublicKeyExposure.HIDDEN, exposureAt(walletUtxosEntry, 0));
    }

    @Test
    public void addressSpentFromIsExposed() {
        Wallet wallet = testWallet();
        BlockTransaction spent = receive(wallet, 0, 100000L);
        receive(wallet, 0, 200000L);
        receive(wallet, 1, 300000L);
        spend(wallet, 0, spent, HEIGHT);

        WalletUtxosEntry walletUtxosEntry = new WalletUtxosEntry(wallet);
        assertEquals(2, walletUtxosEntry.getChildren().size());
        assertEquals(UtxoEntry.PublicKeyExposure.SPENT_FROM, exposureAt(walletUtxosEntry, 0));
        assertEquals(UtxoEntry.PublicKeyExposure.HIDDEN, exposureAt(walletUtxosEntry, 1));
    }

    /**
     * An unconfirmed spend has already broadcast the public key
     */
    @Test
    public void mempoolSpendExposesTheAddress() {
        Wallet wallet = testWallet();
        BlockTransaction spent = receive(wallet, 0, 100000L);
        receive(wallet, 0, 200000L);
        spend(wallet, 0, spent, 0);

        WalletUtxosEntry walletUtxosEntry = new WalletUtxosEntry(wallet);
        assertEquals(UtxoEntry.PublicKeyExposure.SPENT_FROM, exposureAt(walletUtxosEntry, 0));
    }

    @Test
    public void wrappedSegwitAddressIsHiddenUntilSpentFrom() {
        Wallet wallet = testWallet(ScriptType.P2SH_P2WPKH);
        BlockTransaction spent = receive(wallet, 0, 100000L);
        receive(wallet, 0, 200000L);
        receive(wallet, 1, 300000L);
        spend(wallet, 0, spent, HEIGHT);

        WalletUtxosEntry walletUtxosEntry = new WalletUtxosEntry(wallet);
        assertEquals(UtxoEntry.PublicKeyExposure.SPENT_FROM, exposureAt(walletUtxosEntry, 0));
        assertEquals(UtxoEntry.PublicKeyExposure.HIDDEN, exposureAt(walletUtxosEntry, 1));
    }

    /**
     * Spending from a multisig address reveals the public keys of all its cosigners in the witness script
     */
    @Test
    public void multisigAddressIsHiddenUntilSpentFrom() throws Exception {
        Wallet wallet = multisigWallet();
        BlockTransaction spent = receive(wallet, 0, 100000L);
        receive(wallet, 0, 200000L);
        receive(wallet, 1, 300000L);
        spend(wallet, 0, spent, HEIGHT);

        WalletUtxosEntry walletUtxosEntry = new WalletUtxosEntry(wallet);
        assertEquals(UtxoEntry.PublicKeyExposure.SPENT_FROM, exposureAt(walletUtxosEntry, 0));
        assertEquals(UtxoEntry.PublicKeyExposure.HIDDEN, exposureAt(walletUtxosEntry, 1));
    }

    @Test
    public void taprootAddressIsExposedWithoutASpend() {
        Wallet wallet = testWallet(ScriptType.P2TR);
        receive(wallet, 0, 100000L);

        WalletUtxosEntry walletUtxosEntry = new WalletUtxosEntry(wallet);
        assertEquals(UtxoEntry.PublicKeyExposure.SCRIPT_TYPE, exposureAt(walletUtxosEntry, 0));
    }

    /**
     * A nested wallet's utxos are shown in the master wallet's table, and are judged by the nested wallet's own address history
     */
    @Test
    public void nestedWalletAddressSpentFromIsExposedInTheMasterTable() throws Exception {
        Wallet master = softwareWallet(1);
        Wallet nested = nestedWallet(master);
        nested.getNode(KeyPurpose.RECEIVE).fillToIndex(nested, 1);
        BlockTransaction spent = receive(nested, 0, 100000L);
        receive(nested, 0, 200000L);
        receive(nested, 1, 300000L);
        spend(nested, 0, spent, HEIGHT);

        WalletUtxosEntry walletUtxosEntry = new WalletUtxosEntry(master);
        assertEquals(2, walletUtxosEntry.getChildren().size());
        assertEquals(UtxoEntry.PublicKeyExposure.SPENT_FROM, exposureAt(walletUtxosEntry, 0));
        assertEquals(UtxoEntry.PublicKeyExposure.HIDDEN, exposureAt(walletUtxosEntry, 1));
    }

    @Test
    public void refreshMarksAnAddressSpentFromSinceTheModelWasBuilt() {
        Wallet wallet = testWallet();
        BlockTransaction spent = receive(wallet, 0, 100000L);
        receive(wallet, 0, 200000L);

        WalletUtxosEntry walletUtxosEntry = new WalletUtxosEntry(wallet);
        assertEquals(UtxoEntry.PublicKeyExposure.HIDDEN, exposureAt(walletUtxosEntry, 0));

        spend(wallet, 0, spent, HEIGHT);
        walletUtxosEntry.updateUtxos();
        assertEquals(1, walletUtxosEntry.getChildren().size());
        assertEquals(UtxoEntry.PublicKeyExposure.SPENT_FROM, exposureAt(walletUtxosEntry, 0));
    }

    private static Wallet multisigWallet() throws Exception {
        Wallet wallet = new Wallet("multisig");
        wallet.setPolicyType(PolicyType.MULTI_HD);
        wallet.setScriptType(ScriptType.P2WSH);
        wallet.getKeystores().add(softwareWallet(1).getKeystores().getFirst());
        wallet.getKeystores().add(softwareWallet(3).getKeystores().getFirst());
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.MULTI_HD, ScriptType.P2WSH, wallet.getKeystores(), 2));
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(wallet, 1);
        wallet.setStoredBlockHeight(HEIGHT);

        return wallet;
    }

    private static void spend(Wallet wallet, int index, BlockTransaction received, int spendHeight) {
        BlockTransactionHashIndex output = receiveNode(wallet, index).getTransactionOutputs().stream()
                .filter(txo -> txo.getHash().equals(received.getHash())).findFirst().orElseThrow();
        output.setSpentBy(new BlockTransactionHashIndex(SPENDING_TXID, spendHeight, received.getDate(), null, 0, output.getValue()));
    }

    private static UtxoEntry.PublicKeyExposure exposureAt(WalletUtxosEntry walletUtxosEntry, int index) {
        return walletUtxosEntry.getChildren().stream().map(UtxoEntry.class::cast).filter(entry -> entry.getNode().getIndex() == index)
                .map(entry -> entry.addressStatusProperty().get().getPublicKeyExposure()).findFirst().orElseThrow();
    }
}
