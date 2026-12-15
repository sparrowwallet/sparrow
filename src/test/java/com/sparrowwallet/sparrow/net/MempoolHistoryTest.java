package com.sparrowwallet.sparrow.net;

import com.github.arteam.simplejsonrpc.client.Transport;
import com.google.common.net.HostAndPort;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.protocol.TransactionWitness;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentScanAddress;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.io.Config;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a wallet holds of the unconfirmed transactions a server reports, which unlike those in a block are only what the server says they are
 * and can be reported one moment and not the next.
 */
public class MempoolHistoryTest {
    private static final long PAYMENT = 10_000L;

    private static final long FEE = 200L;

    private static final int CONFIRMED_HEIGHT = 800000;

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    private ServerType previousServerType;
    private ElectrumServerRpc previousElectrumServerRpc;
    private CloseableTransport previousTransport;
    private ServerCapability previousServerCapability;
    private MempoolServer server;
    private int coins;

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
        previousServerType = Config.get().getServerType();
        Config.get().setServerType(ServerType.ELECTRUM_SERVER);
        previousElectrumServerRpc = ElectrumServer.electrumServerRpc;
        previousTransport = ElectrumServer.transport;
        previousServerCapability = ElectrumServer.serverCapability;
        ElectrumServer.transport = new UnusedTransport();
        ElectrumServer.serverCapability = null;
        connect(new MempoolServer());
    }

    @AfterEach
    public void tearDown() {
        Config.get().setServerType(previousServerType);
        ElectrumServer.electrumServerRpc = previousElectrumServerRpc;
        ElectrumServer.transport = previousTransport;
        ElectrumServer.serverCapability = previousServerCapability;
        ElectrumServer.clearPreviousServerState();
        ElectrumServer.getSubscribedScriptHashes().clear();
        Network.set(null);
    }

    @Test
    public void holdsATransactionWhileAnOutputRefersToIt() throws Exception {
        Wallet wallet = softwareWallet();
        WalletNode node = receiveNode(wallet, 3);
        WalletNode otherNode = receiveNode(wallet, 4);
        Transaction confirmed = payment(otherNode);
        wallet.updateTransactions(Map.of(confirmed.getTxId(), new BlockTransaction(confirmed.getTxId(), CONFIRMED_HEIGHT, new Date(), 0L, confirmed)));
        refresh(wallet, null);

        Transaction transaction = server.accept(payment(node));
        Transaction other = server.accept(payment(otherNode));
        refresh(wallet, Set.of(node, otherNode));
        assertEquals(Set.of(confirmed.getTxId(), transaction.getTxId(), other.getTxId()), wallet.getTransactions().keySet());

        //The transaction leaves the mempool without being mined, and the address it paid has no history left
        server.drop(transaction);
        refresh(wallet, Set.of(node));

        assertEquals(Set.of(), outputs(node));
        assertEquals(Set.of(other.getTxId()), outputs(otherNode));
        assertEquals(Set.of(confirmed.getTxId(), other.getTxId()), wallet.getTransactions().keySet());
    }

    @Test
    public void holdsTheReplacementOfATransaction() throws Exception {
        Wallet wallet = softwareWallet();
        WalletNode node = receiveNode(wallet, 3);
        refresh(wallet, null);

        Transaction original = server.accept(payment(node));
        refresh(wallet, Set.of(node));
        wallet.getTransactions().get(original.getTxId()).setLabel("Invoice 12");
        node.getTransactionOutputs().iterator().next().setLabel("Deposit");

        Transaction replacement = server.replace(original, payment(node));
        refresh(wallet, Set.of(node));

        assertEquals(Set.of(replacement.getTxId()), outputs(node));
        assertEquals(Set.of(replacement.getTxId()), wallet.getTransactions().keySet());
        //The labels given to the original are kept for its return
        assertEquals("Invoice 12", wallet.getDetachedLabels().get(original.getTxId().toString()));
        assertEquals("Deposit", wallet.getDetachedLabels().get(original.getTxId() + "<0"));

        server.replace(replacement, original);
        refresh(wallet, Set.of(node));

        assertEquals(Set.of(original.getTxId()), wallet.getTransactions().keySet());
        assertEquals("Invoice 12", wallet.getTransactions().get(original.getTxId()).getLabel());
    }

    @Test
    public void clearsAnAddressReportedUnusedOnConnecting() throws Exception {
        Wallet wallet = softwareWallet();
        WalletNode node = receiveNode(wallet, 3);
        WalletNode otherNode = receiveNode(wallet, 4);
        refresh(wallet, null);

        Transaction transaction = server.accept(payment(node));
        Transaction other = server.accept(payment(otherNode));
        refresh(wallet, Set.of(node, otherNode));

        //The transaction is not in the mempool of the server next connected to, which knows only what the wallet holds
        MempoolServer next = new MempoolServer();
        next.mempool.add(other);
        connect(next);
        refresh(wallet, null);

        assertEquals(Set.of(), outputs(node));
        assertEquals(Set.of(other.getTxId()), outputs(otherNode));
        assertEquals(Set.of(other.getTxId()), wallet.getTransactions().keySet());
        assertTrue(wallet.getWalletUtxos().keySet().stream().allMatch(utxo -> utxo.getHash().equals(other.getTxId())));
    }

    @Test
    public void keepsAnAddressTheServerDidNotAnswerFor() throws Exception {
        Wallet wallet = softwareWallet();
        WalletNode node = receiveNode(wallet, 3);
        WalletNode otherNode = receiveNode(wallet, 4);
        refresh(wallet, null);

        Transaction transaction = server.accept(payment(node));
        Transaction other = server.accept(payment(otherNode));
        refresh(wallet, Set.of(node, otherNode));

        MempoolServer next = new MempoolServer();
        next.mempool.add(other);
        next.unanswered.add(ElectrumServer.getScriptHash(node));
        connect(next);
        refresh(wallet, null);

        assertEquals(Set.of(transaction.getTxId()), outputs(node));
        assertEquals(Set.of(transaction.getTxId(), other.getTxId()), wallet.getTransactions().keySet());
    }

    @Test
    public void keepsAnAddressOfASilentPaymentsWalletReportedUnusedOnConnecting() throws Exception {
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
        WalletNode receiveNode = wallet.getNode(KeyPurpose.RECEIVE);
        WalletNode node = receiveNode.addSilentPaymentChild(wallet, 0, Utils.hexToBytes("c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4"));
        WalletNode otherNode = receiveNode.addSilentPaymentChild(wallet, 1, Utils.hexToBytes("d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5"));
        refresh(wallet, null);

        Transaction transaction = server.accept(payment(node));
        Transaction other = server.accept(payment(otherNode));
        refresh(wallet, Set.of(node, otherNode));
        assertEquals(Set.of(transaction.getTxId()), outputs(node));

        //The addresses of the wallet are those its scan has found, and the scan of the server next connected to may not have reached this one
        MempoolServer next = new MempoolServer();
        next.mempool.add(other);
        connect(next);
        refresh(wallet, null);

        assertEquals(Set.of(transaction.getTxId()), outputs(node));
        assertEquals(Set.of(transaction.getTxId(), other.getTxId()), wallet.getTransactions().keySet());
    }

    @Test
    public void refreshesInFullWhereEveryUsedAddressIsReportedUnused() throws Exception {
        Wallet wallet = softwareWallet();
        WalletNode node = receiveNode(wallet, 3);
        refresh(wallet, null);

        Transaction transaction = server.accept(payment(node));
        refresh(wallet, Set.of(node));

        connect(new MempoolServer());
        assertThrows(AllHistoryChangedException.class, () -> refresh(wallet, null));

        assertEquals(Set.of(transaction.getTxId()), outputs(node));
        assertEquals(Set.of(transaction.getTxId()), wallet.getTransactions().keySet());
    }

    @Test
    public void holdsATransactionAsItWasSupplied() throws Exception {
        Wallet wallet = softwareWallet();
        WalletNode node = receiveNode(wallet, 3);
        refresh(wallet, null);

        Transaction transaction = new Transaction();
        TransactionWitness witness = new TransactionWitness(transaction, List.of(new byte[72], new byte[33]));
        transaction.addInput(Sha256Hash.wrap(String.format("%064x", 0xc0 + coins++)), 0, new Script(new byte[0]), witness);
        transaction.addInput(Sha256Hash.wrap(String.format("%064x", 0xc0 + coins++)), 1, new Script(Utils.hexToBytes("0101")));
        transaction.addOutput(PAYMENT, node.getAddress());
        transaction.addOutput(0, new Script(Utils.hexToBytes("6a04deadbeef")));
        server.accept(transaction);
        refresh(wallet, Set.of(node));

        assertArrayEquals(transaction.bitcoinSerialize(), wallet.getTransactions().get(transaction.getTxId()).getTransaction().bitcoinSerialize());
        assertEquals(Set.of(transaction.getTxId()), outputs(node));
    }

    @Test
    public void asksAgainForATransactionThatCouldNotBeHeld() throws Exception {
        Wallet wallet = softwareWallet();
        refresh(wallet, null);

        Transaction repeatedInput = payment(receiveNode(wallet, 3));
        repeatedInput.addInput(repeatedInput.getInputs().getFirst().getOutpoint().getHash(), 0, new Script(new byte[0]));

        Transaction excessiveValue = payment(receiveNode(wallet, 4));
        excessiveValue.addOutput(Transaction.MAX_SATOSHIS + 1, receiveNode(wallet, 4).getAddress());

        Transaction negativeValue = payment(receiveNode(wallet, 5));
        negativeValue.addOutput(-1, receiveNode(wallet, 5).getAddress());

        byte[] data = new byte[Transaction.MAX_BLOCK_SIZE_VBYTES];
        Transaction excessiveWeight = payment(receiveNode(wallet, 6));
        excessiveWeight.addOutput(0, new Script(Utils.concat(Utils.hexToBytes("6a4e40420f00"), data)));
        assertEquals(data.length, 0x0f4240);
        assertTrue(excessiveWeight.getSize() < Transaction.MAX_BLOCK_SIZE_VBYTES * Transaction.WITNESS_SCALE_FACTOR);

        Transaction notSupplied = payment(receiveNode(wallet, 7));
        server.withheld.add(notSupplied.getTxId().toString());

        List<Transaction> refused = List.of(repeatedInput, excessiveValue, negativeValue, excessiveWeight, notSupplied);
        Set<Sha256Hash> held = new HashSet<>();
        for(int i = 0; i < refused.size(); i++) {
            WalletNode node = receiveNode(wallet, 3 + i);
            server.accept(refused.get(i));
            assertThrows(IllegalStateException.class, () -> refresh(wallet, Set.of(node)), "Transaction " + i);
            assertEquals(held, wallet.getTransactions().keySet(), "Transaction " + i);
            assertEquals(Set.of(), outputs(node), "Transaction " + i);

            //Nothing of it was kept, and the address is fetched again
            Transaction replacement = server.replace(refused.get(i), payment(node));
            refresh(wallet, Set.of(node));
            held.add(replacement.getTxId());
            assertEquals(held, wallet.getTransactions().keySet(), "Transaction " + i);
            assertEquals(Set.of(replacement.getTxId()), outputs(node), "Transaction " + i);
        }
    }

    @Test
    public void fetchesATransactionHeldWithoutItsOutputs() throws Exception {
        Wallet wallet = softwareWallet();
        WalletNode node = receiveNode(wallet, 3);
        refresh(wallet, null);

        //A server that reports no fees gives no other reason to fetch the transaction again
        server.fee = null;
        Transaction transaction = server.accept(payment(node));
        wallet.updateTransactions(Map.of(transaction.getTxId(), ElectrumServer.UNFETCHABLE_BLOCK_TRANSACTION));
        refresh(wallet, Set.of(node));

        assertEquals(transaction.getTxId(), wallet.getTransactions().get(transaction.getTxId()).getTransaction().getTxId());
        assertEquals(Set.of(transaction.getTxId()), outputs(node));
        assertEquals(PAYMENT, wallet.getWalletUtxos().keySet().stream().mapToLong(BlockTransactionHashIndex::getValue).sum());
    }

    @Test
    public void holdsTheUnconfirmedTransactionsOfAnAddressWhateverTheirSize() throws Exception {
        Wallet wallet = softwareWallet();
        WalletNode node = receiveNode(wallet, 3);
        refresh(wallet, null);

        Set<Sha256Hash> held = new HashSet<>();
        for(int i = 0; i < 5; i++) {
            held.add(server.accept(largePayment(node)).getTxId());
        }
        refresh(wallet, Set.of(node));

        assertEquals(held, outputs(node));
        assertEquals(held, wallet.getTransactions().keySet());
    }

    @Test
    public void clearsTheChangeAddressesReportedUnusedOnConnecting() throws Exception {
        Wallet wallet = softwareWallet();
        WalletNode keptNode = receiveNode(wallet, 2);
        refresh(wallet, null);

        Transaction kept = server.accept(payment(keptNode));
        Set<WalletNode> nodes = new HashSet<>(Set.of(keptNode));
        for(int i = 0; i < 3; i++) {
            int index = i;
            WalletNode changeNode = wallet.getNode(KeyPurpose.CHANGE).getChildren().stream().filter(child -> child.getIndex() == index).findFirst().orElseThrow();
            server.accept(largePayment(changeNode));
            nodes.add(changeNode);
        }
        refresh(wallet, nodes);
        assertEquals(4, wallet.getTransactions().size());

        //The server next connected to reports none of them, and a payment to a receive address the wallet has yet to see
        MempoolServer next = new MempoolServer();
        next.mempool.add(kept);
        Transaction received = largePayment(receiveNode(wallet, 7));
        next.mempool.add(received);
        connect(next);
        refresh(wallet, null);

        assertEquals(Set.of(kept.getTxId(), received.getTxId()), wallet.getTransactions().keySet());
        assertEquals(Set.of(received.getTxId()), outputs(receiveNode(wallet, 7)));
        assertTrue(wallet.getNode(KeyPurpose.CHANGE).getChildren().stream().allMatch(child -> child.getTransactionOutputs().isEmpty()));
    }

    @Test
    public void keepsATransactionAsItIsHeldWhereItsBlockIsNotSupplied() throws Exception {
        Wallet wallet = softwareWallet();
        WalletNode node = receiveNode(wallet, 3);
        refresh(wallet, null);

        Transaction transaction = server.accept(payment(node));
        refresh(wallet, Set.of(node));

        //The transaction is reported in a block the server does not supply the header of
        server.confirm(transaction, CONFIRMED_HEIGHT);
        assertThrows(ServerException.class, () -> refresh(wallet, Set.of(node)));
        assertEquals(0, wallet.getTransactions().get(transaction.getTxId()).getHeight());
        assertEquals(0, node.getTransactionOutputs().iterator().next().getHeight());

        byte[] header = new byte[80];
        header[0] = 1;
        server.headers.put(CONFIRMED_HEIGHT, Utils.bytesToHex(header));
        refresh(wallet, Set.of(node));
        assertEquals(CONFIRMED_HEIGHT, wallet.getTransactions().get(transaction.getTxId()).getHeight());
        assertEquals(CONFIRMED_HEIGHT, node.getTransactionOutputs().iterator().next().getHeight());
    }

    /** Connects to the given server as to one not connected to before, which is told nothing of what the last one reported */
    private void connect(MempoolServer next) {
        server = next;
        ElectrumServer.electrumServerRpc = next;
        ElectrumServer.clearPreviousServerState();
        ElectrumServer.getSubscribedScriptHashes().clear();
    }

    private static void refresh(Wallet wallet, Set<WalletNode> nodes) throws ServerException {
        assertTrue(new ElectrumServer().fetchAndCalculateHistory(wallet, null, nodes));
    }

    private static Set<Sha256Hash> outputs(WalletNode node) {
        return node.getTransactionOutputs().stream().map(BlockTransactionHashIndex::getHash).collect(Collectors.toSet());
    }

    /** Pays the given address from a coin the wallet does not hold */
    private Transaction payment(WalletNode node) {
        Transaction transaction = new Transaction();
        transaction.addInput(Sha256Hash.wrap(String.format("%064x", 0xc0 + coins++)), 0, new Script(new byte[0]));
        transaction.addOutput(PAYMENT, node.getAddress());

        return transaction;
    }

    /** A payment of some two megabytes, as a transaction with a large witness is */
    private Transaction largePayment(WalletNode node) {
        Transaction transaction = new Transaction();
        TransactionWitness witness = new TransactionWitness(transaction, List.of(new byte[2_100_000]));
        transaction.addInput(Sha256Hash.wrap(String.format("%064x", 0xc0 + coins++)), 0, new Script(new byte[0]), witness);
        transaction.addOutput(PAYMENT, node.getAddress());

        return transaction;
    }

    private static WalletNode receiveNode(Wallet wallet, int index) {
        return wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(node -> node.getIndex() == index).findFirst().orElseThrow();
    }

    private static Wallet softwareWallet() throws MnemonicException {
        Wallet wallet = new Wallet("test");
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        DeterministicSeed deterministicSeed = new DeterministicSeed(Utils.hexToBytes(String.format("%032x", 1)), "", 0);
        Keystore keystore = Keystore.fromSeed(deterministicSeed, PolicyType.SINGLE_HD, ScriptType.P2WPKH.getDefaultDerivation());
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), null));

        return wallet;
    }

    /**
     * A server that reports every transaction in its mempool, unconfirmed and in order of arrival, to each script hash the transaction pays.
     */
    private static class MempoolServer extends SimpleElectrumServerRpc {
        private final List<Transaction> mempool = new ArrayList<>();
        private final Set<String> withheld = new HashSet<>();
        private final Set<String> unanswered = new HashSet<>();
        private final Map<Transaction, Integer> heights = new HashMap<>();
        private final Map<Integer, String> headers = new HashMap<>();
        private Long fee = FEE;

        public Transaction accept(Transaction transaction) {
            mempool.add(transaction);
            notifySubscribers(transaction);

            return transaction;
        }

        public void confirm(Transaction transaction, int height) {
            heights.put(transaction, height);
            notifySubscribers(transaction);
        }

        public void drop(Transaction transaction) {
            mempool.remove(transaction);
            notifySubscribers(transaction);
        }

        public Transaction replace(Transaction original, Transaction replacement) {
            mempool.remove(original);
            mempool.add(replacement);
            notifySubscribers(original);
            notifySubscribers(replacement);

            return replacement;
        }

        //Records the new status of each subscribed script hash the transaction pays, as SubscriptionService does on the notification for it
        private void notifySubscribers(Transaction transaction) {
            transaction.getOutputs().stream().map(ElectrumServer::getScriptHash).filter(ElectrumServer.getSubscribedScriptHashes()::containsKey)
                    .forEach(scriptHash -> ElectrumServer.updateSubscribedScriptHashStatus(scriptHash, getStatus(scriptHash)));
        }

        private List<ScriptHashTx> getHistory(String scriptHash) {
            return mempool.stream().filter(transaction -> transaction.getOutputs().stream().map(ElectrumServer::getScriptHash).anyMatch(scriptHash::equals))
                    .map(transaction -> new ScriptHashTx(heights.getOrDefault(transaction, 0), transaction.getTxId().toString(), fee)).toList();
        }

        private String getStatus(String scriptHash) {
            return ElectrumServer.getScriptHashStatus(getHistory(scriptHash));
        }

        @Override
        public Map<String, String> subscribeScriptHashes(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes) {
            Map<String, String> result = new LinkedHashMap<>();
            pathScriptHashes.forEach((path, scriptHash) -> {
                if(!unanswered.contains(scriptHash)) {
                    result.put(path, getStatus(scriptHash));
                }
            });
            return result;
        }

        @Override
        public Map<String, ScriptHashTx[]> getScriptHashHistory(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes, boolean failOnError) {
            Map<String, ScriptHashTx[]> result = new LinkedHashMap<>();
            pathScriptHashes.forEach((path, scriptHash) -> result.put(path, getHistory(scriptHash).toArray(new ScriptHashTx[0])));
            return result;
        }

        @Override
        public Map<Integer, String> getBlockHeaders(Transport transport, Wallet wallet, Set<Integer> blockHeights) {
            Map<Integer, String> result = new LinkedHashMap<>();
            blockHeights.stream().filter(headers::containsKey).forEach(height -> result.put(height, headers.get(height)));
            return result;
        }

        @Override
        public Map<String, String> getTransactions(Transport transport, Wallet wallet, Set<String> txids) {
            Map<String, String> result = new LinkedHashMap<>();
            for(String txid : txids) {
                Transaction transaction = mempool.stream().filter(tx -> tx.getTxId().toString().equals(txid)).findFirst().orElseThrow();
                result.put(txid, withheld.contains(txid) ? Sha256Hash.ZERO_HASH.toString() : Utils.bytesToHex(transaction.bitcoinSerialize()));
            }
            return result;
        }
    }

    private static class UnusedTransport extends TcpTransport {
        public UnusedTransport() {
            super(HostAndPort.fromParts("localhost", 1));
        }

        @Override
        public String pass(String request) {
            throw new UnsupportedOperationException("The fake server answers without the transport");
        }

        @Override
        public boolean isConnected() {
            return true;
        }
    }
}
