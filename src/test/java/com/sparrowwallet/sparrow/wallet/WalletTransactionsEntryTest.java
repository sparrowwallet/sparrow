package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.TestHome;
import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.sparrow.event.NewWalletTransactionsEvent;
import com.sparrowwallet.sparrow.event.WalletBlockHeightChangedEvent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which transaction entries follow the chain tip. Only an entry held in a wallet form's transactions model is shown, while a refresh builds an entry for every
 * transaction and keeps only those it does not already hold, so an entry that registered itself on construction left a subscriber behind on every refresh.
 */
public class WalletTransactionsEntryTest {
    private static final String TEST_XPUB = "xpub6BosfCnifzxcFwrSzQiqu2DBVTshkCXacvNsWGYJVVhhawA7d4R5WSWGFNbi8Aw6ZRc1brxMyWMzG3DSSSSoekkudhUd9yLb6qx39T9nMdj";
    private static final Sha256Hash FUNDING_TXID = Sha256Hash.wrap("0000000000000000000000000000000000000000000000000000000000000001");
    private static final int HEIGHT = 850000;

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    @BeforeAll
    public static void setup() {
        //Isolate Config.get(), which the balance calculation reads, from the developer's config
        testHome = TestHome.use(tempHome);
        Network.set(Network.MAINNET);
    }

    @AfterAll
    public static void tearDown() {
        testHome.restore();
        Network.set(null);
    }

    @Test
    public void entryHeldInTheModelFollowsTheTip() {
        Wallet wallet = testWallet();
        BlockTransaction received = receive(wallet, 0, 100000L);
        WalletTransactionsEntry walletTransactionsEntry = new WalletTransactionsEntry(wallet);
        walletTransactionsEntry.registerForConfirmations();

        try {
            TransactionEntry held = entryFor(walletTransactionsEntry, received);
            assertEquals(1, held.getConfirmations());
            advanceTip(wallet, HEIGHT + 1);
            assertEquals(2, held.getConfirmations());
        } finally {
            walletTransactionsEntry.unregisterForConfirmations();
        }
    }

    /**
     * The entries a refresh discards, those carrying a label change, and the balance chart's snapshot in the wallet summary are all built this way.
     */
    @Test
    public void entryBuiltOutsideTheModelDoesNotFollowTheTip() {
        Wallet wallet = testWallet();
        BlockTransaction received = receive(wallet, 0, 100000L);
        WalletTransactionsEntry walletTransactionsEntry = new WalletTransactionsEntry(wallet);

        TransactionEntry unheld = entryFor(walletTransactionsEntry, received);
        advanceTip(wallet, HEIGHT + 1);
        assertEquals(1, unheld.getConfirmations());
    }

    @Test
    public void entryRemovedFromTheModelStopsFollowingTheTip() {
        Wallet wallet = testWallet();
        BlockTransaction kept = receive(wallet, 0, 100000L);
        BlockTransaction dropped = receive(wallet, 1, 200000L);
        WalletTransactionsEntry walletTransactionsEntry = new WalletTransactionsEntry(wallet);
        walletTransactionsEntry.registerForConfirmations();

        try {
            TransactionEntry keptEntry = entryFor(walletTransactionsEntry, kept);
            TransactionEntry droppedEntry = entryFor(walletTransactionsEntry, dropped);

            receiveNode(wallet, 1).getTransactionOutputs().clear();
            walletTransactionsEntry.updateTransactions();
            assertFalse(walletTransactionsEntry.getChildren().contains(droppedEntry));

            advanceTip(wallet, HEIGHT + 1);
            assertEquals(1, droppedEntry.getConfirmations());
            assertEquals(2, keptEntry.getConfirmations());
        } finally {
            walletTransactionsEntry.unregisterForConfirmations();
        }
    }

    @Test
    public void entryAddedByARefreshFollowsTheTip() {
        Wallet wallet = testWallet();
        BlockTransaction existing = receive(wallet, 0, 100000L);
        WalletTransactionsEntry walletTransactionsEntry = new WalletTransactionsEntry(wallet);
        walletTransactionsEntry.registerForConfirmations();

        try {
            TransactionEntry existingEntry = entryFor(walletTransactionsEntry, existing);
            BlockTransaction added = receive(wallet, 1, 200000L);
            walletTransactionsEntry.updateTransactions();
            TransactionEntry addedEntry = entryFor(walletTransactionsEntry, added);
            assertEquals(existingEntry, entryFor(walletTransactionsEntry, existing));

            advanceTip(wallet, HEIGHT + 1);
            assertEquals(2, addedEntry.getConfirmations());
            assertEquals(2, entryFor(walletTransactionsEntry, existing).getConfirmations());
        } finally {
            walletTransactionsEntry.unregisterForConfirmations();
        }
    }

    /**
     * A transfer between two of the wallet's addresses arrives a node at a time, and until the node it was funded from has been updated the entry
     * holds what was received and not what was spent. It is not shown, counted in the balance or notified until it is complete.
     */
    @Test
    public void incompleteEntryIsLeftOutOfTheBalanceAndTheNotification() {
        Wallet wallet = testWallet();
        BlockTransaction funding = receive(wallet, 0, 100000L);
        WalletTransactionsEntry walletTransactionsEntry = new WalletTransactionsEntry(wallet);
        assertEquals(100000L, walletTransactionsEntry.getBalance());

        NotificationListener listener = new NotificationListener();
        EventManager.get().register(listener);
        try {
            //The receiving node has the transfer, while the funding node has yet to record its output as spent
            BlockTransaction transfer = transfer(wallet, funding, 1, 90000L);
            walletTransactionsEntry.updateTransactions();

            assertEquals(1, walletTransactionsEntry.getChildren().size());
            assertEquals(100000L, walletTransactionsEntry.getBalance());
            assertTrue(listener.events.isEmpty());

            //Arriving beside a complete entry, it is still not part of what that one is notified with
            BlockTransaction received = receive(wallet, 1, 200000L);
            walletTransactionsEntry.updateTransactions();

            assertEquals(2, walletTransactionsEntry.getChildren().size());
            assertEquals(300000L, walletTransactionsEntry.getBalance());
            assertEquals(1, listener.events.size());
            assertEquals(List.of(received), listener.events.getFirst().getBlockTransactions());
            assertEquals(200000L, listener.events.getFirst().getTotalValue());

            //The path that must keep working: once the funding node records the spend the entry is complete, and is shown at what it moved
            BlockTransactionHashIndex fundingOutput = receiveNode(wallet, 0).getTransactionOutputs().iterator().next();
            fundingOutput.setSpentBy(new BlockTransactionHashIndex(transfer.getHash(), HEIGHT, transfer.getDate(), null, 0, 100000L));
            walletTransactionsEntry.updateTransactions();

            assertEquals(3, walletTransactionsEntry.getChildren().size());
            assertEquals(290000L, walletTransactionsEntry.getBalance());
            assertEquals(2, listener.events.size());
            assertEquals(List.of(transfer), listener.events.getLast().getBlockTransactions());
            assertEquals(-10000L, listener.events.getLast().getTotalValue());
        } finally {
            EventManager.get().unregister(listener);
            walletTransactionsEntry.unregisterForConfirmations();
        }
    }

    /**
     * A model built from a wallet whose history already holds an incomplete transfer, as when the transactions tab is first opened, leaves it out the same way.
     */
    @Test
    public void incompleteEntryIsLeftOutOfANewModel() {
        Wallet wallet = testWallet();
        BlockTransaction funding = receive(wallet, 0, 100000L);
        BlockTransaction transfer = transfer(wallet, funding, 1, 90000L);
        WalletTransactionsEntry walletTransactionsEntry = new WalletTransactionsEntry(wallet);

        NotificationListener listener = new NotificationListener();
        EventManager.get().register(listener);
        try {
            assertEquals(1, walletTransactionsEntry.getChildren().size());
            assertEquals(100000L, walletTransactionsEntry.getBalance());

            //Once the funding node records the spend, a refresh adds the entry at what it moved, and a new model includes it
            BlockTransactionHashIndex fundingOutput = receiveNode(wallet, 0).getTransactionOutputs().iterator().next();
            fundingOutput.setSpentBy(new BlockTransactionHashIndex(transfer.getHash(), HEIGHT, transfer.getDate(), null, 0, 100000L));
            walletTransactionsEntry.updateTransactions();

            assertEquals(2, walletTransactionsEntry.getChildren().size());
            assertEquals(90000L, walletTransactionsEntry.getBalance());
            assertEquals(1, listener.events.size());
            assertEquals(List.of(transfer), listener.events.getFirst().getBlockTransactions());

            WalletTransactionsEntry rebuilt = new WalletTransactionsEntry(wallet);
            assertEquals(2, rebuilt.getChildren().size());
            assertEquals(90000L, rebuilt.getBalance());
        } finally {
            EventManager.get().unregister(listener);
            walletTransactionsEntry.unregisterForConfirmations();
        }
    }

    /**
     * Whether a transaction spends only the wallet's outputs, which decides whether its fee can be increased, is answered from the entry's input children
     * rather than from all of the wallet's outputs. It must agree with the wallet's own answer for a receive, a transfer between the wallet's addresses, and a
     * transaction that spends the wallet's output together with another.
     */
    @Test
    public void entryAgreesWithTheWalletOnWhetherAllInputsAreFromTheWallet() {
        Wallet wallet = testWallet();
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(wallet, 4);
        BlockTransaction first = receive(wallet, 0, 100000L);
        BlockTransaction second = receive(wallet, 1, 50000L);

        //Spends two of the wallet's outputs
        BlockTransaction transfer = spend(wallet, List.of(first, second), null, 2, 140000L);
        //Spends one of the wallet's outputs and one that is not
        BlockTransaction third = receive(wallet, 3, 70000L);
        BlockTransaction mixed = spend(wallet, List.of(third), FUNDING_TXID, 4, 60000L);

        WalletTransactionsEntry walletTransactionsEntry = new WalletTransactionsEntry(wallet);
        for(BlockTransaction blockTransaction : List.of(first, second, transfer, third, mixed)) {
            TransactionEntry entry = entryFor(walletTransactionsEntry, blockTransaction);
            assertEquals(wallet.allInputsFromWallet(blockTransaction.getHash()), entry.isAllInputsFromWallet(), "Transaction " + blockTransaction.getHash());
        }

        assertFalse(entryFor(walletTransactionsEntry, first).isAllInputsFromWallet());
        assertTrue(entryFor(walletTransactionsEntry, transfer).isAllInputsFromWallet());
        assertFalse(entryFor(walletTransactionsEntry, mixed).isAllInputsFromWallet());

        //A spend recorded at another height than its transaction, as while the wallet is between two history updates, is not counted by either
        BlockTransactionHashIndex spentOutput = receiveNode(wallet, 1).getTransactionOutputs().iterator().next();
        BlockTransactionHashIndex spentBy = spentOutput.getSpentBy();
        spentOutput.setSpentBy(new BlockTransactionHashIndex(spentBy.getHash(), 0, spentBy.getDate(), spentBy.getFee(), spentBy.getIndex(), spentBy.getValue()));
        TransactionEntry staleEntry = entryFor(new WalletTransactionsEntry(wallet), transfer);
        assertFalse(wallet.allInputsFromWallet(transfer.getHash()));
        assertFalse(staleEntry.isAllInputsFromWallet());
    }

    /**
     * Spends the first output of each funding transaction, and of a foreign transaction if one is given, to the receive address at the index.
     */
    private static BlockTransaction spend(Wallet wallet, List<BlockTransaction> fundings, Sha256Hash foreignTxid, int index, long value) {
        WalletNode node = receiveNode(wallet, index);
        Transaction transaction = new Transaction();
        for(BlockTransaction funding : fundings) {
            transaction.addInput(funding.getHash(), 0, new Script(new byte[0]));
        }
        if(foreignTxid != null) {
            transaction.addInput(foreignTxid, 7, new Script(new byte[0]));
        }
        transaction.addOutput(value, node.getAddress());

        Date date = new Date(1700000000000L);
        BlockTransaction blockTransaction = new BlockTransaction(transaction.getTxId(), HEIGHT, date, null, transaction);
        wallet.updateTransactions(Map.of(transaction.getTxId(), blockTransaction));
        node.getTransactionOutputs().add(new BlockTransactionHashIndex(transaction.getTxId(), HEIGHT, date, null, 0, value));

        for(int i = 0; i < fundings.size(); i++) {
            BlockTransaction funding = fundings.get(i);
            for(WalletNode fundingNode : wallet.getNode(KeyPurpose.RECEIVE).getChildren()) {
                for(BlockTransactionHashIndex output : fundingNode.getTransactionOutputs()) {
                    if(output.getHash().equals(funding.getHash()) && output.getIndex() == 0) {
                        output.setSpentBy(new BlockTransactionHashIndex(transaction.getTxId(), HEIGHT, date, null, i, output.getValue()));
                    }
                }
            }
        }

        return blockTransaction;
    }

    private static BlockTransaction transfer(Wallet wallet, BlockTransaction funding, int index, long value) {
        WalletNode node = receiveNode(wallet, index);
        Transaction transaction = new Transaction();
        transaction.addInput(funding.getHash(), 0, new Script(new byte[0]));
        transaction.addOutput(value, node.getAddress());
        Date date = new Date(1700000000000L);
        BlockTransaction blockTransaction = new BlockTransaction(transaction.getTxId(), HEIGHT, date, null, transaction);
        wallet.updateTransactions(Map.of(transaction.getTxId(), blockTransaction));
        node.getTransactionOutputs().add(new BlockTransactionHashIndex(transaction.getTxId(), HEIGHT, date, null, 0, value));

        return blockTransaction;
    }

    private static class NotificationListener {
        private final List<NewWalletTransactionsEvent> events = new ArrayList<>();

        @Subscribe
        public void newWalletTransactions(NewWalletTransactionsEvent event) {
            events.add(event);
        }
    }

    private static void advanceTip(Wallet wallet, int height) {
        wallet.setStoredBlockHeight(height);
        EventManager.get().post(new WalletBlockHeightChangedEvent(wallet, height));
    }

    private static TransactionEntry entryFor(WalletTransactionsEntry walletTransactionsEntry, BlockTransaction blockTransaction) {
        return walletTransactionsEntry.getChildren().stream().map(TransactionEntry.class::cast)
                .filter(entry -> entry.getBlockTransaction().getHash().equals(blockTransaction.getHash())).findFirst().orElseThrow();
    }

    static BlockTransaction receive(Wallet wallet, int index, long value) {
        WalletNode node = receiveNode(wallet, index);
        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, index, new Script(new byte[0]));
        transaction.addOutput(value, node.getAddress());
        Date date = new Date(1700000000000L);
        BlockTransaction blockTransaction = new BlockTransaction(transaction.getTxId(), HEIGHT, date, null, transaction);
        wallet.updateTransactions(Map.of(transaction.getTxId(), blockTransaction));
        node.getTransactionOutputs().add(new BlockTransactionHashIndex(transaction.getTxId(), HEIGHT, date, null, 0, value));

        return blockTransaction;
    }

    static WalletNode receiveNode(Wallet wallet, int index) {
        return wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(node -> node.getIndex() == index).findFirst().orElseThrow();
    }

    static Wallet testWallet() {
        Wallet wallet = new Wallet();
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        Keystore keystore = new Keystore();
        keystore.setKeyDerivation(new KeyDerivation("00000000", "m/84'/0'/0'"));
        keystore.setExtendedPublicKey(ExtendedKey.fromDescriptor(TEST_XPUB));
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), 1));
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(wallet, 1);
        wallet.setStoredBlockHeight(HEIGHT);

        return wallet;
    }
}
