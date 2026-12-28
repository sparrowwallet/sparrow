package com.sparrowwallet.sparrow.io;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.address.P2TRAddress;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.crypto.Argon2KeyDeriver;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.crypto.EncryptionType;
import com.sparrowwallet.drongo.crypto.Key;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentAddress;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentScanAddress;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.KeystoreSource;
import com.sparrowwallet.drongo.wallet.SortDirection;
import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.TableType;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletConfig;
import com.sparrowwallet.drongo.wallet.WalletModel;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.drongo.wallet.WalletTable;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.KeystoreEncryptionChangedEvent;
import com.sparrowwallet.sparrow.event.WalletAccountsSkippedEvent;
import com.sparrowwallet.sparrow.event.WalletBlockHeightChangedEvent;
import com.sparrowwallet.sparrow.event.WalletConfigChangedEvent;
import com.sparrowwallet.sparrow.event.WalletEntryLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletExternalOutputLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletFiatRatesChangedEvent;
import com.sparrowwallet.sparrow.event.WalletHistoryClearedEvent;
import com.sparrowwallet.sparrow.event.WalletHistoryChangedEvent;
import com.sparrowwallet.sparrow.event.WalletPasswordChangeFailedEvent;
import com.sparrowwallet.sparrow.event.WalletTableChangedEvent;
import com.sparrowwallet.sparrow.event.WalletTransactionsRemovedEvent;
import com.sparrowwallet.sparrow.io.db.DbPersistence;
import com.sparrowwallet.sparrow.wallet.NodeEntry;
import com.sparrowwallet.sparrow.wallet.TransactionEntry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

public class DbPersistenceTest {
    private Path tempDir;

    @BeforeEach
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("sprw-persistence");
    }

    @AfterEach
    public void tearDown() throws Exception {
        if(tempDir != null) {
            try(Stream<Path> paths = Files.walk(tempDir)) {
                paths.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
            }
        }
    }

    private File buildWalletFile(String... schemaObjects) throws Exception {
        String base = tempDir.resolve("wallet").toString();
        try(Connection connection = DriverManager.getConnection("jdbc:h2:" + base + ";DATABASE_TO_UPPER=false;DB_CLOSE_ON_EXIT=FALSE", "sa", ""); Statement statement = connection.createStatement()) {
            statement.execute("create schema wallet_master");
            statement.execute("create table wallet_master.wallet(id identity not null, name varchar(255) not null)");
            for(String ddl : schemaObjects) {
                statement.execute(ddl);
            }
        }
        return new File(base + ".mv.db");
    }

    private void assertRejected(File walletFile) {
        Storage storage = new Storage(PersistenceType.DB, walletFile);
        try {
            Assertions.assertThrows(StorageException.class, storage::loadUnencryptedWallet);
        } finally {
            storage.closeAndWait();
        }
    }

    private File buildLinkedTableFile(File marker) throws Exception {
        //H2 treats a backslash in a URL setting as an escape, so a Windows marker path must use forward slashes
        String target = "jdbc:h2:" + tempDir.resolve("external") + ";INIT=CREATE TABLE IF NOT EXISTS PUB(ID INT)\\;CALL CSVWRITE('" + marker.getAbsolutePath().replace('\\', '/') + "','SELECT 1')";
        File walletFile = buildWalletFile("create force linked table wallet_master.remote('','" + target.replace("'", "''") + "','sa','','PUB')");
        Assertions.assertTrue(marker.exists(), "fixture did not write the marker");
        marker.delete();

        return walletFile;
    }

    private Path createSymbolicLink(Path link, Path target) {
        try {
            return Files.createSymbolicLink(link, target);
        } catch(UnsupportedOperationException | IOException e) {
            //Windows only allows symbolic links to be created in Developer Mode or when elevated
            throw Assumptions.<RuntimeException>abort("Symbolic links cannot be created: " + e.getMessage());
        }
    }

    @Test
    public void linkedTableRejectedWithoutExecuting() throws Exception {
        File marker = tempDir.resolve("output.csv").toFile();
        File walletFile = buildLinkedTableFile(marker);

        assertRejected(walletFile);
        Assertions.assertFalse(marker.exists(), "linked table connected during load");
    }

    @Test
    public void invalidWalletFileLeftByCompactionRejected() throws Exception {
        File marker = tempDir.resolve("output.csv").toFile();
        File walletFile = buildLinkedTableFile(marker);
        Files.move(walletFile.toPath(), Path.of(walletFile.getPath() + ".newFile"));

        assertRejected(walletFile);
        Assertions.assertFalse(marker.exists(), "linked table connected during load");
    }

    @Test
    public void symlinkToFileWithoutExtensionRejected() throws Exception {
        Path target = Files.move(buildWalletFile().toPath(), tempDir.resolve("Volume.wallet"));
        Path link = createSymbolicLink(Files.createDirectory(tempDir.resolve("wallets")).resolve("Savings." + PersistenceType.DB.getExtension()), target);

        assertRejected(link.toFile());
        Assertions.assertFalse(Files.exists(tempDir.resolve("Volume.." + PersistenceType.DB.getExtension())), "a wallet was written to a file other than the one named");
    }

    @Test
    public void symlinkToMissingFileRejected() throws Exception {
        Path target = tempDir.resolve("Volume.wallet");
        Path link = createSymbolicLink(Files.createDirectory(tempDir.resolve("wallets")).resolve("Savings." + PersistenceType.DB.getExtension()), target);

        assertRejected(link.toFile());
        Assertions.assertFalse(Files.exists(target), "a file was created at the target of the link");
    }

    @Test
    public void symlinkBesideWalletFileRejected() throws Exception {
        Path walletsDir = Files.createDirectory(tempDir.resolve("wallets"));
        Path walletFile = Files.move(buildWalletFile().toPath(), walletsDir.resolve("Savings." + PersistenceType.DB.getExtension()));
        createSymbolicLink(walletsDir.resolve("Savings"), Files.createFile(tempDir.resolve("Volume")));

        assertRejected(walletFile.toFile());
        Assertions.assertFalse(Files.exists(tempDir.resolve("Volume." + PersistenceType.DB.getExtension())), "a wallet was written to a file other than the one named");
    }

    @Test
    public void walletBesideItsNameInAnotherCaseLoads() throws Exception {
        Storage storage = createUnencryptedWallet("savings");
        storage.closeAndWait();
        Files.createDirectory(tempDir.resolve("Savings"));
        Files.createDirectory(tempDir.resolve("Budget"));
        Assumptions.assumeTrue(Files.exists(tempDir.resolve("budget")), "The file system is case sensitive");

        Storage loaded = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Assertions.assertTrue(loaded.loadUnencryptedWallet().getWallet().isValid());
        } finally {
            loaded.closeAndWait();
        }

        Storage created = new Storage(PersistenceType.DB, tempDir.resolve("budget." + PersistenceType.DB.getExtension()).toFile());
        created.setKeyDeriver(new Argon2KeyDeriver());
        created.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        try {
            Assertions.assertThrows(StorageException.class, () -> created.saveWallet(createWallet("budget")));
        } finally {
            created.closeAndWait();
        }
        Assertions.assertFalse(created.getWalletFile().exists(), "a wallet was written to a file other than the one named");
    }

    @Test
    public void backslashInWalletFileNameRejected() throws Exception {
        Assumptions.assumeTrue(File.separatorChar == '/', "A backslash is only part of a file name where it is not the separator");
        Assertions.assertThrows(StorageException.class, () -> createUnencryptedWallet("a\\b"));
        Assertions.assertFalse(Files.exists(tempDir.resolve("a")), "a wallet was written to a file other than the one named");

        Storage jsonStorage = new Storage(PersistenceType.JSON, new File(tempDir.toFile(), "store\\vault." + PersistenceType.JSON.getExtension()));
        jsonStorage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        jsonStorage.saveWallet(createWallet("store\\vault"));
        jsonStorage.closeAndWait();

        Storage storage = new Storage(jsonStorage.getWalletFile());
        try {
            Assertions.assertThrows(StorageException.class, storage::loadUnencryptedWallet);
        } finally {
            storage.closeAndWait();
        }

        Assertions.assertTrue(jsonStorage.getWalletFile().exists(), "the wallet file was removed by the refused migration");
        Assertions.assertFalse(Files.exists(tempDir.resolve("store")), "a wallet was written to a file other than the one named");
    }

    @Test
    public void triggerRejected() throws Exception {
        assertRejected(buildWalletFile("create table wallet_master.t(id int)",
                "create force trigger wallet_master.tg before insert on wallet_master.t for each row call \"com.sparrowwallet.Missing\""));
    }

    @Test
    public void generatedColumnRejected() throws Exception {
        assertRejected(buildWalletFile("create table wallet_master.g(id int, computed int generated always as (id + 1))"));
    }

    @Test
    public void columnDefaultFunctionRejected() throws Exception {
        assertRejected(buildWalletFile("create table wallet_master.d(id int, x int default LENGTH(FILE_READ('/etc/hostname')))"));
    }

    @Test
    public void constantRejected() throws Exception {
        assertRejected(buildWalletFile("create constant wallet_master.k value 1"));
    }

    @Test
    public void javaObjectColumnRejected() throws Exception {
        assertRejected(buildWalletFile("create table wallet_master.j(id int, obj OTHER)"));
    }

    @Test
    public void checkConstraintRejected() throws Exception {
        assertRejected(buildWalletFile("create table wallet_master.c(id int check (LENGTH(FILE_READ('/etc/hostname')) > 0))"));
    }

    @Test
    public void domainRejected() throws Exception {
        assertRejected(buildWalletFile("create domain wallet_master.dm as int default 0"));
    }

    @Test
    public void walletNamePunctuation() throws Exception {
        for(String walletName : List.of("a;b", "Savings;", "Savings;\u0131d=1", "Savings;a\\b=1")) {
            Assertions.assertThrows(StorageException.class,
                    () -> createUnencryptedWallet(walletName), walletName);

            try(Stream<Path> paths = Files.list(tempDir)) {
                List<String> remaining = paths
                        .map(path -> path.getFileName().toString())
                        .toList();

                Assertions.assertEquals(0, remaining.size(),
                        "Wallet name [" + walletName +
                                "] left files: " + remaining);
            }
        }

        try(Stream<Path> paths = Files.list(tempDir)) {
            Assertions.assertEquals(0, paths.count());
        }

        Storage storage = createUnencryptedWallet("Savings (old), #2 & co.");
        storage.closeAndWait();
        Assertions.assertTrue(storage.getWalletFile().exists());
    }

    @Test
    public void analyzedWalletWithChildWalletsLoads() throws Exception {
        Storage storage = createUnencryptedWallet("Savings");
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);
        storage.saveWallet(wallet.addChildWallet(StandardAccount.ACCOUNT_1));
        Wallet namedAccount = wallet.addChildWallet(StandardAccount.ACCOUNT_2);
        namedAccount.setName("Épargne");
        storage.saveWallet(namedAccount);
        storage.closeAndWait();

        String path = storage.getWalletFile().getAbsolutePath();
        String url = "jdbc:h2:" + path.substring(0, path.length() - ".mv.db".length()) + ";DATABASE_TO_UPPER=false;DB_CLOSE_ON_EXIT=FALSE";
        try(Connection connection = DriverManager.getConnection(url, "sa", ""); Statement statement = connection.createStatement()) {
            statement.execute("ANALYZE");
        }

        Storage loaded = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loadedWallet = loaded.loadUnencryptedWallet().getWallet();
            Assertions.assertTrue(loadedWallet.isValid());
            Assertions.assertEquals(2, loadedWallet.getChildWallets().size());
        } finally {
            loaded.closeAndWait();
        }
    }

    private static String getUrl(File walletFile) {
        String path = walletFile.getAbsolutePath();
        return "jdbc:h2:" + path.substring(0, path.length() - ".mv.db".length()) + ";DATABASE_TO_UPPER=false;DB_CLOSE_ON_EXIT=FALSE";
    }

    private static Connection openDatabase(File walletFile) throws Exception {
        return openDatabase(walletFile, "");
    }

    private static Connection openDatabase(File walletFile, String filePassword) throws Exception {
        return DriverManager.getConnection(getUrl(walletFile) + (filePassword.isEmpty() ? "" : ";CIPHER=AES"), "sa", filePassword.isEmpty() ? "" : filePassword + " ");
    }

    private static PaymentCode createPaymentCode(int number) {
        byte[] hash = Sha256Hash.hash(new byte[] {(byte)number});
        return new PaymentCode(ECKey.fromPrivate(hash).getPubKey(), Sha256Hash.hash(hash));
    }

    //The rows written for a wallet, other than their ids
    private static List<String> getWalletRows(Connection connection, String schema) throws Exception {
        List<String> rows = new ArrayList<>();
        try(Statement statement = connection.createStatement()) {
            for(String table : List.of("policy", "wallet", "keystore")) {
                try(ResultSet resultSet = statement.executeQuery("select * from \"" + schema + "\".\"" + table + "\"")) {
                    while(resultSet.next()) {
                        for(int i = 1; i <= resultSet.getMetaData().getColumnCount(); i++) {
                            rows.add(table + "." + resultSet.getMetaData().getColumnName(i) + "=" + resultSet.getString(i));
                        }
                    }
                }
            }
        }

        return rows;
    }

    private static Set<String> getChildNames(Wallet wallet) {
        return wallet.getChildWallets().stream().map(Wallet::getName).collect(Collectors.toSet());
    }

    //Runs the migrations the wallet file schemas are created with, stopping after the given number of statements
    private static void createPartialSchema(Statement statement, String schema, int statements) throws Exception {
        statement.execute("create schema \"" + schema + "\"");
        statement.execute("set schema \"" + schema + "\"");
        int count = 0;
        for(String script : List.of("V1__Initial.sql", "V2__Whirlpool.sql", "V3__Account.sql")) {
            try(InputStream inputStream = DbPersistence.class.getResourceAsStream("/" + DbPersistence.MIGRATION_RESOURCES_DIR + script)) {
                for(String sql : new String(inputStream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if(!sql.isBlank() && count++ < statements) {
                        statement.execute(sql);
                    }
                }
            }
        }
        statement.execute("set schema PUBLIC");
    }

    @Test
    public void completeAccountsAndNestedWalletsAllLoad() throws Exception {
        Storage storage = createUnencryptedWallet("Savings");
        Wallet wallet = createSeedWallet("Savings");
        storage.saveWallet(wallet);
        for(StandardAccount account : List.of(StandardAccount.ACCOUNT_1, StandardAccount.ACCOUNT_2, StandardAccount.WHIRLPOOL_POSTMIX)) {
            storage.saveWallet(wallet.addChildWallet(account));
        }
        for(int i = 1; i <= 2; i++) {
            for(ScriptType scriptType : PaymentCode.SEGWIT_SCRIPT_TYPES) {
                storage.saveWallet(wallet.addChildWallet(createPaymentCode(i), scriptType, "contact " + i));
            }
        }
        storage.closeAndWait();

        AccountsSkippedListener listener = new AccountsSkippedListener();
        Storage loaded = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loadedWallet = loaded.loadUnencryptedWallet().getWallet();
            loaded.restorePublicKeysFromSeed(loadedWallet, null);
            Assertions.assertEquals(9, loadedWallet.getChildWallets().size());
            Assertions.assertEquals(getChildNames(wallet), getChildNames(loadedWallet));
            for(Wallet childWallet : loadedWallet.getChildWallets()) {
                loaded.restorePublicKeysFromSeed(childWallet, null);
                childWallet.checkWallet();
                Wallet savedWallet = wallet.getChildWallet(childWallet.getName());
                Assertions.assertEquals(new WalletNode(savedWallet, KeyPurpose.RECEIVE, 0).getAddress(), new WalletNode(childWallet, KeyPurpose.RECEIVE, 0).getAddress());
            }
            Assertions.assertEquals(List.of(), listener.skipped);
        } finally {
            loaded.closeAndWait();
            listener.close();
        }
    }

    @Test
    public void accountsNotCompletelySavedAreSkippedAndCanBeSavedAgain() throws Exception {
        Storage storage = createUnencryptedWallet("Savings");
        Wallet wallet = createSeedWallet("Savings");
        storage.saveWallet(wallet);
        storage.saveWallet(wallet.addChildWallet(StandardAccount.ACCOUNT_1));
        Wallet migrated = wallet.addChildWallet(StandardAccount.ACCOUNT_2);
        storage.saveWallet(migrated);
        Wallet withoutKeystore = wallet.addChildWallet(StandardAccount.ACCOUNT_3);
        storage.saveWallet(withoutKeystore);
        PaymentCode paymentCode = createPaymentCode(1);
        Wallet nested = wallet.addChildWallet(paymentCode, ScriptType.P2PKH, "contact");
        storage.saveWallet(nested);
        Wallet unfinishedNested = wallet.addChildWallet(paymentCode, ScriptType.P2WPKH, "contact");
        storage.saveWallet(unfinishedNested);
        storage.closeAndWait();

        //An account is saved by creating its schema, running each migration and then writing its rows, any of which can be the last to reach the file
        List<Integer> statementCounts = List.of(0, 1, 7, 8, 12, 22, 24);
        try(Connection connection = openDatabase(storage.getWalletFile()); Statement statement = connection.createStatement()) {
            statement.execute("set referential_integrity false");
            for(Wallet account : List.of(migrated, unfinishedNested)) {
                Assertions.assertEquals(1, statement.executeUpdate("delete from \"wallet_" + account.getName() + "\".\"wallet\""));
            }
            Assertions.assertEquals(1, statement.executeUpdate("delete from \"wallet_" + withoutKeystore.getName() + "\".\"keystore\""));
            for(int i = 0; i < statementCounts.size(); i++) {
                createPartialSchema(statement, "wallet_Account #" + (4 + i), statementCounts.get(i));
            }
        }

        AccountsSkippedListener listener = new AccountsSkippedListener();
        Storage loaded = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loadedWallet = loaded.loadUnencryptedWallet().getWallet();
            loaded.restorePublicKeysFromSeed(loadedWallet, null);
            Assertions.assertTrue(loadedWallet.isValid());
            Set<String> nestedNames = PaymentCode.SEGWIT_SCRIPT_TYPES.stream().map(scriptType -> scriptType + "-" + paymentCode).collect(Collectors.toSet());
            Assertions.assertEquals(4, loadedWallet.getChildWallets().size());
            Assertions.assertTrue(getChildNames(loadedWallet).containsAll(nestedNames));
            Assertions.assertNotNull(loadedWallet.getChildWallet(StandardAccount.ACCOUNT_1.getName()));

            //The nested wallets are restored, so only the accounts are reported
            Assertions.assertEquals(1, listener.skipped.size());
            Assertions.assertEquals(Set.of("Account #2", "Account #3", "Account #4", "Account #5", "Account #6", "Account #7", "Account #8", "Account #9", "Account #10"),
                    Set.copyOf(listener.skipped.getFirst()));

            for(int i = 2; i <= 10; i++) {
                loaded.saveWallet(loadedWallet.addChildWallet(StandardAccount.valueOf("ACCOUNT_" + i)));
            }
        } finally {
            loaded.closeAndWait();
        }

        listener.skipped.clear();
        Storage reloaded = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Assertions.assertEquals(13, reloaded.loadUnencryptedWallet().getWallet().getChildWallets().size());
            Assertions.assertEquals(List.of(), listener.skipped);
        } finally {
            reloaded.closeAndWait();
            listener.close();
        }
    }

    @Test
    public void nestedWalletsNotCompletelySavedAreRestored() throws Exception {
        for(String password : new String[] {null, "pass"}) {
            for(ScriptType masterScriptType : PaymentCode.SEGWIT_SCRIPT_TYPES) {
                String name = "Savings" + masterScriptType + password;
                Storage storage = createUnencryptedWallet(name);
                Wallet wallet = createSeedWallet(name, masterScriptType);
                String filePassword = "";
                if(password != null) {
                    ECKey encryptionPubKey = ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey(password));
                    storage.setEncryptionPubKey(encryptionPubKey);
                    filePassword = Utils.bytesToHex(encryptionPubKey.getPubKey());
                }
                storage.saveWallet(wallet);
                Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
                storage.saveWallet(account);

                //One contact without its last wallet, and another without any
                PaymentCode partial = createPaymentCode(1);
                PaymentCode missing = createPaymentCode(2);
                Map<String, Address> addresses = new HashMap<>();
                for(ScriptType scriptType : PaymentCode.SEGWIT_SCRIPT_TYPES) {
                    for(Wallet nested : List.of(wallet.addChildWallet(partial, scriptType, "contact " + scriptType.getName()),
                            wallet.addChildWallet(missing, scriptType, missing.toAbbreviatedString() + " " + scriptType.getName()))) {
                        storage.saveWallet(nested);
                        addresses.put(nested.getName(), new WalletNode(nested, KeyPurpose.RECEIVE, 0).getAddress());
                    }
                }
                storage.closeAndWait();

                List<String> unsaved = new ArrayList<>(PaymentCode.SEGWIT_SCRIPT_TYPES.stream().map(scriptType -> scriptType + "-" + missing).toList());
                unsaved.add(ScriptType.P2WPKH + "-" + partial);
                Map<String, List<String>> savedRows = new HashMap<>();
                try(Connection connection = openDatabase(storage.getWalletFile(), filePassword); Statement statement = connection.createStatement()) {
                    statement.execute("set referential_integrity false");
                    for(String unsavedName : unsaved) {
                        savedRows.put(unsavedName, getWalletRows(connection, "wallet_" + unsavedName));
                        Assertions.assertEquals(1, statement.executeUpdate("delete from \"wallet_" + unsavedName + "\".\"wallet\""));
                    }
                }

                AccountsSkippedListener listener = new AccountsSkippedListener();
                try {
                    //Opened twice, as the wallets are to be in the file from the first
                    for(int i = 0; i < 2; i++) {
                        Storage loaded = new Storage(PersistenceType.DB, storage.getWalletFile());
                        try {
                            WalletAndKey walletAndKey = password == null ? loaded.loadUnencryptedWallet() : loaded.loadEncryptedWallet(password);
                            Wallet loadedWallet = walletAndKey.getWallet();
                            loaded.restorePublicKeysFromSeed(loadedWallet, walletAndKey.getKey());
                            Assertions.assertEquals(getChildNames(wallet), getChildNames(loadedWallet));
                            for(Map.Entry<String, Address> entry : addresses.entrySet()) {
                                Wallet nested = loadedWallet.getChildWallet(entry.getKey());
                                Assertions.assertTrue(nested.isNested());
                                nested.checkWallet();
                                Assertions.assertEquals(entry.getValue(), new WalletNode(nested, KeyPurpose.RECEIVE, 0).getAddress());
                                Assertions.assertEquals(wallet.getChildWallet(entry.getKey()).getLabel(), nested.getLabel());
                            }
                        } finally {
                            loaded.closeAndWait();
                        }

                        try(Connection connection = openDatabase(storage.getWalletFile(), filePassword)) {
                            for(String unsavedName : unsaved) {
                                Assertions.assertEquals(savedRows.get(unsavedName), getWalletRows(connection, "wallet_" + unsavedName));
                            }
                        }
                    }
                    Assertions.assertEquals(List.of(), listener.skipped);
                } finally {
                    listener.close();
                }
            }
        }
    }

    @Test
    public void contactIsLoadedWithEachOfItsNestedWallets() throws Exception {
        for(ScriptType masterScriptType : PaymentCode.SEGWIT_SCRIPT_TYPES) {
            Storage storage = createUnencryptedWallet("Savings" + masterScriptType);
            Wallet wallet = createSeedWallet("Savings" + masterScriptType, masterScriptType);
            storage.saveWallet(wallet);
            storage.saveWallet(wallet.addChildWallet(createPaymentCode(1), ScriptType.P2PKH, "contact P2PKH"));
            storage.closeAndWait();

            Storage loaded = new Storage(PersistenceType.DB, storage.getWalletFile());
            try {
                //A contact that cannot receive to segwit addresses has only one nested wallet in a legacy wallet, and is not to be paid at others
                List<ScriptType> expected = masterScriptType == ScriptType.P2PKH ? List.of(ScriptType.P2PKH) : PaymentCode.SEGWIT_SCRIPT_TYPES;
                Wallet loadedWallet = loaded.loadUnencryptedWallet().getWallet();
                Assertions.assertEquals(expected.stream().map(scriptType -> "contact " + scriptType.getName()).collect(Collectors.toSet()),
                        loadedWallet.getChildWallets().stream().map(Wallet::getLabel).collect(Collectors.toSet()));
                Assertions.assertEquals(expected.size(), loadedWallet.getChildWallets().size());
            } finally {
                loaded.closeAndWait();
            }
        }
    }

    @Test
    public void contactOfLegacyWalletIsRestoredWithEachOfItsNestedWallets() throws Exception {
        boolean usePayNym = Config.get().isUsePayNym();
        try {
            for(boolean payNym : new boolean[] {false, true}) {
                Config.get().setUsePayNym(payNym);
                //The nested wallets of a contact are saved in turn, so those after the one that was not completely saved are not in the file
                for(int saved = 1; saved <= 3; saved++) {
                    String name = "Savings" + payNym + saved;
                    Storage storage = createUnencryptedWallet(name);
                    Wallet wallet = createSeedWallet(name, ScriptType.P2PKH);
                    storage.saveWallet(wallet);
                    PaymentCode paymentCode = createPaymentCode(1);
                    for(ScriptType scriptType : PaymentCode.SEGWIT_SCRIPT_TYPES.subList(0, saved)) {
                        storage.saveWallet(wallet.addChildWallet(paymentCode, scriptType, "contact " + scriptType.getName()));
                    }
                    storage.closeAndWait();

                    try(Connection connection = openDatabase(storage.getWalletFile()); Statement statement = connection.createStatement()) {
                        statement.execute("set referential_integrity false");
                        String unsavedName = PaymentCode.SEGWIT_SCRIPT_TYPES.get(saved - 1) + "-" + paymentCode;
                        Assertions.assertEquals(1, statement.executeUpdate("delete from \"wallet_" + unsavedName + "\".\"wallet\""));
                    }

                    //With PayNym used, a contact may have been linked with a legacy wallet only
                    List<ScriptType> expected = saved == 1 && payNym ? List.of(ScriptType.P2PKH) : PaymentCode.SEGWIT_SCRIPT_TYPES;
                    Storage loaded = new Storage(PersistenceType.DB, storage.getWalletFile());
                    try {
                        Assertions.assertEquals(expected.stream().map(scriptType -> scriptType + "-" + paymentCode).collect(Collectors.toSet()),
                                getChildNames(loaded.loadUnencryptedWallet().getWallet()), name);
                    } finally {
                        loaded.closeAndWait();
                    }
                }
            }
        } finally {
            Config.get().setUsePayNym(usePayNym);
        }
    }

    @Test
    public void accountWithoutSomeOfItsTablesIsSkippedAndCanBeSavedAgain() throws Exception {
        //Saving an account again first removes its tables one at a time, in this order until the wallet table is removed
        List<String> removedTables = List.of("walletTable", "externalOutputLabel", "detachedLabel");
        for(int i = 1; i <= removedTables.size(); i++) {
            Storage storage = createUnencryptedWallet("Savings" + i);
            Wallet wallet = createSeedWallet("Savings" + i);
            storage.saveWallet(wallet);
            storage.saveWallet(wallet.addChildWallet(StandardAccount.ACCOUNT_1));
            storage.saveWallet(wallet.addChildWallet(StandardAccount.ACCOUNT_2));
            storage.closeAndWait();

            try(Connection connection = openDatabase(storage.getWalletFile()); Statement statement = connection.createStatement()) {
                for(String table : removedTables.subList(0, i)) {
                    statement.execute("drop table \"wallet_Account #1\".\"" + table + "\" cascade");
                }
            }

            AccountsSkippedListener listener = new AccountsSkippedListener();
            Storage loaded = new Storage(PersistenceType.DB, storage.getWalletFile());
            try {
                Wallet loadedWallet = loaded.loadUnencryptedWallet().getWallet();
                loaded.restorePublicKeysFromSeed(loadedWallet, null);
                Assertions.assertEquals(Set.of("Account #2"), getChildNames(loadedWallet));
                Assertions.assertEquals(List.of(List.of("Account #1")), listener.skipped);
                loaded.saveWallet(loadedWallet.addChildWallet(StandardAccount.ACCOUNT_1));
            } finally {
                loaded.closeAndWait();
                listener.close();
            }

            Storage reloaded = new Storage(PersistenceType.DB, storage.getWalletFile());
            try {
                Assertions.assertEquals(Set.of("Account #1", "Account #2"), getChildNames(reloaded.loadUnencryptedWallet().getWallet()));
            } finally {
                reloaded.closeAndWait();
            }
        }
    }

    @Test
    public void accountFromAnOlderVersionIsMigrated() throws Exception {
        Storage storage = createUnencryptedWallet("Savings");
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        account.getKeystores().getFirst().setKeyDerivation(new KeyDerivation("60bcd3a7", "m/84'/0'/4'"));
        account.getKeystores().getFirst().setExtendedPublicKey(ExtendedKey.fromDescriptor(TEST_XPUB));
        storage.saveWallet(account);
        storage.closeAndWait();

        //As the first version to write wallet databases left it, before the wallet table had several of the columns now read
        String schema = "wallet_" + account.getName();
        try(Connection connection = openDatabase(storage.getWalletFile()); Statement statement = connection.createStatement()) {
            statement.execute("alter schema \"" + schema + "\" rename to current_account");
            Flyway.configure().dataSource(getUrl(storage.getWalletFile()), "sa", "")
                    .locations("classpath:" + DbPersistence.MIGRATION_RESOURCES_DIR).schemas(schema).target("1").load().migrate();
            for(String table : List.of("policy", "wallet", "keystore")) {
                List<String> columns = new ArrayList<>();
                try(ResultSet resultSet = statement.executeQuery("select COLUMN_NAME from INFORMATION_SCHEMA.COLUMNS " +
                        "where TABLE_SCHEMA = '" + schema + "' and TABLE_NAME = '" + table + "'")) {
                    while(resultSet.next()) {
                        columns.add("\"" + resultSet.getString(1) + "\"");
                    }
                }
                String names = String.join(", ", columns);
                Assertions.assertEquals(1, statement.executeUpdate("insert into \"" + schema + "\".\"" + table + "\" (" + names + ") " +
                        "select " + names + " from current_account.\"" + table + "\""));
            }
            statement.execute("drop schema current_account cascade");
        }

        Storage loaded = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loadedAccount = loaded.loadUnencryptedWallet().getWallet().getChildWallet(account.getName());
            Assertions.assertNotNull(loadedAccount);
            loadedAccount.checkWallet();
            Assertions.assertEquals(account.getKeystores().getFirst().getExtendedPublicKey(), loadedAccount.getKeystores().getFirst().getExtendedPublicKey());
        } finally {
            loaded.closeAndWait();
        }

        try(Connection connection = openDatabase(storage.getWalletFile()); Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery("select count(*) from \"" + schema + "\".\"fiatRate\"")) {
            Assertions.assertTrue(resultSet.next());
        }
    }

    @Test
    public void completeAccountFailingToMigrateIsNotSkipped() throws Exception {
        Storage storage = createUnencryptedWallet("Savings");
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        storage.saveWallet(account);
        storage.closeAndWait();

        //A migration that ended after its statements ran and before it was recorded is run again, and fails
        try(Connection connection = openDatabase(storage.getWalletFile()); Statement statement = connection.createStatement()) {
            Assertions.assertEquals(1, statement.executeUpdate("delete from \"wallet_" + account.getName() + "\".\"flyway_schema_history\" where \"version\" = '11'"));
        }

        AccountsSkippedListener listener = new AccountsSkippedListener();
        try {
            assertRejected(storage.getWalletFile());
            Assertions.assertEquals(List.of(), listener.skipped);
        } finally {
            listener.close();
        }
    }

    @Test
    public void accountIsNotSavedWithSomeOfItsKeystores() throws Exception {
        Storage storage = createUnencryptedWallet("Savings");
        Wallet wallet = createWallet("Savings");
        wallet.setPolicyType(PolicyType.MULTI_HD);
        wallet.setScriptType(ScriptType.P2WSH);
        for(int i = 2; i <= 3; i++) {
            Keystore keystore = wallet.getKeystores().getFirst().copy();
            keystore.setLabel("Keystore " + i);
            wallet.getKeystores().add(keystore);
        }
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.MULTI_HD, ScriptType.P2WSH, wallet.getKeystores(), 2));
        storage.saveWallet(wallet);
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        account.getKeystores().forEach(keystore -> {
            keystore.setKeyDerivation(new KeyDerivation("60bcd3a7", "m/48'/0'/1'/2'"));
            keystore.setExtendedPublicKey(ExtendedKey.fromDescriptor(TEST_XPUB));
        });

        //The derivation path of the last keystore is too long for its column, so it fails to be written after the two that would make a valid wallet
        account.getKeystores().getLast().setKeyDerivation(new KeyDerivation("60bcd3a7", "m/48'/0'/1'/2'" + "/0".repeat(150)));
        Assertions.assertThrows(RuntimeException.class, () -> storage.saveWallet(account));
        storage.closeAndWait();

        AccountsSkippedListener listener = new AccountsSkippedListener();
        Storage loaded = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Assertions.assertEquals(List.of(), loaded.loadUnencryptedWallet().getWallet().getChildWallets());
            Assertions.assertEquals(List.of(List.of(account.getName())), listener.skipped);
        } finally {
            loaded.closeAndWait();
            listener.close();
        }

        try(Connection connection = openDatabase(storage.getWalletFile()); Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery("select count(*) from \"wallet_" + account.getName() + "\".\"keystore\"")) {
            Assertions.assertTrue(resultSet.next());
            Assertions.assertEquals(0, resultSet.getInt(1));
        }
    }

    public static class AccountsSkippedListener {
        private final List<List<String>> skipped = new CopyOnWriteArrayList<>();

        public AccountsSkippedListener() {
            EventManager.get().register(this);
        }

        @Subscribe
        public void walletAccountsSkipped(WalletAccountsSkippedEvent event) {
            skipped.add(event.getAccountNames());
        }

        public void close() {
            EventManager.get().unregister(this);
        }
    }

    @Test
    public void objectInChildSchemaRejected() throws Exception {
        for(String ddl : List.of("create constant \"wallet_%s\".k value 1", "create domain \"wallet_%s\".dm as int default 0",
                "create force trigger \"wallet_%s\".tg before insert on \"wallet_%s\".\"wallet\" for each row call \"com.sparrowwallet.Missing\"",
                "create table \"wallet_%s\".g(a int, b int generated always as (a + 1))", "create table PUBLIC.g(a int, b int generated always as (a + 1))",
                "create table PUBLIC.c(a int check (a > 0))")) {
            Storage storage = createUnencryptedWallet("Savings");
            Wallet wallet = createWallet("Savings");
            storage.saveWallet(wallet);
            Wallet child = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
            storage.saveWallet(child);
            storage.closeAndWait();

            String path = storage.getWalletFile().getAbsolutePath();
            String url = "jdbc:h2:" + path.substring(0, path.length() - ".mv.db".length()) + ";DATABASE_TO_UPPER=false;DB_CLOSE_ON_EXIT=FALSE";
            try(Connection connection = DriverManager.getConnection(url, "sa", ""); Statement statement = connection.createStatement()) {
                statement.execute(ddl.replace("%s", child.getName()));
            }

            assertRejected(storage.getWalletFile());
            Files.delete(storage.getWalletFile().toPath());
        }
    }

    private static final String TEST_XPUB = "xpub6BrhGFTWPd3DXo8s2BPxHHzCmBCyj8QvamcEUaq8EDwnwXpvvcU9LzpJqENHcqHkqwTn2vPhynGVoEqj3PAB3NxnYZrvCsSfoCniJKaggdy";

    private Wallet createWallet(String walletName) {
        Wallet wallet = new Wallet(walletName);
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);

        Keystore keystore = new Keystore("Keystore 1");
        keystore.setSource(KeystoreSource.SW_WATCH);
        keystore.setWalletModel(WalletModel.SPARROW);
        keystore.setKeyDerivation(new KeyDerivation("60bcd3a7", "m/84'/0'/3'"));
        keystore.setExtendedPublicKey(ExtendedKey.fromDescriptor(TEST_XPUB));
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), null));

        return wallet;
    }

    private Storage createUnencryptedWallet(String walletName) throws Exception {
        Storage storage = new Storage(PersistenceType.DB, tempDir.resolve(walletName + "." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        storage.saveWallet(createWallet(walletName));

        return storage;
    }

    private void setPassword(Storage storage, CharSequence password) throws Exception {
        ECKey encryptionPubKey = password == null ? Storage.NO_PASSWORD_KEY : ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey(password));
        storage.setEncryptionPubKey(encryptionPubKey);
        storage.saveWallet(createWallet(storage.getWalletName(null)));
    }

    private Sha256Hash getFileHash(File file) throws Exception {
        return Sha256Hash.of(Files.readAllBytes(file.toPath()));
    }

    private boolean isWalletValid(File walletFile, CharSequence password) throws Exception {
        Storage storage = new Storage(PersistenceType.DB, walletFile);
        try {
            return (password == null ? storage.loadUnencryptedWallet() : storage.loadEncryptedWallet(password)).getWallet().isValid();
        } finally {
            storage.closeAndWait();
        }
    }

    @Test
    public void passwordChangeLeavesSiblingWalletUntouched() throws Exception {
        Storage siblingStorage = createUnencryptedWallet("Savings.old");
        siblingStorage.closeAndWait();
        File siblingFile = siblingStorage.getWalletFile();
        Sha256Hash siblingHash = getFileHash(siblingFile);

        Storage storage = createUnencryptedWallet("Savings");
        setPassword(storage, "pass");
        storage.closeAndWait();

        Assertions.assertEquals(siblingHash, getFileHash(siblingFile), "sibling wallet file was rewritten by the password change");
        Assertions.assertTrue(isWalletValid(siblingFile, null));
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), "pass"));

        //The conversion must not leave the wallet copy or H2's temp.db behind in the wallets directory
        String[] tempFiles = tempDir.toFile().list((dir, name) -> name.equals("temp.db") || name.startsWith("sparrowenc"));
        Assertions.assertEquals(0, tempFiles == null ? -1 : tempFiles.length, "temporary files were left in the wallets directory");
    }

    @Test
    public void passwordChangeAppliesToWalletNameContainingDot() throws Exception {
        Storage siblingStorage = createUnencryptedWallet("Savings");
        siblingStorage.closeAndWait();
        Sha256Hash siblingHash = getFileHash(siblingStorage.getWalletFile());

        Storage storage = createUnencryptedWallet("Savings.old");
        setPassword(storage, "pass");
        storage.closeAndWait();

        Assertions.assertEquals(siblingHash, getFileHash(siblingStorage.getWalletFile()));
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), "pass"));
    }

    @Test
    public void walletNameContainingExtensionUsesItsOwnFile() throws Exception {
        Storage otherStorage = createUnencryptedWallet("backup2");
        otherStorage.closeAndWait();
        File otherFile = otherStorage.getWalletFile();
        Sha256Hash otherHash = getFileHash(otherFile);

        //The file for this wallet is backup.mv.db2.mv.db - removing every occurrence of the extension from the path yields the database name backup2
        Storage storage = createUnencryptedWallet("backup.mv.db2");
        storage.closeAndWait();

        Assertions.assertTrue(storage.getWalletFile().exists(), "wallet was written to a file other than the one tracked");
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), null));
        Assertions.assertEquals(otherHash, getFileHash(otherFile), "another wallet file was written by a wallet name containing the extension");
    }

    @Test
    public void newWalletFileWithoutExtensionSaves() throws Exception {
        Storage storage = new Storage(tempDir.resolve("newwallet").toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        storage.saveWallet(createWallet("newwallet"));
        storage.closeAndWait();

        File walletFile = tempDir.resolve("newwallet." + PersistenceType.DB.getExtension()).toFile();
        Assertions.assertTrue(walletFile.exists());
        Assertions.assertTrue(isWalletValid(walletFile, null));
    }

    @Test
    public void walletFileWithEmptyNameRejected() throws Exception {
        File dir = tempDir.resolve("wallet").toFile();
        Assertions.assertTrue(dir.mkdir());
        File emptyNameFile = new File(dir, "." + PersistenceType.DB.getExtension());
        File cleanFile = buildWalletFile();
        Files.move(cleanFile.toPath(), emptyNameFile.toPath());

        File marker = tempDir.resolve("output.csv").toFile();
        String target = "jdbc:h2:" + tempDir.resolve("external") + ";INIT=CREATE TABLE IF NOT EXISTS PUB(ID INT)\\;CALL CSVWRITE('" + marker.getAbsolutePath().replace('\\', '/') + "','SELECT 1')";
        buildWalletFile("create force linked table wallet_master.remote('','" + target.replace("'", "''") + "','sa','','PUB')");
        marker.delete();

        assertRejected(emptyNameFile);
        Assertions.assertFalse(marker.exists());
    }

    /**
     * An update is queued with the key the storage held at the time, and can still be waiting when the wallet is saved with a password added. Run
     * after that save, it must leave the file as the save left it.
     */
    @Test
    public void updateQueuedBeforeAPasswordWasAddedLeavesTheFileEncrypted() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Savings." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);

        setPassword(storage, "pass");
        persistence.updateWallet(storage, wallet);      //as it was queued, with no key
        storage.closeAndWait();

        Assertions.assertTrue(Storage.isEncrypted(storage.getWalletFile()));
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), "pass"));
    }

    /**
     * The same in the other direction: an update queued while the wallet had a password does not put it back once it has been removed.
     */
    @Test
    public void updateQueuedBeforeAPasswordWasRemovedLeavesTheFileUnencrypted() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Savings." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);
        setPassword(storage, "pass");
        ECKey queuedKey = storage.getEncryptionPubKey();

        setPassword(storage, null);
        persistence.updateWallet(storage, wallet, queuedKey);
        storage.closeAndWait();

        Assertions.assertFalse(Storage.isEncrypted(storage.getWalletFile()));
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), null));
    }

    /**
     * The path that must keep working: a password added without a full save reaches the file through the update queued with the new key.
     */
    @Test
    public void updateQueuedWithANewPasswordEncryptsTheFile() throws Exception {
        Storage storage = createUnencryptedWallet("Savings");
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);

        storage.setEncryptionPubKey(ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass")));
        storage.updateWallet(wallet);
        storage.closeAndWait();

        Assertions.assertTrue(Storage.isEncrypted(storage.getWalletFile()));
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), "pass"));
    }

    /**
     * Backups requested deleted with a password change go once the update queued with the new key has written the file.
     */
    @Test
    public void updateQueuedWithANewPasswordDeletesBackupsOnceWritten() throws Exception {
        AtomicInteger backupDeletions = new AtomicInteger();
        Storage storage = createBackupCountingStorage("Savings", backupDeletions);
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);

        storage.setEncryptionPubKey(ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass")), true);
        Assertions.assertEquals(0, backupDeletions.get());
        storage.updateWallet(wallet);
        storage.updateWallet(wallet);
        storage.closeAndWait();

        Assertions.assertEquals(1, backupDeletions.get());
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), "pass"));
    }

    /**
     * A write that started before the password was last changed has not written the file with the new key, so it leaves the backups requested deleted.
     */
    @Test
    public void backupsAreDeletedOnlyForTheKeyTheyWereRequestedWith() throws Exception {
        AtomicInteger backupDeletions = new AtomicInteger();
        Storage storage = createBackupCountingStorage("Savings", backupDeletions);
        ECKey previousKey = ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("previous"));
        ECKey requestedKey = ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass"));

        storage.setEncryptionPubKey(requestedKey, true);
        storage.encryptionKeySaved(previousKey);
        storage.encryptionKeySaved(Storage.NO_PASSWORD_KEY);
        Assertions.assertEquals(0, backupDeletions.get());

        storage.encryptionKeySaved(ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass")));
        storage.encryptionKeySaved(requestedKey);
        Assertions.assertEquals(1, backupDeletions.get());
    }

    /**
     * A save confirming the password while a change to it is still to reach the file keeps the deletion requested with the change, and a change to
     * another password without deleting backups withdraws it.
     */
    @Test
    public void backupDeletionSurvivesASaveKeepingThePassword() throws Exception {
        AtomicInteger backupDeletions = new AtomicInteger();
        Storage storage = createBackupCountingStorage("Savings", backupDeletions);
        ECKey requestedKey = ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass"));

        storage.setEncryptionPubKey(requestedKey, true);
        storage.setEncryptionPubKey(ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass")), false);
        storage.encryptionKeySaved(requestedKey);
        Assertions.assertEquals(1, backupDeletions.get());

        ECKey otherKey = ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("other"));
        storage.setEncryptionPubKey(requestedKey, true);
        storage.setEncryptionPubKey(otherKey, false);
        storage.encryptionKeySaved(requestedKey);
        storage.encryptionKeySaved(otherKey);
        Assertions.assertEquals(1, backupDeletions.get());
    }

    /**
     * A password change that fails on the update thread is reported once, however many updates go on to try it, and leaves the file and its backups as
     * they were.
     */
    @Test
    public void updateFailingToChangeThePasswordIsReportedAndKeepsBackups() throws Throwable {
        AtomicInteger backupDeletions = new AtomicInteger();
        Storage storage = createBackupCountingStorage("Savings", backupDeletions);
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);

        List<WalletPasswordChangeFailedEvent> events = failPasswordChange(() -> {
            storage.setEncryptionPubKey(ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass")), true);
            storage.updateWallet(wallet);
            storage.updateWallet(wallet);
            storage.closeAndWait();
        });

        Assertions.assertEquals(1, events.size());
        Assertions.assertSame(wallet, events.getFirst().getWallet());
        Assertions.assertEquals(0, backupDeletions.get());
        Assertions.assertFalse(Storage.isEncrypted(storage.getWalletFile()));
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), null));
    }

    /**
     * A full save that fails to change the password throws to its caller, which reports it and puts back the key, so the updates that follow do not.
     */
    @Test
    public void fullSaveFailingToChangeThePasswordIsNotReportedAgain() throws Throwable {
        AtomicInteger backupDeletions = new AtomicInteger();
        Storage storage = createBackupCountingStorage("Savings", backupDeletions);
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);

        List<WalletPasswordChangeFailedEvent> events = failPasswordChange(() -> {
            storage.setEncryptionPubKey(ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass")), true);
            Assertions.assertThrows(StorageException.class, () -> storage.saveWallet(wallet));
            storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
            storage.updateWallet(wallet);
            storage.closeAndWait();
        });

        Assertions.assertEquals(0, events.size());
        Assertions.assertEquals(0, backupDeletions.get());
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), null));
    }

    /**
     * The same for a full save removing the password.
     */
    @Test
    public void fullSaveFailingToRemoveThePasswordIsNotReportedAgain() throws Throwable {
        AtomicInteger backupDeletions = new AtomicInteger();
        Storage storage = createBackupCountingStorage("Savings", backupDeletions);
        Wallet wallet = createWallet("Savings");
        ECKey existingKey = ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass"));
        storage.setEncryptionPubKey(existingKey);
        storage.saveWallet(wallet);

        List<WalletPasswordChangeFailedEvent> events = failPasswordChange(() -> {
            storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY, true);
            Assertions.assertThrows(StorageException.class, () -> storage.saveWallet(wallet));
            storage.setEncryptionPubKey(existingKey);
            storage.updateWallet(wallet);
            storage.closeAndWait();
        });

        Assertions.assertEquals(0, events.size());
        Assertions.assertEquals(0, backupDeletions.get());
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), "pass"));
    }

    /**
     * Removing a password writes the wallet before the file, so a removal failing on the update thread is reported as one, and the data still saved.
     */
    @Test
    public void updateFailingToRemoveThePasswordIsReportedAsARemoval() throws Throwable {
        AtomicInteger backupDeletions = new AtomicInteger();
        Storage storage = createBackupCountingStorage("Savings", backupDeletions);
        Wallet wallet = createWallet("Savings");
        storage.setEncryptionPubKey(ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass")));
        storage.saveWallet(wallet);

        List<WalletPasswordChangeFailedEvent> events = failPasswordChange(() -> {
            storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY, true);
            EventManager.get().post(new WalletBlockHeightChangedEvent(wallet, 850000));
            storage.updateWallet(wallet);
            storage.closeAndWait();
        });

        Assertions.assertEquals(1, events.size());
        Assertions.assertTrue(events.getFirst().isPasswordRemoved());
        Assertions.assertEquals(0, backupDeletions.get());

        Storage savedStorage = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Assertions.assertEquals(850000, savedStorage.loadEncryptedWallet("pass").getWallet().getStoredBlockHeight());
        } finally {
            savedStorage.closeAndWait();
        }
    }

    /**
     * A full save that succeeds with another password clears a failure recorded by an earlier one, so the same password failing again is reported.
     */
    @Test
    public void passwordFailingAgainAfterASuccessfulSaveIsReported() throws Throwable {
        Storage storage = createBackupCountingStorage("Savings", new AtomicInteger());
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);
        ECKey failingKey = ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass"));

        List<WalletPasswordChangeFailedEvent> events = failPasswordChange(() -> {
            storage.setEncryptionPubKey(failingKey);
            Assertions.assertThrows(StorageException.class, () -> storage.saveWallet(wallet));
        });
        Assertions.assertEquals(0, events.size());

        storage.setEncryptionPubKey(ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("other")));
        storage.saveWallet(wallet);

        events = failPasswordChange(() -> {
            storage.setEncryptionPubKey(failingKey);
            storage.updateWallet(wallet);
            storage.closeAndWait();
        });

        Assertions.assertEquals(1, events.size());
        Assertions.assertFalse(events.getFirst().isPasswordRemoved());
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), "other"));
    }

    /**
     * The settings put back the key of the file on a failed full save, so the same password failing again is another failure, and is reported.
     */
    @Test
    public void passwordFailingAgainAfterAFailedSaveIsReported() throws Throwable {
        Storage storage = createBackupCountingStorage("Savings", new AtomicInteger());
        Wallet wallet = createWallet("Savings");
        storage.saveWallet(wallet);
        ECKey existingKey = storage.getEncryptionPubKey();
        ECKey failingKey = ECKey.fromPublicOnly(storage.getKeyDeriver().deriveECKey("pass"));

        List<WalletPasswordChangeFailedEvent> events = failPasswordChange(() -> {
            storage.setEncryptionPubKey(failingKey);
            Assertions.assertThrows(StorageException.class, () -> storage.saveWallet(wallet));
            storage.setEncryptionPubKey(existingKey);

            storage.setEncryptionPubKey(failingKey);
            storage.updateWallet(wallet);
            storage.closeAndWait();
        });

        Assertions.assertEquals(1, events.size());
        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), null));
    }

    /**
     * A new wallet that fails to be written leaves no file, so that saving it again, with the same password or another, writes a file that opens.
     */
    @Test
    public void newWalletIsSavedAgainAfterFailingToBeWritten() throws Exception {
        String[] passwords = {"pass", "other", null};
        for(String failedPassword : passwords) {
            for(String password : passwords) {
                String name = "New " + failedPassword + " " + password;
                Storage storage = new Storage(PersistenceType.DB, tempDir.resolve(name).toFile());
                Wallet wallet = createWallet(name);
                Wallet failingWallet = new Wallet(name) {
                    @Override
                    public Integer getStoredBlockHeight() {
                        throw new IllegalStateException("Test failure");
                    }
                };
                failingWallet.setPolicyType(wallet.getPolicyType());
                failingWallet.setScriptType(wallet.getScriptType());
                failingWallet.setDefaultPolicy(wallet.getDefaultPolicy());

                storage.setEncryptionPubKey(getEncryptionPubKey(storage, failedPassword));
                IllegalStateException e = Assertions.assertThrows(IllegalStateException.class, () -> storage.saveWallet(failingWallet));
                Assertions.assertEquals("Test failure", e.getMessage());
                try(Stream<Path> files = Files.list(tempDir)) {
                    Assertions.assertTrue(files.noneMatch(file -> file.getFileName().toString().startsWith(name)));
                }

                storage.setEncryptionPubKey(getEncryptionPubKey(storage, password));
                storage.saveWallet(wallet);
                storage.closeAndWait();
                Assertions.assertTrue(isWalletValid(storage.getWalletFile(), password), name);
            }
        }
    }

    private static ECKey getEncryptionPubKey(Storage storage, String password) throws Exception {
        return password == null ? Storage.NO_PASSWORD_KEY : ECKey.fromPublicOnly(storage.getEncryptionKey(password));
    }

    private static Key getEncryptionKey(Storage storage, String password) throws Exception {
        return password == null ? null : new Key(storage.getEncryptionKey(password).getPrivKeyBytes(), storage.getKeyDeriver().getSalt(), EncryptionType.Deriver.ARGON2);
    }

    private Storage createWalletWithAccounts(Persistence persistence, Wallet masterWallet, String password) throws Exception {
        masterWallet.setPolicyType(PolicyType.SINGLE_HD);
        masterWallet.setScriptType(ScriptType.P2WPKH);
        DeterministicSeed seed = new DeterministicSeed(Utils.hexToBytes(String.format("%032x", 3)), "", 0);
        masterWallet.getKeystores().add(Keystore.fromSeed(seed, PolicyType.SINGLE_HD, ScriptType.P2WPKH.getDefaultDerivation()));
        masterWallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, masterWallet.getKeystores(), null));
        masterWallet.addChildWallet(StandardAccount.ACCOUNT_1);
        masterWallet.addChildWallet(StandardAccount.ACCOUNT_2);

        Storage storage = new Storage(persistence, tempDir.resolve(masterWallet.getName() + "." + PersistenceType.DB.getExtension()).toFile());
        storage.setEncryptionPubKey(getEncryptionPubKey(storage, password));
        Key key = getEncryptionKey(storage, password);
        for(Wallet wallet : masterWallet.getAllWallets()) {
            if(key != null) {
                wallet.encrypt(key);
            }
            storage.saveWallet(wallet);
        }

        return storage;
    }

    /**
     * Changes the encryption of the wallets as the settings do for a password change without a full save, leaving the updates to be queued.
     */
    private static void changeEncryption(Storage storage, List<Wallet> wallets, String existingPassword, String newPassword) throws Exception {
        Key existingKey = getEncryptionKey(storage, existingPassword);
        Key newKey = getEncryptionKey(storage, newPassword);
        for(Wallet wallet : wallets) {
            if(existingKey != null) {
                wallet.decrypt(existingKey);
            }
            if(newKey != null) {
                wallet.encrypt(newKey);
            }
            EventManager.get().post(new KeystoreEncryptionChangedEvent(wallet, wallet, storage.getWalletId(wallet), wallet.getKeystores()));
        }
    }

    /**
     * Opens the wallet file again and checks that the seed of every account is encrypted with the password of the file and no other.
     */
    private static void assertSeedsOpen(File walletFile, String password, int wallets, String message) throws Exception {
        Storage storage = new Storage(PersistenceType.DB, walletFile);
        try {
            Wallet masterWallet = (password == null ? storage.loadUnencryptedWallet() : storage.loadEncryptedWallet(password)).getWallet();
            Key key = getEncryptionKey(storage, password);
            Assertions.assertEquals(wallets, masterWallet.getAllWallets().size());
            List<String> words = new DeterministicSeed(Utils.hexToBytes(String.format("%032x", 3)), "", 0).getMnemonicCode();
            for(Wallet wallet : masterWallet.getAllWallets()) {
                DeterministicSeed seed = wallet.getKeystores().getFirst().getSeed();
                Assertions.assertEquals(password != null, seed.isEncrypted(), message + ", " + wallet.getFullName());
                DeterministicSeed decrypted = Assertions.assertDoesNotThrow(() -> key == null ? seed : seed.decrypt(key), message + ", " + wallet.getFullName());
                Assertions.assertEquals(words, decrypted.getMnemonicCode(), message + ", " + wallet.getFullName());
            }
        } finally {
            storage.closeAndWait();
        }
    }

    /**
     * Runs the password change with the wallet folder unable to take new entries until the first failure is reported, which is done on the update thread.
     */
    private void failPasswordChangeOnce(Executable passwordChange) throws Throwable {
        CountDownLatch failed = new CountDownLatch(1);
        Object subscriber = new Object() {
            @Subscribe
            public void walletPasswordChangeFailed(WalletPasswordChangeFailedEvent event) throws IOException {
                Files.setPosixFilePermissions(tempDir, PosixFilePermissions.fromString("rwx------"));
                failed.countDown();
            }
        };

        EventManager.get().register(subscriber);
        try {
            failPasswordChange(() -> {
                passwordChange.execute();
                Assertions.assertTrue(failed.await(20, TimeUnit.SECONDS), "the password change did not fail");
            });
        } finally {
            EventManager.get().unregister(subscriber);
        }
    }

    private static final String[][] PASSWORD_CHANGES = {{"pass", "other"}, {null, "pass"}, {"pass", null}};

    /**
     * Each account is updated on its own, so where the first update fails to change the password and the next does not, the next must write the seeds
     * of both with it.
     */
    @Test
    public void passwordChangeFailingOnceReachesEveryAccount() throws Throwable {
        for(String[] change : PASSWORD_CHANGES) {
            String name = change[0] + " to " + change[1];
            Wallet masterWallet = new Wallet(name);
            Storage storage = createWalletWithAccounts(PersistenceType.DB.getInstance(), masterWallet, change[0]);

            failPasswordChangeOnce(() -> {
                storage.setEncryptionPubKey(getEncryptionPubKey(storage, change[1]));
                for(Wallet wallet : masterWallet.getAllWallets()) {
                    changeEncryption(storage, List.of(wallet), change[0], change[1]);
                    storage.updateWallet(wallet);
                }
            });

            storage.closeAndWait();
            assertSeedsOpen(storage.getWalletFile(), change[1], 3, name);
        }
    }

    /**
     * After a password change fails to be written, the next write of any one account changes the password of the file, and so must write the seeds of them all.
     */
    @Test
    public void writeFollowingAFailedPasswordChangeReachesEveryAccount() throws Throwable {
        for(String[] change : PASSWORD_CHANGES) {
            for(boolean fullSave : new boolean[] {false, true}) {
                for(int i = 0; i < 3; i++) {
                    String name = change[0] + " to " + change[1] + (fullSave ? " saving " : " updating ") + i;
                    Wallet masterWallet = new Wallet(name);
                    Storage storage = createWalletWithAccounts(PersistenceType.DB.getInstance(), masterWallet, change[0]);

                    failPasswordChangeOnce(() -> {
                        storage.setEncryptionPubKey(getEncryptionPubKey(storage, change[1]));
                        changeEncryption(storage, masterWallet.getAllWallets(), change[0], change[1]);
                        storage.updateWallet(masterWallet);
                    });

                    Wallet wallet = masterWallet.getAllWallets().get(i);
                    if(fullSave) {
                        storage.saveWallet(wallet);
                    } else {
                        storage.updateWallet(wallet);
                    }

                    storage.closeAndWait();
                    assertSeedsOpen(storage.getWalletFile(), change[1], 3, name);
                }
            }
        }
    }

    /**
     * The open master wallet is decrypted while accounts are added to it and saved. Where this follows a password change that failed to be written, its seed
     * must still be written as it was encrypted by that change.
     */
    @Test
    public void accountAddedAfterAFailedPasswordChangeLeavesSeedsEncrypted() throws Throwable {
        for(String[] change : PASSWORD_CHANGES) {
            String name = change[0] + " to " + change[1];
            Wallet masterWallet = new Wallet(name);
            Storage storage = createWalletWithAccounts(PersistenceType.DB.getInstance(), masterWallet, change[0]);

            failPasswordChangeOnce(() -> {
                storage.setEncryptionPubKey(getEncryptionPubKey(storage, change[1]));
                changeEncryption(storage, masterWallet.getAllWallets(), change[0], change[1]);
                storage.updateWallet(masterWallet);
            });

            Key key = getEncryptionKey(storage, change[1]);
            if(key != null) {
                masterWallet.decrypt(key);
            }
            Wallet account = masterWallet.addChildWallet(StandardAccount.ACCOUNT_3);
            if(key != null) {
                account.encrypt(key);
            }
            storage.saveWallet(account);

            storage.closeAndWait();     //runs what the save queued, before the master wallet is encrypted again
            assertSeedsOpen(storage.getWalletFile(), change[1], 4, name);
        }
    }

    /**
     * Where the password is changed back after a change that failed to be written, the seeds are left as they were encrypted last.
     */
    @Test
    public void passwordChangedBackAfterAFailedChangeReachesEveryAccount() throws Throwable {
        for(String[] change : PASSWORD_CHANGES) {
            String name = change[0] + " to " + change[1] + " and back";
            Wallet masterWallet = new Wallet(name);
            Storage storage = createWalletWithAccounts(PersistenceType.DB.getInstance(), masterWallet, change[0]);

            failPasswordChangeOnce(() -> {
                storage.setEncryptionPubKey(getEncryptionPubKey(storage, change[1]));
                changeEncryption(storage, masterWallet.getAllWallets(), change[0], change[1]);
                storage.updateWallet(masterWallet);
            });

            storage.setEncryptionPubKey(getEncryptionPubKey(storage, change[0]));
            for(Wallet wallet : masterWallet.getAllWallets()) {
                changeEncryption(storage, List.of(wallet), change[1], change[0]);
                storage.updateWallet(wallet);
            }

            storage.closeAndWait();
            assertSeedsOpen(storage.getWalletFile(), change[0], 3, name);
        }
    }

    /**
     * An account replaced by a full save with another password is written by that save, and what was still to be written of the one it replaced is not.
     */
    @Test
    public void accountReplacedAfterAFailedPasswordChangeKeepsItsOwnEncryption() throws Throwable {
        Wallet masterWallet = new Wallet("Savings");
        Storage storage = createWalletWithAccounts(PersistenceType.DB.getInstance(), masterWallet, "pass");

        failPasswordChangeOnce(() -> {
            storage.setEncryptionPubKey(getEncryptionPubKey(storage, "other"));
            changeEncryption(storage, masterWallet.getAllWallets(), "pass", "other");
            storage.updateWallet(masterWallet);
        });

        Wallet account = masterWallet.getChildWallets().getFirst().copy();
        account.setMasterWallet(masterWallet);
        account.decrypt(getEncryptionKey(storage, "other"));
        account.encrypt(getEncryptionKey(storage, "third"));
        masterWallet.getChildWallets().set(0, account);
        storage.setEncryptionPubKey(getEncryptionPubKey(storage, "third"));
        storage.saveWallet(account);
        for(Wallet wallet : List.of(masterWallet, masterWallet.getChildWallets().getLast())) {
            changeEncryption(storage, List.of(wallet), "other", "third");
            storage.updateWallet(wallet);
        }

        storage.closeAndWait();
        assertSeedsOpen(storage.getWalletFile(), "third", 3, "replaced account");
    }

    /**
     * An update queued with a key that is no longer that of the storage leaves the password of the file as it is, so the seeds encrypted for another are not
     * written to it.
     */
    @Test
    public void updateQueuedWithAnotherKeyDoesNotWriteSeeds() throws Throwable {
        Persistence persistence = PersistenceType.DB.getInstance();
        Wallet masterWallet = new Wallet("Savings");
        Storage storage = createWalletWithAccounts(persistence, masterWallet, "pass");

        failPasswordChangeOnce(() -> {
            storage.setEncryptionPubKey(getEncryptionPubKey(storage, "other"));
            changeEncryption(storage, masterWallet.getAllWallets(), "pass", "other");
            storage.updateWallet(masterWallet);
        });

        storage.setEncryptionPubKey(getEncryptionPubKey(storage, "third"));
        EventManager.get().post(new WalletBlockHeightChangedEvent(masterWallet, 850000));
        persistence.updateWallet(storage, masterWallet, getEncryptionPubKey(storage, "other"));
        storage.closeAndWait();

        assertSeedsOpen(storage.getWalletFile(), "pass", 3, "queued with another key");
        Storage savedStorage = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Assertions.assertEquals(850000, savedStorage.loadEncryptedWallet("pass").getWallet().getStoredBlockHeight());
        } finally {
            savedStorage.closeAndWait();
        }
    }

    /**
     * Runs the password change with the wallet folder unable to take new entries, which the new file is written as. Updates queued by the change
     * run when the storage is closed, which must be done within it.
     */
    private List<WalletPasswordChangeFailedEvent> failPasswordChange(Executable passwordChange) throws Throwable {
        List<WalletPasswordChangeFailedEvent> events = new CopyOnWriteArrayList<>();
        Object subscriber = new Object() {
            @Subscribe
            public void walletPasswordChangeFailed(WalletPasswordChangeFailedEvent event) {
                events.add(event);
            }
        };

        Set<PosixFilePermission> permissions;
        try {
            permissions = Files.getPosixFilePermissions(tempDir);
        } catch(UnsupportedOperationException e) {
            throw Assumptions.<RuntimeException>abort("POSIX permissions are not supported: " + e.getMessage());
        }

        EventManager.get().register(subscriber);
        Files.setPosixFilePermissions(tempDir, PosixFilePermissions.fromString("r-x------"));
        try {
            Assumptions.assumeFalse(Files.isWritable(tempDir), "folder permissions are not enforced for this user");
            passwordChange.execute();
        } finally {
            Files.setPosixFilePermissions(tempDir, permissions);
            EventManager.get().unregister(subscriber);
        }

        return events;
    }

    private Storage createBackupCountingStorage(String walletName, AtomicInteger backupDeletions) {
        Storage storage = new Storage(PersistenceType.DB, tempDir.resolve(walletName + "." + PersistenceType.DB.getExtension()).toFile()) {
            @Override
            public void deleteBackups() {
                backupDeletions.incrementAndGet();
            }
        };
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);

        return storage;
    }

    @Test
    public void passwordChangeKeepsSymlinkedWalletInPlace() throws Exception {
        Storage targetStorage = createUnencryptedWallet("Volume");
        targetStorage.closeAndWait();
        Path walletsDir = Files.createDirectory(tempDir.resolve("wallets"));
        Path link;
        try {
            link = Files.createSymbolicLink(walletsDir.resolve("Savings." + PersistenceType.DB.getExtension()), targetStorage.getWalletFile().toPath());
        } catch(UnsupportedOperationException | IOException e) {
            //Windows only allows symbolic links to be created in Developer Mode or when elevated
            throw Assumptions.<RuntimeException>abort("Symbolic links cannot be created: " + e.getMessage());
        }

        Storage storage = new Storage(PersistenceType.DB, link.toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.loadUnencryptedWallet();
        setPassword(storage, "pass");
        storage.closeAndWait();

        Assertions.assertTrue(Files.isSymbolicLink(link), "the symlink was replaced by the wallet file");
        Assertions.assertTrue(isWalletValid(targetStorage.getWalletFile(), "pass"));
        String[] walletsDirFiles = walletsDir.toFile().list();
        Assertions.assertEquals(1, walletsDirFiles == null ? -1 : walletsDirFiles.length, "files were left in the wallets directory");
        String[] tempFiles = tempDir.toFile().list((dir, name) -> name.equals("temp.db") || name.startsWith("sparrowenc"));
        Assertions.assertEquals(0, tempFiles == null ? -1 : tempFiles.length, "temporary files were left alongside the wallet file");
    }

    @Test
    public void longAddressLabelDoesNotBlockLaterUpdates() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Labels." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Labels");
        storage.saveWallet(wallet);

        WalletNode firstNode = new WalletNode(wallet, KeyPurpose.RECEIVE, 0);
        firstNode.setLabel("a".repeat(300));
        wallet.getNode(KeyPurpose.RECEIVE).getChildren().add(firstNode);
        ((DbPersistence)persistence).walletEntryLabelsChanged(new WalletEntryLabelsChangedEvent(wallet, new NodeEntry(wallet, firstNode, false)));
        persistence.updateWallet(storage, wallet);

        WalletNode secondNode = new WalletNode(wallet, KeyPurpose.RECEIVE, 1);
        secondNode.setLabel("Second");
        wallet.getNode(KeyPurpose.RECEIVE).getChildren().add(secondNode);
        ((DbPersistence)persistence).walletEntryLabelsChanged(new WalletEntryLabelsChangedEvent(wallet, new NodeEntry(wallet, secondNode, false)));
        persistence.updateWallet(storage, wallet);
        storage.closeAndWait();

        Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Map<Integer, String> labels = loaded.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(node -> node.getLabel() != null)
                    .collect(Collectors.toMap(WalletNode::getIndex, WalletNode::getLabel));
            Assertions.assertEquals("a".repeat(255), labels.get(0));
            Assertions.assertEquals("Second", labels.get(1));
        } finally {
            reopened.closeAndWait();
        }
    }

    @Test
    public void removedTransactionOutputsAreDeletedOnUpdate() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("History." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("History");
        storage.saveWallet(wallet);

        WalletNode node = new WalletNode(wallet, KeyPurpose.RECEIVE, 0);
        wallet.getNode(KeyPurpose.RECEIVE).getChildren().add(node);

        BlockTransactionHashIndex unspent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {1}), 100, null, null, 0, 1000);
        BlockTransactionHashIndex removedSpent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {2}), 101, null, null, 1, 2000,
                new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {3}), 102, null, null, 0, 2000));
        BlockTransactionHashIndex retainedSpent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {4}), 103, null, null, 0, 3000,
                new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {5}), 104, null, null, 2, 3000));

        node.setTransactionOutputs(new TreeSet<>(List.of(unspent, removedSpent, retainedSpent)));
        ((DbPersistence)persistence).walletHistoryChanged(new WalletHistoryChangedEvent(wallet, storage, List.of(node), List.of()));
        persistence.updateWallet(storage, wallet);
        storage.closeAndWait();

        //Drop an unspent output and a spent output along with the row recording its spend, as a reorg or replacement would
        Persistence reopenedPersistence = PersistenceType.DB.getInstance();
        Storage reopened = new Storage(reopenedPersistence, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            WalletNode loadedNode = loaded.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(child -> child.getIndex() == 0).findFirst().orElseThrow();
            Assertions.assertEquals(Set.of(unspent, removedSpent, retainedSpent), loadedNode.getTransactionOutputs());

            loadedNode.setTransactionOutputs(loadedNode.getTransactionOutputs().stream().filter(retainedSpent::equals).collect(Collectors.toCollection(TreeSet::new)));
            ((DbPersistence)reopenedPersistence).walletHistoryChanged(new WalletHistoryChangedEvent(loaded, reopened, List.of(loadedNode), List.of()));
            reopenedPersistence.updateWallet(reopened, loaded);
        } finally {
            reopened.closeAndWait();
        }

        Storage verified = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = verified.loadUnencryptedWallet().getWallet();
            WalletNode loadedNode = loaded.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(child -> child.getIndex() == 0).findFirst().orElseThrow();
            Assertions.assertEquals(Set.of(retainedSpent), loadedNode.getTransactionOutputs());
        } finally {
            verified.closeAndWait();
        }
    }

    @Test
    public void replacedTransactionOutputsAreDeletedOnUpdate() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Replaced." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Replaced");
        storage.saveWallet(wallet);

        WalletNode node = new WalletNode(wallet, KeyPurpose.RECEIVE, 0);
        wallet.getNode(KeyPurpose.RECEIVE).getChildren().add(node);

        BlockTransactionHashIndex unspent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {1}), 100, null, null, 0, 1000);
        BlockTransactionHashIndex spent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {2}), 101, null, null, 1, 2000,
                new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {3}), 102, null, null, 0, 2000));
        node.setTransactionOutputs(new TreeSet<>(List.of(unspent, spent)));
        ((DbPersistence)persistence).walletHistoryChanged(new WalletHistoryChangedEvent(wallet, storage, List.of(node), List.of()));
        persistence.updateWallet(storage, wallet);

        //Newly fetched outputs have no ids, so none of the stored rows are retained
        BlockTransactionHashIndex fetchedSpent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {2}), 101, null, null, 1, 2000,
                new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {3}), 102, null, null, 0, 2000));
        BlockTransactionHashIndex fetchedUnspent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {6}), 105, null, null, 0, 4000);
        node.setTransactionOutputs(new TreeSet<>(List.of(fetchedSpent, fetchedUnspent)));
        ((DbPersistence)persistence).walletHistoryChanged(new WalletHistoryChangedEvent(wallet, storage, List.of(node), List.of()));
        persistence.updateWallet(storage, wallet);
        storage.closeAndWait();

        Storage verified = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = verified.loadUnencryptedWallet().getWallet();
            WalletNode loadedNode = loaded.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(child -> child.getIndex() == 0).findFirst().orElseThrow();
            Assertions.assertEquals(Set.of(fetchedSpent, fetchedUnspent), loadedNode.getTransactionOutputs());
            Assertions.assertTrue(loadedNode.getTransactionOutputs().stream().filter(fetchedSpent::equals).findFirst().orElseThrow().isSpent());
        } finally {
            verified.closeAndWait();
        }
    }

    @Test
    public void outputMatchingAnInputSavedWithItLoadsUnspent() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Matching." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Matching");
        storage.saveWallet(wallet);

        WalletNode node = new WalletNode(wallet, KeyPurpose.RECEIVE, 0);
        wallet.getNode(KeyPurpose.RECEIVE).getChildren().add(node);

        //A transaction spending an output of this address at input 0 and paying the same value back to it at output 0
        BlockTransactionHashIndex spent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {1}), 100, null, null, 0, 5000,
                new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {2}), 101, null, null, 0, 5000));
        BlockTransactionHashIndex unspent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {2}), 101, null, null, 0, 5000);
        node.setTransactionOutputs(new TreeSet<>(List.of(spent, unspent)));
        ((DbPersistence)persistence).walletHistoryChanged(new WalletHistoryChangedEvent(wallet, storage, List.of(node), List.of()));
        persistence.updateWallet(storage, wallet);
        storage.closeAndWait();

        assertLoadedOutputs(storage.getWalletFile(), Set.of(spent, unspent));
    }

    @Test
    public void outputMatchingAnInputSavedBeforeItLoadsUnspent() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("MatchingLater." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("MatchingLater");
        storage.saveWallet(wallet);

        WalletNode node = new WalletNode(wallet, KeyPurpose.RECEIVE, 0);
        wallet.getNode(KeyPurpose.RECEIVE).getChildren().add(node);

        BlockTransactionHashIndex unspent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {2}), 101, null, null, 0, 5000);
        node.setTransactionOutputs(new TreeSet<>(List.of(unspent)));
        ((DbPersistence)persistence).walletHistoryChanged(new WalletHistoryChangedEvent(wallet, storage, List.of(node), List.of()));
        persistence.updateWallet(storage, wallet);
        storage.closeAndWait();

        //The spend of the earlier output arrives in a later update, so its input is stored after the matching output
        BlockTransactionHashIndex spent = new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {1}), 100, null, null, 0, 5000,
                new BlockTransactionHashIndex(Sha256Hash.of(new byte[] {2}), 101, null, null, 0, 5000));
        Persistence reopenedPersistence = PersistenceType.DB.getInstance();
        Storage reopened = new Storage(reopenedPersistence, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            WalletNode loadedNode = loaded.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(child -> child.getIndex() == 0).findFirst().orElseThrow();
            TreeSet<BlockTransactionHashIndex> txos = new TreeSet<>(loadedNode.getTransactionOutputs());
            txos.add(spent);
            loadedNode.setTransactionOutputs(txos);
            ((DbPersistence)reopenedPersistence).walletHistoryChanged(new WalletHistoryChangedEvent(loaded, reopened, List.of(loadedNode), List.of()));
            reopenedPersistence.updateWallet(reopened, loaded);
        } finally {
            reopened.closeAndWait();
        }

        assertLoadedOutputs(storage.getWalletFile(), Set.of(spent, unspent));
    }

    private static void assertLoadedOutputs(File walletFile, Set<BlockTransactionHashIndex> expected) throws Exception {
        Storage verified = new Storage(PersistenceType.DB, walletFile);
        try {
            Wallet loaded = verified.loadUnencryptedWallet().getWallet();
            WalletNode loadedNode = loaded.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(child -> child.getIndex() == 0).findFirst().orElseThrow();
            Assertions.assertEquals(expected, loadedNode.getTransactionOutputs());
        } finally {
            verified.closeAndWait();
        }
    }

    private static final Sha256Hash PAYMENT_TXID = Sha256Hash.of(new byte[] {7});

    @Test
    public void externalOutputLabelsAreSavedForEachAccount() throws Exception {
        Storage storage = createUnencryptedWallet("Payouts");
        Wallet wallet = createWallet("Payouts");
        wallet.setExternalOutputLabel(new HashIndex(PAYMENT_TXID, 0), "Supplier");
        wallet.setExternalOutputLabel(new HashIndex(PAYMENT_TXID, 3), "a".repeat(300));
        storage.saveWallet(wallet);
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        account.setExternalOutputLabel(new HashIndex(PAYMENT_TXID, 1), "Contractor");
        storage.saveWallet(account);
        storage.closeAndWait();

        Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(Map.of(new HashIndex(PAYMENT_TXID, 0), "Supplier", new HashIndex(PAYMENT_TXID, 3), "a".repeat(255)), loaded.getExternalOutputLabels());
            Assertions.assertEquals(Map.of(new HashIndex(PAYMENT_TXID, 1), "Contractor"), loaded.getChildWallets().getFirst().getExternalOutputLabels());
        } finally {
            reopened.closeAndWait();
        }
    }

    @Test
    public void externalOutputLabelChangesAreWrittenOnUpdate() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Payouts." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Payouts");
        storage.saveWallet(wallet);

        HashIndex kept = new HashIndex(PAYMENT_TXID, 0);
        HashIndex changed = new HashIndex(PAYMENT_TXID, 1);
        HashIndex removed = new HashIndex(PAYMENT_TXID, 2);
        updateExternalOutputLabels(persistence, storage, wallet, Map.of(kept, "Kept", changed, "Before", removed, "Removed"));
        storage.closeAndWait();

        Persistence reopenedPersistence = PersistenceType.DB.getInstance();
        Storage reopened = new Storage(reopenedPersistence, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(Map.of(kept, "Kept", changed, "Before", removed, "Removed"), loaded.getExternalOutputLabels());

            Map<HashIndex, String> changes = new HashMap<>();
            changes.put(changed, "After");
            changes.put(removed, null);
            updateExternalOutputLabels(reopenedPersistence, reopened, loaded, changes);

            //Clearing the history of the wallet leaves the labels of its payments in place
            loaded.clearHistory();
            ((DbPersistence)reopenedPersistence).walletHistoryCleared(new WalletHistoryClearedEvent(loaded, loaded.copy(), reopened.getWalletId(loaded)));
            reopenedPersistence.updateWallet(reopened, loaded);
        } finally {
            reopened.closeAndWait();
        }

        Assertions.assertEquals(Map.of(kept, "Kept", changed, "After"), loadExternalOutputLabels(storage.getWalletFile()));
    }

    /**
     * A wallet can be closed after its history has been cleared and before it has been fetched again. It must not then reopen with a stored height that
     * says the history it no longer has was already fetched.
     */
    @Test
    public void clearingTheHistoryResetsTheStoredBlockHeight() throws Exception {
        DbPersistence persistence = (DbPersistence)PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Cleared." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Cleared");
        wallet.setBirthHeight(900000);
        wallet.setStoredBlockHeight(980000);
        storage.saveWallet(wallet);

        //A block arriving just before is not what is stored
        persistence.walletBlockHeightChanged(new WalletBlockHeightChangedEvent(wallet, 980001));
        wallet.clearHistory();
        int scanStart = wallet.getNeededScanStart();
        persistence.walletHistoryCleared(new WalletHistoryClearedEvent(wallet, wallet.copy(), storage.getWalletId(wallet)));
        persistence.updateWallet(storage, wallet);
        storage.closeAndWait();

        DbPersistence reopenedPersistence = (DbPersistence)PersistenceType.DB.getInstance();
        Storage reopened = new Storage(reopenedPersistence, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(0, loaded.getStoredBlockHeight());
            Assertions.assertEquals(scanStart, loaded.getNeededScanStart());

            //The height reached once the history has been fetched again is stored as before, including where both are saved at once
            loaded.clearHistory();
            reopenedPersistence.walletHistoryCleared(new WalletHistoryClearedEvent(loaded, loaded.copy(), reopened.getWalletId(loaded)));
            reopenedPersistence.walletBlockHeightChanged(new WalletBlockHeightChangedEvent(loaded, 980002));
            reopenedPersistence.updateWallet(reopened, loaded);
        } finally {
            reopened.closeAndWait();
        }

        Storage refreshed = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Assertions.assertEquals(980002, refreshed.loadUnencryptedWallet().getWallet().getStoredBlockHeight());
        } finally {
            refreshed.closeAndWait();
        }
    }

    @Test
    public void externalOutputLabelChangesOfAnAccountAreWrittenToItsOwnSchema() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Payouts." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Payouts");
        storage.saveWallet(wallet);
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        storage.saveWallet(account);

        HashIndex output = new HashIndex(PAYMENT_TXID, 0);
        updateExternalOutputLabels(persistence, storage, account, Map.of(output, "Contractor"));
        storage.closeAndWait();

        Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Assertions.assertTrue(loaded.getExternalOutputLabels().isEmpty());
            Assertions.assertEquals(Map.of(output, "Contractor"), loaded.getChildWallets().getFirst().getExternalOutputLabels());
        } finally {
            reopened.closeAndWait();
        }
    }

    /**
     * The settings of a wallet are edited on a copy, which replaces the wallet in a full save once they are applied. A label recorded for a payment
     * made while the settings were open is not in that copy.
     */
    @Test
    public void externalOutputLabelAddedAfterASettingsCopySurvivesItsSave() throws Exception {
        Storage storage = new Storage(PersistenceType.DB, tempDir.resolve("Payouts." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Payouts");
        HashIndex removed = new HashIndex(PAYMENT_TXID, 0);
        HashIndex added = new HashIndex(PAYMENT_TXID, 1);
        wallet.setExternalOutputLabel(removed, "Removed");
        storage.saveWallet(wallet);

        //No update is queued for the changes, so that what is stored depends only on the save of the copy
        Wallet settingsCopy = wallet.copy();
        wallet.setExternalOutputLabel(added, "Added");
        wallet.setExternalOutputLabel(removed, null);

        settingsCopy.clearNodes(wallet);
        storage.saveWallet(settingsCopy.copy());
        storage.closeAndWait();

        Assertions.assertEquals(Map.of(added, "Added"), loadExternalOutputLabels(storage.getWalletFile()));
    }

    @Test
    public void externalOutputLabelsOfANestedWalletAreSavedWithItsMaster() throws Exception {
        Storage storage = new Storage(PersistenceType.DB, tempDir.resolve("Payouts." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);

        Wallet wallet = createSeedWallet("Payouts");
        Wallet nested = addNestedWallet(wallet);

        HashIndex masterOutput = new HashIndex(PAYMENT_TXID, 0);
        HashIndex nestedOutput = new HashIndex(PAYMENT_TXID, 1);
        wallet.setExternalOutputLabel(masterOutput, "From master");
        nested.setExternalOutputLabel(nestedOutput, "From nested");
        storage.saveWallet(wallet);
        storage.saveWallet(nested);
        storage.closeAndWait();

        Assertions.assertEquals(0, countRows(storage.getWalletFile(), "\"wallet_" + nested.getName() + "\".externalOutputLabel"));
        Assertions.assertEquals(2, countRows(storage.getWalletFile(), "wallet_master.externalOutputLabel"));

        Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Wallet loadedNested = loaded.getChildWallets().getFirst();
            Assertions.assertTrue(loadedNested.isNested());
            Assertions.assertEquals(Map.of(masterOutput, "From master", nestedOutput, "From nested"), loaded.getExternalOutputLabels());
            Assertions.assertEquals("From nested", loadedNested.getExternalOutputLabel(nestedOutput));
        } finally {
            reopened.closeAndWait();
        }
    }

    //Silent payments scan address at m/352'/0'/0' of the BIP39 mnemonic with fingerprint 60bcd3a7
    private static final String SP_SCAN_ADDRESS = "spscan1qu6d9s9lfd3a99nckpjw7as602lg0950wvcfwg7g4kakhsp32r57qx4853d0ylm42uewydgx6xgz0v20hgthsk2kr84f96jls3q0jywktrv8us5";

    @Test
    public void silentPaymentAddressesOfANestedWalletAreSavedWithItsMaster() throws Exception {
        Storage storage = new Storage(PersistenceType.DB, tempDir.resolve("Payments." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);

        Wallet wallet = createSeedWallet("Payments");
        Wallet nested = addNestedWallet(wallet);

        SilentPaymentAddress silentPaymentAddress = SilentPaymentScanAddress.fromKeyString(SP_SCAN_ADDRESS).getSilentPaymentAddress();
        Address masterPaid = new P2TRAddress(Sha256Hash.of(new byte[] {8}).getBytes());
        Address nestedPaid = new P2TRAddress(Sha256Hash.of(new byte[] {9}).getBytes());
        wallet.addSilentPaymentAddress(masterPaid, silentPaymentAddress);
        nested.addSilentPaymentAddress(nestedPaid, silentPaymentAddress);
        storage.saveWallet(wallet);
        storage.saveWallet(nested);
        storage.closeAndWait();

        Assertions.assertEquals(0, countRows(storage.getWalletFile(), "\"wallet_" + nested.getName() + "\".silentPaymentAddress"));
        Assertions.assertEquals(2, countRows(storage.getWalletFile(), "wallet_master.silentPaymentAddress"));

        Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Wallet loadedNested = loaded.getChildWallets().getFirst();
            Assertions.assertTrue(loadedNested.isNested());
            Assertions.assertEquals(Map.of(masterPaid, silentPaymentAddress, nestedPaid, silentPaymentAddress), loaded.getSilentPaymentAddresses());
            Assertions.assertEquals(silentPaymentAddress, loadedNested.getSilentPaymentAddress(nestedPaid));
        } finally {
            reopened.closeAndWait();
        }
    }

    private static Wallet createSeedWallet(String walletName) throws Exception {
        return createSeedWallet(walletName, ScriptType.P2WPKH);
    }

    private static Wallet createSeedWallet(String walletName, ScriptType scriptType) throws Exception {
        DeterministicSeed seed = new DeterministicSeed("absent essay fox snake vast pumpkin height crouch silent bulb excuse razor", "", 0, DeterministicSeed.Type.BIP39);
        Wallet wallet = new Wallet(walletName);
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(scriptType);
        wallet.getKeystores().add(Keystore.fromSeed(seed, PolicyType.SINGLE_HD, wallet.getScriptType().getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, scriptType, wallet.getKeystores(), null));

        return wallet;
    }

    private static Wallet addNestedWallet(Wallet wallet) throws Exception {
        PaymentCode externalPaymentCode = new PaymentCode("PM8TJS2JxQ5ztXUpBBRnpTbcUXbUHy2T1abfrb3KkAAtMEGNbey4oumH7Hc578WgQJhPjBxteQ5GHHToTYHE3A1w6p7tU6KSoFmWBVbFGjKPisZDbP97");
        Wallet nested = wallet.addChildWallet(externalPaymentCode, ScriptType.P2WPKH, "Nested");
        Assertions.assertTrue(nested.isNested());

        return nested;
    }

    private static int countRows(File walletFile, String table) throws Exception {
        String path = walletFile.getAbsolutePath();
        String url = "jdbc:h2:" + path.substring(0, path.length() - ".mv.db".length()) + ";DATABASE_TO_UPPER=false;DB_CLOSE_ON_EXIT=FALSE";
        try(Connection connection = DriverManager.getConnection(url, "sa", ""); Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery("select count(*) from " + table)) {
            Assertions.assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private static void updateExternalOutputLabels(Persistence persistence, Storage storage, Wallet wallet, Map<HashIndex, String> changes) throws Exception {
        changes.forEach(wallet::setExternalOutputLabel);
        ((DbPersistence)persistence).walletExternalOutputLabelsChanged(new WalletExternalOutputLabelsChangedEvent(wallet, changes));
        persistence.updateWallet(storage, wallet);
    }

    private static Map<HashIndex, String> loadExternalOutputLabels(File walletFile) throws Exception {
        Storage verified = new Storage(PersistenceType.DB, walletFile);
        try {
            return verified.loadUnencryptedWallet().getWallet().getExternalOutputLabels();
        } finally {
            verified.closeAndWait();
        }
    }

    private static final Sha256Hash RATE_TXID = Sha256Hash.of(new byte[] {11});
    private static final Currency USD = Currency.getInstance("USD");
    private static final Currency EUR = Currency.getInstance("EUR");

    @Test
    public void fiatRatesAreSavedInTheMasterSchemaOnly() throws Exception {
        Storage storage = new Storage(PersistenceType.DB, tempDir.resolve("Rates." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);

        Wallet wallet = createSeedWallet("Rates");
        Wallet nested = addNestedWallet(wallet);
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);

        Sha256Hash nestedTxid = Sha256Hash.of(new byte[] {12});
        Sha256Hash accountTxid = Sha256Hash.of(new byte[] {13});
        FiatRate userRate = new FiatRate(new BigDecimal("95000.12"), FiatRate.Source.USER);
        FiatRate importedRate = new FiatRate(new BigDecimal("87654.3"), FiatRate.Source.IMPORTED);
        FiatRate zeroRate = new FiatRate(BigDecimal.ZERO, FiatRate.Source.USER);
        FiatRate roundedRate = FiatRate.fromValue(new BigDecimal("100"), 300_000_000L, FiatRate.Source.USER);
        FiatRate recordedRate = new FiatRate(new BigDecimal("76543.21"), FiatRate.Source.RECORDED);
        Currency gbp = Currency.getInstance("GBP");
        wallet.setFiatRate(RATE_TXID, USD, userRate);
        wallet.setFiatRate(RATE_TXID, EUR, importedRate);
        wallet.setFiatRate(RATE_TXID, gbp, recordedRate);
        nested.setFiatRate(nestedTxid, USD, zeroRate);
        account.setFiatRate(accountTxid, USD, roundedRate);
        storage.saveWallet(wallet);
        storage.saveWallet(nested);
        storage.saveWallet(account);
        storage.closeAndWait();

        Assertions.assertEquals(0, countRows(storage.getWalletFile(), "\"wallet_" + nested.getName() + "\".fiatRate"));
        Assertions.assertEquals(0, countRows(storage.getWalletFile(), "\"wallet_" + account.getName() + "\".fiatRate"));
        Assertions.assertEquals(Set.of(RATE_TXID + " USD 95000.12000000 0", RATE_TXID + " EUR 87654.30000000 1", RATE_TXID + " GBP 76543.21000000 2",
                        nestedTxid + " USD 0.00000000 0", accountTxid + " USD 33.33333333 0"), loadFiatRateRows(storage.getWalletFile()));

        Map<FiatRate.Key, FiatRate> expected = Map.of(new FiatRate.Key(RATE_TXID, USD), userRate, new FiatRate.Key(RATE_TXID, EUR), importedRate,
                new FiatRate.Key(RATE_TXID, gbp), recordedRate, new FiatRate.Key(nestedTxid, USD), zeroRate, new FiatRate.Key(accountTxid, USD), roundedRate);
        Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(expected, loaded.getFiatRates());
            Assertions.assertEquals(4, loaded.getChildWallets().size());
            for(Wallet loadedChild : loaded.getChildWallets()) {
                Assertions.assertSame(loaded.getFiatRates(), loadedChild.getFiatRates());
            }

            //A rate of zero is loaded as a recorded rate
            FiatRate loadedZeroRate = loaded.getFiatRate(nestedTxid, USD);
            Assertions.assertNotNull(loadedZeroRate);
            Assertions.assertEquals(0, loadedZeroRate.rate().signum());
        } finally {
            reopened.closeAndWait();
        }
    }

    @Test
    public void fiatRateChangesAreWrittenOnUpdate() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Rates." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Rates");
        storage.saveWallet(wallet);

        FiatRate.Key kept = new FiatRate.Key(RATE_TXID, USD);
        FiatRate.Key changed = new FiatRate.Key(RATE_TXID, EUR);
        FiatRate.Key removed = new FiatRate.Key(Sha256Hash.of(new byte[] {12}), USD);
        FiatRate before = new FiatRate(new BigDecimal("95000"), FiatRate.Source.IMPORTED);
        FiatRate after = new FiatRate(new BigDecimal("96000.5"), FiatRate.Source.USER);
        updateFiatRates(persistence, storage, wallet, Map.of(kept, before, changed, before, removed, before));
        storage.closeAndWait();

        Persistence reopenedPersistence = PersistenceType.DB.getInstance();
        Storage reopened = new Storage(reopenedPersistence, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(Map.of(kept, before, changed, before, removed, before), loaded.getFiatRates());

            Map<FiatRate.Key, FiatRate> changes = new HashMap<>();
            changes.put(changed, after);
            changes.put(removed, null);
            updateFiatRates(reopenedPersistence, reopened, loaded, changes);

            //Clearing the history of the wallet leaves the rates recorded for its transactions in place
            loaded.clearHistory();
            ((DbPersistence)reopenedPersistence).walletHistoryCleared(new WalletHistoryClearedEvent(loaded, loaded.copy(), reopened.getWalletId(loaded)));
            reopenedPersistence.updateWallet(reopened, loaded);
        } finally {
            reopened.closeAndWait();
        }

        Assertions.assertEquals(Map.of(kept, before, changed, after), loadFiatRates(storage.getWalletFile()));
    }

    @Test
    public void fiatRateChangesOfAnAccountAndANestedWalletAreWrittenToTheMasterSchema() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Rates." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createSeedWallet("Rates");
        Wallet nested = addNestedWallet(wallet);
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        storage.saveWallet(wallet);
        storage.saveWallet(nested);
        storage.saveWallet(account);

        FiatRate.Key accountKey = new FiatRate.Key(RATE_TXID, USD);
        FiatRate.Key nestedKey = new FiatRate.Key(Sha256Hash.of(new byte[] {12}), USD);
        FiatRate accountRate = new FiatRate(new BigDecimal("95000"), FiatRate.Source.USER);
        FiatRate nestedRate = new FiatRate(new BigDecimal("96000"), FiatRate.Source.USER);
        updateFiatRates(persistence, storage, account, Map.of(accountKey, accountRate));
        updateFiatRates(persistence, storage, nested, Map.of(nestedKey, nestedRate));
        storage.closeAndWait();

        Assertions.assertEquals(0, countRows(storage.getWalletFile(), "\"wallet_" + nested.getName() + "\".fiatRate"));
        Assertions.assertEquals(0, countRows(storage.getWalletFile(), "\"wallet_" + account.getName() + "\".fiatRate"));
        Assertions.assertEquals(2, countRows(storage.getWalletFile(), "wallet_master.fiatRate"));

        Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(Map.of(accountKey, accountRate, nestedKey, nestedRate), loaded.getFiatRates());

            //A transfer between accounts has the one rate on both sides
            for(Wallet loadedChild : loaded.getChildWallets()) {
                Assertions.assertEquals(accountRate, loadedChild.getFiatRate(RATE_TXID, USD));
            }
            Assertions.assertEquals(accountRate, loaded.getFiatRate(RATE_TXID, USD));
        } finally {
            reopened.closeAndWait();
        }
    }

    /**
     * The settings of a wallet are edited on a copy, which replaces the wallet in a full save once they are applied. A rate recorded while the settings
     * were open is not in that copy.
     */
    @Test
    public void fiatRateChangedAfterASettingsCopySurvivesItsSave() throws Exception {
        Storage storage = new Storage(PersistenceType.DB, tempDir.resolve("Rates." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = createWallet("Rates");
        FiatRate fiatRate = new FiatRate(new BigDecimal("95000"), FiatRate.Source.USER);
        wallet.setFiatRate(RATE_TXID, USD, fiatRate);
        storage.saveWallet(wallet);

        //No update is queued for the changes, so that what is stored depends only on the save of the copy
        Wallet settingsCopy = wallet.copy();
        wallet.setFiatRate(RATE_TXID, EUR, fiatRate);
        wallet.removeFiatRate(RATE_TXID, USD);

        settingsCopy.clearNodes(wallet);
        storage.saveWallet(settingsCopy.copy());
        storage.closeAndWait();

        Assertions.assertEquals(Map.of(new FiatRate.Key(RATE_TXID, EUR), fiatRate), loadFiatRates(storage.getWalletFile()));
    }

    @Test
    public void fiatRateRowsThatWereNotWrittenByTheApplicationAreSkipped() throws Exception {
        Storage storage = createUnencryptedWallet("Rates");
        storage.closeAndWait();

        String[] invalidRates = {"1E999999999", "-1", "1.123456789", "abc", "", "1e2", "+1", " 1", "1.", ".5", "0x10", "9".repeat(25), "\u0661\u0662"};
        String path = storage.getWalletFile().getAbsolutePath();
        String url = "jdbc:h2:" + path.substring(0, path.length() - ".mv.db".length()) + ";DATABASE_TO_UPPER=false;DB_CLOSE_ON_EXIT=FALSE";
        try(Connection connection = DriverManager.getConnection(url, "sa", "");
                PreparedStatement statement = connection.prepareStatement("insert into wallet_master.fiatRate (txid, currency, rate, source) values (?, ?, ?, ?)")) {
            for(int i = 0; i < invalidRates.length; i++) {
                insertFiatRateRow(statement, Sha256Hash.of(new byte[] {20, (byte)i}), "USD", invalidRates[i], 0);
            }
            insertFiatRateRow(statement, Sha256Hash.of(new byte[] {21}), "XXQ", "95000.00000000", 0);
            insertFiatRateRow(statement, Sha256Hash.of(new byte[] {22}), "usd", "95000.00000000", 0);
            insertFiatRateRow(statement, Sha256Hash.of(new byte[] {23}), "US", "95000.00000000", 0);
            insertFiatRateRow(statement, RATE_TXID, "USD", "95000.12", 1);
            insertFiatRateRow(statement, RATE_TXID, "EUR", "0", 7);
            insertFiatRateRow(statement, RATE_TXID, "GBP", "9".repeat(24) + ".99999999", -1);
        }

        Map<FiatRate.Key, FiatRate> expected = Map.of(new FiatRate.Key(RATE_TXID, USD), new FiatRate(new BigDecimal("95000.12"), FiatRate.Source.IMPORTED),
                new FiatRate.Key(RATE_TXID, EUR), new FiatRate(BigDecimal.ZERO, FiatRate.Source.IMPORTED),
                new FiatRate.Key(RATE_TXID, Currency.getInstance("GBP")), new FiatRate(new BigDecimal("9".repeat(24) + ".99999999"), FiatRate.Source.IMPORTED));

        Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = Assertions.assertTimeoutPreemptively(Duration.ofSeconds(30), () -> reopened.loadUnencryptedWallet().getWallet());
            Assertions.assertTrue(loaded.isValid());
            Assertions.assertEquals(expected, loaded.getFiatRates());

            //The skipped rows are removed when the wallet is next saved in full
            reopened.saveWallet(loaded);
        } finally {
            reopened.closeAndWait();
        }

        Assertions.assertEquals(Set.of(RATE_TXID + " USD 95000.12000000 1", RATE_TXID + " EUR 0.00000000 1", RATE_TXID + " GBP " + "9".repeat(24) + ".99999999 1"), loadFiatRateRows(storage.getWalletFile()));
    }

    private static void insertFiatRateRow(PreparedStatement statement, Sha256Hash txid, String currency, String rate, int source) throws Exception {
        statement.setBytes(1, txid.getBytes());
        statement.setString(2, currency);
        statement.setString(3, rate);
        statement.setInt(4, source);
        statement.executeUpdate();
    }

    private static void updateFiatRates(Persistence persistence, Storage storage, Wallet wallet, Map<FiatRate.Key, FiatRate> changes) throws Exception {
        changes.forEach((key, fiatRate) -> wallet.setFiatRate(key.txid(), key.currency(), fiatRate));
        WalletFiatRatesChangedEvent event = new WalletFiatRatesChangedEvent(wallet, changes);
        ((DbPersistence)persistence).walletFiatRatesChanged(event);
        persistence.updateWallet(storage, event.getWallet());
    }

    private static Map<FiatRate.Key, FiatRate> loadFiatRates(File walletFile) throws Exception {
        Storage verified = new Storage(PersistenceType.DB, walletFile);
        try {
            return verified.loadUnencryptedWallet().getWallet().getFiatRates();
        } finally {
            verified.closeAndWait();
        }
    }

    private static Set<String> loadFiatRateRows(File walletFile) throws Exception {
        String path = walletFile.getAbsolutePath();
        String url = "jdbc:h2:" + path.substring(0, path.length() - ".mv.db".length()) + ";DATABASE_TO_UPPER=false;DB_CLOSE_ON_EXIT=FALSE";
        Set<String> rows = new HashSet<>();
        try(Connection connection = DriverManager.getConnection(url, "sa", ""); Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("select txid, currency, rate, source from wallet_master.fiatRate")) {
            while(rs.next()) {
                rows.add(Sha256Hash.wrap(rs.getBytes("txid")) + " " + rs.getString("currency") + " " + rs.getString("rate") + " " + rs.getInt("source"));
            }
        }

        return rows;
    }

    @Test
    public void transactionsNoOutputRefersToAreNotKeptOnLoading() throws Exception {
        Storage storage = new Storage(PersistenceType.DB, tempDir.resolve("History." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);

        Wallet wallet = createSeedWallet("History");
        Wallet nested = addNestedWallet(wallet);
        PaymentCode externalPaymentCode = nested.getKeystores().getFirst().getExternalPaymentCode();
        WalletNode node = getReceiveNode(wallet);
        WalletNode nestedNode = getReceiveNode(nested);
        node.setLabel("Savings");

        //The wallet has received a payment, and spent it in a notification to the payment code its nested wallet is for
        Transaction funding = createPayment(1, node.getAddress());
        Transaction notification = new Transaction();
        notification.addInput(funding.getTxId(), 0, new Script(new byte[0]));
        notification.addOutput(546L, externalPaymentCode.getNotificationAddress());
        notification.addOutput(0L, new Script(Utils.concat(Utils.hexToBytes("6a4c50010002"), new byte[77])));
        node.getTransactionOutputs().add(new BlockTransactionHashIndex(funding.getTxId(), 100, new Date(1000), 0L, 0, 10_000L,
                new BlockTransactionHashIndex(notification.getTxId(), 101, new Date(2000), 200L, 0, 10_000L)));

        //The nested wallet holds the notification it was created for, and a payment to it is in the mempool, where the others below once were
        Transaction received = createPayment(6, wallet.getPaymentCode().getNotificationAddress());
        nested.getNode(KeyPurpose.NOTIFICATION).getTransactionOutputs().add(new BlockTransactionHashIndex(received.getTxId(), 0, null, 200L, 0, 10_000L));
        Transaction nestedPayment = createPayment(2, nestedNode.getAddress());
        nestedNode.getTransactionOutputs().add(new BlockTransactionHashIndex(nestedPayment.getTxId(), 0, null, 200L, 0, 10_000L));
        Transaction replaced = createPayment(3, node.getAddress());
        Transaction reorged = createPayment(4, node.getAddress());
        Transaction nestedReplaced = createPayment(5, nestedNode.getAddress());

        wallet.updateTransactions(Map.of(funding.getTxId(), new BlockTransaction(funding.getTxId(), 100, new Date(1000), 0L, funding),
                notification.getTxId(), new BlockTransaction(notification.getTxId(), 101, new Date(2000), 200L, notification),
                nestedPayment.getTxId(), new BlockTransaction(nestedPayment.getTxId(), 0, null, 200L, nestedPayment),
                replaced.getTxId(), new BlockTransaction(replaced.getTxId(), 0, null, 200L, replaced, null, "Rent"),
                reorged.getTxId(), new BlockTransaction(reorged.getTxId(), 102, new Date(3000), 200L, reorged, null, "Savings")));
        nested.updateTransactions(Map.of(received.getTxId(), new BlockTransaction(received.getTxId(), 0, null, 200L, received),
                nestedPayment.getTxId(), new BlockTransaction(nestedPayment.getTxId(), 0, null, 200L, nestedPayment),
                nestedReplaced.getTxId(), new BlockTransaction(nestedReplaced.getTxId(), 0, null, 200L, nestedReplaced, null, "Gift")));

        FiatRate recorded = new FiatRate(new BigDecimal("95000"), FiatRate.Source.RECORDED);
        FiatRate user = new FiatRate(new BigDecimal("96000"), FiatRate.Source.USER);
        for(Transaction transaction : List.of(funding, notification, nestedPayment, replaced, reorged, nestedReplaced)) {
            wallet.setFiatRate(transaction.getTxId(), USD, recorded);
        }
        wallet.setFiatRate(replaced.getTxId(), EUR, user);

        storage.saveWallet(wallet);
        storage.saveWallet(nested);
        storage.closeAndWait();
        Assertions.assertEquals(5, countRows(storage.getWalletFile(), "wallet_master.blockTransaction"));
        Assertions.assertEquals(3, countRows(storage.getWalletFile(), "\"wallet_" + nested.getName() + "\".blockTransaction"));

        Map<FiatRate.Key, FiatRate> expectedRates = Map.of(new FiatRate.Key(funding.getTxId(), USD), recorded, new FiatRate.Key(notification.getTxId(), USD), recorded,
                new FiatRate.Key(nestedPayment.getTxId(), USD), recorded, new FiatRate.Key(reorged.getTxId(), USD), recorded, new FiatRate.Key(replaced.getTxId(), EUR), user);

        //Loading a second time finds the file as the first load left it
        for(int i = 0; i < 2; i++) {
            Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
            try {
                Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
                Wallet loadedNested = loaded.getChildWallet(nested.getName());
                Assertions.assertEquals(Set.of(funding.getTxId(), notification.getTxId()), loaded.getTransactions().keySet());
                Assertions.assertEquals(Set.of(received.getTxId(), nestedPayment.getTxId()), loadedNested.getTransactions().keySet());
                Assertions.assertArrayEquals(received.bitcoinSerialize(), loadedNested.getTransactions().get(received.getTxId()).getTransaction().bitcoinSerialize());
                Assertions.assertEquals(Set.of(received.getTxId()),
                        loadedNested.getNode(KeyPurpose.NOTIFICATION).getTransactionOutputs().stream().map(BlockTransactionHashIndex::getHash).collect(Collectors.toSet()));
                Assertions.assertEquals(Map.of(), loadedNested.removeUnusedTransactions());
                Assertions.assertEquals(Map.of(), loaded.removeUnusedTransactions());
                Assertions.assertArrayEquals(notification.bitcoinSerialize(), loaded.getTransactions().get(notification.getTxId()).getTransaction().bitcoinSerialize());
                Assertions.assertEquals(101, loaded.getTransactions().get(notification.getTxId()).getHeight());
                Assertions.assertEquals(Set.of(loaded.getTransactions().get(notification.getTxId())), loaded.getNotificationTransaction(externalPaymentCode).keySet());
                Assertions.assertEquals(1, getReceiveNode(loaded).getTransactionOutputs().size());
                Assertions.assertEquals(1, getReceiveNode(loadedNested).getTransactionOutputs().size());

                //A label is kept for the return of the transaction, other than one it would be given again from the label of an address
                Assertions.assertEquals(Map.of(replaced.getTxId().toString(), "Rent"), loaded.getDetachedLabels());
                Assertions.assertEquals(Map.of(nestedReplaced.getTxId().toString(), "Gift"), loadedNested.getDetachedLabels());

                //The rate recorded as a transaction was first seen goes with it only where it did not confirm and no wallet in the file still holds it
                Assertions.assertEquals(expectedRates, loaded.getFiatRates());
            } finally {
                reopened.closeAndWait();
            }

            Assertions.assertEquals(2, countRows(storage.getWalletFile(), "wallet_master.blockTransaction"));
            Assertions.assertEquals(2, countRows(storage.getWalletFile(), "\"wallet_" + nested.getName() + "\".blockTransaction"));
            Assertions.assertEquals(1, countRows(storage.getWalletFile(), "wallet_master.detachedLabel"));
            Assertions.assertEquals(5, countRows(storage.getWalletFile(), "wallet_master.fiatRate"));
        }
    }

    @Test
    public void labelsNotTakenFromTheAddressPaidAreKeptOnLoading() throws Exception {
        Storage storage = new Storage(PersistenceType.DB, tempDir.resolve("Labels." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);

        Wallet wallet = createWallet("Labels");
        WalletNode node = getReceiveNode(wallet);
        WalletNode exchangeNode = wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(child -> child.getIndex() == 1).findFirst().orElseThrow();
        WalletNode unlabelledNode = wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(child -> child.getIndex() == 2).findFirst().orElseThrow();
        node.setLabel("Savings");
        exchangeNode.setLabel("Exchange");

        //Each has the label of an address of the wallet, which is not the address it pays for any but the first
        Transaction toSavings = createPayment(1, node.getAddress());
        Transaction toOther = createPayment(2, unlabelledNode.getAddress());
        Transaction toBoth = createPayment(3, exchangeNode.getAddress());
        toBoth.addOutput(10_000L, node.getAddress());
        Transaction toExchange = createPayment(4, exchangeNode.getAddress());
        wallet.updateTransactions(Map.of(toSavings.getTxId(), new BlockTransaction(toSavings.getTxId(), 100, new Date(1000), 0L, toSavings, null, "Savings"),
                toOther.getTxId(), new BlockTransaction(toOther.getTxId(), 100, new Date(1000), 0L, toOther, null, "Savings"),
                toBoth.getTxId(), new BlockTransaction(toBoth.getTxId(), 0, null, 0L, toBoth, null, "Savings"),
                toExchange.getTxId(), new BlockTransaction(toExchange.getTxId(), 0, null, 0L, toExchange)));
        wallet.getDetachedLabels().putAll(Map.of(toSavings.getTxId() + "<0", "Savings (received)", toOther.getTxId() + "<0", "Savings (received)",
                toBoth.getTxId() + "<0", "Savings (received)", toBoth.getTxId() + "<1", "Savings (change)", toExchange.getTxId() + "<0", "Exchange (sent)",
                toExchange.getTxId() + "<1", "Exchange (sent)", Sha256Hash.of(new byte[] {9}) + "<0", "Savings (received)"));
        storage.saveWallet(wallet);
        storage.closeAndWait();

        Map<String, String> expected = Map.of(toOther.getTxId().toString(), "Savings", toBoth.getTxId().toString(), "Savings", toOther.getTxId() + "<0", "Savings (received)",
                toBoth.getTxId() + "<0", "Savings (received)", toExchange.getTxId() + "<1", "Exchange (sent)", Sha256Hash.of(new byte[] {9}) + "<0", "Savings (received)");
        for(int i = 0; i < 2; i++) {
            Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
            try {
                Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
                Assertions.assertEquals(Map.of(), loaded.getTransactions());
                Assertions.assertEquals(expected, loaded.getDetachedLabels());
            } finally {
                reopened.closeAndWait();
            }

            Assertions.assertEquals(0, countRows(storage.getWalletFile(), "wallet_master.blockTransaction"));
            Assertions.assertEquals(6, countRows(storage.getWalletFile(), "wallet_master.detachedLabel"));
        }
    }

    @Test
    public void transactionsTheWalletNoLongerHoldsAreDeletedOnUpdate() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("History." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);

        Wallet wallet = createWallet("History");
        WalletNode node = getReceiveNode(wallet);
        Transaction original = createPayment(1, node.getAddress());
        Transaction other = createPayment(2, node.getAddress());
        node.getTransactionOutputs().add(new BlockTransactionHashIndex(original.getTxId(), 0, null, 200L, 0, 10_000L));
        node.getTransactionOutputs().add(new BlockTransactionHashIndex(other.getTxId(), 0, null, 200L, 0, 10_000L));
        wallet.updateTransactions(Map.of(original.getTxId(), new BlockTransaction(original.getTxId(), 0, null, 200L, original, null, "Rent"),
                other.getTxId(), new BlockTransaction(other.getTxId(), 0, null, 200L, other)));
        storage.saveWallet(wallet);

        //The first payment is replaced in the mempool
        Transaction replacement = createPayment(3, node.getAddress());
        wallet.updateTransactions(Map.of(replacement.getTxId(), new BlockTransaction(replacement.getTxId(), 0, null, 300L, replacement)));
        node.updateTransactionOutputs(wallet, new TreeSet<>(List.of(new BlockTransactionHashIndex(other.getTxId(), 0, null, 200L, 0, 10_000L),
                new BlockTransactionHashIndex(replacement.getTxId(), 0, null, 300L, 0, 10_000L))));
        Assertions.assertEquals(Set.of(original.getTxId()), wallet.removeUnusedTransactions().keySet());

        ((DbPersistence)persistence).walletHistoryChanged(new WalletHistoryChangedEvent(wallet, storage, List.of(node), List.of()));
        ((DbPersistence)persistence).walletTransactionsRemoved(new WalletTransactionsRemovedEvent(wallet, Set.of(original.getTxId(), other.getTxId())));
        persistence.updateWallet(storage, wallet);
        storage.closeAndWait();

        Assertions.assertEquals(2, countRows(storage.getWalletFile(), "wallet_master.blockTransaction"));
        Storage verified = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = verified.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(Set.of(other.getTxId(), replacement.getTxId()), loaded.getTransactions().keySet());
            Assertions.assertEquals(Map.of(original.getTxId().toString(), "Rent"), loaded.getDetachedLabels());
        } finally {
            verified.closeAndWait();
        }
    }

    @Test
    public void detachedLabelsAreWrittenAsTheyChange() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempDir.resolve("Labels." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);

        Wallet wallet = createWallet("Labels");
        WalletNode node = getReceiveNode(wallet);
        node.setLabel("Savings");

        //The wallet once held a transaction paying the address four times, and was stored then with the labels of its outputs
        Transaction payment = createPayment(1, node.getAddress());
        for(int i = 0; i < 3; i++) {
            payment.addOutput(10_000L, node.getAddress());
        }
        wallet.updateTransactions(Map.of(payment.getTxId(), new BlockTransaction(payment.getTxId(), 0, null, 200L, payment)));
        String txid = payment.getTxId().toString();
        String otherTxid = Sha256Hash.of(new byte[] {2}).toString();
        wallet.getDetachedLabels().putAll(Map.of(txid, "Savings", txid + "<0", "Savings (received)", txid + "<1", "Savings (change)", txid + "<2", "Savings (sent)",
                txid + "<3", "Deposit", txid + ">0", "Savings (input)", txid + ":0", "FROZEN", otherTxid + "<0", "Other (received)"));
        storage.saveWallet(wallet);
        storage.closeAndWait();
        Assertions.assertEquals(8, countRows(storage.getWalletFile(), "wallet_master.detachedLabel"));

        //The label of an output is kept for its return other than where it would be given again from the label of its address
        Map<String, String> expected = new HashMap<>(Map.of(txid, "Savings", txid + "<3", "Deposit", txid + ">0", "Savings (input)", txid + ":0", "FROZEN",
                otherTxid + "<0", "Other (received)"));
        Persistence reopenedPersistence = PersistenceType.DB.getInstance();
        Storage reopened = new Storage(reopenedPersistence, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(expected, loaded.getDetachedLabels());

            loaded.getDetachedLabels().remove(txid + ":0");
            loaded.getDetachedLabels().put(txid + "<3", "Withdrawal");
            loaded.getDetachedLabels().put(otherTxid, "a".repeat(300));
            ((DbPersistence)reopenedPersistence).walletHistoryChanged(new WalletHistoryChangedEvent(loaded, reopened, List.of(getReceiveNode(loaded)), List.of()));
            reopenedPersistence.updateWallet(reopened, loaded);
        } finally {
            reopened.closeAndWait();
        }

        expected.remove(txid + ":0");
        expected.put(txid + "<3", "Withdrawal");
        expected.put(otherTxid, "a".repeat(255));
        Assertions.assertEquals(5, countRows(storage.getWalletFile(), "wallet_master.detachedLabel"));
        Storage verified = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Assertions.assertEquals(expected, verified.loadUnencryptedWallet().getWallet().getDetachedLabels());
        } finally {
            verified.closeAndWait();
        }
    }

    private static WalletNode getReceiveNode(Wallet wallet) {
        return wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(child -> child.getIndex() == 0).findFirst().orElseThrow();
    }

    private static Transaction createPayment(int coin, Address address) {
        Transaction transaction = new Transaction();
        transaction.addInput(Sha256Hash.of(new byte[] {(byte)coin}), 0, new Script(new byte[0]));
        transaction.addOutput(10_000L, address);

        return transaction;
    }

    private Storage createStorage(Persistence persistence, String walletName) {
        Storage storage = new Storage(persistence, tempDir.resolve(walletName + "." + PersistenceType.DB.getExtension()).toFile());
        storage.setKeyDeriver(new Argon2KeyDeriver());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);

        return storage;
    }

    //As the Sparrow wallet file export does, while the wallet remains open
    private File saveCopy(Wallet wallet) throws Exception {
        Storage copyStorage = createStorage(PersistenceType.DB.getInstance(), "Copy");
        Wallet copy = wallet.copy();
        copyStorage.saveWallet(copy);
        for(Wallet childWallet : copy.getChildWallets()) {
            copyStorage.saveWallet(childWallet);
        }
        copyStorage.closeAndWait();

        return copyStorage.getWalletFile();
    }

    private Wallet createReceivingWallet(String walletName) {
        Wallet wallet = createWallet(walletName);
        wallet.setStoredBlockHeight(900_000);

        return wallet;
    }

    private static WalletNode getReceiveNode(Wallet wallet, int index) {
        return wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(child -> child.getIndex() == index).findFirst().orElseThrow();
    }

    private static Sha256Hash getPaymentTxid(Wallet wallet, int index) {
        return createPayment(index, getReceiveNode(wallet, index).getAddress()).getTxId();
    }

    //A wallet holds the transactions a refresh has retrieved before the outputs that refer to them, and stores both once the refresh has completed
    private static void retrievePayment(Wallet wallet, int index, int height) {
        Transaction payment = createPayment(index, getReceiveNode(wallet, index).getAddress());
        wallet.updateTransactions(Map.of(payment.getTxId(), new BlockTransaction(payment.getTxId(), height, null, 200L, payment)));
    }

    private static void storePayments(Persistence persistence, Storage storage, Wallet wallet, int height, int... indexes) throws Exception {
        List<WalletNode> nodes = new ArrayList<>();
        for(int index : indexes) {
            WalletNode node = getReceiveNode(wallet, index);
            node.updateTransactionOutputs(wallet, new TreeSet<>(List.of(new BlockTransactionHashIndex(getPaymentTxid(wallet, index), height, null, 200L, 0, 10_000L))));
            nodes.add(node);
        }
        ((DbPersistence)persistence).walletHistoryChanged(new WalletHistoryChangedEvent(wallet, storage, nodes, List.of()));
        persistence.updateWallet(storage, wallet);
    }

    //The payments are stored one at a time, so the ids of their rows follow that order. All are retrieved first, as the updates read the transactions on another thread
    private static void receivePayments(Persistence persistence, Storage storage, Wallet wallet, int from, int to) throws Exception {
        for(int index = from; index < to; index++) {
            retrievePayment(wallet, index, 800_000);
        }
        for(int index = from; index < to; index++) {
            storePayments(persistence, storage, wallet, 800_000, index);
        }
    }

    private static void setTransactionLabel(Persistence persistence, Storage storage, Wallet wallet, BlockTransaction blockTransaction, String label) throws Exception {
        blockTransaction.setLabel(label);
        ((DbPersistence)persistence).walletEntryLabelsChanged(new WalletEntryLabelsChangedEvent(wallet, new TransactionEntry(wallet, blockTransaction, Map.of(), Map.of())));
        persistence.updateWallet(storage, wallet);
    }

    private static Map<Sha256Hash, String> getTransactionLabels(Wallet wallet) {
        Map<Sha256Hash, String> labels = new HashMap<>();
        wallet.getTransactions().forEach((txid, blockTransaction) -> labels.put(txid, blockTransaction.getLabel()));

        return labels;
    }

    //Every output must have the transaction it refers to, as a coin cannot be spent without it
    private static void assertStoredTransactions(File walletFile, Map<Sha256Hash, String> expectedLabels) throws Exception {
        Assertions.assertEquals(expectedLabels.size(), countRows(walletFile, "wallet_master.blockTransaction"));
        Storage verified = new Storage(PersistenceType.DB, walletFile);
        try {
            Wallet loaded = verified.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(expectedLabels, getTransactionLabels(loaded));
            Assertions.assertEquals(expectedLabels.keySet(), loaded.getWalletTxos().entrySet().stream()
                    .filter(entry -> entry.getValue().getWallet() == loaded).map(entry -> entry.getKey().getHash()).collect(Collectors.toSet()));
            loaded.getTransactions().forEach((txid, blockTransaction) -> Assertions.assertEquals(txid, blockTransaction.getTransaction().getTxId()));
        } finally {
            verified.closeAndWait();
        }
    }

    private static Map<Sha256Hash, Long> getTransactionIds(File walletFile) throws Exception {
        Map<Sha256Hash, Long> ids = new HashMap<>();
        try(Connection connection = openDatabase(walletFile); Statement statement = connection.createStatement();
            ResultSet rs = statement.executeQuery("select txid, id from wallet_master.blockTransaction")) {
            while(rs.next()) {
                ids.put(Sha256Hash.wrap(rs.getBytes(1)), rs.getLong(2));
            }
        }

        return ids;
    }

    @Test
    public void storedTransactionsAreUpdatedInPlace() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = createStorage(persistence, "Updated");
        Wallet wallet = createReceivingWallet("Updated");
        storage.saveWallet(wallet);
        receivePayments(persistence, storage, wallet, 0, 3);
        storage.closeAndWait();
        Map<Sha256Hash, Long> ids = getTransactionIds(storage.getWalletFile());
        Assertions.assertEquals(3, ids.size());

        //Two of the transactions are retrieved again in another block, and a new one is stored and then stored again
        Persistence reopenedPersistence = PersistenceType.DB.getInstance();
        Storage reopened = new Storage(reopenedPersistence, storage.getWalletFile());
        Map<Sha256Hash, Integer> heights = new HashMap<>();
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            retrievePayment(loaded, 0, 800_001);
            retrievePayment(loaded, 2, 800_001);
            retrievePayment(loaded, 3, 800_001);
            storePayments(reopenedPersistence, reopened, loaded, 800_001, 0, 2, 3);
            storePayments(reopenedPersistence, reopened, loaded, 800_001, 2, 3);
            loaded.getTransactions().forEach((txid, blockTransaction) -> heights.put(txid, blockTransaction.getHeight()));
            Assertions.assertEquals(800_000, heights.get(getPaymentTxid(loaded, 1)));
        } finally {
            reopened.closeAndWait();
        }

        Map<Sha256Hash, Long> updatedIds = getTransactionIds(storage.getWalletFile());
        Assertions.assertEquals(4, countRows(storage.getWalletFile(), "wallet_master.blockTransaction"));
        Assertions.assertEquals(4, updatedIds.size());
        ids.forEach((txid, id) -> Assertions.assertEquals(id, updatedIds.get(txid)));

        Storage verified = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Map<Sha256Hash, Integer> storedHeights = new HashMap<>();
            verified.loadUnencryptedWallet().getWallet().getTransactions().forEach((txid, blockTransaction) -> storedHeights.put(txid, blockTransaction.getHeight()));
            Assertions.assertEquals(heights, storedHeights);
        } finally {
            verified.closeAndWait();
        }
    }

    @Test
    public void transactionLabelSetBeforeTheTransactionIsStoredIsKept() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = createStorage(persistence, "Labels");
        Wallet wallet = createReceivingWallet("Labels");
        storage.saveWallet(wallet);
        retrievePayment(wallet, 2, 800_000);
        receivePayments(persistence, storage, wallet, 0, 2);

        setTransactionLabel(persistence, storage, wallet, wallet.getTransactions().get(getPaymentTxid(wallet, 2)), "Early");
        setTransactionLabel(persistence, storage, wallet, wallet.getTransactions().get(getPaymentTxid(wallet, 1)), "Stored");
        storePayments(persistence, storage, wallet, 800_000, 2);
        storage.closeAndWait();

        Map<Sha256Hash, String> expected = new HashMap<>();
        expected.put(getPaymentTxid(wallet, 0), null);
        expected.put(getPaymentTxid(wallet, 1), "Stored");
        expected.put(getPaymentTxid(wallet, 2), "Early");
        assertStoredTransactions(storage.getWalletFile(), expected);
    }

    @Test
    public void transactionLabelsAreStoredWithTheirTransactions() throws Exception {
        assertTransactionLabelsStored(false);
    }

    /**
     * A copy of a wallet shares its transactions, which are given the ids of their rows in any other file the copy is saved to
     */
    @Test
    public void transactionLabelsAreStoredWithTheirTransactionsAfterACopyIsSaved() throws Exception {
        assertTransactionLabelsStored(true);
    }

    private void assertTransactionLabelsStored(boolean saveCopy) throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = createStorage(persistence, "Labels");
        Wallet wallet = createReceivingWallet("Labels");
        storage.saveWallet(wallet);
        receivePayments(persistence, storage, wallet, 0, 12);
        for(int index = 0; index < 12; index++) {
            setTransactionLabel(persistence, storage, wallet, wallet.getTransactions().get(getPaymentTxid(wallet, index)), "Payment " + index);
        }
        storage.closeAndWait();

        Persistence reopenedPersistence = PersistenceType.DB.getInstance();
        Storage reopened = new Storage(reopenedPersistence, storage.getWalletFile());
        Map<Sha256Hash, String> expected;
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            if(saveCopy) {
                saveCopy(loaded);
            }
            //The labels of the rest are to be left as they are
            for(int index = 0; index < 12; index += 2) {
                setTransactionLabel(reopenedPersistence, reopened, loaded, loaded.getTransactions().get(getPaymentTxid(loaded, index)), "Edited " + index);
            }
            expected = getTransactionLabels(loaded);
            Assertions.assertEquals(12, new HashSet<>(expected.values()).size());
        } finally {
            reopened.closeAndWait();
        }
        assertStoredTransactions(storage.getWalletFile(), expected);
    }

    @Test
    public void transactionsRetrievedByARefreshAreStored() throws Exception {
        for(int stored : new int[] {0, 2, 12}) {
            assertRetrievedTransactionsStored("Refreshed" + stored, stored, false);
        }
    }

    @Test
    public void transactionsRetrievedByARefreshAreStoredWhenACopyIsSavedDuringIt() throws Exception {
        for(int stored : new int[] {0, 2, 12}) {
            assertRetrievedTransactionsStored("Refreshed" + stored, stored, true);
        }
    }

    private void assertRetrievedTransactionsStored(String walletName, int stored, boolean saveCopy) throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = createStorage(persistence, walletName);
        Wallet wallet = createReceivingWallet(walletName);
        storage.saveWallet(wallet);
        receivePayments(persistence, storage, wallet, 0, stored);
        for(int index = 0; index < stored; index++) {
            setTransactionLabel(persistence, storage, wallet, wallet.getTransactions().get(getPaymentTxid(wallet, index)), "Payment " + index);
        }
        storage.closeAndWait();

        Persistence reopenedPersistence = PersistenceType.DB.getInstance();
        Storage reopened = new Storage(reopenedPersistence, storage.getWalletFile());
        Map<Sha256Hash, String> expected;
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            for(int index = stored; index < stored + 5; index++) {
                retrievePayment(loaded, index, 800_000);
            }
            if(saveCopy) {
                saveCopy(loaded);
            }
            storePayments(reopenedPersistence, reopened, loaded, 800_000, IntStream.range(stored, stored + 5).toArray());
            expected = getTransactionLabels(loaded);
            Assertions.assertEquals(stored + 5, expected.size());
        } finally {
            reopened.closeAndWait();
        }
        assertStoredTransactions(storage.getWalletFile(), expected);
    }

    @Test
    public void historyRetrievedAgainAfterItIsClearedIsStored() throws Exception {
        assertClearedHistoryStoredAgain(false);
    }

    @Test
    public void historyRetrievedAgainAfterItIsClearedIsStoredWhenACopyIsSavedDuringIt() throws Exception {
        assertClearedHistoryStoredAgain(true);
    }

    private void assertClearedHistoryStoredAgain(boolean saveCopy) throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = createStorage(persistence, "Cleared");
        Wallet wallet = createReceivingWallet("Cleared");
        storage.saveWallet(wallet);
        receivePayments(persistence, storage, wallet, 0, 8);
        for(int index = 0; index < 8; index++) {
            setTransactionLabel(persistence, storage, wallet, wallet.getTransactions().get(getPaymentTxid(wallet, index)), "Payment " + index);
        }
        storage.closeAndWait();
        Map<Sha256Hash, String> expected = getTransactionLabels(wallet);

        Persistence reopenedPersistence = PersistenceType.DB.getInstance();
        Storage reopened = new Storage(reopenedPersistence, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            Assertions.assertEquals(expected, getTransactionLabels(loaded));
            Wallet pastWallet = loaded.copy();
            loaded.clearHistory();
            ((DbPersistence)reopenedPersistence).walletHistoryCleared(new WalletHistoryClearedEvent(loaded, pastWallet, reopened.getWalletId(loaded)));
            reopenedPersistence.updateWallet(reopened, loaded);
            for(int index = 0; index < 8; index++) {
                retrievePayment(loaded, index, 800_000);
            }
            if(saveCopy) {
                saveCopy(loaded);
            }
            storePayments(reopenedPersistence, reopened, loaded, 800_000, IntStream.range(0, 8).toArray());
        } finally {
            reopened.closeAndWait();
        }
        assertStoredTransactions(storage.getWalletFile(), expected);
    }

    @Test
    public void savedCopyOfAWalletIsComplete() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = createStorage(persistence, "Original");
        Wallet wallet = createSeedWallet("Original");
        wallet.setStoredBlockHeight(900_000);
        wallet.setWalletConfig(new WalletConfig(new byte[] {1, 2, 3}, true, true));
        wallet.getWalletTables().put(TableType.UTXOS, new WalletTable(TableType.UTXOS, new Double[] {100.0, 200.0}, 1, SortDirection.ASCENDING));
        Wallet account = wallet.addChildWallet(StandardAccount.ACCOUNT_1);
        account.setStoredBlockHeight(900_000);
        storage.saveWallet(wallet);
        storage.saveWallet(account);
        for(Wallet receivingWallet : List.of(wallet, account)) {
            receivePayments(persistence, storage, receivingWallet, 0, 6);
            for(int index = 0; index < 6; index++) {
                setTransactionLabel(persistence, storage, receivingWallet, receivingWallet.getTransactions().get(getPaymentTxid(receivingWallet, index)),
                        receivingWallet.getName() + " " + index);
            }
        }

        storage.closeAndWait();

        Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
        File copyFile;
        try {
            copyFile = saveCopy(reopened.loadUnencryptedWallet().getWallet());
        } finally {
            reopened.closeAndWait();
        }

        for(File walletFile : List.of(storage.getWalletFile(), copyFile)) {
            Storage verified = new Storage(PersistenceType.DB, walletFile);
            try {
                Wallet loaded = verified.loadUnencryptedWallet().getWallet();
                Wallet loadedAccount = loaded.getChildWallets().getFirst();
                Assertions.assertEquals(getTransactionLabels(wallet), getTransactionLabels(loaded));
                Assertions.assertEquals(getTransactionLabels(account), getTransactionLabels(loadedAccount));
                Assertions.assertEquals(6, loaded.getWalletTxos().size());
                Assertions.assertEquals(6, loadedAccount.getWalletTxos().size());
                Assertions.assertArrayEquals(new Double[] {100.0, 200.0}, loaded.getWalletTable(TableType.UTXOS).getWidths());
                Assertions.assertArrayEquals(new byte[] {1, 2, 3}, loaded.getWalletConfig().getIconData());
                Assertions.assertTrue(loaded.getWalletConfig().isUsePayNym());
            } finally {
                verified.closeAndWait();
            }
        }
    }

    @Test
    public void walletTableChangesAreStored() throws Exception {
        assertWalletTableChangesStored(false);
    }

    @Test
    public void walletTableChangesAreStoredAfterACopyIsSaved() throws Exception {
        assertWalletTableChangesStored(true);
    }

    private void assertWalletTableChangesStored(boolean saveCopy) throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = createStorage(persistence, "Tables");
        Wallet wallet = createWallet("Tables");
        wallet.getWalletTables().put(TableType.TRANSACTIONS, new WalletTable(TableType.TRANSACTIONS, new Double[] {100.0}, 0, SortDirection.DESCENDING));
        wallet.getWalletTables().put(TableType.UTXOS, new WalletTable(TableType.UTXOS, new Double[] {200.0}, 0, SortDirection.DESCENDING));
        storage.saveWallet(wallet);

        //One table has a row to update, and the other is stored for the first time
        WalletTable changedTable = new WalletTable(TableType.UTXOS, new Double[] {250.0}, 1, SortDirection.ASCENDING);
        WalletTable addedTable = new WalletTable(TableType.RECEIVE_ADDRESSES, new Double[] {300.0}, 0, SortDirection.ASCENDING);
        for(WalletTable walletTable : List.of(changedTable, addedTable)) {
            wallet.getWalletTables().put(walletTable.getTableType(), walletTable);
        }
        if(saveCopy) {
            saveCopy(wallet);
        }
        for(WalletTable walletTable : List.of(changedTable, addedTable)) {
            ((DbPersistence)persistence).walletTableChanged(new WalletTableChangedEvent(wallet, walletTable));
            persistence.updateWallet(storage, wallet);
        }
        storage.closeAndWait();

        Assertions.assertEquals(3, countRows(storage.getWalletFile(), "wallet_master.walletTable"));
        Storage verified = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = verified.loadUnencryptedWallet().getWallet();
            Assertions.assertArrayEquals(new Double[] {100.0}, loaded.getWalletTable(TableType.TRANSACTIONS).getWidths());
            Assertions.assertArrayEquals(new Double[] {250.0}, loaded.getWalletTable(TableType.UTXOS).getWidths());
            Assertions.assertArrayEquals(new Double[] {300.0}, loaded.getWalletTable(TableType.RECEIVE_ADDRESSES).getWidths());
        } finally {
            verified.closeAndWait();
        }
    }

    /**
     * A transaction found through a wallet can be that of one of its nested wallets, which has its own rows
     */
    @Test
    public void labelOfANestedWalletTransactionDoesNotReplaceThoseOfItsMaster() throws Exception {
        Persistence persistence = PersistenceType.DB.getInstance();
        Storage storage = createStorage(persistence, "Master");
        Wallet wallet = createSeedWallet("Master");
        wallet.setStoredBlockHeight(900_000);
        Wallet nested = addNestedWallet(wallet);
        storage.saveWallet(wallet);
        storage.saveWallet(nested);
        receivePayments(persistence, storage, wallet, 0, 3);
        for(int index = 0; index < 3; index++) {
            setTransactionLabel(persistence, storage, wallet, wallet.getTransactions().get(getPaymentTxid(wallet, index)), "Payment " + index);
        }
        receivePayments(persistence, storage, nested, 0, 2);
        Map<Sha256Hash, String> expected = getTransactionLabels(wallet);

        BlockTransaction nestedTransaction = wallet.getWalletTransaction(getPaymentTxid(nested, 1));
        Assertions.assertSame(nested.getTransactions().get(getPaymentTxid(nested, 1)), nestedTransaction);
        setTransactionLabel(persistence, storage, wallet, nestedTransaction, "Contact");
        storage.closeAndWait();

        assertStoredTransactions(storage.getWalletFile(), expected);
    }

    @Test
    public void walletConfigOfAWalletLoadedFromAnotherFileIsStored() throws Exception {
        assertLoadedWalletConfigStored(false);
    }

    @Test
    public void walletConfigChangesOfAWalletLoadedFromAnotherFileAreStored() throws Exception {
        assertLoadedWalletConfigStored(true);
    }

    private void assertLoadedWalletConfigStored(boolean change) throws Exception {
        Storage storage = createStorage(PersistenceType.DB.getInstance(), "Exported");
        Wallet wallet = createWallet("Exported");
        wallet.setWalletConfig(new WalletConfig(new byte[] {1, 2, 3}, true, false));
        storage.saveWallet(wallet);
        storage.closeAndWait();

        //As a wallet file is imported
        Storage exported = new Storage(PersistenceType.DB, storage.getWalletFile());
        Wallet imported = exported.loadUnencryptedWallet().getWallet();
        exported.closeAndWait();
        Persistence importedPersistence = PersistenceType.DB.getInstance();
        Storage importedStorage = createStorage(importedPersistence, "Imported");
        importedStorage.saveWallet(imported);
        if(change) {
            imported.getWalletConfig().setUsePayNym(true);
            ((DbPersistence)importedPersistence).walletConfigChanged(new WalletConfigChangedEvent(imported));
            importedPersistence.updateWallet(importedStorage, imported);
        }
        importedStorage.closeAndWait();

        Assertions.assertEquals(1, countRows(importedStorage.getWalletFile(), "wallet_master.walletConfig"));
        Storage verified = new Storage(PersistenceType.DB, importedStorage.getWalletFile());
        try {
            WalletConfig walletConfig = verified.loadUnencryptedWallet().getWallet().getWalletConfig();
            Assertions.assertArrayEquals(new byte[] {1, 2, 3}, walletConfig.getIconData());
            Assertions.assertEquals(change, walletConfig.isUsePayNym());
        } finally {
            verified.closeAndWait();
        }
    }

    @Test
    public void passwordRemovalDecryptsWalletFile() throws Exception {
        Storage storage = createUnencryptedWallet("Savings");
        setPassword(storage, "pass");
        setPassword(storage, null);
        storage.closeAndWait();

        Assertions.assertTrue(isWalletValid(storage.getWalletFile(), null));
    }
}
