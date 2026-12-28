package com.sparrowwallet.sparrow.transaction;

import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.KeystoreSource;
import com.sparrowwallet.drongo.wallet.Payment;
import com.sparrowwallet.drongo.wallet.Persistable;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletModel;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.sparrow.event.WalletHistoryChangedEvent;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public class HeadersControllerTest {
    //BIP84 test vector account key at m/84'/0'/0'
    private static final String XPUB = "xpub6CatWdiZiodmUeTDp8LT5or8nmbKNcuyvz7WyksVFkKB4RHwCD3XyuvPEbvqAQY3rAPshWcMLoP2fMFMKHPJ4ZeZXYVUhLv1VMrjPC7PW6V";
    private static final String EXTERNAL_ADDRESS = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4";
    private static final Sha256Hash FUNDING_TXID = Sha256Hash.wrap("1111111111111111111111111111111111111111111111111111111111111111");

    @Test
    public void paymentLabelsOfASentTransactionAreExternalOutputLabels() throws Exception {
        Wallet wallet = createWallet();
        Iterator<WalletNode> receiveNodes = wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator();
        WalletNode spentNode = receiveNodes.next();
        WalletNode changeNode = receiveNodes.next();

        //Pays two others, with a third payment the wallet already has a label for, a fourth with a label of spaces, and change
        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        transaction.addOutput(10000L, Address.fromString(EXTERNAL_ADDRESS));
        transaction.addOutput(20000L, changeNode.getAddress());
        transaction.addOutput(30000L, Address.fromString(EXTERNAL_ADDRESS));
        transaction.addOutput(40000L, Address.fromString(EXTERNAL_ADDRESS));
        transaction.addOutput(50000L, Address.fromString(EXTERNAL_ADDRESS));
        Sha256Hash txid = transaction.getTxId();

        spend(spentNode, txid);
        changeNode.getTransactionOutputs().add(new BlockTransactionHashIndex(txid, 0, null, null, 1, 20000L));
        wallet.setExternalOutputLabel(new HashIndex(txid, 3), "Already labelled");

        Map<Integer, String> paymentLabels = Map.of(0, "Supplier", 1, "To self", 2, "a".repeat(300), 3, "Contractor", 4, "   ", 5, "No such output");
        Assertions.assertEquals(Map.of(new HashIndex(txid, 0), "Supplier", new HashIndex(txid, 2), "a".repeat(Persistable.MAX_LABEL_LENGTH)),
                HeadersController.getExternalOutputLabels(wallet, transaction, paymentLabels));
    }

    /**
     * A transaction making several payments is labelled with all of their labels, and its inputs and change take that label rather than the first payment's.
     * A payment to the wallet keeps its own label.
     */
    @Test
    public void inputsAndChangeOfASentTransactionTakeItsLabel() throws Exception {
        Wallet wallet = createWallet();
        wallet.setStoredBlockHeight(800000);
        Iterator<WalletNode> receiveNodes = wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator();
        WalletNode spentNode = receiveNodes.next();
        WalletNode paidNode = receiveNodes.next();
        WalletNode changeNode = wallet.getNode(KeyPurpose.CHANGE).getChildren().iterator().next();

        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        transaction.addOutput(10000L, Address.fromString(EXTERNAL_ADDRESS));
        transaction.addOutput(20000L, paidNode.getAddress());
        transaction.addOutput(30000L, changeNode.getAddress());
        Sha256Hash txid = transaction.getTxId();
        BlockTransaction blockTransaction = new BlockTransaction(txid, 0, new Date(1700000000000L), 1000L, transaction);
        wallet.updateTransactions(Map.of(txid, blockTransaction));

        spend(spentNode, txid);
        paidNode.getTransactionOutputs().add(new BlockTransactionHashIndex(txid, 0, null, null, 1, 20000L));
        changeNode.getTransactionOutputs().add(new BlockTransactionHashIndex(txid, 0, null, null, 2, 30000L));

        WalletHistoryChangedEvent event = new WalletHistoryChangedEvent(wallet, null, List.of(spentNode, paidNode, changeNode), List.of());
        HeadersController.labelSentTransaction(event, txid, blockTransaction, "Supplier", new TreeMap<>(Map.of(0, "Supplier", 1, "Savings")));

        Assertions.assertEquals("Supplier, Savings", blockTransaction.getLabel());
        Assertions.assertEquals("Supplier, Savings (input)", spentNode.getTransactionOutputs().iterator().next().getSpentBy().getLabel());
        Assertions.assertEquals("Savings (received)", paidNode.getTransactionOutputs().iterator().next().getLabel());
        Assertions.assertEquals("Supplier, Savings (change)", changeNode.getTransactionOutputs().iterator().next().getLabel());
    }

    /**
     * A transaction whose label was cleared while its tab stayed open is not labelled again by a later change to the wallet history, such as its
     * confirmation, which leaves its inputs and outputs to take the next label entered.
     */
    @Test
    public void aSentTransactionWithAClearedLabelIsNotLabelledAgain() throws Exception {
        Wallet wallet = createWallet();
        wallet.setStoredBlockHeight(800000);
        Iterator<WalletNode> receiveNodes = wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator();
        WalletNode spentNode = receiveNodes.next();
        WalletNode paidNode = receiveNodes.next();
        WalletNode changeNode = wallet.getNode(KeyPurpose.CHANGE).getChildren().iterator().next();

        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        transaction.addOutput(10000L, Address.fromString(EXTERNAL_ADDRESS));
        transaction.addOutput(20000L, paidNode.getAddress());
        transaction.addOutput(30000L, changeNode.getAddress());
        Sha256Hash txid = transaction.getTxId();
        BlockTransaction blockTransaction = new BlockTransaction(txid, 0, new Date(1700000000000L), 1000L, transaction);
        blockTransaction.setLabel("");
        wallet.updateTransactions(Map.of(txid, blockTransaction));

        spend(spentNode, txid);
        paidNode.getTransactionOutputs().add(new BlockTransactionHashIndex(txid, 0, null, null, 1, 20000L));
        changeNode.getTransactionOutputs().add(new BlockTransactionHashIndex(txid, 0, null, null, 2, 30000L));

        WalletHistoryChangedEvent event = new WalletHistoryChangedEvent(wallet, null, List.of(spentNode, paidNode, changeNode), List.of());
        Assertions.assertTrue(HeadersController.labelSentTransaction(event, txid, blockTransaction, "Supplier", new TreeMap<>(Map.of(0, "Supplier", 1, "Savings"))).isEmpty());

        Assertions.assertEquals("", blockTransaction.getLabel());
        Assertions.assertNull(spentNode.getTransactionOutputs().iterator().next().getSpentBy().getLabel());
        Assertions.assertNull(paidNode.getTransactionOutputs().iterator().next().getLabel());
        Assertions.assertNull(changeNode.getTransactionOutputs().iterator().next().getLabel());
    }

    /**
     * The transaction tab asks again each time the history of the wallet changes, for as long as it is open.
     */
    @Test
    public void coinsOfTheWalletAreNotSearchedWithNoPaymentLabelLeftToStore() throws Exception {
        Wallet wallet = new Wallet("Sender") {
            @Override
            public Map<BlockTransactionHashIndex, WalletNode> getWalletTxos() {
                throw new AssertionError("Searched the coins of the wallet");
            }
        };

        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        transaction.addOutput(10000L, Address.fromString(EXTERNAL_ADDRESS));
        transaction.addOutput(20000L, Address.fromString(EXTERNAL_ADDRESS));
        wallet.setExternalOutputLabel(new HashIndex(transaction.getTxId(), 0), "Supplier");

        Assertions.assertTrue(HeadersController.getExternalOutputLabels(wallet, transaction, Map.of(0, "Supplier", 1, "   ")).isEmpty());
    }

    @Test
    public void paymentLabelsOfAReceivedTransactionAreNotExternalOutputLabels() throws Exception {
        Wallet wallet = createWallet();
        WalletNode receiveNode = wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator().next();

        //The wallet of a recipient, open alongside that of the sender, holds the transaction but did not fund it
        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        transaction.addOutput(10000L, receiveNode.getAddress());
        transaction.addOutput(20000L, Address.fromString(EXTERNAL_ADDRESS));
        receiveNode.getTransactionOutputs().add(new BlockTransactionHashIndex(transaction.getTxId(), 0, null, null, 0, 10000L));

        Assertions.assertTrue(HeadersController.getExternalOutputLabels(wallet, transaction, Map.of(0, "Received", 1, "Other recipient")).isEmpty());
    }

    @Test
    public void paymentLabelsOfAReplacedTransactionAreNotExternalOutputLabels() throws Exception {
        Wallet wallet = createWallet();
        WalletNode spentNode = wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator().next();

        Transaction replaced = new Transaction();
        replaced.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        replaced.addOutput(10000L, Address.fromString(EXTERNAL_ADDRESS));

        Transaction replacement = new Transaction();
        replacement.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        replacement.addOutput(9000L, Address.fromString(EXTERNAL_ADDRESS));
        spend(spentNode, replacement.getTxId());

        Assertions.assertTrue(HeadersController.getExternalOutputLabels(wallet, replaced, Map.of(0, "Supplier")).isEmpty());
        Assertions.assertEquals(Map.of(new HashIndex(replacement.getTxId(), 0), "Supplier"), HeadersController.getExternalOutputLabels(wallet, replacement, Map.of(0, "Supplier")));
    }

    @Test
    public void paymentLabelsOfASpendFromANestedWalletAreExternalOutputLabelsOfItsMaster() throws Exception {
        DeterministicSeed seed = new DeterministicSeed("absent essay fox snake vast pumpkin height crouch silent bulb excuse razor", "", 0, DeterministicSeed.Type.BIP39);
        Wallet wallet = new Wallet("Master");
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        wallet.getKeystores().add(Keystore.fromSeed(seed, PolicyType.SINGLE_HD, wallet.getScriptType().getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), null));

        PaymentCode externalPaymentCode = new PaymentCode("PM8TJS2JxQ5ztXUpBBRnpTbcUXbUHy2T1abfrb3KkAAtMEGNbey4oumH7Hc578WgQJhPjBxteQ5GHHToTYHE3A1w6p7tU6KSoFmWBVbFGjKPisZDbP97");
        Wallet nestedWallet = wallet.addChildWallet(externalPaymentCode, ScriptType.P2WPKH, "Nested");
        Assertions.assertTrue(nestedWallet.isNested());
        WalletNode nestedNode = nestedWallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator().next();

        Transaction transaction = new Transaction();
        transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
        transaction.addOutput(10000L, Address.fromString(EXTERNAL_ADDRESS));
        spend(nestedNode, transaction.getTxId());

        Assertions.assertEquals(Map.of(new HashIndex(transaction.getTxId(), 0), "Supplier"),
                HeadersController.getExternalOutputLabels(nestedWallet.resolveMasterWallet(), transaction, Map.of(0, "Supplier")));
    }

    @Test
    public void paymentsOfTheSameAmountToTheSameAddressKeepTheirOwnLabels() throws Exception {
        Address address = Address.fromString(EXTERNAL_ADDRESS);
        Payment firstInvoice = new Payment(address, "Invoice 12", 10000L, false);
        Payment secondInvoice = new Payment(address, "Invoice 13", 10000L, false);
        Payment otherAmount = new Payment(address, "Invoice 14", 20000L, false);
        List<Payment> createdPayments = List.of(firstInvoice, otherAmount, secondInvoice);

        //The outputs of the transaction, in the order they are found in it
        Set<Payment> matchedPayments = new HashSet<>();
        Assertions.assertSame(firstInvoice, HeadersController.getCreatedPayment(createdPayments, matchedPayments, new Payment(address, null, 10000L, false), null));
        Assertions.assertSame(secondInvoice, HeadersController.getCreatedPayment(createdPayments, matchedPayments, new Payment(address, null, 10000L, false), null));
        Assertions.assertSame(otherAmount, HeadersController.getCreatedPayment(createdPayments, matchedPayments, new Payment(address, null, 20000L, false), null));

        //An output with no payment left to match, or none of its amount, was not among those created
        Assertions.assertNull(HeadersController.getCreatedPayment(createdPayments, matchedPayments, new Payment(address, null, 10000L, false), null));
        Assertions.assertNull(HeadersController.getCreatedPayment(createdPayments, new HashSet<>(), new Payment(address, null, 30000L, false), null));
    }

    private static void spend(WalletNode node, Sha256Hash spendingTxid) {
        BlockTransactionHashIndex txo = new BlockTransactionHashIndex(FUNDING_TXID, 100, null, null, 0, 100000L);
        txo.setSpentBy(new BlockTransactionHashIndex(spendingTxid, 0, null, null, 0, 100000L));
        node.getTransactionOutputs().add(txo);
    }

    private static Wallet createWallet() {
        Wallet wallet = new Wallet("Sender");
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);

        Keystore keystore = new Keystore("Test Keystore");
        keystore.setSource(KeystoreSource.SW_WATCH);
        keystore.setWalletModel(WalletModel.SPARROW);
        keystore.setKeyDerivation(new KeyDerivation("73c5da0a", "m/84'/0'/0'"));
        keystore.setExtendedPublicKey(ExtendedKey.fromDescriptor(XPUB));
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), null));

        return wallet;
    }
}
