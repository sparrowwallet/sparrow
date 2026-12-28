package com.sparrowwallet.sparrow.io;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.crypto.EncryptionType;
import com.sparrowwallet.drongo.crypto.Key;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.KeystoreSource;
import com.sparrowwallet.drongo.wallet.MasterPrivateExtendedKey;
import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.Status;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.InteractionServices;
import com.sparrowwallet.sparrow.TabData;
import com.sparrowwallet.sparrow.WalletTabData;
import com.sparrowwallet.sparrow.event.NestedWalletsSkippedEvent;
import com.sparrowwallet.sparrow.event.OpenWalletsEvent;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The nested wallets of a file, both when it is opened and when it is imported
 */
public class NestedWalletTest {
    private static final String SET_NESTED = "update \"wallet_account\".keystore set source = " + KeystoreSource.SW_PAYMENT_CODE.ordinal();

    @TempDir
    private Path tempDir;

    private final List<NestedWalletsSkippedEvent> skippedEvents = new ArrayList<>();
    private int passphraseRequests;
    private boolean passphraseCancelled;

    @BeforeEach
    public void setUp() {
        EventManager.get().register(this);
        AppServices.initialize(null, new InteractionServices() {
            @Override
            public Optional<ButtonType> showAlert(String title, String content, Alert.AlertType alertType, Node graphic, ButtonType... buttons) {
                throw new IllegalStateException(title);
            }

            @Override
            public Optional<String> requestPassphrase(String walletName, Keystore keystore) {
                passphraseRequests++;
                return passphraseCancelled ? Optional.empty() : Optional.of("passphrase");
            }
        });
    }

    @AfterEach
    public void tearDown() {
        EventManager.get().unregister(this);
    }

    @Subscribe
    public void nestedWalletsSkipped(NestedWalletsSkippedEvent event) {
        skippedEvents.add(event);
    }

    @Test
    public void nestedWalletsKeepAddresses() throws Exception {
        for(ScriptType masterType : PaymentCode.SEGWIT_SCRIPT_TYPES) {
            for(boolean encrypted : new boolean[] {false, true}) {
                Wallet wallet = seedWallet(1, PolicyType.SINGLE_HD, masterType, "");
                addContact(wallet);
                assertUnchanged(wallet, encrypted, 0);
            }
        }
    }

    @Test
    public void nestedWalletsKeepAddressesWithPassphraseAndAccounts() throws Exception {
        for(boolean encrypted : new boolean[] {false, true}) {
            Wallet wallet = seedWallet(1, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "passphrase");
            wallet.addChildWallet(StandardAccount.ACCOUNT_1);
            wallet.addChildWallet(StandardAccount.ACCOUNT_2);
            addContact(wallet);
            assertUnchanged(wallet, encrypted, 1);
        }
    }

    @Test
    public void nestedWalletsOfMasterPrivateKeyKeepAddresses() throws Exception {
        Wallet wallet = seedWallet(1, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "");
        Keystore keystore = wallet.getKeystores().getFirst();
        wallet.getKeystores().set(0, Keystore.fromMasterPrivateExtendedKey(new MasterPrivateExtendedKey(keystore.getMasterPrivateKey()),
                PolicyType.SINGLE_HD, keystore.getKeyDerivation().getDerivation()));
        addContact(wallet);
        assertUnchanged(wallet, false, 0);
    }

    @Test
    public void storedPublicKeyIsNotUsed() throws Exception {
        Wallet account = seedWallet(2, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "");
        Keystore keystore = account.getKeystores().getFirst();
        keystore.setSeed(null);
        keystore.setSource(KeystoreSource.SW_WATCH);
        assertSkipped(saveAccount(multisigWallet(), account), account.getFreshNode(KeyPurpose.RECEIVE).getAddress());
        assertSkipped(saveAccount(seedWallet(1, PolicyType.SINGLE_HD, ScriptType.P2WPKH, ""), account), account.getFreshNode(KeyPurpose.RECEIVE).getAddress());
    }

    @Test
    public void storedSeedIsNotUsed() throws Exception {
        Wallet account = seedWallet(2, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "");
        assertSkipped(saveAccount(multisigWallet(), account), account.getFreshNode(KeyPurpose.RECEIVE).getAddress());
    }

    @Test
    public void storedScanAddressIsNotUsed() throws Exception {
        Wallet account = seedWallet(2, PolicyType.SINGLE_SP, ScriptType.P2TR, "");
        byte[] tweak = new byte[32];
        tweak[31] = 5;
        Address address = account.getNode(KeyPurpose.RECEIVE).addSilentPaymentChild(account, 0, tweak).getAddress();
        account.getKeystores().getFirst().setSeed(null);
        account.getKeystores().getFirst().setSource(KeystoreSource.SW_WATCH);
        assertSkipped(saveAccount(multisigWallet(), account), address);
    }

    @Test
    public void storedSeedOfContactIsNotUsed() throws Exception {
        Wallet wallet = seedWallet(1, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "");
        List<Wallet> nestedWallets = addContact(wallet);
        List<Address> addresses = addresses(wallet);
        nestedWallets.forEach(nestedWallet -> nestedWallet.getKeystores().getFirst().setSeed(seed(2, "")));
        File walletFile = save(wallet, null);

        for(Wallet loaded : List.of(open(walletFile, null), importWallet(walletFile, null))) {
            Assertions.assertEquals(addresses, addresses(loaded));
            Assertions.assertTrue(loaded.getChildWallets().stream().noneMatch(Wallet::containsMasterPrivateKeys));
        }
        Assertions.assertTrue(skippedEvents.isEmpty());
    }

    @Test
    public void multisigWalletHasNoNestedWallets() throws Exception {
        Wallet contactOwner = seedWallet(1, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "");
        Wallet nestedWallet = addContact(contactOwner).getLast();
        Address address = nestedWallet.getFreshNode(KeyPurpose.RECEIVE).getAddress();
        Wallet wallet = multisigWallet();
        nestedWallet.setMasterWallet(wallet);
        wallet.getChildWallets().add(nestedWallet);
        Assertions.assertNotNull(wallet.getKeystores().getFirst().getBip47ExtendedPrivateKey());
        assertSkipped(save(wallet, null), address);
    }

    @Test
    public void nestedWalletsWithoutMasterPrivateKeyAreSkipped() throws Exception {
        Wallet wallet = seedWallet(1, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "");
        Address address = addContact(wallet).getLast().getFreshNode(KeyPurpose.RECEIVE).getAddress();
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        for(Wallet watchOnly : List.of(wallet, account)) {
            Keystore keystore = watchOnly.getKeystores().getFirst();
            keystore.setSeed(null);
            keystore.setSource(KeystoreSource.SW_WATCH);
            keystore.setBip47ExtendedPrivateKey(null);
        }
        File walletFile = save(wallet, null);
        assertSkipped(walletFile, address);

        //The other accounts are still loaded, and the file still has the nested wallets
        Wallet opened = open(walletFile, null);
        Assertions.assertEquals(List.of(account.getName()), opened.getChildWallets().stream().map(Wallet::getName).toList());
        Assertions.assertEquals(wallet.getFreshNode(KeyPurpose.RECEIVE).getAddress(), opened.getFreshNode(KeyPurpose.RECEIVE).getAddress());
        Storage storage = new Storage(walletFile);
        try {
            Assertions.assertEquals(PaymentCode.SEGWIT_SCRIPT_TYPES.size() + 1, storage.loadUnencryptedWallet().getChildWallets().size());
        } finally {
            storage.closeAndWait();
        }
    }

    @Test
    public void storedSeedIsNotUsedWithoutMasterPassphrase() throws Exception {
        Wallet wallet = multisigWallet();
        Keystore keystore = Keystore.fromSeed(seed(4, "other"), PolicyType.MULTI_HD, ScriptType.P2WSH.getDefaultDerivation());
        keystore.setLabel("Keystore 1");
        wallet.getKeystores().forEach(watchOnly -> {
            watchOnly.setSeed(null);
            watchOnly.setSource(KeystoreSource.SW_WATCH);
        });
        wallet.getKeystores().set(0, keystore);
        Wallet account = seedWallet(2, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "");
        account.getKeystores().getFirst().setExternalPaymentCode(seedWallet(3, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "").getPaymentCode());
        Wallet nestedWallet = seedWallet(2, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "").addChildWallet(account.getKeystores().getFirst().getExternalPaymentCode(), ScriptType.P2WPKH, "contact");
        //The keystore is complete without its passphrase, having a public key as well as a seed
        File walletFile = saveAccount(wallet, account, "update \"wallet_master\".keystore set source = " + KeystoreSource.SW_WATCH.ordinal() + ", extendedPublicKey = '" +
                keystore.getExtendedPublicKey() + "', masterFingerprint = '" + keystore.getKeyDerivation().getMasterFingerprint() + "' where label = 'Keystore 1'");

        passphraseCancelled = true;
        assertSkipped(walletFile, nestedWallet.getFreshNode(KeyPurpose.RECEIVE).getAddress());
    }

    @Test
    public void cancelledPassphraseDoesNotReportNestedWallets() throws Exception {
        Wallet wallet = seedWallet(1, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "passphrase");
        addContact(wallet);
        File walletFile = save(wallet, null);

        passphraseCancelled = true;
        Assertions.assertFalse(importWallet(walletFile, null).isValid());
        Assertions.assertTrue(skippedEvents.isEmpty());

        passphraseCancelled = false;
        assertUnchanged(wallet, false, 1);
    }

    @Test
    public void exportedWalletKeepsSkippedNestedWallets() throws Exception {
        Wallet wallet = seedWallet(1, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "");
        List<Wallet> nestedWallets = addContact(wallet);
        nestedWallets.getFirst().getFreshNode(KeyPurpose.RECEIVE).setLabel("invoice");
        Keystore keystore = wallet.getKeystores().getFirst();
        keystore.setSeed(null);
        keystore.setSource(KeystoreSource.SW_WATCH);
        File walletFile = save(wallet, null);

        Storage storage = new Storage(walletFile);
        File exportedFile = walletFile.toPath().resolveSibling("exported.mv.db").toFile();
        try {
            Wallet opened = storage.loadUnencryptedWallet().getWallet();
            storage.restorePublicKeysFromSeed(opened, null);
            Assertions.assertTrue(opened.getChildWallets().isEmpty());
            setOpenWallet(storage, opened);
            try(OutputStream outputStream = new FileOutputStream(exportedFile)) {
                new Sparrow().exportWallet(opened, outputStream, null);
            }
        } finally {
            storage.closeAndWait();
        }

        Storage exportedStorage = new Storage(exportedFile);
        try {
            Wallet exported = exportedStorage.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(nestedWallets.stream().map(Wallet::getName).sorted().toList(), exported.getChildWallets().stream().map(Wallet::getName).sorted().toList());
            Wallet nestedWallet = exported.getChildWallet(nestedWallets.getFirst().getName());
            Assertions.assertEquals("contact " + ScriptType.P2PKH.getName(), nestedWallet.getLabel());
            Assertions.assertEquals("invoice", nestedWallet.getFreshNode(KeyPurpose.RECEIVE).getLabel());
        } finally {
            exportedStorage.closeAndWait();
        }
    }

    @Test
    public void exportedWalletKeepsFrozenCoins() throws Exception {
        Wallet wallet = seedWallet(1, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "");
        wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        addContact(wallet);
        addCoins(wallet);
        wallet.getChildWallets().forEach(NestedWalletTest::addCoins);
        List<String> frozenCoins = frozenCoins(wallet);
        Assertions.assertEquals(1 + wallet.getChildWallets().size(), frozenCoins.size());
        File walletFile = save(wallet, null);

        Storage storage = new Storage(walletFile);
        File exportedFile = walletFile.toPath().resolveSibling("exported.mv.db").toFile();
        try {
            Wallet opened = storage.loadUnencryptedWallet().getWallet();
            storage.restorePublicKeysFromSeed(opened, null);
            setOpenWallet(storage, opened);
            try(OutputStream outputStream = new FileOutputStream(exportedFile)) {
                new Sparrow().exportWallet(opened, outputStream, null);
            }
        } finally {
            storage.closeAndWait();
        }

        Assertions.assertEquals(frozenCoins, frozenCoins(open(exportedFile, null)));
    }

    /**
     * Adds a frozen and an unfrozen coin to the first receive address of the wallet
     */
    private static void addCoins(Wallet wallet) {
        WalletNode node = wallet.getFreshNode(KeyPurpose.RECEIVE);
        Transaction transaction = new Transaction();
        transaction.addInput(Sha256Hash.of(wallet.getName().getBytes(StandardCharsets.UTF_8)), 0, new Script(new byte[0]));
        transaction.addOutput(1000, node.getAddress());
        transaction.addOutput(2000, node.getAddress());
        Sha256Hash txid = transaction.getTxId();
        wallet.updateTransactions(Map.of(txid, new BlockTransaction(txid, 100, new Date(), 1L, transaction)));

        BlockTransactionHashIndex frozen = new BlockTransactionHashIndex(txid, 100, new Date(), 1L, 0, 1000);
        frozen.setStatus(Status.FROZEN);
        node.updateTransactionOutputs(wallet, Set.of(frozen, new BlockTransactionHashIndex(txid, 100, new Date(), 1L, 1, 2000)));
    }

    private static List<String> frozenCoins(Wallet wallet) {
        return Stream.concat(Stream.of(wallet), wallet.getChildWallets().stream()).flatMap(frozenWallet -> frozenWallet.getPurposeNodes().stream()
                .flatMap(purposeNode -> purposeNode.getChildren().stream()).flatMap(addressNode -> addressNode.getTransactionOutputs().stream())
                .filter(output -> output.getStatus() == Status.FROZEN).map(BlockTransactionHashIndex::toString)).sorted().toList();
    }

    private static void setOpenWallet(Storage storage, Wallet wallet) {
        try {
            AppServices.get().openWallets(new OpenWalletsEvent(null, List.of(new WalletTabData(TabData.TabType.WALLET, new WalletForm(storage, wallet)))));
        } catch(IllegalStateException e) {
            //The wallet is added before the recent wallet files are updated, which needs the JavaFX toolkit
        }
        Assertions.assertEquals(storage, AppServices.get().getOpenWallets().get(wallet));
    }

    private void assertUnchanged(Wallet wallet, boolean encrypted, int expectedPassphraseRequests) throws Exception {
        List<Address> addresses = addresses(wallet);
        String password = encrypted ? "password" : null;
        File walletFile = save(wallet, password);

        passphraseRequests = 0;
        Assertions.assertEquals(addresses, addresses(open(walletFile, password)));
        Assertions.assertEquals(expectedPassphraseRequests, passphraseRequests);

        passphraseRequests = 0;
        Assertions.assertEquals(addresses, addresses(importWallet(walletFile, password)));
        Assertions.assertEquals(expectedPassphraseRequests, passphraseRequests);
        Assertions.assertTrue(skippedEvents.isEmpty());
    }

    private void assertSkipped(File walletFile, Address address) throws Exception {
        for(boolean imported : new boolean[] {false, true}) {
            skippedEvents.clear();
            Wallet wallet = imported ? importWallet(walletFile, null) : open(walletFile, null);
            Assertions.assertDoesNotThrow(wallet::checkWallet);
            Assertions.assertTrue(wallet.getChildWallets().stream().noneMatch(Wallet::isNested));
            Assertions.assertFalse(wallet.isWalletAddress(address));
            Assertions.assertEquals(1, skippedEvents.size());
        }
    }

    //The first receive and send addresses of the wallet, its accounts and its nested wallets
    private static List<Address> addresses(Wallet wallet) {
        List<Wallet> wallets = new ArrayList<>(List.of(wallet));
        wallet.getChildWallets().stream().sorted(Comparator.comparing(Wallet::getName)).forEach(wallets::add);
        List<Address> addresses = new ArrayList<>();
        for(Wallet each : wallets) {
            for(KeyPurpose keyPurpose : KeyPurpose.DEFAULT_PURPOSES) {
                addresses.add(new WalletNode(each, keyPurpose, 0).getAddress());
            }
        }

        return addresses;
    }

    private static Wallet open(File walletFile, String password) throws Exception {
        Storage storage = new Storage(walletFile);
        try {
            WalletAndKey walletAndKey = password == null ? storage.loadUnencryptedWallet() : storage.loadEncryptedWallet(password);
            storage.restorePublicKeysFromSeed(walletAndKey.getWallet(), walletAndKey.getKey());
            for(WalletAndKey childWalletAndKey : walletAndKey.getChildWallets().keySet()) {
                if(walletAndKey.getWallet().getChildWallets().contains(childWalletAndKey.getWallet())) {
                    storage.restorePublicKeysFromSeed(childWalletAndKey.getWallet(), childWalletAndKey.getKey());
                    childWalletAndKey.getWallet().checkWallet();
                }
            }

            return walletAndKey.getWallet();
        } finally {
            storage.closeAndWait();
        }
    }

    private static Wallet importWallet(File walletFile, String password) throws Exception {
        try(ByteArrayInputStream inputStream = new ByteArrayInputStream(Files.readAllBytes(walletFile.toPath()))) {
            return new Sparrow().importWallet(inputStream, password);
        }
    }

    private File save(Wallet wallet, String password) throws Exception {
        Storage storage = new Storage(Files.createTempDirectory(tempDir, "nested").resolve("nested.mv.db").toFile());
        if(password == null) {
            storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        } else {
            ECKey encryptionKey = storage.getEncryptionKey(password);
            Key key = new Key(encryptionKey.getPrivKeyBytes(), storage.getKeyDeriver().getSalt(), EncryptionType.Deriver.ARGON2);
            wallet.encrypt(key);
            wallet.getChildWallets().stream().filter(childWallet -> !childWallet.isNested()).forEach(childWallet -> childWallet.encrypt(key));
            storage.setEncryptionPubKey(ECKey.fromPublicOnly(encryptionKey));
        }

        try {
            storage.saveWallet(wallet);
            for(Wallet childWallet : wallet.getChildWallets()) {
                storage.saveWallet(childWallet);
            }
        } finally {
            storage.closeAndWait();
        }

        return storage.getWalletFile();
    }

    //An account with keys of its own, stored as a nested wallet
    private File saveAccount(Wallet wallet, Wallet account, String... updates) throws Exception {
        account.setName("account");
        account.setMasterWallet(wallet);
        wallet.getChildWallets().add(account);
        File walletFile = save(wallet, null);
        String url = "jdbc:h2:" + walletFile.getPath().replace(".mv.db", "") + ";DATABASE_TO_UPPER=false";
        try(Connection connection = DriverManager.getConnection(url, "sa", ""); Statement statement = connection.createStatement()) {
            Assertions.assertEquals(1, statement.executeUpdate(SET_NESTED));
            for(String update : updates) {
                Assertions.assertEquals(1, statement.executeUpdate(update));
            }
        }

        return walletFile;
    }

    private static List<Wallet> addContact(Wallet wallet) throws Exception {
        PaymentCode paymentCode = seedWallet(3, PolicyType.SINGLE_HD, ScriptType.P2WPKH, "").getPaymentCode();
        List<Wallet> nestedWallets = new ArrayList<>();
        for(ScriptType scriptType : PaymentCode.SEGWIT_SCRIPT_TYPES) {
            nestedWallets.add(wallet.addChildWallet(paymentCode, scriptType, "contact " + scriptType.getName()));
        }

        return nestedWallets;
    }

    private static DeterministicSeed seed(int seed, String passphrase) {
        return new DeterministicSeed(Utils.hexToBytes(String.format("%032x", seed)), passphrase, 0);
    }

    private static Wallet seedWallet(int seed, PolicyType policyType, ScriptType scriptType, String passphrase) throws Exception {
        Wallet wallet = new Wallet("nested");
        wallet.setPolicyType(policyType);
        wallet.setScriptType(scriptType);
        wallet.getKeystores().add(Keystore.fromSeed(seed(seed, passphrase), policyType,
                policyType == PolicyType.SINGLE_SP ? KeyDerivation.getBip352Derivation(0) : scriptType.getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(policyType, scriptType, wallet.getKeystores(), 1));

        return wallet;
    }

    private static Wallet multisigWallet() throws Exception {
        Wallet wallet = new Wallet("nested");
        wallet.setPolicyType(PolicyType.MULTI_HD);
        wallet.setScriptType(ScriptType.P2WSH);
        for(int i = 1; i <= 3; i++) {
            Keystore keystore = Keystore.fromSeed(seed(i, ""), PolicyType.MULTI_HD, ScriptType.P2WSH.getDefaultDerivation());
            keystore.setLabel("Keystore " + i);
            wallet.getKeystores().add(keystore);
        }
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.MULTI_HD, ScriptType.P2WSH, wallet.getKeystores(), 2));

        return wallet;
    }
}
