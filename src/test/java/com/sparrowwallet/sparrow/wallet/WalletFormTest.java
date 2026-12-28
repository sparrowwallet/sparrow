package com.sparrowwallet.sparrow.wallet;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentScanAddress;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.WalletEntryLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletHistoryFailedEvent;
import com.sparrowwallet.sparrow.net.ServerException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which nodes a wallet update reports as changed, and so which rows the persistence layer rewrites. The case covered here is the one the ordinary
 * comparison cannot see: a transaction re-proven against a different block at an unchanged height, whose block hash and date are stale on disk until
 * the nodes holding it are written again.
 */
public class WalletFormTest {
    private static final String TEST_XPUB = "xpub6BosfCnifzxcFwrSzQiqu2DBVTshkCXacvNsWGYJVVhhawA7d4R5WSWGFNbi8Aw6ZRc1brxMyWMzG3DSSSSoekkudhUd9yLb6qx39T9nMdj";

    private static final Sha256Hash TXID = Sha256Hash.wrap("f4184fc596403b9d638783cf57adfe4c75c605f6356fbc91338530e9831e9e16");
    private static final Sha256Hash ORPHANED_BLOCK = Sha256Hash.wrap("00000000000000000001a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f6");
    private static final Sha256Hash REPLACING_BLOCK = Sha256Hash.wrap("00000000000000000002b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f607");

    private static final int HEIGHT = 800000;

    @BeforeEach
    public void setUp() {
        Network.set(Network.MAINNET);
    }

    @AfterEach
    public void tearDown() {
        Network.set(null);
    }

    /**
     * The same-height reorg: the height, the outputs and the wallet's own view of them are all unchanged, and only the block the transaction was
     * proven against differs. The node has to be reported so that its outputs and its transaction row are written with the replacing block's hash and
     * timestamp, which are otherwise corrected in memory and lost on restart.
     */
    @Test
    public void reportsTheNodeHoldingATransactionProvenAgainstAnotherBlock() {
        Wallet wallet = testWallet();
        WalletNode node = receiveNode(wallet, 0);
        node.getTransactionOutputs().add(new BlockTransactionHashIndex(TXID, HEIGHT, new Date(1600000000000L), 0L, 0, 10000));
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000000000L), ORPHANED_BLOCK)));

        Wallet previousWallet = wallet.copy();
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000600000L), REPLACING_BLOCK)));

        List<WalletNode> changedNodes = new ArrayList<>();
        WalletForm.addReprovenNodes(wallet, previousWallet, changedNodes);

        assertEquals(List.of(node), changedNodes);
    }

    /**
     * A node whose output was spent in the replaced block is the same case, since the spend carries the stale height's date too.
     */
    @Test
    public void reportsTheNodeWhoseSpendWasProvenAgainstAnotherBlock() {
        Wallet wallet = testWallet();
        WalletNode node = receiveNode(wallet, 0);
        BlockTransactionHashIndex output = new BlockTransactionHashIndex(Sha256Hash.ZERO_HASH, 700000, new Date(1500000000000L), 0L, 0, 10000);
        output.setSpentBy(new BlockTransactionHashIndex(TXID, HEIGHT, new Date(1600000000000L), 0L, 0, 10000));
        node.getTransactionOutputs().add(output);
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000000000L), ORPHANED_BLOCK)));

        Wallet previousWallet = wallet.copy();
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000600000L), REPLACING_BLOCK)));

        List<WalletNode> changedNodes = new ArrayList<>();
        WalletForm.addReprovenNodes(wallet, previousWallet, changedNodes);

        assertEquals(List.of(node), changedNodes);
    }

    /**
     * The non-regression that matters most: a wallet whose transactions predate the feature carries no block hash at all, and an ordinary pass must
     * report nothing here, or every node would be rewritten on every update.
     */
    @Test
    public void reportsNothingWhereNoBlockWasProvenAgainstAnother() {
        Wallet wallet = testWallet();
        WalletNode node = receiveNode(wallet, 0);
        node.getTransactionOutputs().add(new BlockTransactionHashIndex(TXID, HEIGHT, new Date(1600000000000L), 0L, 0, 10000));

        //No block hash at all, as everything written before this feature has
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000000000L), null)));
        Wallet previousWallet = wallet.copy();
        List<WalletNode> changedNodes = new ArrayList<>();
        WalletForm.addReprovenNodes(wallet, previousWallet, changedNodes);
        assertTrue(changedNodes.isEmpty());

        //And a pass that rewrites the transaction without changing the block it was proven against
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000000000L), null)));
        WalletForm.addReprovenNodes(wallet, previousWallet, changedNodes);
        assertTrue(changedNodes.isEmpty());

        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000000000L), ORPHANED_BLOCK)));
        Wallet provenWallet = wallet.copy();
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000000000L), ORPHANED_BLOCK)));
        WalletForm.addReprovenNodes(wallet, provenWallet, changedNodes);
        assertTrue(changedNodes.isEmpty());
    }

    /**
     * A block hash follows the height, so it changes on every ordinary confirmation, demotion and unfetchable transaction too. In each of those the
     * node has an output at a new height and the ordinary comparison has already reported it, so this must not walk the wallet again to reach it.
     */
    @Test
    public void reportsNothingWhereTheHeightChangedWithTheBlock() {
        Wallet wallet = testWallet();
        WalletNode node = receiveNode(wallet, 0);
        node.getTransactionOutputs().add(new BlockTransactionHashIndex(TXID, 0, null, 0L, 0, 10000));
        wallet.updateTransactions(Map.of(TXID, new BlockTransaction(TXID, 0, null, 0L, null, null)));

        //Confirmed: a height and a block hash where there was neither
        Wallet previousWallet = wallet.copy();
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000000000L), ORPHANED_BLOCK)));
        List<WalletNode> changedNodes = new ArrayList<>();
        WalletForm.addReprovenNodes(wallet, previousWallet, changedNodes);
        assertTrue(changedNodes.isEmpty());

        //Demoted: the block hash goes away with the height
        previousWallet = wallet.copy();
        wallet.updateTransactions(Map.of(TXID, new BlockTransaction(TXID, 0, null, 0L, null, null)));
        WalletForm.addReprovenNodes(wallet, previousWallet, changedNodes);
        assertTrue(changedNodes.isEmpty());
    }

    /**
     * A node already reported by the ordinary comparison is not reported twice.
     */
    @Test
    public void doesNotReportANodeTwice() {
        Wallet wallet = testWallet();
        WalletNode node = receiveNode(wallet, 0);
        node.getTransactionOutputs().add(new BlockTransactionHashIndex(TXID, HEIGHT, new Date(1600000000000L), 0L, 0, 10000));
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000000000L), ORPHANED_BLOCK)));

        Wallet previousWallet = wallet.copy();
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000600000L), REPLACING_BLOCK)));

        List<WalletNode> changedNodes = new ArrayList<>(List.of(node));
        WalletForm.addReprovenNodes(wallet, previousWallet, changedNodes);

        assertEquals(List.of(node), changedNodes);
    }

    /**
     * A silent payments scan adds the payments it finds to the wallet before fetching their history. Where that fetch fails, the nodes are reported
     * against the copy taken before the refresh so that they are saved, since the next refresh copies a wallet already holding them. The stored block
     * height, where the next scan starts, is left unchanged.
     */
    @Test
    public void reportsTheNodesAddedByARefreshThatFailed() {
        Wallet wallet = silentPaymentsWallet();
        wallet.setStoredBlockHeight(HEIGHT - 1000);
        WalletForm walletForm = new WalletForm(null, wallet);

        Wallet previousWallet = wallet.copy();
        wallet.updateTransactions(Map.of(TXID, blockTransaction(new Date(1600000000000L), ORPHANED_BLOCK)));
        WalletNode node = wallet.getNode(KeyPurpose.RECEIVE).addSilentPaymentChild(wallet, 0, Utils.hexToBytes("c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4"));
        node.updateTransactionOutputs(wallet, Set.of(new BlockTransactionHashIndex(TXID, HEIGHT, new Date(1600000000000L), 0L, 0, 50000)));

        HistoryFailedListener listener = new HistoryFailedListener();
        EventManager.get().register(listener);
        try {
            assertTrue(reportsChanges(() -> walletForm.handleHistoryFailed(previousWallet, new ServerException("Failed to subscribe"))));
            assertEquals(1, listener.events);
            assertEquals(HEIGHT - 1000, wallet.getStoredBlockHeight());

            //A refresh that changed nothing before failing reports the failure alone
            Wallet unchangedWallet = wallet.copy();
            assertFalse(reportsChanges(() -> walletForm.handleHistoryFailed(unchangedWallet, new ServerException("Failed to subscribe"))));
            assertEquals(2, listener.events);
        } finally {
            EventManager.get().unregister(listener);
        }
    }

    /**
     * An unconfirmed transaction the wallet held before a refresh and not after it is reported, so that it is not kept in storage, and the rate recorded
     * as it was first seen goes with it.
     */
    @Test
    public void reportsTheUnconfirmedTransactionsARefreshRemoved() {
        Wallet wallet = testWallet();
        WalletForm walletForm = new WalletForm(null, wallet);
        Currency usd = Currency.getInstance("USD");
        FiatRate recordedRate = new FiatRate(new BigDecimal("95000"), FiatRate.Source.RECORDED);
        FiatRate enteredRate = new FiatRate(new BigDecimal("96000"), FiatRate.Source.USER);
        Sha256Hash confirmedTxid = Sha256Hash.of(new byte[] {2});
        wallet.updateTransactions(Map.of(TXID, new BlockTransaction(TXID, 0, null, 0L, null),
                confirmedTxid, new BlockTransaction(confirmedTxid, HEIGHT, new Date(1600000000000L), 0L, null)));
        wallet.setFiatRate(TXID, usd, recordedRate);
        wallet.setFiatRate(TXID, Currency.getInstance("EUR"), enteredRate);
        wallet.setFiatRate(confirmedTxid, usd, recordedRate);

        Wallet previousWallet = wallet.copy();
        assertEquals(Set.of(TXID), wallet.removeUnusedTransactions().keySet());

        assertTrue(reportsChanges(() -> walletForm.handleHistoryFailed(previousWallet, new ServerException("Failed to subscribe"))));
        assertEquals(Map.of(new FiatRate.Key(TXID, Currency.getInstance("EUR")), enteredRate, new FiatRate.Key(confirmedTxid, usd), recordedRate), wallet.getFiatRates());

        //A transaction the wallet holds as it did before is not reported
        Wallet unchangedWallet = wallet.copy();
        assertFalse(reportsChanges(() -> walletForm.handleHistoryFailed(unchangedWallet, new ServerException("Failed to subscribe"))));
    }

    /**
     * A labelled address with no history has already been given out, so the desktop and terminal receive views both pass over it rather than handing it to
     * a second payer.
     */
    @Test
    public void freshEntrySkipsLabelledAddresses() {
        Wallet wallet = testWallet();
        receiveNode(wallet, 0).setLabel("Invoice 1");
        receiveNode(wallet, 1).setLabel("Invoice 2");
        WalletForm walletForm = new WalletForm(null, wallet);

        NodeEntry freshEntry = walletForm.getFreshNodeEntry(KeyPurpose.RECEIVE, null);
        assertEquals(2, freshEntry.getNode().getIndex());
        assertEquals(3, walletForm.getFreshNodeEntry(KeyPurpose.RECEIVE, freshEntry).getNode().getIndex());

        //An empty label does not allocate
        receiveNode(wallet, 3).setLabel("");
        assertEquals(3, walletForm.getFreshNodeEntry(KeyPurpose.RECEIVE, freshEntry).getNode().getIndex());
    }

    /**
     * Stepping past the gap limit widens it, so that a recovery with the persisted limit still reaches the address that was issued. An address within the
     * limit leaves it unchanged.
     */
    @Test
    public void issuingAnAddressPastTheGapLimitWidensIt() {
        Wallet wallet = testWallet();
        WalletForm walletForm = new WalletForm(null, wallet) {
            @Override
            public String getWalletId() {
                return "test";
            }
        };

        int gapLimit = wallet.getGapLimit();
        walletForm.ensureSufficientGapLimit(walletForm.getFreshNodeEntry(KeyPurpose.RECEIVE, entryAt(walletForm, gapLimit - 2)));
        assertEquals(gapLimit, wallet.getGapLimit());

        walletForm.ensureSufficientGapLimit(walletForm.getFreshNodeEntry(KeyPurpose.RECEIVE, entryAt(walletForm, gapLimit + 4)));
        assertEquals(gapLimit + 6, wallet.getGapLimit());

        //Measured from the highest used address rather than from the first: index 29 is past the limit from nothing used, and within it from index 10
        receiveNode(wallet, 10).getTransactionOutputs().add(new BlockTransactionHashIndex(TXID, HEIGHT, new Date(1600000000000L), 0L, 0, 10000));
        walletForm.ensureSufficientGapLimit(walletForm.getFreshNodeEntry(KeyPurpose.RECEIVE, entryAt(walletForm, 28)));
        assertEquals(gapLimit + 6, wallet.getGapLimit());
    }

    /**
     * The terminal builds the transactions only when they are first viewed, which can be after the full history has loaded. Leaving a transaction out
     * then has to warn just as it does when the history finishes loading, while the desktop builds them before loading, when nothing has been checked yet.
     */
    @Test
    public void warnsOfAnIncompleteTransactionWhenTheTransactionsAreFirstBuiltAfterLoading() {
        Wallet wallet = WalletTransactionsEntryTest.testWallet();
        BlockTransaction funding = WalletTransactionsEntryTest.receive(wallet, 0, 100000L);
        WalletTransactionsEntryTest.transfer(wallet, funding, 1, 90000L);

        WalletForm loadedForm = new WalletForm(null, wallet);
        try {
            loadedForm.fullHistoryLoaded();
            assertTrue(warns(loadedForm::getWalletTransactionsEntry));
            assertTrue(loadedForm.getWalletTransactionsEntry().hasIncompleteTransactions());
        } finally {
            loadedForm.getWalletTransactionsEntry().unregisterForConfirmations();
        }

        WalletForm loadingForm = new WalletForm(null, wallet);
        try {
            assertFalse(warns(loadingForm::getWalletTransactionsEntry));
        } finally {
            loadingForm.getWalletTransactionsEntry().unregisterForConfirmations();
        }
    }

    /**
     * The path that must keep working: a wallet whose transactions are all complete builds them after loading without a warning.
     */
    @Test
    public void doesNotWarnWhereTheTransactionsAreCompleteWhenFirstBuiltAfterLoading() {
        Wallet wallet = WalletTransactionsEntryTest.testWallet();
        WalletTransactionsEntryTest.receive(wallet, 0, 100000L);

        WalletForm walletForm = new WalletForm(null, wallet);
        try {
            walletForm.fullHistoryLoaded();
            assertFalse(warns(walletForm::getWalletTransactionsEntry));
        } finally {
            walletForm.getWalletTransactionsEntry().unregisterForConfirmations();
        }
    }

    /**
     * A transaction paying several labelled addresses takes the label of the first one, as the wallet history pass labels it, and passing that label on
     * must leave each output with the label it took from its own address, and each of those addresses with its own label. An unlabelled address it pays
     * still takes the transaction label.
     */
    @Test
    public void keepsTheLabelEachOutputTookFromItsOwnAddress() {
        Wallet wallet = testWallet();
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(wallet, 2);
        receiveNode(wallet, 0).setLabel("Alpha");
        receiveNode(wallet, 1).setLabel("Beta");
        BlockTransaction blockTransaction = pay(wallet, 0, 1, 2);
        blockTransaction.setLabel("Alpha");
        output(wallet, 0).setLabel("Alpha (received)");
        output(wallet, 1).setLabel("Beta (received)");

        TransactionEntry transactionEntry = new TransactionEntry(wallet, blockTransaction, Map.of(), Map.of());
        passOnTransactionLabels(wallet, new WalletEntryLabelsChangedEvent(wallet, transactionEntry), transactionEntry);

        assertEquals("Alpha", receiveNode(wallet, 0).getLabel());
        assertEquals("Alpha (received)", output(wallet, 0).getLabel());
        assertEquals("Beta", receiveNode(wallet, 1).getLabel());
        assertEquals("Beta (received)", output(wallet, 1).getLabel());
        assertEquals("Alpha", receiveNode(wallet, 2).getLabel());
        assertEquals("Alpha (received)", output(wallet, 2).getLabel());
    }

    /**
     * Editing the label of that transaction replaces the labels passed on from the label it replaces, on outputs and on the addresses that held it, and
     * keeps those of the other outputs and addresses.
     */
    @Test
    public void passesAnEditedTransactionLabelOverTheLabelsPassedOnFromTheOneItReplaces() {
        Wallet wallet = testWallet();
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(wallet, 2);
        receiveNode(wallet, 0).setLabel("Alpha");
        receiveNode(wallet, 1).setLabel("Beta");
        receiveNode(wallet, 2).setLabel("Alpha");
        BlockTransaction blockTransaction = pay(wallet, 0, 1, 2);
        blockTransaction.setLabel("Gamma");
        output(wallet, 0).setLabel("Alpha (received)");
        output(wallet, 1).setLabel("Beta (received)");
        output(wallet, 2).setLabel("Alpha (received)");

        TransactionEntry transactionEntry = new TransactionEntry(wallet, blockTransaction, Map.of(), Map.of());
        passOnTransactionLabels(wallet, new WalletEntryLabelsChangedEvent(wallet, transactionEntry, "Alpha"), transactionEntry);

        assertEquals("Gamma", receiveNode(wallet, 0).getLabel());
        assertEquals("Gamma (received)", output(wallet, 0).getLabel());
        assertEquals("Beta", receiveNode(wallet, 1).getLabel());
        assertEquals("Beta (received)", output(wallet, 1).getLabel());
        assertEquals("Gamma", receiveNode(wallet, 2).getLabel());
        assertEquals("Gamma (received)", output(wallet, 2).getLabel());
    }

    /**
     * Clearing the transaction label clears the output labels passed on from it and keeps the labels of addresses, so that a label entered after it
     * still reaches those outputs.
     */
    @Test
    public void passesALabelEnteredAfterTheTransactionLabelWasCleared() {
        Wallet wallet = testWallet();
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(wallet, 2);
        receiveNode(wallet, 0).setLabel("Alpha");
        receiveNode(wallet, 1).setLabel("Beta");
        receiveNode(wallet, 2).setLabel("Alpha");
        BlockTransaction blockTransaction = pay(wallet, 0, 1, 2);
        blockTransaction.setLabel("");
        output(wallet, 0).setLabel("Alpha (received)");
        output(wallet, 1).setLabel("Beta (received)");
        output(wallet, 2).setLabel("Alpha (received)");

        TransactionEntry transactionEntry = new TransactionEntry(wallet, blockTransaction, Map.of(), Map.of());
        passOnTransactionLabels(wallet, new WalletEntryLabelsChangedEvent(wallet, transactionEntry, "Alpha"), transactionEntry);

        assertNull(output(wallet, 0).getLabel());
        assertEquals("Beta (received)", output(wallet, 1).getLabel());
        assertNull(output(wallet, 2).getLabel());
        assertEquals("Alpha", receiveNode(wallet, 0).getLabel());
        assertEquals("Alpha", receiveNode(wallet, 2).getLabel());

        blockTransaction.setLabel("Gamma");
        TransactionEntry relabelledEntry = new TransactionEntry(wallet, blockTransaction, Map.of(), Map.of());
        passOnTransactionLabels(wallet, new WalletEntryLabelsChangedEvent(wallet, relabelledEntry, ""), relabelledEntry);

        assertEquals("Gamma (received)", output(wallet, 0).getLabel());
        assertEquals("Beta (received)", output(wallet, 1).getLabel());
        assertEquals("Gamma (received)", output(wallet, 2).getLabel());
        assertEquals("Alpha", receiveNode(wallet, 0).getLabel());
        assertEquals("Beta", receiveNode(wallet, 1).getLabel());
        assertEquals("Alpha", receiveNode(wallet, 2).getLabel());
    }

    /**
     * The inputs of an edited transaction follow the same rule: one labelled from the label it replaces takes the new one, and one labelled otherwise
     * keeps its label. Clearing the transaction label then clears the input label passed on from it, and keeps the other.
     */
    @Test
    public void passesAnEditedTransactionLabelOverTheInputLabelsPassedOnFromTheOneItReplaces() {
        Wallet wallet = testWallet();
        pay(wallet, 0, 1);
        Transaction spend = new Transaction();
        spend.addInput(output(wallet, 0).getHash(), 0, new Script(new byte[0]));
        spend.addInput(output(wallet, 1).getHash(), 1, new Script(new byte[0]));
        BlockTransaction spendTransaction = new BlockTransaction(spend.getTxId(), HEIGHT, new Date(1700000600000L), 0L, spend);
        wallet.updateTransactions(Map.of(spend.getTxId(), spendTransaction));
        spendTransaction.setLabel("Gamma");
        output(wallet, 0).setSpentBy(new BlockTransactionHashIndex(spend.getTxId(), HEIGHT, spendTransaction.getDate(), 0L, 0, 10000L, null, "Alpha (input)"));
        output(wallet, 1).setSpentBy(new BlockTransactionHashIndex(spend.getTxId(), HEIGHT, spendTransaction.getDate(), 0L, 1, 10000L, null, "Other (input)"));

        TransactionEntry transactionEntry = new TransactionEntry(wallet, spendTransaction, Map.of(), Map.of());
        passOnTransactionLabels(wallet, new WalletEntryLabelsChangedEvent(wallet, transactionEntry, "Alpha"), transactionEntry);

        assertEquals("Gamma (input)", output(wallet, 0).getSpentBy().getLabel());
        assertEquals("Other (input)", output(wallet, 1).getSpentBy().getLabel());

        spendTransaction.setLabel("");
        TransactionEntry clearedEntry = new TransactionEntry(wallet, spendTransaction, Map.of(), Map.of());
        passOnTransactionLabels(wallet, new WalletEntryLabelsChangedEvent(wallet, clearedEntry, "Gamma"), clearedEntry);

        assertNull(output(wallet, 0).getSpentBy().getLabel());
        assertEquals("Other (input)", output(wallet, 1).getSpentBy().getLabel());
    }

    private static void passOnTransactionLabels(Wallet wallet, WalletEntryLabelsChangedEvent event, TransactionEntry transactionEntry) {
        WalletForm.passOnTransactionLabels(wallet, event, Map.of(transactionEntry.getBlockTransaction().getHash(), transactionEntry), new LinkedHashMap<>());
    }

    private static BlockTransaction pay(Wallet wallet, int... indexes) {
        wallet.setStoredBlockHeight(HEIGHT);
        Transaction transaction = new Transaction();
        transaction.addInput(TXID, 0, new Script(new byte[0]));
        for(int index : indexes) {
            transaction.addOutput(10000L, receiveNode(wallet, index).getAddress());
        }

        Date date = new Date(1700000000000L);
        BlockTransaction blockTransaction = new BlockTransaction(transaction.getTxId(), HEIGHT, date, 0L, transaction);
        wallet.updateTransactions(Map.of(transaction.getTxId(), blockTransaction));
        for(int i = 0; i < indexes.length; i++) {
            receiveNode(wallet, indexes[i]).getTransactionOutputs().add(new BlockTransactionHashIndex(transaction.getTxId(), HEIGHT, date, 0L, i, 10000L));
        }

        return blockTransaction;
    }

    private static BlockTransactionHashIndex output(Wallet wallet, int index) {
        return receiveNode(wallet, index).getTransactionOutputs().iterator().next();
    }

    /**
     * Returns whether the wallet form warned while running the given call. The warning is posted through Platform.runLater, and no test here starts the
     * JavaFX toolkit, so reaching that call is observable as its refusal.
     */
    private static boolean warns(Runnable call) {
        try {
            call.run();
            return false;
        } catch(IllegalStateException e) {
            assertEquals("Toolkit not initialized", e.getMessage());
            return true;
        }
    }

    /**
     * Returns whether the wallet form reported changed nodes. They are posted through Platform.runLater, and no test here starts the JavaFX toolkit,
     * so reaching that call is observable as its refusal.
     */
    private static boolean reportsChanges(Runnable refreshHandler) {
        try {
            refreshHandler.run();
            return false;
        } catch(IllegalStateException e) {
            assertEquals("Toolkit not initialized", e.getMessage());
            return true;
        }
    }

    private static class HistoryFailedListener {
        private int events;

        @Subscribe
        public void walletHistoryFailed(WalletHistoryFailedEvent event) {
            events++;
        }
    }

    private static NodeEntry entryAt(WalletForm walletForm, int index) {
        Wallet wallet = walletForm.getWallet();
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(wallet, index);
        return new NodeEntry(wallet, receiveNode(wallet, index));
    }

    private static BlockTransaction blockTransaction(Date date, Sha256Hash blockHash) {
        return new BlockTransaction(TXID, HEIGHT, date, 0L, null, blockHash);
    }

    private static WalletNode receiveNode(Wallet wallet, int index) {
        return wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(node -> node.getIndex() == index).findFirst().orElseThrow();
    }

    private static Wallet silentPaymentsWallet() {
        ECKey scanKey = ECKey.fromPrivate(Utils.hexToBytes("a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2"));
        ECKey spendKey = ECKey.fromPrivate(Utils.hexToBytes("b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3"));

        Wallet wallet = new Wallet();
        wallet.setPolicyType(PolicyType.SINGLE_SP);
        wallet.setScriptType(ScriptType.P2TR);
        Keystore keystore = new Keystore();
        keystore.setSilentPaymentScanAddress(new SilentPaymentScanAddress(scanKey, ECKey.fromPublicOnly(spendKey)));
        keystore.setKeyDerivation(new KeyDerivation("00000000", "m/352'/0'/0'"));
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_SP, ScriptType.P2TR, wallet.getKeystores(), 1));

        return wallet;
    }

    private static Wallet testWallet() {
        Wallet wallet = new Wallet();
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        Keystore keystore = new Keystore();
        keystore.setKeyDerivation(new KeyDerivation("00000000", "m/84'/0'/0'"));
        keystore.setExtendedPublicKey(ExtendedKey.fromDescriptor(TEST_XPUB));
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), 1));
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(wallet, 1);

        return wallet;
    }
}
