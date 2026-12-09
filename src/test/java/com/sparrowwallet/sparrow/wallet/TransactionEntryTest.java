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

import static com.sparrowwallet.sparrow.wallet.WalletTransactionsEntryTest.testWallet;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The payments of a transaction that replaces another keep the labels of the payments replaced.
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
