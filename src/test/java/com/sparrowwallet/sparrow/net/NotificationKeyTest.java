package com.sparrowwallet.sparrow.net;

import com.github.arteam.simplejsonrpc.client.Transport;
import com.google.common.net.HostAndPort;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.bip47.SecretPoint;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.ScriptChunk;
import com.sparrowwallet.drongo.protocol.ScriptOpCodes;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.protocol.TransactionInput;
import com.sparrowwallet.drongo.protocol.TransactionSignature;
import com.sparrowwallet.drongo.protocol.TransactionWitness;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.MnemonicException;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.io.Config;
import javafx.concurrent.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which senders a wallet links from the notification transactions paying its notification address. The payment code in a notification transaction is
 * unblinded with a public key of one of its inputs. A txid, and so a proof of it, covers a scriptSig but not a witness, so a key received in a witness
 * is the sender's only where the output spent by that input pays to it. A server of the user's own may not hold the transaction that output is in.
 */
public class NotificationKeyTest {
    private static final long COIN_VALUE = 10_000L;

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    private final ECKey coinKey = getKey(1);
    private final TransactionSignature signature = TransactionSignature.dummy(TransactionSignature.Type.ECDSA);

    private ServerType previousServerType;
    private ElectrumServerRpc previousElectrumServerRpc;
    private CloseableTransport previousTransport;
    private ServerCapability previousServerCapability;
    private NotificationServer server;
    private PaymentCode sender;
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
    public void setUp() throws MnemonicException {
        Network.set(Network.TESTNET);
        previousServerType = Config.get().getServerType();
        Config.get().setServerType(ServerType.PUBLIC_ELECTRUM_SERVER);
        previousElectrumServerRpc = ElectrumServer.electrumServerRpc;
        previousTransport = ElectrumServer.transport;
        previousServerCapability = ElectrumServer.serverCapability;
        ElectrumServer.transport = new UnusedTransport();
        ElectrumServer.serverCapability = null;
        sender = softwareWallet(2).getPaymentCode();
        connect();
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
    public void linksSenderWithWitnessKeySpentOutputPaysTo() throws Exception {
        for(ScriptType scriptType : List.of(ScriptType.P2WPKH, ScriptType.P2SH_P2WPKH)) {
            connect();
            Wallet wallet = softwareWallet(1);
            Transaction coin = server.serve(coin(scriptType, coinKey));
            server.serve(notification(wallet, scriptType, coin));

            scan(wallet);

            assertEquals(Set.of(sender), linked(wallet), scriptType.toString());
            assertEquals(1, Collections.frequency(server.requested, coin.getTxId().toString()), scriptType.toString());

            //Nothing is fetched again for a sender that is linked
            assertEquals(List.of(), scan(wallet), scriptType.toString());
            assertEquals(1, Collections.frequency(server.requested, coin.getTxId().toString()), scriptType.toString());
        }
    }

    @Test
    public void linksSenderWithScriptSigKeyWithoutSpentOutput() throws Exception {
        Wallet wallet = softwareWallet(1);
        Transaction notification = server.serve(notification(wallet, ScriptType.P2PKH, coin(ScriptType.P2PKH, coinKey)));

        scan(wallet);

        assertEquals(Set.of(sender), linked(wallet));
        assertEquals(List.of(notification.getTxId().toString()), server.requested);
    }

    @Test
    public void linksSenderFromOwnNodeWithoutSpentOutput() throws Exception {
        Config.get().setServerType(ServerType.BITCOIN_CORE);
        Wallet wallet = softwareWallet(1);
        Transaction notification = server.serve(notification(wallet, ScriptType.P2WPKH, coin(ScriptType.P2WPKH, coinKey)));

        scan(wallet);

        assertEquals(Set.of(sender), linked(wallet));
        assertEquals(List.of(notification.getTxId().toString()), server.requested);
    }

    @Test
    public void leavesUnlinkedWitnessKeySpentOutputDoesNotPayTo() throws Exception {
        for(ServerType serverType : List.of(ServerType.PUBLIC_ELECTRUM_SERVER, ServerType.ELECTRUM_SERVER)) {
            for(ScriptType scriptType : List.of(ScriptType.P2WPKH, ScriptType.P2SH_P2WPKH)) {
                Config.get().setServerType(serverType);
                connect();
                Wallet wallet = softwareWallet(1);
                Transaction coin = server.serve(coin(scriptType, coinKey));
                Transaction notification = notification(wallet, scriptType, coin);
                assertEquals(notification.getTxId(), server.serve(withAnotherWitnessKey(wallet, notification)).getTxId());

                assertEquals(List.of(), scan(wallet), serverType + " " + scriptType);
                assertEquals(Set.of(), linked(wallet), serverType + " " + scriptType);

                //Nothing of it was kept, so the sender is linked once the transaction is received as it was signed
                server.serve(notification);
                scan(wallet);
                assertEquals(Set.of(sender), linked(wallet), serverType + " " + scriptType);
            }
        }
    }

    @Test
    public void linksOtherSendersWhereOneIsLeftUnlinked() throws Exception {
        Wallet wallet = softwareWallet(1);
        Transaction coin = server.serve(coin(ScriptType.P2WPKH, coinKey));
        server.serve(withAnotherWitnessKey(wallet, notification(wallet, ScriptType.P2WPKH, coin)));

        PaymentCode otherSender = softwareWallet(3).getPaymentCode();
        ECKey otherKey = getKey(100);
        Transaction otherCoin = server.serve(coin(ScriptType.P2WPKH, otherKey));
        server.serve(notification(wallet, otherSender, otherKey, ScriptType.P2WPKH, otherCoin));

        scan(wallet);

        assertEquals(Set.of(otherSender), linked(wallet));
    }

    @Test
    public void linksOtherSendersWhereFirstInputSpendsNonStandardScript() throws Exception {
        Wallet wallet = softwareWallet(1);

        //A multisig script in all but its first chunk, which is a push where the count of signatures is expected
        Transaction firstCoin = new Transaction();
        firstCoin.addInput(Sha256Hash.wrap(String.format("%064x", 0xc0 + coins++)), 0, new Script(new byte[0]));
        firstCoin.addOutput(COIN_VALUE, new Script(Utils.hexToBytes("0101" + "21" + Utils.bytesToHex(coinKey.getPubKey()) + "51ae")));
        server.serve(firstCoin);
        Transaction notification = new Transaction();
        notification.addInput(firstCoin.getTxId(), 0, new Script(new byte[0]));
        server.serve(notification(notification, wallet, sender, coinKey, ScriptType.P2WPKH, server.serve(coin(ScriptType.P2WPKH, coinKey))));

        PaymentCode otherSender = softwareWallet(3).getPaymentCode();
        ECKey otherKey = getKey(100);
        server.serve(notification(wallet, otherSender, otherKey, ScriptType.P2WPKH, server.serve(coin(ScriptType.P2WPKH, otherKey))));

        scan(wallet);

        assertEquals(Set.of(otherSender), linked(wallet));
    }

    @Test
    public void leavesUnlinkedWitnessKeyOfLaterInputWhereFirstIsReceivedWithoutOne() throws Exception {
        Wallet wallet = softwareWallet(1);
        Transaction firstCoin = server.serve(coin(ScriptType.P2WPKH, coinKey));

        //The first input is the designated one, and the transaction is received with the witness of the second only
        Transaction notification = null;
        Transaction received = null;
        for(int i = 2; received == null || !unblindsValidPaymentCode(wallet, received); i++) {
            Transaction secondCoin = server.serve(coin(ScriptType.P2WPKH, getKey(i)));
            notification = notification(wallet, ScriptType.P2WPKH, firstCoin);
            ScriptType.P2WPKH.addSpendingInput(PolicyType.SINGLE_HD, notification, secondCoin.getOutputs().get(0), getKey(i), signature);
            received = new Transaction(notification.bitcoinSerialize());
            received.getInputs().get(0).setWitness(new TransactionWitness(received));
        }
        assertEquals(notification.getTxId(), server.serve(received).getTxId());

        assertEquals(List.of(), scan(wallet));
        assertEquals(Set.of(), linked(wallet));

        server.serve(notification);
        scan(wallet);
        assertEquals(Set.of(sender), linked(wallet));
    }

    @Test
    public void leavesUnlinkedWitnessKeyWithoutSpentOutput() throws Exception {
        Wallet wallet = softwareWallet(1);
        Transaction coin = coin(ScriptType.P2WPKH, coinKey);
        server.serve(notification(wallet, ScriptType.P2WPKH, coin));

        assertEquals(List.of(), scan(wallet));
        assertEquals(Set.of(), linked(wallet));

        server.serve(coin);
        scan(wallet);
        assertEquals(Set.of(sender), linked(wallet));
    }

    @Test
    public void linksSenderWithWitnessKeyWhereOwnServerLacksSpentOutput() throws Exception {
        Config.get().setServerType(ServerType.ELECTRUM_SERVER);
        Wallet wallet = softwareWallet(1);
        Transaction coin = coin(ScriptType.P2WPKH, coinKey);
        server.serve(notification(wallet, ScriptType.P2WPKH, coin));

        scan(wallet);

        assertEquals(Set.of(sender), linked(wallet));
        assertTrue(server.requested.contains(coin.getTxId().toString()));
    }

    private void connect() {
        server = new NotificationServer();
        ElectrumServer.electrumServerRpc = server;
        ElectrumServer.clearPreviousServerState();
        ElectrumServer.getSubscribedScriptHashes().clear();
    }

    /** Looks for notification transactions as a wallet does when its history is refreshed, returning the wallets added for the senders newly linked */
    @SuppressWarnings("unchecked")
    private static List<Wallet> scan(Wallet wallet) throws Exception {
        Task<List<Wallet>> task = new ElectrumServer.PaymentCodesService(wallet.getName(), wallet).createTask();
        //Called here rather than by starting the service, which needs the JavaFX platform
        Method call = Task.class.getDeclaredMethod("call");
        call.setAccessible(true);
        return (List<Wallet>)call.invoke(task);
    }

    private static Set<PaymentCode> linked(Wallet wallet) {
        return wallet.getChildWallets().stream().filter(Wallet::isBip47).map(childWallet -> childWallet.getKeystores().get(0).getExternalPaymentCode()).collect(Collectors.toSet());
    }

    /** Whether the payment code the wallet unblinds from the transaction has a valid public key, as one without is not linked whichever key unblinded it */
    private static boolean unblindsValidPaymentCode(Wallet wallet, Transaction transaction) throws Exception {
        try {
            PaymentCode.getPaymentCode(transaction, wallet.getNotificationWallet().getKeystores().get(0)).getNotificationKey();
            return true;
        } catch(IllegalArgumentException e) {
            return false;
        }
    }

    /** A coin of the sender, from a transaction no wallet here holds */
    private Transaction coin(ScriptType scriptType, ECKey key) {
        Transaction transaction = new Transaction();
        transaction.addInput(Sha256Hash.wrap(String.format("%064x", 0xc0 + coins++)), 0, new Script(new byte[0]));
        transaction.addOutput(COIN_VALUE, scriptType.getOutputScript(PolicyType.SINGLE_HD, key));

        return transaction;
    }

    /** The same transaction by txid, as received with another public key in the witness of its first input */
    private Transaction withAnotherWitnessKey(Wallet wallet, Transaction notification) throws Exception {
        Transaction received = null;
        for(int i = 2; received == null || !unblindsValidPaymentCode(wallet, received); i++) {
            received = new Transaction(notification.bitcoinSerialize());
            received.getInputs().get(0).setWitness(new TransactionWitness(received, getKey(i), signature));
        }

        return received;
    }

    /** The notification transaction linking the sender to the wallet, which spends the coin as its designated input */
    private Transaction notification(Wallet wallet, ScriptType scriptType, Transaction coin) throws Exception {
        return notification(wallet, sender, coinKey, scriptType, coin);
    }

    private Transaction notification(Wallet wallet, PaymentCode sender, ECKey coinKey, ScriptType scriptType, Transaction coin) throws Exception {
        return notification(new Transaction(), wallet, sender, coinKey, scriptType, coin);
    }

    /** As above, with the designated input added after those the given transaction has, none of which has a public key */
    private Transaction notification(Transaction transaction, Wallet wallet, PaymentCode sender, ECKey coinKey, ScriptType scriptType, Transaction coin) throws Exception {
        TransactionInput designatedInput = scriptType.addSpendingInput(PolicyType.SINGLE_HD, transaction, coin.getOutputs().get(0), coinKey, signature);

        PaymentCode recipient = wallet.getPaymentCode();
        SecretPoint secretPoint = new SecretPoint(coinKey.getPrivKeyBytes(), recipient.getNotificationKey().getPubKey());
        byte[] blindingMask = PaymentCode.getMask(secretPoint.ECDHSecretAsBytes(), designatedInput.getOutpoint().bitcoinSerialize());
        transaction.addOutput(546L, recipient.getNotificationAddress());
        transaction.addOutput(0L, new Script(List.of(ScriptChunk.fromOpcode(ScriptOpCodes.OP_RETURN), ScriptChunk.fromData(PaymentCode.blind(sender.getPayload(), blindingMask)))));

        return transaction;
    }

    private static ECKey getKey(int number) {
        return ECKey.fromPrivate(Sha256Hash.hash(new byte[] {(byte)number}));
    }

    private static Wallet softwareWallet(int seed) throws MnemonicException {
        Wallet wallet = new Wallet("test" + seed);
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        DeterministicSeed deterministicSeed = new DeterministicSeed(Utils.hexToBytes(String.format("%032x", seed)), "", 0);
        Keystore keystore = Keystore.fromSeed(deterministicSeed, PolicyType.SINGLE_HD, ScriptType.P2WPKH.getDefaultDerivation());
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), null));

        return wallet;
    }

    /**
     * A server that holds the transactions it is given by txid, and reports each unconfirmed to the script hashes it pays.
     */
    private static class NotificationServer extends SimpleElectrumServerRpc {
        private final Map<String, Transaction> transactions = new LinkedHashMap<>();
        private final List<String> requested = new ArrayList<>();

        public Transaction serve(Transaction transaction) {
            transactions.put(transaction.getTxId().toString(), transaction);
            return transaction;
        }

        private List<ScriptHashTx> getHistory(String scriptHash) {
            return transactions.values().stream().filter(transaction -> transaction.getOutputs().stream().map(ElectrumServer::getScriptHash).anyMatch(scriptHash::equals))
                    .map(transaction -> new ScriptHashTx(0, transaction.getTxId().toString(), 0L)).toList();
        }

        @Override
        public Map<String, String> subscribeScriptHashes(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes) {
            Map<String, String> result = new LinkedHashMap<>();
            pathScriptHashes.forEach((path, scriptHash) -> result.put(path, ElectrumServer.getScriptHashStatus(getHistory(scriptHash))));
            return result;
        }

        @Override
        public Map<String, ScriptHashTx[]> getScriptHashHistory(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes, boolean failOnError) {
            Map<String, ScriptHashTx[]> result = new LinkedHashMap<>();
            pathScriptHashes.forEach((path, scriptHash) -> result.put(path, getHistory(scriptHash).toArray(new ScriptHashTx[0])));
            return result;
        }

        @Override
        public Map<String, String> getTransactions(Transport transport, Wallet wallet, Set<String> txids) {
            requested.addAll(txids);
            Map<String, String> result = new LinkedHashMap<>();
            for(String txid : txids) {
                //A transaction the server does not have is reported as the batched and simple requests report it
                Transaction transaction = transactions.get(txid);
                result.put(txid, transaction == null ? Sha256Hash.ZERO_HASH.toString() : Utils.bytesToHex(transaction.bitcoinSerialize()));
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
