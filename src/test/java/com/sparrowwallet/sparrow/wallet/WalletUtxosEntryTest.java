package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.Network;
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
        spend(wallet, 0, spent);

        WalletUtxosEntry walletUtxosEntry = new WalletUtxosEntry(wallet);
        assertEquals(2, walletUtxosEntry.getChildren().size());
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

    @Test
    public void refreshMarksAnAddressSpentFromSinceTheModelWasBuilt() {
        Wallet wallet = testWallet();
        BlockTransaction spent = receive(wallet, 0, 100000L);
        receive(wallet, 0, 200000L);

        WalletUtxosEntry walletUtxosEntry = new WalletUtxosEntry(wallet);
        assertEquals(UtxoEntry.PublicKeyExposure.HIDDEN, exposureAt(walletUtxosEntry, 0));

        spend(wallet, 0, spent);
        walletUtxosEntry.updateUtxos();
        assertEquals(1, walletUtxosEntry.getChildren().size());
        assertEquals(UtxoEntry.PublicKeyExposure.SPENT_FROM, exposureAt(walletUtxosEntry, 0));
    }

    private static void spend(Wallet wallet, int index, BlockTransaction received) {
        BlockTransactionHashIndex output = receiveNode(wallet, index).getTransactionOutputs().stream()
                .filter(txo -> txo.getHash().equals(received.getHash())).findFirst().orElseThrow();
        output.setSpentBy(new BlockTransactionHashIndex(SPENDING_TXID, HEIGHT, received.getDate(), null, 0, output.getValue()));
    }

    private static UtxoEntry.PublicKeyExposure exposureAt(WalletUtxosEntry walletUtxosEntry, int index) {
        return walletUtxosEntry.getChildren().stream().map(UtxoEntry.class::cast).filter(entry -> entry.getNode().getIndex() == index)
                .map(entry -> entry.addressStatusProperty().get().getPublicKeyExposure()).findFirst().orElseThrow();
    }
}
