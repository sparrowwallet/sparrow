package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.event.WalletEntryLabelsChangedEvent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.sparrowwallet.sparrow.wallet.WalletTransactionsEntryTest.receive;
import static com.sparrowwallet.sparrow.wallet.WalletTransactionsEntryTest.receiveNode;
import static com.sparrowwallet.sparrow.wallet.WalletTransactionsEntryTest.testWallet;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A label change arrives as entries built outside the tables, which relabel the matching entries held in each table's tree.
 */
public class EntryTest {
    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    @BeforeAll
    public static void setup() {
        testHome = TestHome.use(tempHome);
        Network.set(Network.MAINNET);
    }

    @AfterAll
    public static void tearDown() {
        testHome.restore();
        Network.set(null);
    }

    @Test
    public void changedEntriesRelabelTheirMatchesInTheTree() {
        Wallet wallet = testWallet();
        BlockTransaction labelled = receive(wallet, 0, 100000L);
        BlockTransaction unlabelled = receive(wallet, 1, 200000L);
        WalletNode labelledNode = receiveNode(wallet, 0);
        BlockTransactionHashIndex labelledOutput = labelledNode.getTransactionOutputs().iterator().next();

        WalletTransactionsEntry transactionsRoot = new WalletTransactionsEntry(wallet);
        NodeEntry addressesRoot = new NodeEntry(wallet, wallet.getNode(KeyPurpose.RECEIVE));

        labelled.setLabel("Payment");
        labelledOutput.setLabel("Payment (received)");
        labelledNode.setLabel("Payment");
        //Built as WalletForm builds them: the transaction entry has no children, unlike the one held in the transactions tree
        List<Entry> changed = List.of(new TransactionEntry(wallet, labelled, Collections.emptyMap(), Collections.emptyMap()),
                new HashIndexEntry(wallet, labelledOutput, HashIndexEntry.Type.OUTPUT, KeyPurpose.RECEIVE), new NodeEntry(wallet, labelledNode, false));

        transactionsRoot.updateLabels(changed);
        addressesRoot.updateLabels(changed);

        TransactionEntry labelledEntry = transactionEntry(transactionsRoot, labelled);
        assertEquals("Payment", labelledEntry.getLabel());
        assertEquals("Payment (received)", labelledEntry.getChildren().getFirst().getLabel());
        assertNull(transactionEntry(transactionsRoot, unlabelled).getLabel());

        NodeEntry labelledNodeEntry = nodeEntry(addressesRoot, labelledNode);
        assertEquals("Payment", labelledNodeEntry.getLabel());
        assertEquals("Payment (received)", labelledNodeEntry.getChildren().getFirst().getLabel());
        assertNull(nodeEntry(addressesRoot, receiveNode(wallet, 1)).getLabel());
    }

    @Test
    public void entriesFromAnotherWalletLeaveTheTreeUnchanged() {
        Wallet wallet = testWallet();
        BlockTransaction received = receive(wallet, 0, 100000L);
        WalletTransactionsEntry transactionsRoot = new WalletTransactionsEntry(wallet);

        Wallet otherWallet = testWallet();
        received.setLabel("Payment");
        transactionsRoot.updateLabels(List.of(new TransactionEntry(otherWallet, received, Collections.emptyMap(), Collections.emptyMap())));

        assertNull(transactionEntry(transactionsRoot, received).getLabel());
    }

    @Test
    public void updatedUtxosAreAddedAndRemoved() {
        Wallet wallet = testWallet();
        receive(wallet, 0, 100000L);
        receive(wallet, 1, 200000L);
        receive(wallet, 2, 300000L);
        WalletUtxosEntry utxosRoot = new WalletUtxosEntry(wallet);
        List<Entry> initial = new ArrayList<>(utxosRoot.getChildren());
        assertEquals(3, initial.size());

        //Unchanged utxos keep their entries
        utxosRoot.updateUtxos();
        assertEquals(initial, new ArrayList<>(utxosRoot.getChildren()));
        for(int i = 0; i < initial.size(); i++) {
            assertSame(initial.get(i), utxosRoot.getChildren().get(i));
        }

        BlockTransactionHashIndex removed = receiveNode(wallet, 1).getTransactionOutputs().iterator().next();
        receiveNode(wallet, 1).getTransactionOutputs().clear();
        receive(wallet, 3, 400000L);
        BlockTransactionHashIndex added = receiveNode(wallet, 3).getTransactionOutputs().iterator().next();
        utxosRoot.updateUtxos();

        List<BlockTransactionHashIndex> utxos = utxosRoot.getChildren().stream().map(entry -> ((UtxoEntry)entry).getHashIndex()).toList();
        assertEquals(3, utxos.size());
        assertTrue(utxos.stream().noneMatch(utxo -> utxo == removed));
        assertSame(added, utxos.getLast());
        assertTrue(utxosRoot.getChildren().containsAll(initial.stream().filter(entry -> ((UtxoEntry)entry).getHashIndex() != removed).toList()));
    }

    @Test
    public void relabelledEntriesAreNotPostedAgain() {
        Wallet wallet = testWallet();
        BlockTransaction received = receive(wallet, 0, 100000L);
        WalletNode node = receiveNode(wallet, 0);
        BlockTransactionHashIndex output = node.getTransactionOutputs().iterator().next();

        WalletTransactionsEntry transactionsRoot = new WalletTransactionsEntry(wallet);
        NodeEntry addressesRoot = new NodeEntry(wallet, wallet.getNode(KeyPurpose.RECEIVE));

        received.setLabel("Payment");
        output.setLabel("Payment (received)");
        node.setLabel("Payment");
        List<Entry> changed = List.of(new TransactionEntry(wallet, received, Collections.emptyMap(), Collections.emptyMap()),
                new HashIndexEntry(wallet, output, HashIndexEntry.Type.OUTPUT, KeyPurpose.RECEIVE), new NodeEntry(wallet, node, false));

        //Relabelled before the change above is handled, as where a transaction is labelled from both its address and the transaction tab it was sent from
        received.setLabel("Invoice");
        output.setLabel("Invoice (received)");
        node.setLabel("Invoice");

        LabelListener listener = new LabelListener();
        EventManager.get().register(listener);
        try {
            transactionsRoot.updateLabels(changed);
            addressesRoot.updateLabels(changed);
            assertEquals(0, listener.events.size());

            //The later labels are kept, and shown
            assertEquals("Invoice", received.getLabel());
            assertEquals("Invoice (received)", output.getLabel());
            assertEquals("Invoice", node.getLabel());
            TransactionEntry receivedEntry = transactionEntry(transactionsRoot, received);
            assertEquals("Invoice", receivedEntry.getLabel());
            assertEquals("Invoice (received)", receivedEntry.getChildren().getFirst().getLabel());
            assertEquals("Invoice", nodeEntry(addressesRoot, node).getLabel());

            //Editing a label still posts the change
            receivedEntry.labelProperty().set("Edited");
            assertEquals("Edited", received.getLabel());
            assertEquals(1, listener.events.size());
            assertEquals(List.of(receivedEntry), new ArrayList<>(listener.events.getFirst().getEntries()));
        } finally {
            EventManager.get().unregister(listener);
        }
    }

    @Test
    public void changedEntryForAnotherObjectIsPosted() {
        Wallet wallet = testWallet();
        BlockTransaction received = receive(wallet, 0, 100000L);
        WalletTransactionsEntry transactionsRoot = new WalletTransactionsEntry(wallet);

        //An equal transaction held by another wallet, as a nested wallet holds its own
        BlockTransaction other = new BlockTransaction(received.getHash(), received.getHeight(), received.getDate(), received.getFee(), received.getTransaction());
        other.setLabel("Payment");
        assertEquals(received, other);

        LabelListener listener = new LabelListener();
        EventManager.get().register(listener);
        try {
            transactionsRoot.updateLabels(List.of(new TransactionEntry(wallet, other, Collections.emptyMap(), Collections.emptyMap())));

            TransactionEntry receivedEntry = transactionEntry(transactionsRoot, received);
            assertEquals("Payment", receivedEntry.getLabel());
            assertEquals("Payment", received.getLabel());
            assertEquals(1, listener.events.size());
            assertEquals(List.of(receivedEntry), new ArrayList<>(listener.events.getFirst().getEntries()));
        } finally {
            EventManager.get().unregister(listener);
        }
    }

    private static class LabelListener {
        private final List<WalletEntryLabelsChangedEvent> events = new ArrayList<>();

        @Subscribe
        public void walletEntryLabelsChanged(WalletEntryLabelsChangedEvent event) {
            events.add(event);
        }
    }

    private static TransactionEntry transactionEntry(WalletTransactionsEntry root, BlockTransaction blockTransaction) {
        return root.getChildren().stream().map(TransactionEntry.class::cast).filter(entry -> entry.getBlockTransaction().equals(blockTransaction)).findFirst().orElseThrow();
    }

    private static NodeEntry nodeEntry(NodeEntry root, WalletNode node) {
        return root.getChildren().stream().map(NodeEntry.class::cast).filter(entry -> entry.getNode().equals(node)).findFirst().orElseThrow();
    }
}
