package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.ScriptChunk;
import com.sparrowwallet.drongo.protocol.ScriptOpCodes;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.protocol.TransactionOutput;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.TestHome;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.sparrowwallet.sparrow.wallet.WalletTransactionsEntryTest.testWallet;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The payments of a transaction that replaces another keep the labels of the payments replaced, and its default fee pays enough for nodes to accept it.
 */
public class TransactionEntryTest {
    private static final String EXTERNAL_ADDRESS = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4";
    private static final Sha256Hash FUNDING_TXID = Sha256Hash.wrap("0000000000000000000000000000000000000000000000000000000000000002");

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
    public void replacementPaymentsTakeTheLabelsOfTheTransactionWhereNoneAreStored() throws Exception {
        Wallet wallet = testWallet();

        assertEquals("Rent (Replaced By Fee)", replacementLabel(send(wallet, "Rent", 1), 0));
        assertEquals("Alice (Replaced By Fee)", replacementLabel(send(wallet, "Alice, Bob", 2), 0));
        assertEquals("Bob (Replaced By Fee)", replacementLabel(send(wallet, "Alice, Bob", 2), 1));
        assertEquals("Alice, Bob, rent (Replaced By Fee)", replacementLabel(send(wallet, "Alice, Bob, rent", 2), 1));
        assertEquals(" (Replaced By Fee)", replacementLabel(send(wallet, null, 1), 0));
    }

    @Test
    public void replacementPaymentsAreNumberedFromTheLabelOfTheTransaction() throws Exception {
        Wallet wallet = testWallet();

        assertEquals("Rent (Replaced By Fee #2)", replacementLabel(send(wallet, "Rent (Replaced By Fee)", 1), 0));
        assertEquals("Rent (Replaced By Fee #3)", replacementLabel(send(wallet, "Rent (Replaced By Fee #2)", 1), 0));
        assertEquals("Bob (Replaced By Fee #2)", replacementLabel(send(wallet, "Alice, Bob (Replaced By Fee)", 2), 1));
    }

    @Test
    public void replacementPaymentsOfSeveralTakeTheLabelStoredForEach() throws Exception {
        Wallet wallet = testWallet();

        //A payment label containing the separator, by which the label of the transaction cannot be divided into its payments
        TransactionEntry separator = send(wallet, "Alice, Bob, rent", 2, "Alice", "Bob, rent");
        assertEquals("Alice (Replaced By Fee)", replacementLabel(separator, 0));
        assertEquals("Bob, rent (Replaced By Fee)", replacementLabel(separator, 1));

        //A transaction label edited since it was sent, into one or by chance as many parts as there are payments
        assertEquals("Bob (Replaced By Fee)", replacementLabel(send(wallet, "October payouts", 2, "Alice", "Bob"), 1));
        assertEquals("Bob (Replaced By Fee)", replacementLabel(send(wallet, "Payouts, October", 2, "Alice", "Bob"), 1));

        //The label stored for a payment of a replacement ends in the number of that replacement, which is counted on from the label of the transaction
        assertEquals("Bob (Replaced By Fee #2)", replacementLabel(send(wallet, "Alice, Bob (Replaced By Fee)", 2, "Alice (Replaced By Fee)", "Bob (Replaced By Fee)"), 1));
        assertEquals("Bob (Replaced By Fee #3)", replacementLabel(send(wallet, "Alice, Bob (Replaced By Fee #2)", 2, "Alice (Replaced By Fee #2)", "Bob (Replaced By Fee #2)"), 1));

        //A payment with no label stored among those that have one
        assertEquals("Alice (Replaced By Fee)", replacementLabel(send(wallet, "Alice, Bob", 2, null, "Robert"), 0));
        assertEquals("Robert (Replaced By Fee)", replacementLabel(send(wallet, "Alice, Bob", 2, null, "Robert"), 1));
    }

    @Test
    public void replacementOfASinglePaymentTakesTheLabelOfTheTransaction() throws Exception {
        //The label of the transaction is that of its one payment unless it has been edited since, which the replacement keeps
        assertEquals("Rent October (Replaced By Fee)", replacementLabel(send(testWallet(), "Rent October", 1, "Landlord"), 0));
    }

    @Test
    public void replacementPaymentsTakeTheLabelStoredForTheirOutputOfTheTransaction() throws Exception {
        Wallet wallet = testWallet();
        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        transaction.addOutput(50000L, wallet.getNode(KeyPurpose.CHANGE).getChildren().iterator().next().getAddress());
        transaction.addOutput(10000L, Address.fromString(EXTERNAL_ADDRESS));
        transaction.addOutput(20000L, Address.fromString(EXTERNAL_ADDRESS));
        BlockTransaction blockTransaction = new BlockTransaction(transaction.getTxId(), 0, new Date(1700000000000L), 500L, transaction);
        blockTransaction.setLabel("October payouts");
        wallet.updateTransactions(Map.of(transaction.getTxId(), blockTransaction));
        wallet.setExternalOutputLabel(new HashIndex(transaction.getTxId(), 1), "Alice");
        wallet.setExternalOutputLabel(new HashIndex(transaction.getTxId(), 2), "Bob");

        //The payments are the outputs other than the change, so are not at the same position among them as in the transaction
        TransactionEntry transactionEntry = new TransactionEntry(wallet, blockTransaction, Collections.emptyMap(), Collections.emptyMap());
        List<TransactionOutput> paymentOutputs = transaction.getOutputs().subList(1, 3);
        assertEquals("Alice (Replaced By Fee)", transactionEntry.getReplacementLabel(paymentOutputs, paymentOutputs.get(0)));
        assertEquals("Bob (Replaced By Fee)", transactionEntry.getReplacementLabel(paymentOutputs, paymentOutputs.get(1)));
    }

    @Test
    public void replacementOfASinglePaymentWithDataTakesTheLabelOfTheTransaction() throws Exception {
        Wallet wallet = testWallet();
        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        transaction.addOutput(10000L, Address.fromString(EXTERNAL_ADDRESS));
        transaction.addOutput(0L, new Script(List.of(ScriptChunk.fromOpcode(ScriptOpCodes.OP_RETURN), ScriptChunk.fromData(new byte[] {1, 2, 3}))));
        BlockTransaction blockTransaction = new BlockTransaction(transaction.getTxId(), 0, new Date(1700000000000L), 500L, transaction);
        blockTransaction.setLabel("Rent October");
        wallet.updateTransactions(Map.of(transaction.getTxId(), blockTransaction));
        wallet.setExternalOutputLabel(new HashIndex(transaction.getTxId(), 0), "Landlord");

        //The data output is replaced along with the payment, but is not a second payment
        TransactionEntry transactionEntry = new TransactionEntry(wallet, blockTransaction, Collections.emptyMap(), Collections.emptyMap());
        assertEquals("Rent October (Replaced By Fee)", transactionEntry.getReplacementLabel(transaction.getOutputs(), transaction.getOutputs().get(0)));

        //Nor does it take a part of a transaction label that has as many parts as there are outputs
        blockTransaction.setLabel("Rent, October");
        transactionEntry = new TransactionEntry(wallet, blockTransaction, Collections.emptyMap(), Collections.emptyMap());
        assertEquals("Rent, October (Replaced By Fee)", transactionEntry.getReplacementLabel(transaction.getOutputs(), transaction.getOutputs().get(0)));
    }

    @Test
    public void replacementPaymentsWithDataTakeTheirPartOfTheTransactionLabel() throws Exception {
        Wallet wallet = testWallet();
        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        transaction.addOutput(10000L, Address.fromString(EXTERNAL_ADDRESS));
        transaction.addOutput(0L, new Script(List.of(ScriptChunk.fromOpcode(ScriptOpCodes.OP_RETURN), ScriptChunk.fromData(new byte[] {1, 2, 3}))));
        transaction.addOutput(20000L, Address.fromString(EXTERNAL_ADDRESS));
        BlockTransaction blockTransaction = new BlockTransaction(transaction.getTxId(), 0, new Date(1700000000000L), 500L, transaction);
        blockTransaction.setLabel("Alice, Bob");
        wallet.updateTransactions(Map.of(transaction.getTxId(), blockTransaction));

        //The label of the transaction has a part for each payment, and none for the data output between them
        TransactionEntry transactionEntry = new TransactionEntry(wallet, blockTransaction, Collections.emptyMap(), Collections.emptyMap());
        assertEquals("Alice (Replaced By Fee)", transactionEntry.getReplacementLabel(transaction.getOutputs(), transaction.getOutputs().get(0)));
        assertEquals("Bob (Replaced By Fee)", transactionEntry.getReplacementLabel(transaction.getOutputs(), transaction.getOutputs().get(2)));
        assertEquals("Alice, Bob (Replaced By Fee)", transactionEntry.getReplacementLabel(transaction.getOutputs(), transaction.getOutputs().get(1)));
    }

    @Test
    public void replacementPaymentsTakeThePartOfTheTransactionLabelAtTheirOutput() throws Exception {
        Wallet wallet = testWallet();
        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        transaction.addOutput(10000L, wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator().next().getAddress());
        transaction.addOutput(20000L, Address.fromString(EXTERNAL_ADDRESS));
        BlockTransaction blockTransaction = new BlockTransaction(transaction.getTxId(), 0, new Date(1700000000000L), 500L, transaction);
        blockTransaction.setLabel("Savings, Alice");
        wallet.updateTransactions(Map.of(transaction.getTxId(), blockTransaction));

        //The payments to addresses of the wallet come after those to others, while the transaction label has them in the order of its outputs
        TransactionEntry transactionEntry = new TransactionEntry(wallet, blockTransaction, Collections.emptyMap(), Collections.emptyMap());
        List<TransactionOutput> paymentOutputs = List.of(transaction.getOutputs().get(1), transaction.getOutputs().get(0));
        assertEquals("Alice (Replaced By Fee)", transactionEntry.getReplacementLabel(paymentOutputs, paymentOutputs.get(0)));
        assertEquals("Savings (Replaced By Fee)", transactionEntry.getReplacementLabel(paymentOutputs, paymentOutputs.get(1)));

        //Only the payment to another has a label stored for it
        wallet.setExternalOutputLabel(new HashIndex(transaction.getTxId(), 1), "Alice");
        assertEquals("Alice (Replaced By Fee)", transactionEntry.getReplacementLabel(paymentOutputs, paymentOutputs.get(0)));
        assertEquals("Savings (Replaced By Fee)", transactionEntry.getReplacementLabel(paymentOutputs, paymentOutputs.get(1)));
    }

    @Test
    public void replacementAddingInputsPaysAtLeastTheFeeRateOfTheTransaction() {
        //189 vB at 138 sats, one input and a change output added to 288 vB, at a relay fee rate of 0.2 sats/vB
        long fee = TransactionEntry.getReplacementFee(138, 138d / 189, 288, true, 0.2);
        assertEquals(269, fee);
        assertTrue((double)fee / 288 > 138d / 189 + 0.2);

        //141 vB at 10 sats/vB, 99 vB added at a relay fee rate of 1 sat/vB
        assertEquals(2400 + 240, TransactionEntry.getReplacementFee(1410, 10.0, 240, true, 1.0));
        //The fees of the descendants replaced with it exceed the fee rate over the new size
        assertEquals(3000 + 240, TransactionEntry.getReplacementFee(3000, 10.0, 240, true, 1.0));
    }

    @Test
    public void replacementAddingInputsPaysAtLeastTheFeeRateOfAHigherRateChild() throws Exception {
        Wallet wallet = testWallet();
        Transaction parent = spend(FUNDING_TXID, 0, 2);
        Transaction child = spend(parent.getTxId(), 0, 1);
        Transaction grandchild = spend(child.getTxId(), 0, 3);
        Transaction lowChild = spend(parent.getTxId(), 1, 1);
        double parentVSize = parent.getVirtualSize();
        double childVSize = child.getVirtualSize();

        BlockTransaction parentTransaction = new BlockTransaction(parent.getTxId(), 0, null, (long)parentVSize, parent);
        wallet.updateTransactions(Map.of(parent.getTxId(), parentTransaction,
                child.getTxId(), new BlockTransaction(child.getTxId(), 0, null, (long)childVSize * 100, child),
                grandchild.getTxId(), new BlockTransaction(grandchild.getTxId(), 0, null, (long)grandchild.getVirtualSize(), grandchild),
                lowChild.getTxId(), new BlockTransaction(lowChild.getTxId(), 0, null, 1L, lowChild)));

        //A child paying 100 sats/vB raises the rate to that of the two together, which a low rate grandchild does not lower, nor does a low rate child
        double packageFeeRate = (parentVSize + childVSize * 100) / (parentVSize + childVSize);
        assertEquals(1.0, TransactionEntry.getReplacedFeeRate(wallet, parentTransaction, Set.of()), 0.0001);
        assertEquals(1.0, TransactionEntry.getReplacedFeeRate(wallet, parentTransaction, Set.of(lowChild.getTxId())), 0.0001);
        assertEquals(packageFeeRate, TransactionEntry.getReplacedFeeRate(wallet, parentTransaction, Set.of(child.getTxId(), grandchild.getTxId(), lowChild.getTxId())), 0.0001);

        //Inputs are added to a replacement larger than the transaction and its child together
        double replacementVSize = parentVSize + childVSize + 100;
        long replacedFees = (long)parentVSize + (long)childVSize * 100 + (long)grandchild.getVirtualSize() + 1;
        long fee = TransactionEntry.getReplacementFee(replacedFees, packageFeeRate, replacementVSize, true, 1.0);
        assertTrue(fee / replacementVSize >= packageFeeRate + 1.0);
        assertTrue(fee >= replacedFees + replacementVSize);
    }

    @Test
    public void replacementWithoutAddedInputsPaysTheFeeAndItsRelayCost() {
        assertEquals(1410 + 141, TransactionEntry.getReplacementFee(1410, 10.0, 141, false, 1.0));
        assertEquals(1410 + 300 + 172, TransactionEntry.getReplacementFee(1410 + 300, 10.0, 172, false, 1.0));
        assertEquals(138 + 38, TransactionEntry.getReplacementFee(138, 138d / 189, 189, false, 0.2));
    }

    private static Transaction spend(Sha256Hash txid, long index, int outputs) {
        Transaction transaction = new Transaction();
        transaction.addInput(txid, index, new Script(new byte[0]));
        for(int i = 0; i < outputs; i++) {
            transaction.addOutput(10_000, new Script(new byte[22]));
        }

        return transaction;
    }

    private static String replacementLabel(TransactionEntry transactionEntry, int paymentIndex) {
        List<TransactionOutput> paymentOutputs = transactionEntry.getBlockTransaction().getTransaction().getOutputs();

        return transactionEntry.getReplacementLabel(paymentOutputs, paymentOutputs.get(paymentIndex));
    }

    /**
     * A transaction making the given number of payments to others, with a label stored for each as given.
     */
    private static TransactionEntry send(Wallet wallet, String transactionLabel, int payments, String... storedLabels) throws Exception {
        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, wallet.getTransactions().size(), new Script(new byte[0]));
        for(int i = 0; i < payments; i++) {
            transaction.addOutput(10000L * (i + 1), Address.fromString(EXTERNAL_ADDRESS));
        }

        BlockTransaction blockTransaction = new BlockTransaction(transaction.getTxId(), 0, new Date(1700000000000L), 500L, transaction);
        blockTransaction.setLabel(transactionLabel);
        wallet.updateTransactions(Map.of(transaction.getTxId(), blockTransaction));
        for(int i = 0; i < storedLabels.length; i++) {
            wallet.setExternalOutputLabel(new HashIndex(transaction.getTxId(), i), storedLabels[i]);
        }

        return new TransactionEntry(wallet, blockTransaction, Collections.emptyMap(), Collections.emptyMap());
    }
}
