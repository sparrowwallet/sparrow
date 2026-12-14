package com.sparrowwallet.sparrow.net;

import com.github.arteam.simplejsonrpc.client.Transport;
import com.google.common.net.HostAndPort;
import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.psbt.PSBT;
import com.sparrowwallet.drongo.silentpayments.SilentPayment;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentScanAddress;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentUtils;
import com.sparrowwallet.drongo.wallet.BlockTransactionHash;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.MaxUtxoSelector;
import com.sparrowwallet.drongo.wallet.MnemonicException;
import com.sparrowwallet.drongo.wallet.Payment;
import com.sparrowwallet.drongo.wallet.Status;
import com.sparrowwallet.drongo.wallet.TransactionParameters;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.sparrow.TestHome;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigInteger;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a batch of silent payments entries adds to a wallet. The entries held for a subscription are all processed again on every refresh, so an entry
 * that cannot be processed is passed over rather than failing the batch it is in and each one after it.
 */
public class SilentPaymentsBatchTest {
    private static final String UNKNOWN_TXID = "1100000000000000000000000000000000000000000000000000000000000000";

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    private ElectrumServerRpc previousElectrumServerRpc;
    private CloseableTransport previousTransport;
    private ServerCapability previousServerCapability;
    private final Map<String, Transaction> served = new LinkedHashMap<>();
    private final Set<String> refusedTxids = new HashSet<>();
    private final Set<String> usedScriptHashes = new HashSet<>();
    private final Map<String, String> paymentTxids = new HashMap<>();

    @BeforeAll
    public static void setUpAll() {
        testHome = TestHome.use(tempHome);
    }

    @AfterAll
    public static void tearDownAll() {
        testHome.restore();
    }

    @BeforeEach
    public void setUp() {
        Network.set(Network.TESTNET);
        previousElectrumServerRpc = ElectrumServer.electrumServerRpc;
        previousTransport = ElectrumServer.transport;
        previousServerCapability = ElectrumServer.serverCapability;
        ElectrumServer.transport = new TcpTransport(HostAndPort.fromParts("localhost", 1));
        ElectrumServer.serverCapability = new ServerCapability(false, false, false);
        ElectrumServer.electrumServerRpc = new SimpleElectrumServerRpc() {
            @Override
            public Map<String, String> getTransactions(Transport transport, Wallet wallet, Set<String> txids) {
                if(txids.stream().anyMatch(refusedTxids::contains)) {
                    throw new ElectrumServerRpcException("Error getting transactions");
                }

                Map<String, String> result = new LinkedHashMap<>();
                txids.forEach(txid -> result.put(txid, served.containsKey(txid) ? Utils.bytesToHex(served.get(txid).bitcoinSerialize()) : Sha256Hash.ZERO_HASH.toString()));
                return result;
            }

            @Override
            public String broadcastTransaction(Transport transport, String txHex) {
                return new Transaction(Utils.hexToBytes(txHex)).getTxId().toString();
            }

            @Override
            public Map<String, String> subscribeScriptHashes(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes) {
                Map<String, String> result = new LinkedHashMap<>();
                pathScriptHashes.forEach((path, scriptHash) -> result.put(path, usedScriptHashes.contains(scriptHash) ? Sha256Hash.of(scriptHash.getBytes()).toString() : null));
                return result;
            }

            @Override
            public Map<String, ScriptHashTx[]> getScriptHashHistory(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes, boolean failOnError) {
                Map<String, ScriptHashTx[]> result = new LinkedHashMap<>();
                pathScriptHashes.forEach((path, scriptHash) -> result.put(path, paymentTxids.containsKey(scriptHash)
                        ? new ScriptHashTx[] {new ScriptHashTx(0, paymentTxids.get(scriptHash), 0L)} : new ScriptHashTx[0]));
                return result;
            }
        };
    }

    @AfterEach
    public void tearDown() {
        ElectrumServer.electrumServerRpc = previousElectrumServerRpc;
        ElectrumServer.transport = previousTransport;
        ElectrumServer.serverCapability = previousServerCapability;
        ElectrumServer.clearPreviousServerState();
        Network.set(null);
    }

    @Test
    public void addsANodeForEachPaymentFound() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        List<SilentPaymentsTx> entries = List.of(payment(wallet, 1, 10000L), payment(wallet, 2, 20000L));

        Set<WalletNode> affectedNodes = new ElectrumServer().processSilentPaymentBatch(wallet, entries);

        assertEquals(2, affectedNodes.size());
        assertEquals(30000L, walletBalance(wallet));
    }

    /**
     * A transaction can leave the mempool between being announced and being fetched. The entry naming it is skipped as a malformed one is, and
     * nothing is recorded for it, so the other entries of this batch and of those that follow are still processed.
     */
    @Test
    public void skipsAnEntryWhoseTransactionTheServerDoesNotSupply() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        SilentPaymentsTx first = payment(wallet, 1, 10000L);
        SilentPaymentsTx unfetchable = new SilentPaymentsTx(0, UNKNOWN_TXID, first.tweak_key);

        assertEquals(1, new ElectrumServer().processSilentPaymentBatch(wallet, List.of(unfetchable, first)).size());
        assertFalse(wallet.getTransactions().containsKey(Sha256Hash.wrap(UNKNOWN_TXID)));

        SilentPaymentsTx second = payment(wallet, 2, 20000L);
        assertEquals(1, new ElectrumServer().processSilentPaymentBatch(wallet, List.of(unfetchable, first, second)).size());
        assertEquals(2, wallet.getNode(KeyPurpose.RECEIVE).getChildren().size());
        assertEquals(30000L, walletBalance(wallet));
    }

    /**
     * A skipped entry is asked for again on each refresh, so its payment is found once the server has the transaction.
     */
    @Test
    public void findsAPaymentOnceTheServerSuppliesItsTransaction() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        SilentPaymentsTx payment = payment(wallet, 1, 10000L);
        Transaction transaction = served.remove(payment.tx_hash);

        assertTrue(new ElectrumServer().processSilentPaymentBatch(wallet, List.of(payment)).isEmpty());
        assertEquals(0L, walletBalance(wallet));

        served.put(payment.tx_hash, transaction);
        assertEquals(1, new ElectrumServer().processSilentPaymentBatch(wallet, List.of(payment)).size());
        assertEquals(10000L, walletBalance(wallet));
    }

    /**
     * A failed script hash fetch leaves the unfetchable placeholder in the wallet's transactions. It is fetched again rather than taken as the transaction.
     */
    @Test
    public void fetchesAgainATransactionTheWalletHoldsAsUnfetchable() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        SilentPaymentsTx payment = payment(wallet, 1, 10000L);
        wallet.updateTransactions(Map.of(Sha256Hash.wrap(payment.tx_hash), ElectrumServer.UNFETCHABLE_BLOCK_TRANSACTION));

        assertEquals(1, new ElectrumServer().processSilentPaymentBatch(wallet, List.of(payment)).size());
        assertEquals(10000L, walletBalance(wallet));
    }

    /**
     * A payment is only known to be the wallet's once its node exists, so a spend of it reported in the same batch is checked for the wallet's signature
     * after that. One without it reaches neither the wallet's transactions nor the payment, and no node is kept for what it pays the wallet.
     */
    @Test
    public void leavesOutAnUnsignedSpendOfAPaymentInTheSameBatch() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        SilentPaymentsTx payment = payment(wallet, 1, 10000L);
        SilentPaymentsTx spend = payment(wallet, 2, new HashIndex(Sha256Hash.wrap(payment.tx_hash), 0), 9000L);

        Set<WalletNode> affectedNodes = new ElectrumServer().processSilentPaymentBatch(wallet, List.of(payment, spend));

        assertEquals(1, affectedNodes.size());
        assertEquals(1, wallet.getNode(KeyPurpose.RECEIVE).getChildren().size());
        assertTrue(wallet.getTransactions().containsKey(Sha256Hash.wrap(payment.tx_hash)));
        assertFalse(wallet.getTransactions().containsKey(Sha256Hash.wrap(spend.tx_hash)));
        assertTrue(wallet.getWalletTxos().keySet().stream().noneMatch(BlockTransactionHashIndex::isSpent));
        assertEquals(10000L, walletBalance(wallet));
    }

    /**
     * A spend the wallet signed is recorded against the payment it spends where both are found by the same batch.
     */
    @Test
    public void keepsASignedSpendOfAPaymentInTheSameBatch() throws Exception {
        Wallet signer = signingSilentPaymentsWallet();
        SilentPaymentsTx payment = payment(signer, 1, 10000L);
        new ElectrumServer().processSilentPaymentBatch(signer, List.of(payment));
        TransactionParameters params = new TransactionParameters(List.of(new MaxUtxoSelector()), Collections.emptyList(),
                List.of(new Payment(ScriptType.P2WPKH.getAddress(new byte[20]), "test", 9000L, true)), Collections.emptyList(),
                Collections.emptySet(), 1.0d, 1.0d, 1.0d, null, 1, false, true, true);
        PSBT psbt = signer.createWalletTransaction(params).createPSBT();
        signer.sign(psbt);
        signer.finalise(psbt);
        Transaction spend = psbt.extractTransaction();

        Wallet wallet = signingSilentPaymentsWallet();
        Set<WalletNode> affectedNodes = new ElectrumServer().processSilentPaymentBatch(wallet, List.of(payment, spend(spend, payment)));

        assertEquals(1, affectedNodes.size());
        assertTrue(wallet.getTransactions().containsKey(spend.getTxId()));
        assertTrue(wallet.getWalletTxos().keySet().stream().allMatch(txo -> txo.isSpent() && txo.getSpentBy().getHash().equals(spend.getTxId())));
        assertEquals(0L, walletBalance(wallet));
    }

    /**
     * The signatures of a spend cannot be checked where the server does not supply the other transactions it spends. The batch then fails having
     * added nothing to the wallet, and adds its payments once they can be.
     */
    @Test
    public void addsNothingWhereTheSignaturesCannotBeChecked() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        SilentPaymentsTx payment = payment(wallet, 1, 10000L);
        Transaction spend = new Transaction();
        spend.addInput(Sha256Hash.wrap(payment.tx_hash), 0, new Script(new byte[0]));
        spend.addInput(Sha256Hash.wrap(UNKNOWN_TXID), 0, new Script(new byte[0]));
        spend.addOutput(9000L, ScriptType.P2WPKH.getAddress(new byte[20]));
        List<SilentPaymentsTx> entries = List.of(payment, spend(spend, payment));

        refusedTxids.add(UNKNOWN_TXID);
        assertThrows(ServerException.class, () -> new ElectrumServer().processSilentPaymentBatch(wallet, entries));
        assertTrue(wallet.getNode(KeyPurpose.RECEIVE).getChildren().isEmpty());
        assertTrue(wallet.getTransactions().isEmpty());

        refusedTxids.clear();
        assertEquals(1, new ElectrumServer().processSilentPaymentBatch(wallet, entries).size());
        assertFalse(wallet.getTransactions().containsKey(spend.getTxId()));
        assertEquals(10000L, walletBalance(wallet));
    }

    /**
     * A node takes the labels and status kept for it from before the wallet's nodes were cleared. Where the batch fails they stay with the wallet, for the
     * node to take when the batch is next processed.
     */
    @Test
    public void keepsLabelsAndStatusWhereTheSignaturesCannotBeChecked() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        SilentPaymentsTx payment = payment(wallet, 1, 10000L);
        Map<String, String> detachedLabels = detachedLabels(payment);
        wallet.getDetachedLabels().putAll(detachedLabels);
        Transaction spend = new Transaction();
        spend.addInput(Sha256Hash.wrap(payment.tx_hash), 0, new Script(new byte[0]));
        spend.addInput(Sha256Hash.wrap(UNKNOWN_TXID), 0, new Script(new byte[0]));
        spend.addOutput(9000L, ScriptType.P2WPKH.getAddress(new byte[20]));
        List<SilentPaymentsTx> entries = List.of(payment, spend(spend, payment));

        refusedTxids.add(UNKNOWN_TXID);
        assertThrows(ServerException.class, () -> new ElectrumServer().processSilentPaymentBatch(wallet, entries));
        assertEquals(detachedLabels, wallet.getDetachedLabels());

        refusedTxids.clear();
        new ElectrumServer().processSilentPaymentBatch(wallet, entries);
        WalletNode node = wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator().next();
        BlockTransactionHashIndex output = node.getTransactionOutputs().iterator().next();
        assertEquals("address", node.getLabel());
        assertEquals("output", output.getLabel());
        assertEquals(Status.FROZEN, output.getStatus());
    }

    /**
     * The labels and status kept for what a transaction pays the wallet stay with the wallet where the transaction is left out.
     */
    @Test
    public void keepsLabelsAndStatusOfWhatALeftOutSpendPays() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        SilentPaymentsTx payment = payment(wallet, 1, 10000L);
        SilentPaymentsTx spend = payment(wallet, 2, new HashIndex(Sha256Hash.wrap(payment.tx_hash), 0), 9000L);
        Map<String, String> detachedLabels = detachedLabels(spend);
        wallet.getDetachedLabels().putAll(detachedLabels);

        new ElectrumServer().processSilentPaymentBatch(wallet, List.of(payment, spend));

        assertFalse(wallet.getTransactions().containsKey(Sha256Hash.wrap(spend.tx_hash)));
        assertEquals(detachedLabels, wallet.getDetachedLabels());
    }

    /**
     * A transaction broadcast from here is taken from those kept rather than fetched. A spend in the same batch of what it pays the wallet is checked
     * against it as against one that was fetched.
     */
    @Test
    public void leavesOutAnUnsignedSpendOfABroadcastPaymentInTheSameBatch() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        SilentPaymentsTx payment = payment(wallet, 3, 10000L);
        new ElectrumServer().broadcastTransaction(served.get(payment.tx_hash), null);
        Transaction spend = new Transaction();
        spend.addInput(Sha256Hash.wrap(payment.tx_hash), 0, new Script(new byte[0]));
        spend.addOutput(9000L, ScriptType.P2WPKH.getAddress(new byte[20]));

        Set<WalletNode> affectedNodes = new ElectrumServer().processSilentPaymentBatch(wallet, List.of(payment, spend(spend, payment)));

        assertEquals(1, affectedNodes.size());
        assertFalse(wallet.getTransactions().containsKey(spend.getTxId()));
        assertEquals(10000L, walletBalance(wallet));
    }

    /**
     * A transaction broadcast from here is not fetched, and reaches the wallet along with the node for what it pays the wallet as one that was fetched
     * does. The history fetched afterwards does not always include that node, and its output would then belong to a transaction the wallet does not hold.
     */
    @Test
    public void addsABroadcastPaymentToTheWallet() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        SilentPaymentsTx payment = payment(wallet, 4, 10000L);
        new ElectrumServer().broadcastTransaction(served.get(payment.tx_hash), null);

        Set<WalletNode> affectedNodes = new ElectrumServer().processSilentPaymentBatch(wallet, List.of(payment));

        assertEquals(1, affectedNodes.size());
        assertTrue(wallet.getTransactions().containsKey(Sha256Hash.wrap(payment.tx_hash)));
        assertEquals(10000L, walletBalance(wallet));
    }

    /**
     * A transaction broadcast from here is kept for every open wallet to take, and a wallet's transaction carries what is that wallet's own: the label
     * and the row it is stored in. Each wallet that takes it holds a transaction of its own.
     */
    @Test
    public void holdsABroadcastPaymentApartFromThatOfAnotherWallet() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        Wallet otherWallet = silentPaymentsWallet();
        SilentPaymentsTx payment = payment(wallet, 5, 10000L);
        Sha256Hash txid = Sha256Hash.wrap(payment.tx_hash);
        new ElectrumServer().broadcastTransaction(served.get(payment.tx_hash), null);

        new ElectrumServer().processSilentPaymentBatch(wallet, List.of(payment));
        new ElectrumServer().processSilentPaymentBatch(otherWallet, List.of(payment));

        assertTrue(wallet.getTransactions().containsKey(txid));
        assertTrue(otherWallet.getTransactions().containsKey(txid));
        assertNotSame(wallet.getTransactions().get(txid), otherWallet.getTransactions().get(txid));
    }

    /**
     * Silent payments nodes are not derived, so the wallet may hold a node without those below it. Fetching its history does not try to fill to it.
     */
    @Test
    public void fetchesTheHistoryOfNodesWithoutContiguousIndexes() {
        Wallet wallet = silentPaymentsWallet();
        WalletNode node = wallet.getNode(KeyPurpose.RECEIVE).addSilentPaymentChild(wallet, 1, Utils.hexToBytes("c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4"));
        usedScriptHashes.add(ElectrumServer.getScriptHash(node));

        Map<WalletNode, Set<BlockTransactionHash>> history = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> new ElectrumServer().getHistory(wallet));
        assertTrue(history.containsKey(node));
        assertEquals(1, wallet.getNode(KeyPurpose.RECEIVE).getChildren().size());
    }

    /**
     * A deterministic wallet still derives and fetches nodes to the gap limit past the highest used one.
     */
    @Test
    public void fetchesTheHistoryOfDeterministicNodesToTheGapLimit() {
        Wallet wallet = deterministicWallet();
        WalletNode receiveNode = wallet.getNode(KeyPurpose.RECEIVE);
        receiveNode.fillToIndex(wallet, 1);
        WalletNode usedNode = receiveNode.getChildren().stream().filter(node -> node.getIndex() == 1).findFirst().orElseThrow();
        Transaction transaction = new Transaction();
        transaction.addInput(Sha256Hash.of(new byte[] {1}), 0, new Script(new byte[0]));
        transaction.addOutput(10000L, usedNode.getAddress());
        served.put(transaction.getTxId().toString(), transaction);
        usedScriptHashes.add(ElectrumServer.getScriptHash(usedNode));
        paymentTxids.put(ElectrumServer.getScriptHash(usedNode), transaction.getTxId().toString());

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> new ElectrumServer().getHistory(wallet));
        assertEquals(2 + wallet.getGapLimit(), receiveNode.getChildren().size());
    }

    /**
     * Builds a payment to the wallet's silent payment address, which the server then holds in its mempool, returning the entry a subscription reports for it.
     */
    private SilentPaymentsTx payment(Wallet wallet, int sender, long amount) throws Exception {
        return payment(wallet, sender, new HashIndex(Sha256Hash.of(new byte[] {(byte)sender}), 0), amount);
    }

    /**
     * As above for a payment spending the given outpoint, which it carries no signature for.
     */
    private SilentPaymentsTx payment(Wallet wallet, int sender, HashIndex outpoint, long amount) throws Exception {
        ECKey senderKey = ECKey.fromPrivate(BigInteger.valueOf(1000 + sender));
        SilentPayment silentPayment = new SilentPayment(wallet.getSilentPaymentScanAddress().getSilentPaymentAddress(), null, amount, false);
        SilentPaymentUtils.computeOutputAddresses(List.of(silentPayment), senderKey, Set.of(outpoint));

        Transaction transaction = new Transaction();
        transaction.addInput(outpoint.getHash(), outpoint.getIndex(), new Script(new byte[0]));
        transaction.addOutput(amount, silentPayment.getAddress());
        served.put(transaction.getTxId().toString(), transaction);

        ECKey senderPubKey = ECKey.fromPublicOnly(senderKey);
        BigInteger inputHash = SilentPaymentUtils.getInputHash(Set.of(outpoint), senderPubKey);
        return new SilentPaymentsTx(0, transaction.getTxId().toString(), Utils.bytesToHex(senderPubKey.multiply(inputHash, true).getPubKey(true)));
    }

    /**
     * Has the server hold the given spend of a payment in its mempool, returning the entry a subscription reports for it.
     */
    private SilentPaymentsTx spend(Transaction spend, SilentPaymentsTx payment) {
        served.put(spend.getTxId().toString(), spend);
        return new SilentPaymentsTx(0, spend.getTxId().toString(), payment.tweak_key);
    }

    /**
     * The labels and status a wallet keeps for the address and output of a payment whose node it no longer has.
     */
    private Map<String, String> detachedLabels(SilentPaymentsTx payment) {
        String address = served.get(payment.tx_hash).getOutputs().get(0).getScript().getToAddress().toString();
        return Map.of(address, "address", payment.tx_hash + "<0", "output", payment.tx_hash + ":0", Status.FROZEN.toString());
    }

    private static long walletBalance(Wallet wallet) {
        return wallet.getWalletUtxos().keySet().stream().mapToLong(BlockTransactionHashIndex::getValue).sum();
    }

    private static Wallet silentPaymentsWallet() {
        ECKey scanKey = ECKey.fromPrivate(Utils.hexToBytes("a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2"));
        ECKey spendKey = ECKey.fromPrivate(Utils.hexToBytes("b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3"));

        Wallet wallet = new Wallet("silentpayments");
        wallet.setPolicyType(PolicyType.SINGLE_SP);
        wallet.setScriptType(ScriptType.P2TR);
        Keystore keystore = new Keystore();
        keystore.setSilentPaymentScanAddress(new SilentPaymentScanAddress(scanKey, ECKey.fromPublicOnly(spendKey)));
        keystore.setKeyDerivation(new KeyDerivation("deadbeef", "m/352'/1'/0'"));
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_SP, ScriptType.P2TR, wallet.getKeystores(), 1));
        return wallet;
    }

    private static Wallet signingSilentPaymentsWallet() throws MnemonicException {
        Wallet wallet = new Wallet("silentpayments");
        wallet.setPolicyType(PolicyType.SINGLE_SP);
        wallet.setScriptType(ScriptType.P2TR);
        DeterministicSeed seed = new DeterministicSeed(Utils.hexToBytes(String.format("%032x", 1)), "", 0);
        wallet.getKeystores().add(Keystore.fromSeed(seed, PolicyType.SINGLE_SP, ScriptType.P2TR.getDefaultDerivation(PolicyType.SINGLE_SP)));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_SP, ScriptType.P2TR, wallet.getKeystores(), 1));
        wallet.setStoredBlockHeight(1);
        return wallet;
    }

    private static Wallet deterministicWallet() {
        Wallet wallet = new Wallet("deterministic");
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        Keystore keystore = new Keystore();
        keystore.setKeyDerivation(new KeyDerivation("00000000", "m/84'/1'/0'"));
        keystore.setExtendedPublicKey(ExtendedKey.fromDescriptor("tpubD6NzVbkrYhZ4XzL5Dhayo67Gorv1YMS7j8pRUvVMd5odC2LBPLAygka9p7748JtSq82FNGPppFEz5xxZUdasBRCqJqXvUHq6xpnsMcYJzeh"));
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), 1));
        return wallet;
    }
}
