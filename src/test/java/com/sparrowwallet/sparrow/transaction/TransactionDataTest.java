package com.sparrowwallet.sparrow.transaction;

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
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;

public class TransactionDataTest {
    private static final Sha256Hash TXID = Sha256Hash.wrap("1111111111111111111111111111111111111111111111111111111111111111");
    private static final String TEST_XPUB = "xpub6BosfCnifzxcFwrSzQiqu2DBVTshkCXacvNsWGYJVVhhawA7d4R5WSWGFNbi8Aw6ZRc1brxMyWMzG3DSSSSoekkudhUd9yLb6qx39T9nMdj";
    private static final Sha256Hash FUNDING_TXID = Sha256Hash.wrap("3333333333333333333333333333333333333333333333333333333333333333");
    private static final Sha256Hash FOREIGN_TXID = Sha256Hash.wrap("4444444444444444444444444444444444444444444444444444444444444444");
    private static final Sha256Hash BLOCK_HASH = Sha256Hash.wrap("2222222222222222222222222222222222222222222222222222222222222222");

    private static Transaction getTransaction() {
        Transaction transaction = new Transaction();
        transaction.addInput(BLOCK_HASH, 0, new Script(new byte[0]));
        transaction.addOutput(1000, new Script(new byte[] {0x51}));
        return transaction;
    }

    @Test
    public void unprovenHeightIsServerReported() {
        TransactionData txdata = new TransactionData("tx", new BlockTransaction(TXID, 100, null, null, getTransaction()));
        Assertions.assertTrue(txdata.isServerReported(Collections.emptySet()));
    }

    @Test
    public void provenHeightIsNotServerReported() {
        TransactionData txdata = new TransactionData("tx", new BlockTransaction(TXID, 100, null, null, getTransaction(), BLOCK_HASH));
        Assertions.assertFalse(txdata.isServerReported(Collections.emptySet()));
    }

    @Test
    public void walletTransactionIsNotServerReported() {
        BlockTransaction blockTransaction = new BlockTransaction(TXID, 100, null, null, getTransaction());
        Wallet wallet = new Wallet();
        wallet.updateTransactions(Map.of(TXID, blockTransaction));
        TransactionData txdata = new TransactionData("tx", blockTransaction);
        Assertions.assertFalse(txdata.isServerReported(List.of(wallet)));
    }

    @Test
    public void viewedTransactionIsNotTheWalletCopy() {
        BlockTransaction blockTransaction = new BlockTransaction(TXID, 100, null, null, getTransaction());
        TransactionData txdata = new TransactionData("tx", blockTransaction);
        Assertions.assertNotSame(blockTransaction.getTransaction(), txdata.getTransaction());
        Assertions.assertEquals(blockTransaction.getTransaction().getTxId(), txdata.getTransaction().getTxId());

        txdata.getTransaction().setLocktime(500);
        Assertions.assertEquals(0, blockTransaction.getTransaction().getLocktime());
    }

    @Test
    public void noStatusIsNotServerReported() {
        Assertions.assertFalse(new TransactionData("tx", new Transaction()).isServerReported(Collections.emptySet()));
    }

    /**
     * The signing wallet nodes are those holding an output the transaction spends, then those its outputs pay to, change before receive, in transaction
     * order. Inputs and outputs that are not the wallet's are passed over.
     */
    @Test
    public void signingWalletNodesAreTheSpentAndPaidNodesInTransactionOrder() {
        Network.set(Network.MAINNET);
        try {
            Wallet wallet = testWallet();
            WalletNode spentReceive = node(wallet, KeyPurpose.RECEIVE, 2);
            WalletNode spentChange = node(wallet, KeyPurpose.CHANGE, 1);
            spentReceive.getTransactionOutputs().add(new BlockTransactionHashIndex(FUNDING_TXID, 100, new Date(0), 0L, 0, 50000));
            spentChange.getTransactionOutputs().add(new BlockTransactionHashIndex(FUNDING_TXID, 100, new Date(0), 0L, 1, 20000));
            //An output of the wallet at another index of the same transaction is not spent
            node(wallet, KeyPurpose.RECEIVE, 3).getTransactionOutputs().add(new BlockTransactionHashIndex(FUNDING_TXID, 100, new Date(0), 0L, 2, 10000));

            WalletNode paidChange = node(wallet, KeyPurpose.CHANGE, 0);
            WalletNode paidReceive = node(wallet, KeyPurpose.RECEIVE, 0);

            Transaction transaction = new Transaction();
            transaction.addInput(FUNDING_TXID, 1, new Script(new byte[0]));
            transaction.addInput(FOREIGN_TXID, 0, new Script(new byte[0]));
            transaction.addInput(FUNDING_TXID, 0, new Script(new byte[0]));
            transaction.addOutput(30000, paidReceive.getAddress());
            transaction.addOutput(10000, new Script(new byte[] {0x51}));
            transaction.addOutput(25000, paidChange.getAddress());

            TransactionData txdata = new TransactionData("tx", transaction);
            txdata.setSigningWallet(wallet);

            Assertions.assertEquals(List.of(spentChange, spentReceive, paidReceive, paidChange), new ArrayList<>(txdata.getSigningWalletNodes()));
        } finally {
            Network.set(null);
        }
    }

    @Test
    public void transactionWithNothingOfTheWalletHasNoSigningWalletNodes() {
        Network.set(Network.MAINNET);
        try {
            Transaction transaction = new Transaction();
            transaction.addInput(FOREIGN_TXID, 0, new Script(new byte[0]));
            transaction.addOutput(10000, new Script(new byte[] {0x51}));

            TransactionData txdata = new TransactionData("tx", transaction);
            txdata.setSigningWallet(testWallet());

            Assertions.assertTrue(txdata.getSigningWalletNodes().isEmpty());
        } finally {
            Network.set(null);
        }
    }

    private static WalletNode node(Wallet wallet, KeyPurpose keyPurpose, int index) {
        return wallet.getNode(keyPurpose).getChildren().stream().filter(node -> node.getIndex() == index).findFirst().orElseThrow();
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
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(wallet, 3);
        wallet.getNode(KeyPurpose.CHANGE).fillToIndex(wallet, 1);

        return wallet;
    }
}
