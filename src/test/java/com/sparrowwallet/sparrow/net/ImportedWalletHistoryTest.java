package com.sparrowwallet.sparrow.net;

import com.google.common.net.HostAndPort;
import com.github.arteam.simplejsonrpc.client.Transport;
import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.Utils;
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
import com.sparrowwallet.drongo.wallet.MnemonicException;
import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.Status;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.InteractionServices;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Electrum;
import com.sparrowwallet.sparrow.io.ImportException;
import com.sparrowwallet.sparrow.io.Sparrow;
import com.sparrowwallet.sparrow.io.Storage;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An imported wallet has the history the server gives, and what the user recorded in the file
 */
public class ImportedWalletHistoryTest {
    private static final long PAYMENT = 10_000L;

    private static final long FEE = 200L;

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    private ServerType previousServerType;
    private ElectrumServerRpc previousElectrumServerRpc;
    private CloseableTransport previousTransport;
    private ServerCapability previousServerCapability;
    private MempoolServer server;
    private int coins;
    private String passphrase;
    private int passphraseRequests;

    @TempDir
    private Path tempDir;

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
        AppServices.initialize(null, new InteractionServices() {
            @Override
            public Optional<ButtonType> showAlert(String title, String content, Alert.AlertType alertType, Node graphic, ButtonType... buttons) {
                throw new IllegalStateException(title);
            }

            @Override
            public Optional<String> requestPassphrase(String walletName, Keystore keystore) {
                passphraseRequests++;
                return Optional.ofNullable(passphrase);
            }
        });
        previousServerType = Config.get().getServerType();
        Config.get().setServerType(ServerType.ELECTRUM_SERVER);
        previousElectrumServerRpc = ElectrumServer.electrumServerRpc;
        previousTransport = ElectrumServer.transport;
        previousServerCapability = ElectrumServer.serverCapability;
        server = new MempoolServer();
        ElectrumServer.electrumServerRpc = server;
        ElectrumServer.transport = new UnusedTransport();
        ElectrumServer.serverCapability = null;
        ElectrumServer.clearPreviousServerState();
        ElectrumServer.getSubscribedScriptHashes().clear();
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
    public void labelsAndFrozenCoinsReturn() throws Exception {
        for(boolean reopened : new boolean[] {false, true}) {
            Wallet wallet = softwareWallet(1, "");
            Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
            Wallet nestedWallet = wallet.addChildWallet(softwareWallet(2, "").getPaymentCode(), ScriptType.P2WPKH, "payer");
            List<Wallet> wallets = List.of(wallet, account, nestedWallet);
            for(Wallet each : wallets) {
                //The last is past the gap limit of a wallet without a history
                for(int index : new int[] {0, 19, 25}) {
                    each.getNode(KeyPurpose.RECEIVE).fillToIndex(index);
                    server.accept(payment(receiveNode(each, index)));
                    refresh(wallet);
                    refresh(account);
                }
                receiveNode(each, 19).setLabel("address");
                receiveNode(each, 30).setLabel("unused address");
                BlockTransactionHashIndex output = output(receiveNode(each, 25));
                output.setLabel("output");
                output.setStatus(Status.FROZEN);
                each.getTransactions().get(output.getHash()).setLabel("transaction");
            }
            HashIndex externalOutput = new HashIndex(Sha256Hash.wrap(String.format("%064x", 0xe0)), 1);
            wallet.setExternalOutputLabel(externalOutput, "supplier");
            Map<String, String> expected = details(wallets);
            assertTrue(expected.values().stream().anyMatch(details -> details.contains("FROZEN")));

            Wallet imported = importWallet(save(wallet));
            assertTrue(imported.getTransactions().isEmpty());
            if(reopened) {
                imported = open(save(imported));
            }
            Wallet importedAccount = imported.getChildWallet(account.getName());
            Wallet importedNested = imported.getChildWallet(nestedWallet.getName());
            sync(imported, importedAccount);

            assertEquals(expected, details(List.of(imported, importedAccount, importedNested)));
            assertEquals("supplier", imported.getExternalOutputLabel(externalOutput));
            server.mempool.clear();
        }
    }

    @Test
    public void storedHistoryIsNotKept() throws Exception {
        Wallet wallet = softwareWallet(1, "");
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        for(Wallet each : List.of(wallet, account)) {
            Transaction transaction = server.accept(payment(receiveNode(each, 0)));
            refresh(each);
            //The entry for the transaction holds one paying more
            Transaction altered = payingMore(transaction);
            BlockTransaction stored = each.getTransactions().get(transaction.getTxId());
            each.updateTransactions(Map.of(transaction.getTxId(), new BlockTransaction(transaction.getTxId(), stored.getHeight(), stored.getDate(), stored.getFee(), altered)));
            BlockTransactionHashIndex output = output(receiveNode(each, 0));
            receiveNode(each, 0).getTransactionOutputs().clear();
            receiveNode(each, 0).getTransactionOutputs().add(new BlockTransactionHashIndex(output.getHash(), output.getHeight(), output.getDate(), output.getFee(), output.getIndex(), PAYMENT * 1000));
        }

        Wallet imported = importWallet(save(wallet));
        Wallet importedAccount = imported.getChildWallets().getFirst();
        assertEquals(0, balance(imported) + balance(importedAccount));
        sync(imported, importedAccount);
        assertEquals(PAYMENT, balance(imported));
        assertEquals(PAYMENT, balance(importedAccount));
        for(Wallet each : List.of(imported, importedAccount)) {
            each.getTransactions().forEach((txid, blockTransaction) -> assertEquals(txid, blockTransaction.getTransaction().getTxId()));
        }
    }

    @Test
    public void storedSilentPaymentAddressesAreNotKept() throws Exception {
        Wallet wallet = softwareWallet(1, "");
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        for(Wallet each : List.of(wallet, account)) {
            Address address = ScriptType.P2TR.getAddress(Utils.hexToBytes("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"));
            each.getSilentPaymentAddresses().put(address, silentPaymentsWallet().getSilentPaymentScanAddress());
        }

        Wallet imported = importWallet(save(wallet));
        assertTrue(imported.getSilentPaymentAddresses().isEmpty());
        assertTrue(imported.getChildWallets().getFirst().getSilentPaymentAddresses().isEmpty());
    }

    @Test
    public void addressesAreThoseOfTheirChain() throws Exception {
        Wallet honest = walletWithChildWallets();
        Map<String, List<String>> expected = addresses(honest);

        //A longer path, a shorter one, the other chain, a hardened index, and an index out of reach
        for(String path : List.of("concat(derivationPath, '/7')", "regexp_replace(derivationPath, '^m/[01]/', 'm/')", "concat('m/', 1 - cast(substring(derivationPath, 3, 1) as int), substring(derivationPath, 4))",
                "concat(derivationPath, '''')", "concat(substring(derivationPath, 1, 4), cast(substring(derivationPath, 5) as int) + 2000000000)")) {
            File walletFile = save(walletWithChildWallets(), "update %s.walletNode set derivationPath = " + path + " where parent is not null");
            assertStandard(expected, importWallet(walletFile), path);
        }

        //The chains themselves
        File walletFile = save(honest, "update %s.walletNode set derivationPath = concat(derivationPath, '''') where parent is null");
        assertStandard(expected, importWallet(walletFile), "chains");
    }

    @Test
    public void addressesHaveNoneBelowThem() throws Exception {
        Wallet honest = walletWithChildWallets();
        File walletFile = save(honest, "insert into %s.walletNode (derivationPath, label, wallet, parent, addressData) select 'm/0/0/0', 'savings', wallet, id, X'" + "11".repeat(20) + "' " +
                "from %s.walletNode where derivationPath = 'm/0/0'");
        Wallet imported = importWallet(walletFile);
        assertStandard(addresses(honest), imported, "below");
        for(Wallet each : Stream.concat(Stream.of(imported), imported.getChildWallets().stream()).toList()) {
            for(WalletNode purposeNode : each.getPurposeNodes()) {
                purposeNode.getChildren().forEach(node -> assertTrue(node.getChildren().isEmpty()));
            }
        }
    }

    @Test
    public void missingAddressesAreFilled() throws Exception {
        Wallet wallet = softwareWallet(1, "");
        receiveNode(wallet, 30).setLabel("invoice");
        List<String> expected = addresses(wallet).get("master");
        Wallet imported = importWallet(save(wallet, "delete from %s.walletNode where derivationPath in ('m/0/0', 'm/0/3', 'm/0/21', 'm/1/4')"));
        assertEquals(expected, addresses(imported).get("master"));
        assertEquals("invoice", receiveNode(imported, 30).getLabel());
    }

    @Test
    public void lastIndexIsNotFilledTo() throws Exception {
        Wallet wallet = softwareWallet(1, "");
        List<String> expected = addresses(wallet).get("master");
        File walletFile = save(wallet, "delete from %s.walletNode where derivationPath like 'm/0/%' and derivationPath <> 'm/0/0'",
                "update %s.walletNode set derivationPath = 'm/0/2147483647' where derivationPath = 'm/0/0'");
        Wallet imported = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> importWallet(walletFile));
        assertEquals(expected, addresses(imported).get("master"));
    }

    @Test
    public void addressLabelPastAGapReturns() throws Exception {
        Wallet wallet = softwareWallet(1, "");
        wallet.setGapLimit(100);
        server.accept(payment(receiveNode(wallet, 60)));
        refresh(wallet);
        receiveNode(wallet, 60).setLabel("customer");
        //The furthest address the gap limit reaches
        receiveNode(wallet, 160).setLabel("unused");

        Wallet imported = importWallet(save(wallet, "delete from %s.walletNode where parent is not null and derivationPath not in ('m/0/0', 'm/0/1', 'm/0/60', 'm/0/160')"));
        assertEquals("customer", receiveNode(imported, 60).getLabel());
        assertEquals("unused", receiveNode(imported, 160).getLabel());
        //They are stored with their addresses, as one returning to an address later is not
        assertTrue(imported.getDetachedLabels().isEmpty());
        imported = open(save(imported));
        refresh(imported);
        assertEquals("customer", receiveNode(imported, 60).getLabel());
        assertEquals("unused", receiveNode(imported, 160).getLabel());
    }

    @Test
    public void silentPaymentsWalletKeepsAddresses() throws Exception {
        Wallet wallet = silentPaymentsWallet();
        byte[] tweak = new byte[32];
        for(int index : new int[] {0, 1, 40}) {
            tweak[31] = (byte)(index + 5);
            wallet.getNode(KeyPurpose.RECEIVE).addSilentPaymentChild(wallet, index, tweak.clone()).setLabel("payment " + index);
        }
        WalletNode node = receiveNode(wallet, 1);
        Transaction transaction = payment(node);
        wallet.updateTransactions(Map.of(transaction.getTxId(), new BlockTransaction(transaction.getTxId(), 100, new Date(), FEE, transaction)));
        BlockTransactionHashIndex output = new BlockTransactionHashIndex(transaction.getTxId(), 100, new Date(), FEE, 0, PAYMENT);
        output.setStatus(Status.FROZEN);
        node.getTransactionOutputs().add(output);
        wallet.setStoredBlockHeight(200);
        wallet.setBirthHeight(90);
        List<String> expected = addresses(wallet).get("master");

        Wallet imported = importWallet(save(wallet));
        assertEquals(expected, addresses(imported).get("master"));
        assertEquals("payment 40", receiveNode(imported, 40).getLabel());
        assertTrue(imported.getTransactions().isEmpty());
        //It is scanned from its birth again
        assertEquals(0, imported.getNeededScanStart());

        WalletNode importedNode = receiveNode(imported, 1);
        importedNode.updateTransactionOutputs(imported, Set.of(new BlockTransactionHashIndex(transaction.getTxId(), 100, new Date(), FEE, 0, PAYMENT)));
        assertEquals(Status.FROZEN, output(importedNode).getStatus());
    }

    @Test
    public void passphraseIsCheckedAgainstHistory() throws Exception {
        Wallet wallet = softwareWallet(1, "right");
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        Address expected = receiveNode(wallet, 0).getAddress();
        File withoutHistory = save(wallet);
        server.accept(payment(receiveNode(account, 0)));
        refresh(account);
        File accountHistory = save(wallet);
        server.accept(payment(receiveNode(wallet, 3)));
        refresh(wallet);
        File bothHistories = save(wallet);

        for(File walletFile : List.of(withoutHistory, accountHistory, bothHistories)) {
            passphrase = "right";
            passphraseRequests = 0;
            assertEquals(expected, receiveNode(importWallet(walletFile), 0).getAddress());
            assertEquals(1, passphraseRequests);
        }

        for(String wrong : List.of("wrong", "")) {
            passphrase = wrong;
            for(File walletFile : List.of(accountHistory, bothHistories)) {
                ImportException exception = assertThrows(ImportException.class, () -> importWallet(walletFile));
                assertTrue(exception.getMessage().contains("passphrase"), exception.getMessage());
            }
            //There is nothing to compare it with
            assertTrue(importWallet(withoutHistory).isValid());
        }

        //Not entering it is reported as before
        passphrase = null;
        assertFalse(importWallet(bothHistories).isValid());
    }

    @Test
    public void passphraseIsCheckedAgainstHistoryOfContacts() throws Exception {
        Wallet wallet = softwareWallet(1, "right");
        Wallet nestedWallet = wallet.addChildWallet(softwareWallet(2, "").getPaymentCode(), ScriptType.P2WPKH, "payer");
        server.accept(payment(receiveNode(nestedWallet, 0)));
        refresh(wallet);
        assertEquals(PAYMENT, balance(nestedWallet));
        File walletFile = save(wallet);

        passphrase = "right";
        assertEquals(receiveNode(wallet, 0).getAddress(), receiveNode(importWallet(walletFile), 0).getAddress());
        for(String wrong : List.of("wrong", "")) {
            passphrase = wrong;
            assertThrows(ImportException.class, () -> importWallet(walletFile));
        }
    }

    @Test
    public void electrumWalletHistoryIsNotKept() throws Exception {
        Wallet wallet = softwareWallet(1, "");
        Transaction transaction = server.accept(payment(receiveNode(wallet, 0)));
        Transaction labelled = server.accept(payment(receiveNode(wallet, 1)));
        Transaction altered = payingMore(transaction);
        Keystore keystore = wallet.getKeystores().getFirst();
        List<String> receiving = wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().map(node -> node.getAddress().toString()).toList();
        String json = "{\"keystore\": {\"type\": \"bip32\", \"pw_hash_version\": 1, \"xpub\": \"" + keystore.getExtendedPublicKey().toString(ExtendedKey.Header.vpub) + "\", \"derivation\": \"m/84h/1h/0h\", " +
                "\"root_fingerprint\": \"" + keystore.getKeyDerivation().getMasterFingerprint() + "\"}, \"wallet_type\": \"standard\", \"use_encryption\": false, \"seed_version\": 28, " +
                "\"addresses\": {\"receiving\": [\"" + String.join("\", \"", receiving) + "\"], \"change\": []}, " +
                "\"labels\": {\"" + labelled.getTxId() + "\": \"rent\", \"" + receiving.get(5) + "\": \"invoice\"}, " +
                "\"verified_tx3\": {\"" + transaction.getTxId() + "\": [100, 1700000000, 1, \"" + Sha256Hash.ZERO_HASH + "\"], \"" + labelled.getTxId() + "\": [100, 1700000000, 2, \"" + Sha256Hash.ZERO_HASH + "\"]}, " +
                "\"transactions\": {\"" + transaction.getTxId() + "\": \"" + Utils.bytesToHex(altered.bitcoinSerialize()) + "\", \"" + labelled.getTxId() + "\": \"" + Utils.bytesToHex(labelled.bitcoinSerialize()) + "\"}}";

        Wallet imported = new Electrum().importWallet(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), null);
        assertTrue(imported.getTransactions().isEmpty());
        refresh(imported);
        assertEquals(2 * PAYMENT, balance(imported));
        imported.getTransactions().forEach((txid, blockTransaction) -> assertEquals(txid, blockTransaction.getTransaction().getTxId()));
        assertEquals("rent", imported.getTransactions().get(labelled.getTxId()).getLabel());
        assertEquals("invoice", receiveNode(imported, 5).getLabel());
    }

    private static void refresh(Wallet wallet) throws ServerException {
        ElectrumServer.clearPreviousServerState();
        ElectrumServer.getSubscribedScriptHashes().clear();
        assertTrue(new ElectrumServer().fetchAndCalculateHistory(wallet, null, null));
    }

    private static void sync(Wallet... wallets) throws ServerException {
        for(Wallet wallet : wallets) {
            refresh(wallet);
        }
    }

    private static long balance(Wallet wallet) {
        return wallet.getWalletUtxos().keySet().stream().mapToLong(BlockTransactionHashIndex::getValue).sum();
    }

    private static BlockTransactionHashIndex output(WalletNode node) {
        assertEquals(1, node.getTransactionOutputs().size());
        return node.getTransactionOutputs().iterator().next();
    }

    //What each address, and the transaction and output it received, shows to the user
    private static Map<String, String> details(List<Wallet> wallets) {
        Map<String, String> details = new TreeMap<>();
        for(Wallet wallet : wallets) {
            for(WalletNode node : wallet.getNode(KeyPurpose.RECEIVE).getChildren()) {
                String outputs = node.getTransactionOutputs().stream().map(output -> output.getHash() + ":" + output.getIndex() + " " + output.getValue() + " " + output.getLabel() + " " + output.getStatus() +
                        " " + wallet.getTransactions().get(output.getHash()).getLabel()).collect(Collectors.joining(", "));
                if(node.getLabel() != null || !outputs.isEmpty()) {
                    details.put(node.getAddress().toString(), node.getLabel() + " " + outputs);
                }
            }
        }

        return details;
    }

    //The addresses of each wallet in the file, by its name, up to the lookahead and any stored past it
    private static Map<String, List<String>> addresses(Wallet wallet) {
        Map<String, List<String>> addresses = new TreeMap<>();
        for(Wallet each : Stream.concat(Stream.of(wallet), wallet.getChildWallets().stream()).toList()) {
            List<String> walletAddresses = new ArrayList<>();
            for(KeyPurpose keyPurpose : KeyPurpose.DEFAULT_PURPOSES) {
                each.getNode(keyPurpose).getChildren().forEach(node -> walletAddresses.add(keyPurpose + " " + node.getDerivationPath() + " " + node.getAddress()));
            }
            addresses.put(each.isMasterWallet() ? "master" : each.getName(), walletAddresses);
        }

        return addresses;
    }

    //All addresses are those of the honest wallet, and none within its lookahead are missing
    private static void assertStandard(Map<String, List<String>> expected, Wallet imported, String message) {
        Map<String, List<String>> addresses = addresses(imported);
        assertEquals(expected.keySet(), addresses.keySet(), message);
        for(Wallet wallet : Stream.concat(Stream.of(imported), imported.getChildWallets().stream()).toList()) {
            String name = wallet.isMasterWallet() ? "master" : wallet.getName();
            Set<String> lookahead = expected.get(name).stream().filter(address -> Integer.parseInt(address.split("[/ ]")[3]) < wallet.getGapLimit()).collect(Collectors.toSet());
            assertEquals(2 * wallet.getGapLimit(), lookahead.size(), message);
            assertTrue(addresses.get(name).containsAll(lookahead), message);
            assertTrue(expected.get(name).containsAll(addresses.get(name)), message);
        }
    }

    private Wallet importWallet(File walletFile) throws Exception {
        return new Sparrow().importWallet(new ByteArrayInputStream(Files.readAllBytes(walletFile.toPath())), null);
    }

    private static Wallet open(File walletFile) throws Exception {
        Storage storage = new Storage(walletFile);
        try {
            Wallet wallet = storage.loadUnencryptedWallet().getWallet();
            storage.restorePublicKeysFromSeed(wallet, null);
            for(Wallet childWallet : wallet.getChildWallets()) {
                storage.restorePublicKeysFromSeed(childWallet, null);
            }

            return wallet;
        } finally {
            storage.closeAndWait();
        }
    }

    /** Saves the wallet, with the updates made to the tables of it and each of its child wallets */
    private File save(Wallet wallet, String... updates) throws Exception {
        Storage storage = new Storage(Files.createTempDirectory(tempDir, "import").resolve("import.mv.db").toFile());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet copy = wallet.copy();
        copyStatuses(wallet, copy);
        try {
            storage.saveWallet(copy);
            for(Wallet childWallet : copy.getChildWallets()) {
                copyStatuses(wallet.getChildWallet(childWallet.getName()), childWallet);
                storage.saveWallet(childWallet);
            }
        } finally {
            storage.closeAndWait();
        }

        String url = "jdbc:h2:" + storage.getWalletFile().getPath().replace(".mv.db", "") + ";DATABASE_TO_UPPER=false";
        if(updates.length > 0) {
            try(Connection connection = DriverManager.getConnection(url, "sa", ""); Statement statement = connection.createStatement()) {
                List<String> schemas = new ArrayList<>();
                try(ResultSet resultSet = statement.executeQuery("select SCHEMA_NAME from INFORMATION_SCHEMA.SCHEMATA where SCHEMA_NAME like 'wallet_%'")) {
                    while(resultSet.next()) {
                        schemas.add("\"" + resultSet.getString(1) + "\"");
                    }
                }
                for(String schema : schemas) {
                    for(String update : updates) {
                        assertTrue(statement.executeUpdate(update.replace("%s", schema)) > 0);
                    }
                }
            }
        }

        return storage.getWalletFile();
    }

    //The copy of an output does not have its status, which the file of the wallet does
    private static void copyStatuses(Wallet wallet, Wallet copy) {
        for(WalletNode purposeNode : wallet.getPurposeNodes()) {
            for(WalletNode node : purposeNode.getChildren()) {
                for(BlockTransactionHashIndex output : node.getTransactionOutputs()) {
                    copy.getNode(node.getKeyPurpose()).getChildren().stream().filter(copyNode -> copyNode.getDerivationPath().equals(node.getDerivationPath()))
                            .flatMap(copyNode -> copyNode.getTransactionOutputs().stream()).filter(output::equals).forEach(copyOutput -> copyOutput.setStatus(output.getStatus()));
                }
            }
        }
    }

    /** Pays each of the given addresses from a coin no wallet here holds */
    private Transaction payment(WalletNode... nodes) {
        Transaction transaction = new Transaction();
        transaction.addInput(Sha256Hash.wrap(String.format("%064x", 0xc0 + coins++)), 0, new Script(new byte[0]));
        for(WalletNode node : nodes) {
            transaction.addOutput(PAYMENT, node.getAddress());
        }

        return transaction;
    }

    private static Transaction payingMore(Transaction transaction) {
        Transaction altered = new Transaction();
        altered.addInput(transaction.getInputs().getFirst().getOutpoint().getHash(), 0, new Script(new byte[0]));
        altered.addOutput(PAYMENT * 1000, transaction.getOutputs().getFirst().getScript());

        return altered;
    }

    private static WalletNode receiveNode(Wallet wallet, int index) {
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(index);
        return wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(node -> node.getIndex() == index).findFirst().orElseThrow();
    }

    //A wallet with an account and a payer, with the nodes of their addresses
    private static Wallet walletWithChildWallets() throws MnemonicException {
        Wallet wallet = softwareWallet(1, "");
        wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        for(ScriptType scriptType : PaymentCode.SEGWIT_SCRIPT_TYPES) {
            wallet.addChildWallet(softwareWallet(2, "").getPaymentCode(), scriptType, "payer " + scriptType.getName());
        }
        receiveNode(wallet, 25);
        addresses(wallet);

        return wallet;
    }

    private static Wallet softwareWallet(int seed, String passphrase) throws MnemonicException {
        return wallet(seed, passphrase, PolicyType.SINGLE_HD, ScriptType.P2WPKH);
    }

    private static Wallet silentPaymentsWallet() throws MnemonicException {
        return wallet(3, "", PolicyType.SINGLE_SP, ScriptType.P2TR);
    }

    private static Wallet wallet(int seed, String passphrase, PolicyType policyType, ScriptType scriptType) throws MnemonicException {
        Wallet wallet = new Wallet("import");
        wallet.setPolicyType(policyType);
        wallet.setScriptType(scriptType);
        DeterministicSeed deterministicSeed = new DeterministicSeed(Utils.hexToBytes(String.format("%032x", seed)), passphrase, 0);
        wallet.getKeystores().add(Keystore.fromSeed(deterministicSeed, policyType, policyType == PolicyType.SINGLE_SP ? KeyDerivation.getBip352Derivation(0) : scriptType.getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(policyType, scriptType, wallet.getKeystores(), 1));

        return wallet;
    }

    /**
     * A server that reports every transaction in its mempool, unconfirmed and in order of arrival, to each script hash the transaction pays.
     */
    private static class MempoolServer extends SimpleElectrumServerRpc {
        private final List<Transaction> mempool = new ArrayList<>();
        private final List<String> requested = new ArrayList<>();

        public Transaction accept(Transaction transaction) {
            mempool.add(transaction);
            notifySubscribers(transaction);

            return transaction;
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
                    .map(transaction -> new ScriptHashTx(0, transaction.getTxId().toString(), FEE)).toList();
        }

        private String getStatus(String scriptHash) {
            return ElectrumServer.getScriptHashStatus(getHistory(scriptHash));
        }

        @Override
        public Map<String, String> subscribeScriptHashes(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes) {
            Map<String, String> result = new LinkedHashMap<>();
            pathScriptHashes.forEach((path, scriptHash) -> result.put(path, getStatus(scriptHash)));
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
                Transaction transaction = mempool.stream().filter(tx -> tx.getTxId().toString().equals(txid)).findFirst().orElseThrow();
                result.put(txid, Utils.bytesToHex(transaction.bitcoinSerialize()));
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
