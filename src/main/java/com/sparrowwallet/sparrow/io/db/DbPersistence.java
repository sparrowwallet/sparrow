package com.sparrowwallet.sparrow.io.db;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.IOUtils;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.crypto.Argon2KeyDeriver;
import com.sparrowwallet.drongo.crypto.AsymmetricKeyDeriver;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.crypto.InvalidPasswordException;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.io.*;
import com.sparrowwallet.sparrow.paynym.PayNym;
import com.sparrowwallet.sparrow.wallet.*;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.HikariPool;
import org.apache.commons.lang3.concurrent.BasicThreadFactory;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.h2.api.JavaObjectSerializer;
import org.h2.engine.ConnectionInfo;
import org.h2.engine.Constants;
import org.h2.engine.MetaRecord;
import org.h2.message.DbException;
import org.h2.mvstore.Cursor;
import org.h2.mvstore.DataUtils;
import org.h2.mvstore.MVMap;
import org.h2.mvstore.MVStore;
import org.h2.mvstore.MVStoreException;
import org.h2.mvstore.WriteBuffer;
import org.h2.mvstore.db.ValueDataType;
import org.h2.mvstore.tx.TransactionStore;
import org.h2.mvstore.tx.VersionedValueType;
import org.h2.mvstore.type.BasicDataType;
import org.h2.mvstore.type.DataType;
import org.h2.mvstore.type.LongDataType;
import org.h2.mvstore.type.MetaType;
import org.h2.mvstore.type.StringDataType;
import org.h2.result.RowFactory;
import org.h2.result.SearchRow;
import org.h2.store.fs.FileUtils;
import org.h2.tools.ChangeFileEncryption;
import org.h2.util.JdbcUtils;
import org.h2.value.CompareMode;
import org.h2.value.TypeInfo;
import org.h2.value.Typed;
import org.h2.value.Value;
import org.h2.value.VersionedValue;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.h2.H2DatabasePlugin;
import org.jdbi.v3.core.statement.StatementExceptions;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.regex.Pattern;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class DbPersistence implements Persistence {
    private static final Logger log = LoggerFactory.getLogger(DbPersistence.class);

    static final String DEFAULT_SCHEMA = "PUBLIC";
    private static final String WALLET_SCHEMA_PREFIX = "wallet_";
    private static final String MASTER_SCHEMA = WALLET_SCHEMA_PREFIX + "master";
    private static final byte[] H2_ENCRYPT_HEADER = "H2encrypt\n".getBytes(StandardCharsets.UTF_8);
    private static final int H2_ENCRYPT_SALT_LENGTH_BYTES = 8;
    private static final int SALT_LENGTH_BYTES = 16;
    public static final byte[] HEADER_MAGIC_1 = "SPRW1\n".getBytes(StandardCharsets.UTF_8);
    private static final String H2_USER = "sa";
    private static final String H2_PASSWORD = "";
    public static final String MIGRATION_RESOURCES_DIR = "com/sparrowwallet/sparrow/sql/";
    private static final Pattern JDBC_URL_INJECTION_PATTERN = Pattern.compile(";");
    private static final String H2_META_TABLE_MAP = "table.0";
    private static final Typed[] H2_META_TABLE_COLUMNS = {TypeInfo.TYPE_INTEGER, TypeInfo.TYPE_INTEGER, TypeInfo.TYPE_INTEGER, TypeInfo.TYPE_VARCHAR};
    private static final int H2_META_TABLE_SQL_COLUMN = 3;
    private static final String H2_TYPE_REGISTRY_MAP = "_";
    private static final String H2_PREPARED_TRANSACTIONS_MAP = "openTransactions";
    private static final String H2_TABLE_MAP_PREFIX = "table.";
    private static final String H2_INDEX_MAP_PREFIX = "index.";
    private static final String H2_ROW_DATA_TYPE = "org.h2.mvstore.db.RowDataType$Factory";
    private static final String H2_VALUE_DATA_TYPE = "org.h2.mvstore.db.ValueDataType$Factory";
    private static final String H2_VERSIONED_VALUE_TYPE = "org.h2.mvstore.tx.VersionedValueType$Factory";
    private static final Set<String> VALID_STORE_DATA_TYPES = Set.of(H2_ROW_DATA_TYPE, H2_VALUE_DATA_TYPE, H2_VERSIONED_VALUE_TYPE, "org.h2.mvstore.db.NullValueDataType",
            "org.h2.mvstore.type.LongDataType", "org.h2.mvstore.type.ByteArrayDataType", "org.h2.mvstore.db.LobStorageMap$BlobMeta$Type", "org.h2.mvstore.db.LobStorageMap$BlobReference$Type");
    private static final int MAX_DATA_TYPE_NAME_LENGTH = 256;
    private static final String DDL_NAME = "(?:\"[^\"]*+\"|U&\"(?:[^\"\\\\]|\\\\\\\\|\\\\(?!00[2-6]|007[0-9a-eA-E])[0-9a-fA-F]{4}|\\\\\\+(?:0[1-9a-fA-F]|10)[0-9a-fA-F]{4})*+\")";
    private static final String DDL_OBJECT = DDL_NAME + "\\." + DDL_NAME;
    private static final String DDL_COLUMNS = "\\(" + DDL_NAME + "(?:, " + DDL_NAME + ")*+\\)";
    private static final String DDL_INDEX_COLUMNS = "\\(" + DDL_NAME + "(?: NULLS FIRST)?(?:, " + DDL_NAME + "(?: NULLS FIRST)?)*+\\)";
    private static final String DDL_TYPE = "(?:INTEGER|BIGINT|BOOLEAN|TIMESTAMP|DOUBLE PRECISION ARRAY|BINARY\\(\\d+\\)|(?:CHARACTER|BINARY) VARYING(?:\\(\\d+\\))?)";
    private static final String DDL_COLUMN = DDL_NAME + " " + DDL_TYPE + "(?: DEFAULT (?:\\d+|CURRENT_TIMESTAMP)| GENERATED BY DEFAULT AS IDENTITY SEQUENCE " + DDL_OBJECT + ")?"
            + "(?: SELECTIVITY \\d+)?(?: NOT NULL)?";
    private static final String DDL_CONSTRAINT = "ALTER TABLE " + DDL_OBJECT + " ADD CONSTRAINT " + DDL_OBJECT;
    private static final Pattern VALID_SCHEMA_DDL_PATTERN = Pattern.compile("SET CREATE_BUILD \\d+"
            + "|CREATE USER IF NOT EXISTS " + DDL_NAME + " SALT '[0-9a-f]*' HASH '[0-9a-f]*' ADMIN"
            + "|CREATE SCHEMA IF NOT EXISTS " + DDL_NAME + " AUTHORIZATION " + DDL_NAME
            + "|CREATE SEQUENCE " + DDL_OBJECT + " START WITH \\d+(?: RESTART WITH \\d+)? BELONGS_TO_TABLE"
            + "|CREATE CACHED TABLE " + DDL_OBJECT + "\\(\n    " + DDL_COLUMN + "(?:,\n    " + DDL_COLUMN + ")*+\n\\)"
            + "|CREATE (?:PRIMARY KEY|(?:UNIQUE )?INDEX) " + DDL_OBJECT + " ON " + DDL_OBJECT + DDL_INDEX_COLUMNS
            + "|" + DDL_CONSTRAINT + " (?:PRIMARY KEY|UNIQUE)" + DDL_COLUMNS + "(?: INDEX " + DDL_OBJECT + ")?"
            + "|" + DDL_CONSTRAINT + " FOREIGN KEY" + DDL_COLUMNS + "(?: INDEX " + DDL_OBJECT + ")? REFERENCES " + DDL_OBJECT + DDL_COLUMNS + " NOCHECK");
    private static final Map<String, String> VALID_COLUMN_DEFAULTS = Map.of("UTXOMIXDATA.MIXESDONE", "0", "FLYWAY_SCHEMA_HISTORY.INSTALLED_ON", "CURRENT_TIMESTAMP");
    private static final String H2_BASE_TABLE_CLASS = "org.h2.mvstore.db.MVTable";
    private static final String H2_ALLOWED_CLASSES_PROPERTY = "h2.allowedClasses";
    private static final String H2_NO_ALLOWED_CLASSES = "com.sparrowwallet.sparrow.NONE";

    static {
        System.setProperty(H2_ALLOWED_CLASSES_PROPERTY, H2_NO_ALLOWED_CLASSES);
        JdbcUtils.serializer = new NoDeserializationSerializer();
        MetaRecord.setStatementFilter(statement -> statement != null && VALID_SCHEMA_DDL_PATTERN.matcher(statement).matches());
    }

    private HikariDataSource dataSource;
    private AsymmetricKeyDeriver keyDeriver;

    private Wallet masterWallet;
    private final Map<Wallet, DirtyPersistables> dirtyPersistablesMap = new HashMap<>();
    private final Map<Wallet, List<Keystore>> encryptionKeystoresMap = new HashMap<>();     //must match the password of the file, which all its wallets share
    private ExecutorService updateExecutor;
    private volatile ECKey passwordFailureKey;  //the storage key a failed password change was last reported for by the update thread

    public DbPersistence() {
        EventManager.get().register(this);
    }

    @Override
    public WalletAndKey loadWallet(Storage storage) throws IOException, StorageException {
        return loadWallet(storage, null, null);
    }

    @Override
    public WalletAndKey loadWallet(Storage storage, CharSequence password) throws IOException, StorageException {
        return loadWallet(storage, password, null);
    }

    @Override
    public WalletAndKey loadWallet(Storage storage, CharSequence password, ECKey alreadyDerivedKey) throws IOException, StorageException {
        ECKey encryptionKey = getEncryptionKey(password, storage.getWalletFile(), alreadyDerivedKey);

        try {
            validateFile(storage, encryptionKey);
            migrate(storage, MASTER_SCHEMA, encryptionKey);

            Set<Sha256Hash> removedTxids = new HashSet<>();
            Jdbi jdbi = getJdbi(storage, getFilePassword(encryptionKey));
            masterWallet = jdbi.withHandle(handle -> {
                WalletDao walletDao = handle.attach(WalletDao.class);
                return walletDao.getMainWallet(MASTER_SCHEMA, getWalletName(storage.getWalletFile(), null), removedTxids);
            });

            if(masterWallet == null) {
                throw new StorageException("The wallet file was corrupted. Check the backups folder for previous copies.");
            }

            List<String> skippedAccounts = new ArrayList<>();
            Map<WalletAndKey, Storage> childWallets = loadChildWallets(storage, masterWallet, encryptionKey, removedTxids, skippedAccounts);
            validateFile(storage, encryptionKey);
            masterWallet.setChildWallets(childWallets.keySet().stream().map(WalletAndKey::getWallet).collect(Collectors.toList()));

            //The rate recorded for an unconfirmed transaction as it was first seen is not kept once no wallet in the file holds the transaction
            List<FiatRate.Key> unusedRates = masterWallet.getFiatRates().entrySet().stream().filter(entry -> entry.getValue().source() == FiatRate.Source.RECORDED
                    && removedTxids.contains(entry.getKey().txid()) && !masterWallet.getTransactions().containsKey(entry.getKey().txid())
                    && masterWallet.getChildWallets().stream().noneMatch(wallet -> wallet.getTransactions().containsKey(entry.getKey().txid()))).map(Map.Entry::getKey).toList();
            if(!unusedRates.isEmpty()) {
                unusedRates.forEach(masterWallet.getFiatRates()::remove);
                jdbi.useHandle(handle -> {
                    WalletDao walletDao = handle.attach(WalletDao.class);
                    try {
                        walletDao.setSchema(MASTER_SCHEMA);
                        FiatRateDao fiatRateDao = handle.attach(FiatRateDao.class);
                        unusedRates.forEach(key -> fiatRateDao.addOrUpdate(key, null));
                    } finally {
                        walletDao.setSchema(DEFAULT_SCHEMA);
                    }
                });
            }

            createUpdateExecutor(masterWallet);

            if(!skippedAccounts.isEmpty()) {
                EventManager.get().post(new WalletAccountsSkippedEvent(masterWallet, skippedAccounts));
            }

            return new WalletAndKey(masterWallet, encryptionKey, keyDeriver, childWallets);
        } catch(StorageException | RuntimeException e) {
            closeDataSource();
            throw e;
        }
    }

    private Map<WalletAndKey, Storage> loadChildWallets(Storage storage, Wallet masterWallet, ECKey encryptionKey, Set<Sha256Hash> removedTxids,
                                                        List<String> skippedAccounts) throws StorageException {
        Jdbi jdbi = getJdbi(storage, getFilePassword(encryptionKey));
        List<String> schemas = jdbi.withHandle(handle -> {
           return handle.createQuery("show schemas").mapTo(String.class).list();
        });

        List<String> childSchemas = schemas.stream().filter(schema -> schema.startsWith(WALLET_SCHEMA_PREFIX) && !schema.equals(MASTER_SCHEMA)).collect(Collectors.toList());
        //Queried once for all schemas, since the cost of a query here grows with the whole file
        Map<String, Set<String>> schemaTables = childSchemas.isEmpty() ? Collections.emptyMap() : getSchemaTables(jdbi);

        Map<WalletAndKey, Storage> childWallets = new TreeMap<>();
        Set<String> unsavedNestedNames = new HashSet<>();
        for(String schema : childSchemas) {
            //An account that was not completely saved has no wallet to load, and may not be able to be migrated. The other wallets in the file are unaffected
            boolean saved = schemaTables.getOrDefault(schema, Collections.emptySet()).contains("wallet")
                    && jdbi.withHandle(handle -> handle.attach(WalletDao.class).hasMainWallet(schema));
            if(saved) {
                migrate(storage, schema, encryptionKey);
                //Saving an account again removes its tables one at a time, so once migrated it may have a wallet and still not have all of the tables the master wallet has
                Set<String> masterTables = schemaTables.get(MASTER_SCHEMA);
                saved = schemaTables.get(schema).containsAll(masterTables) || getSchemaTables(jdbi).get(schema).containsAll(masterTables);
            }

            String childName = schema.substring(WALLET_SCHEMA_PREFIX.length());
            if(saved) {
                Jdbi childJdbi = getJdbi(storage, getFilePassword(encryptionKey));
                Wallet wallet = childJdbi.withHandle(handle -> {
                    WalletDao walletDao = handle.attach(WalletDao.class);
                    Wallet childWallet = walletDao.getMainWallet(schema, null, removedTxids);
                    childWallet.setName(childName);
                    childWallet.setMasterWallet(masterWallet);
                    return childWallet;
                });
                childWallets.put(new WalletAndKey(wallet, encryptionKey, keyDeriver, Collections.emptyMap()), storage);
            } else if(supportsNestedWallets(masterWallet) && getNestedPaymentCode(childName) != null) {
                unsavedNestedNames.add(childName);
            } else {
                log.warn("Not loading account " + childName + " as it was not completely saved");
                skippedAccounts.add(childName);
            }
        }

        if(supportsNestedWallets(masterWallet)) {
            List<Wallet> nestedWallets = childWallets.keySet().stream().map(WalletAndKey::getWallet).filter(Wallet::isNested)
                    .filter(wallet -> wallet.getKeystores().getFirst().getExternalPaymentCode() != null).toList();
            for(Wallet nestedWallet : getMissingNestedWallets(masterWallet, nestedWallets, unsavedNestedNames)) {
                log.warn("Restoring a " + nestedWallet.getScriptType().getName() + " wallet of a contact as it was not completely saved");
                try {
                    cleanAndAddWallet(storage, nestedWallet, getFilePassword(encryptionKey));
                } catch(StorageException | RuntimeException e) {
                    log.error("Error saving restored wallet", e);
                }
                childWallets.put(new WalletAndKey(nestedWallet, encryptionKey, keyDeriver, Collections.emptyMap()), storage);
            }
        }

        return childWallets;
    }

    private static boolean supportsNestedWallets(Wallet masterWallet) {
        return masterWallet.getPolicyType() == PolicyType.SINGLE_HD && PaymentCode.SEGWIT_SCRIPT_TYPES.contains(masterWallet.getScriptType())
                && (masterWallet.getNetwork() == null || masterWallet.getNetwork() == Network.getCanonical());
    }

    private static PaymentCode getNestedPaymentCode(String walletName) {
        for(ScriptType scriptType : PaymentCode.SEGWIT_SCRIPT_TYPES) {
            if(walletName.startsWith(scriptType + "-")) {
                try {
                    PaymentCode paymentCode = new PaymentCode(walletName.substring((scriptType + "-").length()));
                    return paymentCode.isValid() ? paymentCode : null;
                } catch(Exception e) {
                    return null;
                }
            }
        }

        return null;
    }

    /**
     * A nested wallet is stored without keys or anything else not known from its name and the master wallet, so one that was not completely saved can be created again.
     * A contact is given a nested wallet for every script type, except in a legacy wallet where one that cannot receive to segwit addresses is given a legacy wallet only.
     * As this is only known from PayNym, a contact there with nothing but a legacy wallet is given the others only if that was not completely saved and PayNym is not used.
     */
    private static List<Wallet> getMissingNestedWallets(Wallet masterWallet, List<Wallet> nestedWallets, Set<String> unsavedNestedNames) {
        Map<PaymentCode, String> nymNames = new LinkedHashMap<>();
        nestedWallets.forEach(nestedWallet -> nymNames.putIfAbsent(nestedWallet.getKeystores().getFirst().getExternalPaymentCode(), PayNym.getNymName(nestedWallet)));
        unsavedNestedNames.stream().map(DbPersistence::getNestedPaymentCode).forEach(paymentCode -> nymNames.putIfAbsent(paymentCode, null));
        Set<String> nestedNames = nestedWallets.stream().map(Wallet::getName).collect(Collectors.toSet());

        List<Wallet> missingWallets = new ArrayList<>();
        for(PaymentCode paymentCode : nymNames.keySet()) {
            String nymName = nymNames.get(paymentCode) == null ? paymentCode.toAbbreviatedString() : nymNames.get(paymentCode);
            List<ScriptType> missingTypes = PaymentCode.SEGWIT_SCRIPT_TYPES.stream().filter(scriptType -> !nestedNames.contains(scriptType + "-" + paymentCode)).toList();
            boolean legacyOnly = masterWallet.getScriptType() == ScriptType.P2PKH && PaymentCode.SEGWIT_SCRIPT_TYPES.stream().filter(scriptType -> scriptType != ScriptType.P2PKH)
                    .map(scriptType -> scriptType + "-" + paymentCode).noneMatch(name -> nestedNames.contains(name) || unsavedNestedNames.contains(name));
            if(legacyOnly && (!missingTypes.contains(ScriptType.P2PKH) || Config.get().isUsePayNym())) {
                missingTypes = missingTypes.stream().filter(scriptType -> scriptType == ScriptType.P2PKH).toList();
            }

            for(ScriptType scriptType : missingTypes) {
                missingWallets.add(createNestedWallet(masterWallet, paymentCode, scriptType, nymName + " " + scriptType.getName()));
            }
        }

        return missingWallets;
    }

    //As created by Wallet.addChildWallet, without the keys. These are not stored, and are set from the master wallet once it is opened
    private static Wallet createNestedWallet(Wallet masterWallet, PaymentCode paymentCode, ScriptType scriptType, String label) {
        Wallet nestedWallet = new Wallet(scriptType + "-" + paymentCode);
        nestedWallet.setLabel(label);
        nestedWallet.setPolicyType(PolicyType.SINGLE_HD);
        nestedWallet.setScriptType(scriptType);
        nestedWallet.setGapLimit(5);

        Keystore keystore = new Keystore("BIP47");
        keystore.setSource(KeystoreSource.SW_PAYMENT_CODE);
        keystore.setWalletModel(WalletModel.SPARROW);
        keystore.setKeyDerivation(new KeyDerivation(null, KeyDerivation.getBip47Derivation(masterWallet.getAccountIndex())));
        keystore.setExternalPaymentCode(paymentCode);

        nestedWallet.getKeystores().add(keystore);
        nestedWallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, masterWallet.getScriptType(), nestedWallet.getKeystores(), 1));
        nestedWallet.setMasterWallet(masterWallet);

        return nestedWallet;
    }

    private Map<String, Set<String>> getSchemaTables(Jdbi jdbi) {
        return jdbi.withHandle(handle -> handle.createQuery("SELECT TABLE_SCHEMA, TABLE_NAME FROM INFORMATION_SCHEMA.TABLES")
                .map((rs, _) -> Map.entry(rs.getString(1), rs.getString(2)))
                .collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toSet()))));
    }

    @Override
    public File storeWallet(Storage storage, Wallet wallet) throws IOException, StorageException {
        File walletFile = storage.getWalletFile();
        walletFile = renameToDbFile(walletFile);

        updatePasswordAndAddWallet(storage, walletFile, wallet, null);

        return walletFile;
    }

    @Override
    public File storeWallet(Storage storage, Wallet wallet, ECKey encryptionPubKey) throws IOException, StorageException {
        File walletFile = storage.getWalletFile();
        walletFile = renameToDbFile(walletFile);

        updatePasswordAndAddWallet(storage, walletFile, wallet, encryptionPubKey);

        return walletFile;
    }

    private void updatePasswordAndAddWallet(Storage storage, File walletFile, Wallet wallet, ECKey encryptionPubKey) throws IOException, StorageException {
        boolean opened = (dataSource != null);
        boolean existing = walletFile.exists();
        String existingPassword = getDatasourcePassword();
        String newPassword = getFilePassword(encryptionPubKey);
        updatePassword(storage, newPassword);
        passwordFailureKey = null;

        try {
            cleanAndAddWallet(storage, wallet, newPassword);
            if(newPassword != null && (!opened || !existing)) {
                writeBinaryHeader(walletFile);
            }
        } catch(IOException | StorageException | RuntimeException e) {
            if(opened) {
                //The keystores of the other wallets in the file are still encrypted with its existing password
                try {
                    updatePassword(storage, existingPassword);
                } catch(StorageException | RuntimeException ex) {
                    e.addSuppressed(ex);
                }
            } else {
                //A new wallet is saved again to a new file, which may be given another password
                closeDataSource();
                dataSource = null;
                if(!existing && walletFile.exists() && !IOUtils.secureDelete(walletFile)) {
                    log.warn("Could not delete incomplete wallet file " + walletFile);
                }
            }

            throw e;
        }

        if(updateExecutor != null && !updateExecutor.isShutdown()) {
            //The save writes the keystores of this wallet only, and may have changed the password of the file where an earlier update failed to
            updateExecutor.execute(() -> {
                try {
                    if(isStorageKey(storage.getEncryptionPubKey(), encryptionPubKey) && Objects.equals(getDatasourcePassword(), newPassword)) {
                        updateKeystoreEncryption(storage, newPassword);
                    }
                } catch(Exception e) {
                    log.error("Error updating keystore encryption", e);
                }
            });
        }
    }

    @Override
    public void updateWallet(Storage storage, Wallet wallet) throws StorageException {
        updateWallet(storage, wallet, null);
    }

    @Override
    public void updateWallet(Storage storage, Wallet wallet, ECKey encryptionPubKey) throws StorageException {
        updateExecutor.execute(() -> {
            //An update can wait behind others while the wallet is saved with a password added or removed. The key it was queued with is then
            //no longer the key of the storage, and it leaves the encryption of the file as it finds it
            ECKey storagePubKey = storage.getEncryptionPubKey();
            boolean queuedWithStorageKey = isStorageKey(storagePubKey, encryptionPubKey);
            String newPassword = getFilePassword(encryptionPubKey);
            boolean passwordUpdated = false;

            try {
                String currentPassword = getDatasourcePassword();

                if(!queuedWithStorageKey) {
                    update(storage, wallet, currentPassword);
                } else if(dataSource != null && currentPassword != null && newPassword == null) {
                    //Removing encryption: write data first
                    updateKeystoreEncryption(storage, currentPassword);
                    update(storage, wallet, currentPassword);
                    passwordUpdated = true;
                    updatePassword(storage, newPassword);
                } else {
                    //Adding encryption or no change: change file first
                    passwordUpdated = true;
                    updatePassword(storage, newPassword);
                    updateKeystoreEncryption(storage, newPassword);
                    update(storage, wallet, newPassword);
                }

                if(queuedWithStorageKey) {
                    passwordFailureKey = null;
                    storage.encryptionKeySaved(storagePubKey);
                }
            } catch(Exception e) {
                log.error("Error updating wallet db", e);

                //A password changed without a full save of the wallet reaches the file only here, after the change has been reported as made.
                //Each later update tries the change again, so it is reported once for each password rather than on every attempt
                if(passwordUpdated && !Objects.equals(getDatasourcePassword(), newPassword) && !Objects.equals(storagePubKey, passwordFailureKey)) {
                    passwordFailureKey = storagePubKey;
                    EventManager.get().post(new WalletPasswordChangeFailedEvent(wallet, newPassword == null, e));
                }
            }
        });
    }

    private boolean isStorageKey(ECKey storagePubKey, ECKey encryptionPubKey) {
        return Objects.equals(encryptionPubKey, Storage.NO_PASSWORD_KEY.equals(storagePubKey) ? null : storagePubKey);
    }

    private synchronized void createUpdateExecutor(Wallet masterWallet) {
        if(updateExecutor == null) {
            BasicThreadFactory factory = BasicThreadFactory.builder().namingPattern(masterWallet.getFullName().replace("%", "%%") + "-dbupdater").daemon(true).priority(Thread.NORM_PRIORITY).build();
            updateExecutor = Executors.newSingleThreadExecutor(factory);
        }
    }

    private File renameToDbFile(File walletFile) throws IOException {
        if(!walletFile.getName().endsWith("." + getType().getExtension())) {
            File dbFile = new File(walletFile.getParentFile(), walletFile.getName() + "." + getType().getExtension());
            if(walletFile.exists()) {
                if(!walletFile.renameTo(dbFile)) {
                    throw new IOException("Could not rename " + walletFile.getName() + " to " + dbFile.getName());
                }
            }

            return dbFile;
        }

        return walletFile;
    }

    //Writes the changed keystore encryption of every wallet in the file, as a wallet left with its previous encryption cannot be opened with the password of the file
    private void updateKeystoreEncryption(Storage storage, String password) throws StorageException {
        //A wallet replaced by a full save was written by it, with keystores that may since have been encrypted with another password
        List<Wallet> wallets = encryptionKeystoresMap.keySet().stream().filter(this::persistsFor).toList();
        if(wallets.isEmpty()) {
            return;
        }

        getJdbi(storage, password).useHandle(handle -> {
            List<String> schemas = handle.createQuery("show schemas").mapTo(String.class).list();
            WalletDao walletDao = handle.attach(WalletDao.class);
            KeystoreDao keystoreDao = handle.attach(KeystoreDao.class);
            try {
                for(Wallet wallet : wallets) {
                    if(schemas.contains(getSchema(wallet))) {
                        walletDao.setSchema(getSchema(wallet));
                        encryptionKeystoresMap.get(wallet).forEach(keystoreDao::updateKeystoreEncryption);
                    }
                    encryptionKeystoresMap.remove(wallet);
                }
            } finally {
                walletDao.setSchema(DEFAULT_SCHEMA);
            }
        });
    }

    private void update(Storage storage, Wallet wallet, String password) throws StorageException {
        DirtyPersistables dirtyPersistables = dirtyPersistablesMap.get(wallet);
        if(dirtyPersistables == null) {
            return;
        }

        log.debug("Updating " + wallet.getFullName() + " on " + Thread.currentThread().getName());
        log.debug(dirtyPersistables.toString());

        Jdbi jdbi = getJdbi(storage, password);
        List<String> schemas = jdbi.withHandle(handle -> {
            return handle.createQuery("show schemas").mapTo(String.class).list();
        });
        if(!schemas.contains(getSchema(wallet))) {
            log.debug("Not persisting update for missing schema " + getSchema(wallet));
            return;
        }

        jdbi.useHandle(handle -> {
            WalletDao walletDao = handle.attach(WalletDao.class);
            try {
                if(dirtyPersistables.deleteAccount && !wallet.isMasterWallet()) {
                    handle.execute("drop schema `" + getSchema(wallet).replace("`", "``") + "` cascade");
                    return;
                }

                walletDao.setSchema(getSchema(wallet));

                if(dirtyPersistables.clearHistory) {
                    WalletNodeDao walletNodeDao = handle.attach(WalletNodeDao.class);
                    BlockTransactionDao blockTransactionDao = handle.attach(BlockTransactionDao.class);
                    DetachedLabelDao detachedLabelDao = handle.attach(DetachedLabelDao.class);
                    detachedLabelDao.clearAndAddAll(wallet);
                    walletNodeDao.clearHistory(wallet);
                    blockTransactionDao.clear(wallet.getId());
                }

                if(!dirtyPersistables.historyNodes.isEmpty()) {
                    WalletNodeDao walletNodeDao = handle.attach(WalletNodeDao.class);
                    BlockTransactionDao blockTransactionDao = handle.attach(BlockTransactionDao.class);
                    Set<Sha256Hash> referencedTxIds = new HashSet<>();
                    for(WalletNode addressNode : dirtyPersistables.historyNodes) {
                        if(addressNode.getId() == null) {
                            WalletNode purposeNode = wallet.getNode(addressNode.getKeyPurpose());
                            if(purposeNode.getId() == null) {
                                long purposeNodeId = walletNodeDao.insertWalletNode(purposeNode.getDerivationPath(), walletNodeDao.truncate(purposeNode.getLabel()),
                                        wallet.getId(), null, null, null);
                                purposeNode.setId(purposeNodeId);
                            }

                            long nodeId = walletNodeDao.insertWalletNode(addressNode.getDerivationPath(), walletNodeDao.truncate(addressNode.getLabel()), wallet.getId(),
                                    purposeNode.getId(), addressNode.getAddressData(), addressNode.getSilentPaymentTweak());
                            addressNode.setId(nodeId);
                        } else if(addressNode.getAddress() != null) {
                            walletNodeDao.updateNodeAddressData(addressNode.getId(), addressNode.getAddressData());
                        }

                        List<BlockTransactionHashIndex> txos = addressNode.getTransactionOutputs().stream().flatMap(txo -> txo.isSpent() ? Stream.of(txo, txo.getSpentBy()) : Stream.of(txo)).collect(Collectors.toList());
                        List<Long> existingIds = txos.stream().map(Persistable::getId).filter(Objects::nonNull).collect(Collectors.toList());
                        referencedTxIds.addAll(txos.stream().map(BlockTransactionHash::getHash).collect(Collectors.toSet()));

                        walletNodeDao.deleteNodeTxosNotInList(addressNode, existingIds.isEmpty() ? List.of(-1L) : existingIds);
                        for(BlockTransactionHashIndex txo : addressNode.getTransactionOutputs()) {
                            walletNodeDao.addOrUpdate(addressNode, txo);
                        }
                    }
                    for(Sha256Hash txid : referencedTxIds) {
                        BlockTransaction blkTx = wallet.getTransactions().get(txid);
                        //May be null for a nested wallet if still updating
                        if(blkTx != null) {
                            blockTransactionDao.addOrUpdate(wallet, txid, blkTx);
                        }
                    }
                    if(!dirtyPersistables.clearHistory) {
                        DetachedLabelDao detachedLabelDao = handle.attach(DetachedLabelDao.class);
                        detachedLabelDao.update(wallet);
                    }
                }

                if(!dirtyPersistables.removedTransactions.isEmpty()) {
                    //A transaction the wallet has since come to hold again stays stored
                    List<byte[]> txids = dirtyPersistables.removedTransactions.stream().filter(txid -> !wallet.getTransactions().containsKey(txid))
                            .map(Sha256Hash::getBytes).toList();
                    if(!txids.isEmpty()) {
                        handle.attach(BlockTransactionDao.class).deleteBlockTransactions(txids, wallet.getId());
                    }
                    if(dirtyPersistables.historyNodes.isEmpty() && !dirtyPersistables.clearHistory) {
                        handle.attach(DetachedLabelDao.class).update(wallet);
                    }
                }

                if(dirtyPersistables.label != null) {
                    walletDao.updateLabel(wallet.getId(), dirtyPersistables.label.length() > Wallet.MAX_LABEL_LENGTH ? dirtyPersistables.label.substring(0, Wallet.MAX_LABEL_LENGTH) : dirtyPersistables.label);
                }

                if(dirtyPersistables.blockHeight != null) {
                    walletDao.updateStoredBlockHeight(wallet.getId(), dirtyPersistables.blockHeight);
                }

                if(dirtyPersistables.gapLimit != null) {
                    walletDao.updateGapLimit(wallet.getId(), dirtyPersistables.gapLimit);
                }

                if(dirtyPersistables.watchLast != null) {
                    walletDao.updateWatchLast(wallet.getId(), dirtyPersistables.watchLast);
                }

                if(!dirtyPersistables.labelEntries.isEmpty()) {
                    BlockTransactionDao blockTransactionDao = handle.attach(BlockTransactionDao.class);
                    WalletNodeDao walletNodeDao = handle.attach(WalletNodeDao.class);
                    for(Entry entry : dirtyPersistables.labelEntries) {
                        if(entry instanceof TransactionEntry) {
                            blockTransactionDao.updateLabel(((TransactionEntry)entry).getBlockTransaction().getHash().getBytes(), blockTransactionDao.truncate(entry.getLabel()));
                        } else if(entry instanceof NodeEntry) {
                            WalletNode addressNode = ((NodeEntry)entry).getNode();
                            if(addressNode.getId() == null) {
                                WalletNode purposeNode = wallet.getNode(addressNode.getKeyPurpose());
                                if(purposeNode.getId() == null) {
                                    long purposeNodeId = walletNodeDao.insertWalletNode(purposeNode.getDerivationPath(), walletNodeDao.truncate(purposeNode.getLabel()),
                                            wallet.getId(), null, null, null);
                                    purposeNode.setId(purposeNodeId);
                                }

                                long nodeId = walletNodeDao.insertWalletNode(addressNode.getDerivationPath(), walletNodeDao.truncate(addressNode.getLabel()), wallet.getId(),
                                        purposeNode.getId(), addressNode.getAddressData(), addressNode.getSilentPaymentTweak());
                                addressNode.setId(nodeId);
                            } else if(addressNode.getAddress() != null) {
                                walletNodeDao.updateNodeAddressData(addressNode.getId(), addressNode.getAddressData());
                            }

                            walletNodeDao.updateNodeLabel(addressNode.getId(), walletNodeDao.truncate(entry.getLabel()));
                        } else if(entry instanceof HashIndexEntry && ((HashIndexEntry)entry).getHashIndex().getId() != null) {
                            walletNodeDao.updateTxoLabel(((HashIndexEntry)entry).getHashIndex().getId(), walletNodeDao.truncate(entry.getLabel()));
                        }
                    }
                }

                if(!dirtyPersistables.utxoStatuses.isEmpty()) {
                    WalletNodeDao walletNodeDao = handle.attach(WalletNodeDao.class);
                    for(BlockTransactionHashIndex utxo : dirtyPersistables.utxoStatuses) {
                        walletNodeDao.updateTxoStatus(utxo.getId(), utxo.getStatus() == null ? null : utxo.getStatus().ordinal());
                    }
                }

                if(dirtyPersistables.walletConfig) {
                    WalletConfigDao walletConfigDao = handle.attach(WalletConfigDao.class);
                    walletConfigDao.addOrUpdate(wallet, wallet.getWalletConfig());
                }

                if(dirtyPersistables.silentPaymentAddresses) {
                    SilentPaymentAddressDao silentPaymentAddressDao = handle.attach(SilentPaymentAddressDao.class);
                    silentPaymentAddressDao.clearAndAddAll(wallet);
                }

                if(!dirtyPersistables.externalOutputLabels.isEmpty()) {
                    ExternalOutputLabelDao externalOutputLabelDao = handle.attach(ExternalOutputLabelDao.class);
                    for(Map.Entry<HashIndex, String> labelEntry : dirtyPersistables.externalOutputLabels.entrySet()) {
                        externalOutputLabelDao.addOrUpdate(labelEntry.getKey(), labelEntry.getValue());
                    }
                }

                if(!dirtyPersistables.fiatRates.isEmpty()) {
                    FiatRateDao fiatRateDao = handle.attach(FiatRateDao.class);
                    for(Map.Entry<FiatRate.Key, FiatRate> rateEntry : dirtyPersistables.fiatRates.entrySet()) {
                        fiatRateDao.addOrUpdate(rateEntry.getKey(), rateEntry.getValue());
                    }
                }

                if(dirtyPersistables.walletTable != null) {
                    WalletTableDao walletTableDao = handle.attach(WalletTableDao.class);
                    walletTableDao.addOrUpdate(wallet, dirtyPersistables.walletTable.getTableType(), dirtyPersistables.walletTable);
                }

                if(dirtyPersistables.mixConfig) {
                    MixConfigDao mixConfigDao = handle.attach(MixConfigDao.class);
                    mixConfigDao.addOrUpdate(wallet, wallet.getMixConfig());
                }

                if(!dirtyPersistables.changedUtxoMixes.isEmpty()) {
                    UtxoMixDataDao utxoMixDataDao = handle.attach(UtxoMixDataDao.class);
                    for(Map.Entry<Sha256Hash, UtxoMixData> utxoMixDataEntry : dirtyPersistables.changedUtxoMixes.entrySet()) {
                        utxoMixDataDao.addOrUpdate(wallet, utxoMixDataEntry.getKey(), utxoMixDataEntry.getValue());
                    }
                }

                if(!dirtyPersistables.removedUtxoMixes.isEmpty()) {
                    UtxoMixDataDao utxoMixDataDao = handle.attach(UtxoMixDataDao.class);
                    List<Long> ids = dirtyPersistables.removedUtxoMixes.values().stream().map(Persistable::getId).filter(Objects::nonNull).collect(Collectors.toList());
                    utxoMixDataDao.deleteUtxoMixData(ids);
                }

                if(!dirtyPersistables.labelKeystores.isEmpty()) {
                    KeystoreDao keystoreDao = handle.attach(KeystoreDao.class);
                    for(Keystore keystore : dirtyPersistables.labelKeystores) {
                        keystoreDao.updateLabel(keystoreDao.truncate(keystore.getLabel()), keystore.getId());
                    }
                }

                if(!dirtyPersistables.registrationKeystores.isEmpty()) {
                    KeystoreDao keystoreDao = handle.attach(KeystoreDao.class);
                    for(Keystore keystore : dirtyPersistables.registrationKeystores) {
                        keystoreDao.updateDeviceRegistration(keystore.getDeviceRegistration(), keystore.getId());
                    }
                }

                dirtyPersistablesMap.remove(wallet);
            } finally {
                walletDao.setSchema(DEFAULT_SCHEMA);
            }
        });
    }

    private void cleanAndAddWallet(Storage storage, Wallet wallet, String password) throws StorageException {
        String schema = getSchema(wallet);
        cleanAndMigrate(storage, schema, password);

        Jdbi jdbi = getJdbi(storage, password);
        jdbi.useHandle(handle -> {
            WalletDao walletDao = handle.attach(WalletDao.class);
            //The rest is left out of the transaction, as the previous wallet has already been removed and its seed should be back in the file as soon as possible
            handle.useTransaction(_ -> walletDao.addWalletKeystores(schema, wallet));
            walletDao.addWalletData(schema, wallet);
        });

        if(wallet.isMasterWallet()) {
            masterWallet = wallet;
            createUpdateExecutor(masterWallet);
        }
    }

    private void validateStore(File walletFile, String filePassword) throws StorageException {
        if(!walletFile.exists()) {
            return;
        }

        boolean storeOpened = false;
        List<String> schemaDdl = null;
        try {
            try(MVStore store = openValidationStore(walletFile, filePassword)) {
                storeOpened = true;
                if(store.hasData(H2_PREPARED_TRANSACTIONS_MAP)) {
                    throw new StorageException("This is not a valid wallet file.\n\nWallet file contains unexpected database objects.");
                }

                if(store.hasMap(H2_TYPE_REGISTRY_MAP)) {
                    MVMap<String, String> typeRegistry = store.openMap(H2_TYPE_REGISTRY_MAP, new MVMap.Builder<String, String>().keyType(StringDataType.INSTANCE).valueType(new DataTypeNames()));
                    Cursor<String, String> registryCursor = typeRegistry.cursor(null);
                    while(registryCursor.hasNext()) {
                        registryCursor.next();
                    }
                }
            }

            try(MVStore store = openValidationStore(walletFile, filePassword)) {
                if(store.getMapNames().contains(H2_META_TABLE_MAP)) {
                    int metaTableId = DataUtils.parseHexInt(store.getMetaMap().get(DataUtils.META_NAME + H2_META_TABLE_MAP));
                    UndoRecords undoRecords = null;
                    for(String mapName : new ArrayList<>(store.getMapNames())) {
                        if(mapName.startsWith(TransactionStore.UNDO_LOG_NAME_PREFIX) && store.hasData(mapName)) {
                            if(undoRecords == null) {
                                undoRecords = new UndoRecords(store);
                            }
                            Cursor<Long, Integer> undoCursor = store.openMap(mapName, new MVMap.Builder<Long, Integer>().keyType(LongDataType.INSTANCE).valueType(undoRecords)).cursor(null);
                            while(undoCursor.hasNext()) {
                                undoCursor.next();
                            }
                        }
                    }

                    DataType<?> keyType;
                    DataType<?> valueType;
                    if(undoRecords != null && undoRecords.mapIds.contains(metaTableId)) {
                        keyType = undoRecords.getKeyType(metaTableId);
                        valueType = undoRecords.getValueType(metaTableId);
                    } else {
                        RowFactory rowFactory = RowFactory.getDefaultRowFactory().createRowFactory(null, CompareMode.getInstance(null, 0), null, H2_META_TABLE_COLUMNS, null, false);
                        keyType = LongDataType.INSTANCE;
                        valueType = new VersionedValueType<>(rowFactory.getRowDataType());
                    }
                    @SuppressWarnings("unchecked")
                    MVMap.Builder<Long, VersionedValue<?>> metaTableBuilder = new MVMap.Builder<Long, VersionedValue<?>>().keyType((DataType<Long>)keyType).valueType((DataType<VersionedValue<?>>)valueType);
                    MVMap<Long, VersionedValue<?>> metaTable = store.openMap(H2_META_TABLE_MAP, metaTableBuilder);
                    List<String> statements = new ArrayList<>();
                    Cursor<Long, VersionedValue<?>> cursor = metaTable.cursor(null);
                    while(cursor.hasNext()) {
                        cursor.next();
                        for(Object value : Arrays.asList(cursor.getValue().getCurrentValue(), cursor.getValue().getCommittedValue())) {
                            if(value != null) {
                                Value sql = ((SearchRow)value).getValue(H2_META_TABLE_SQL_COLUMN);
                                statements.add(sql != null && sql.getValueType() == Value.VARCHAR ? sql.getString() : null);
                            }
                        }
                    }

                    schemaDdl = statements;
                }
            }
        } catch(MVStoreException e) {
            if(schemaDdl != null) {
                log.warn("Error closing wallet file store after validation", e);
            } else if(!storeOpened) {
                log.debug("Could not open wallet file store for validation, deferring to standard open", e);
                return;
            } else {
                log.error("Error validating wallet file", e);
                throw new StorageException("This is not a valid wallet file.\n\nWallet file could not be validated.");
            }
        } catch(RuntimeException e) {
            log.error("Error validating wallet file", e);
            throw new StorageException("This is not a valid wallet file.\n\nWallet file could not be validated.");
        }

        if(schemaDdl == null) {
            throw new StorageException("This is not a valid wallet file.\n\nWallet file could not be validated.");
        }

        for(String statement : schemaDdl) {
            if(statement == null || !VALID_SCHEMA_DDL_PATTERN.matcher(statement).matches()) {
                String loggedStatement = statement == null ? null : statement.replaceAll("'[^']*'", "'?'");
                log.error("Wallet file contains unexpected statement: " + (loggedStatement != null && loggedStatement.length() > 1000 ? loggedStatement.substring(0, 1000) + "..." : loggedStatement));
                throw new StorageException("This is not a valid wallet file.\n\nWallet file contains unexpected database objects.");
            }
        }
    }

    private MVStore openValidationStore(File walletFile, String filePassword) {
        MVStore.Builder builder = new MVStore.Builder().fileName(walletFile.getAbsolutePath()).readOnly();
        if(filePassword != null) {
            builder.encryptionKey(filePassword.toCharArray());
        }

        return builder.open();
    }

    private void migrate(Storage storage, String schema, ECKey encryptionKey) throws StorageException {
        File migrationDir = getMigrationDir();
        try {
            Flyway flyway = getFlyway(storage, schema, getFilePassword(encryptionKey), migrationDir);
            flyway.migrate();
        } catch(FlywayValidateException e) {
            log.error("Failed to open wallet file. Validation error during schema migration.", e);
            throw new StorageException("Failed to open wallet file. Validation error during schema migration.", e);
        } catch(FlywayException e) {
            log.error("Failed to open wallet file. ", e);
            throw new StorageException("Failed to open wallet file.\n" + e.getMessage(), e);
        } finally {
            IOUtils.deleteDirectory(migrationDir);
        }
    }

    //Checks every schema in the file at once, before any is migrated and again once all have been, since the cost of a query here grows with the whole file
    private void validateFile(Storage storage, ECKey encryptionKey) throws StorageException {
        Jdbi jdbi = getJdbi(storage, getFilePassword(encryptionKey));
        try {
            jdbi.useHandle(handle -> {
                List<String> routines = handle.createQuery("SELECT ROUTINE_NAME FROM INFORMATION_SCHEMA.ROUTINES WHERE ROUTINE_SCHEMA <> 'INFORMATION_SCHEMA'").mapTo(String.class).list();
                if(!routines.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected database routines: " + String.join(", ", routines) + "."));
                }

                List<String> triggers = handle.createQuery("SELECT TRIGGER_NAME FROM INFORMATION_SCHEMA.TRIGGERS WHERE TRIGGER_SCHEMA <> 'INFORMATION_SCHEMA'").mapTo(String.class).list();
                if(!triggers.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected database triggers: " + String.join(", ", triggers) + "."));
                }

                List<String> checkConstraints = handle.createQuery("SELECT CHECK_CLAUSE FROM INFORMATION_SCHEMA.CHECK_CONSTRAINTS WHERE CONSTRAINT_SCHEMA <> 'INFORMATION_SCHEMA'")
                        .mapTo(String.class).list();
                if(!checkConstraints.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected check constraints: " + String.join(", ", checkConstraints) + "."));
                }

                List<String> nonBaseTables = handle.createQuery("SELECT TABLE_NAME, TABLE_TYPE FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA <> 'INFORMATION_SCHEMA' "
                        + "AND TABLE_TYPE <> 'BASE TABLE'")
                        .map((rs, ctx) -> rs.getString("TABLE_NAME") + " (" + rs.getString("TABLE_TYPE") + ")").list();
                if(!nonBaseTables.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected database object types: " + String.join(", ", nonBaseTables) + "."));
                }

                List<String> linkedTables = handle.createQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA <> 'INFORMATION_SCHEMA' AND STORAGE_TYPE = 'TABLE LINK'")
                        .mapTo(String.class).list();
                if(!linkedTables.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected linked tables: " + String.join(", ", linkedTables) + "."));
                }

                List<String> engineTables = handle.createQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA <> 'INFORMATION_SCHEMA' "
                        + "AND TABLE_TYPE = 'BASE TABLE' AND (TABLE_CLASS IS NULL OR TABLE_CLASS <> :tableClass)").bind("tableClass", H2_BASE_TABLE_CLASS).mapTo(String.class).list();
                if(!engineTables.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected table storage engines: " + String.join(", ", engineTables) + "."));
                }

                List<String> synonyms = handle.createQuery("SELECT SYNONYM_NAME FROM INFORMATION_SCHEMA.SYNONYMS WHERE SYNONYM_SCHEMA <> 'INFORMATION_SCHEMA'")
                        .mapTo(String.class).list();
                if(!synonyms.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected synonyms: " + String.join(", ", synonyms) + "."));
                }

                List<String> generatedColumns = handle.createQuery("SELECT TABLE_NAME || '.' || COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA <> 'INFORMATION_SCHEMA' AND GENERATION_EXPRESSION IS NOT NULL")
                        .mapTo(String.class).list();
                if(!generatedColumns.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected generated columns: " + String.join(", ", generatedColumns) + "."));
                }

                List<String[]> defaultColumns = handle.createQuery("SELECT TABLE_NAME, COLUMN_NAME, COLUMN_DEFAULT, COLUMN_ON_UPDATE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_SCHEMA <> 'INFORMATION_SCHEMA' AND (COLUMN_DEFAULT IS NOT NULL OR COLUMN_ON_UPDATE IS NOT NULL)")
                        .map((rs, ctx) -> new String[] {rs.getString("TABLE_NAME"), rs.getString("COLUMN_NAME"), rs.getString("COLUMN_DEFAULT"), rs.getString("COLUMN_ON_UPDATE")}).list();
                List<String> unexpectedDefaults = new ArrayList<>();
                for(String[] column : defaultColumns) {
                    String qualifiedName = column[0] + "." + column[1];
                    if(column[3] != null || !Objects.equals(VALID_COLUMN_DEFAULTS.get(qualifiedName.toUpperCase(Locale.ROOT)), column[2])) {
                        unexpectedDefaults.add(qualifiedName);
                    }
                }
                if(!unexpectedDefaults.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected column default or update expressions: " + String.join(", ", unexpectedDefaults) + "."));
                }

                List<String> domains = handle.createQuery("SELECT DOMAIN_NAME FROM INFORMATION_SCHEMA.DOMAINS WHERE DOMAIN_SCHEMA <> 'INFORMATION_SCHEMA'").mapTo(String.class).list();
                if(!domains.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected database domains: " + String.join(", ", domains) + "."));
                }

                List<String> constants = handle.createQuery("SELECT CONSTANT_NAME FROM INFORMATION_SCHEMA.CONSTANTS WHERE CONSTANT_SCHEMA <> 'INFORMATION_SCHEMA'").mapTo(String.class).list();
                if(!constants.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected database constants: " + String.join(", ", constants) + "."));
                }

                List<String> serializedColumns = handle.createQuery("SELECT TABLE_NAME || '.' || COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA <> 'INFORMATION_SCHEMA' AND DATA_TYPE = 'JAVA_OBJECT' "
                        + "UNION SELECT OBJECT_NAME FROM INFORMATION_SCHEMA.ELEMENT_TYPES WHERE OBJECT_SCHEMA <> 'INFORMATION_SCHEMA' AND OBJECT_TYPE = 'TABLE' AND DATA_TYPE = 'JAVA_OBJECT'")
                        .mapTo(String.class).list();
                if(!serializedColumns.isEmpty()) {
                    throw new RuntimeException(new StorageException("Wallet file contains unexpected serialized object columns: " + String.join(", ", serializedColumns) + "."));
                }
            });
        } catch(RuntimeException e) {
            if(e.getCause() instanceof StorageException) {
                throw new StorageException("This is not a valid wallet file.\n\n" + e.getCause().getMessage());
            }
            throw e;
        }
    }

    private void cleanAndMigrate(Storage storage, String schema, String password) throws StorageException {
        File migrationDir = getMigrationDir();
        try {
            Flyway flyway = getFlyway(storage, schema, password, migrationDir);
            flyway.clean();
            flyway.migrate();
        } catch(FlywayException e) {
            log.error("Failed to save wallet file.", e);
            throw new StorageException("Failed to save wallet file.\n" + e.getMessage(), e);
        } finally {
            IOUtils.deleteDirectory(migrationDir);
        }
    }

    private String getSchema(Wallet wallet) {
        return wallet.isMasterWallet() ? MASTER_SCHEMA : WALLET_SCHEMA_PREFIX + wallet.getName();
    }

    private String getFilePassword(ECKey encryptionKey) {
        if(encryptionKey == null) {
            return null;
        }

        return Utils.bytesToHex(encryptionKey.getPubKey());
    }

    private void writeBinaryHeader(File walletFile) throws IOException {
        if(dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }

        ByteBuffer header = ByteBuffer.allocate(HEADER_MAGIC_1.length + SALT_LENGTH_BYTES);
        header.put(HEADER_MAGIC_1);
        header.put(keyDeriver.getSalt());
        header.flip();

        try(FileChannel fileChannel = new RandomAccessFile(walletFile, "rwd").getChannel()) {
            fileChannel.position(H2_ENCRYPT_HEADER.length + H2_ENCRYPT_SALT_LENGTH_BYTES);
            fileChannel.write(header);
        }
    }

    private void updatePassword(Storage storage, String newPassword) throws StorageException {
        String currentPassword = getDatasourcePassword();

        //The password only needs to be changed if the datasource is not null - if we have not loaded the wallet from a datasource, it is a new wallet and the database is still to be created
        if(dataSource != null && !Objects.equals(currentPassword, newPassword)) {
            if(!dataSource.isClosed()) {
                dataSource.close();
            }

            try {
                changeFileEncryption(storage.getWalletFile(), currentPassword, newPassword);

                //This sets the new password on the datasource for the next updatePassword check
                getDataSource(storage, newPassword);
            } catch(Exception e) {
                //The wallet file is either unchanged or fully converted, so do not go on to write to it with a password it may not have
                log.error("Error changing database password", e);
                throw new StorageException("Failed to change the password of the wallet file.\n" + e.getMessage(), e);
            }
        }
    }

    //H2's ChangeFileEncryption converts every file in the given directory whose name starts with the database name followed by a dot, which also
    //matches sibling wallet files where the wallet name itself contains a dot. Convert a copy of this wallet file in a temporary directory of its
    //own so that no other file can be touched, and only replace the original once the conversion has been verified. The temporary directory is
    //created alongside the wallet file so that the replacement is an atomic move, and so that the copy is not written to a shared temp location.
    private void changeFileEncryption(File walletFile, String currentPassword, String newPassword) throws IOException, SQLException {
        File dbFile = walletFile.getAbsoluteFile();
        //A wallet file may be a symlink to a file stored elsewhere, so convert and replace the file it points to rather than the link
        Path targetFile = dbFile.toPath().toRealPath();
        Path encryptionDir = Files.createTempDirectory(targetFile.getParent(), "sparrowenc");

        try {
            Path encryptionFile = encryptionDir.resolve(dbFile.getName());
            Files.copy(dbFile.toPath(), encryptionFile);
            ChangeFileEncryption.execute(encryptionDir.toString(), getWalletName(dbFile, null), "AES",
                    currentPassword == null ? null : currentPassword.toCharArray(),
                    newPassword == null ? null : newPassword.toCharArray(), true);

            //Verify the conversion happened before replacing the original
            if(hasEncryptHeader(encryptionFile.toFile()) == (newPassword == null)) {
                throw new IOException("The encryption of the wallet file was not changed");
            }

            //H2 writes a new file header on every conversion, discarding the salt written there previously
            if(newPassword != null) {
                writeBinaryHeader(encryptionFile.toFile());
            }

            try {
                Files.setPosixFilePermissions(encryptionFile, Files.getPosixFilePermissions(dbFile.toPath()));
            } catch(UnsupportedOperationException | IOException e) {
                log.debug("Could not copy permissions to " + encryptionFile, e);
            }

            try {
                Files.move(encryptionFile, targetFile, StandardCopyOption.ATOMIC_MOVE);
            } catch(AtomicMoveNotSupportedException e) {
                Files.move(encryptionFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            File[] remainingFiles = encryptionDir.toFile().listFiles();
            if(remainingFiles != null) {
                for(File remainingFile : remainingFiles) {
                    IOUtils.secureDelete(remainingFile);
                }
            }

            IOUtils.deleteDirectory(encryptionDir.toFile());
        }
    }

    private String getDatasourcePassword() {
        if(dataSource != null) {
            String dsPassword = dataSource.getPassword();
            if(dsPassword.isEmpty()) {
                return null;
            }

            return dsPassword.substring(0, dsPassword.length() - (" " + H2_PASSWORD).length());
        }

        return null;
    }

    @Override
    public boolean isPersisted(Storage storage, Wallet wallet) {
        return wallet.getId() != null;
    }

    @Override
    public ECKey getEncryptionKey(CharSequence password) throws IOException {
        return getEncryptionKey(password, null, null);
    }

    private ECKey getEncryptionKey(CharSequence password, File walletFile, ECKey alreadyDerivedKey) throws IOException {
        if(alreadyDerivedKey != null) {
            return alreadyDerivedKey;
        } else if(password == null) {
            return null;
        } else if(password.equals("")) {
            return Storage.NO_PASSWORD_KEY;
        }

        AsymmetricKeyDeriver keyDeriver = getKeyDeriver(walletFile);
        return keyDeriver.deriveECKey(password);
    }

    @Override
    public AsymmetricKeyDeriver getKeyDeriver() {
        return keyDeriver;
    }

    @Override
    public void setKeyDeriver(AsymmetricKeyDeriver keyDeriver) {
        this.keyDeriver = keyDeriver;
    }

    private AsymmetricKeyDeriver getKeyDeriver(File walletFile) throws IOException {
        if(keyDeriver == null) {
            keyDeriver = getWalletKeyDeriver(walletFile);
        }

        return keyDeriver;
    }

    private AsymmetricKeyDeriver getWalletKeyDeriver(File walletFile) throws IOException {
        if(keyDeriver == null) {
            byte[] salt = new byte[SALT_LENGTH_BYTES];

            if(walletFile != null && walletFile.exists()) {
                try(InputStream inputStream = new FileInputStream(walletFile)) {
                    inputStream.skip(H2_ENCRYPT_HEADER.length + H2_ENCRYPT_SALT_LENGTH_BYTES + HEADER_MAGIC_1.length);
                    inputStream.read(salt, 0, salt.length);
                }
            } else {
                SecureRandom secureRandom = new SecureRandom();
                secureRandom.nextBytes(salt);
            }

            return new Argon2KeyDeriver(salt);
        }

        return keyDeriver;
    }

    @Override
    public boolean isEncrypted(File walletFile) throws IOException {
        if(dataSource != null) {
            return getDatasourcePassword() != null;
        }

        return hasEncryptHeader(walletFile);
    }

    private boolean hasEncryptHeader(File walletFile) throws IOException {
        byte[] header = new byte[H2_ENCRYPT_HEADER.length];
        try(InputStream inputStream = new FileInputStream(walletFile)) {
            inputStream.read(header, 0, H2_ENCRYPT_HEADER.length);
            return Arrays.equals(H2_ENCRYPT_HEADER, header);
        }
    }

    @Override
    public String getWalletId(Storage storage, Wallet wallet) {
        return storage.getWalletFile().getParentFile().getAbsolutePath() + File.separator + getWalletName(storage.getWalletFile(), null) + ":" + (wallet == null || wallet.isMasterWallet() ? "master" : wallet.getName());
    }

    @Override
    public String getWalletName(File walletFile, Wallet wallet) {
        if(wallet != null && wallet.getMasterWallet() != null) {
            return wallet.getName();
        }

        String name = walletFile.getName();
        if(name.endsWith("." + getType().getExtension())) {
            name = name.substring(0, name.length() - getType().getExtension().length() - 1);
        }

        return name;
    }

    @Override
    public PersistenceType getType() {
        return PersistenceType.DB;
    }

    @Override
    public void copyWallet(File walletFile, OutputStream outputStream) throws IOException {
        if(dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }

        com.google.common.io.Files.copy(walletFile, outputStream);
    }

    @Override
    public boolean isClosed() {
        return dataSource == null || dataSource.isClosed();
    }

    @Override
    public void close() {
        EventManager.get().unregister(this);
        if(updateExecutor != null) {
            updateExecutor.shutdown();
            try {
                if(!updateExecutor.awaitTermination(1, TimeUnit.MINUTES)) {
                    updateExecutor.shutdownNow();
                }

                closeDataSource();
            } catch (InterruptedException e) {
                updateExecutor.shutdownNow();
                closeDataSource();
            }
        } else {
            closeDataSource();
        }
    }

    private void closeDataSource() {
        if(dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }

    private Jdbi getJdbi(Storage storage, String password) throws StorageException {
        Jdbi jdbi = Jdbi.create(getDataSource(storage, password));
        jdbi.installPlugin(new H2DatabasePlugin());
        jdbi.installPlugin(new SqlObjectPlugin());
        jdbi.getConfig(StatementExceptions.class).setMessageRendering(StatementExceptions.MessageRendering.NONE);

        return jdbi;
    }

    private Flyway getFlyway(Storage storage, String schema, String password, File resourcesDir) throws StorageException {
        if(schema.contains("\"")) {
            throw new StorageException("This is not a valid wallet file.\n\nWallet file contains an invalid account name.");
        }

        return Flyway.configure().cleanDisabled(false).dataSource(getDataSource(storage, password)).locations("filesystem:" + resourcesDir.getAbsolutePath()).schemas(schema)
                .placeholderReplacement(false).failOnMissingLocations(true).load();
    }

    //Flyway does not support JPMS yet, so the migration files are extracted to a temp dir in order to avoid classloader encapsulation issues
    private File getMigrationDir() throws StorageException {
        try {
            File migrationDir = Files.createTempDirectory("sparrowfly").toFile();
            String[] files = IOUtils.getResourceListing(DbPersistence.class, MIGRATION_RESOURCES_DIR);
            for(String name : files) {
                File targetFile = new File(migrationDir, name);
                try(InputStream inputStream = DbPersistence.class.getResourceAsStream("/" + MIGRATION_RESOURCES_DIR + name)) {
                    if(inputStream != null) {
                        Files.copy(inputStream, targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } else {
                        log.error("Could not load resource at /" + MIGRATION_RESOURCES_DIR + name);
                    }
                }
            }

            return migrationDir;
        } catch(Exception e) {
            log.error("Could not extract migration resources", e);
            throw new StorageException("Could not extract migration resources", e);
        }
    }

    private HikariDataSource getDataSource(Storage storage, String password) throws StorageException {
        if(dataSource == null || dataSource.isClosed()) {
            dataSource = createDataSource(storage.getWalletFile(), password);
        }

        return dataSource;
    }

    private HikariDataSource createDataSource(File walletFile, String password) throws StorageException {
        try {
            File dbName = getDbName(walletFile);
            validateStore(new File(dbName.getPath() + "." + getType().getExtension()), password);
            Class.forName("org.h2.Driver");
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl(getUrl(dbName, password));
            config.setUsername(H2_USER);
            config.setPassword(password == null ? H2_PASSWORD : password + " " + H2_PASSWORD);
            return new HikariDataSource(config);
        } catch(ClassNotFoundException e) {
            log.error("Cannot find H2 driver", e);
            throw new StorageException("Cannot find H2 driver", e);
        } catch(HikariPool.PoolInitializationException e) {
            if(e.getMessage() != null && e.getMessage().contains("Database may be already in use")) {
                log.error("Wallet file may already be in use. Make sure the application is not running elsewhere.", e);
                throw new StorageException("Wallet file may already be in use. Make sure the application is not running elsewhere.", e);
            } else if(e.getMessage() != null && (e.getMessage().contains("Wrong user name or password") || e.getMessage().contains("Encryption error in file"))) {
                throw new InvalidPasswordException("Incorrect password for wallet file " + walletFile.getAbsolutePath(), e);
            } else {
                log.error("Failed to open database file", e);
                throw new StorageException("Failed to open database file.\n" + e.getMessage(), e);
            }
        }
    }
    @Override
    public void validateWalletFile(File walletFile) throws StorageException {
        getDbName(walletFile);
    }

    private File getDbName(File walletFile) throws StorageException {
        File dbFile = walletFile.getAbsoluteFile();
        if(JDBC_URL_INJECTION_PATTERN.matcher(dbFile.getPath()).find()) {
            throw new StorageException("Wallet file path contains invalid characters");
        }

        //H2 appends the extension to the database name in the URL, so only a trailing extension can be removed - removing every occurrence would
        //open a different file to the one tracked here, as would removing one from a directory name
        String walletName = getWalletName(dbFile, null);
        if(walletName.isEmpty()) {
            throw new StorageException("Invalid wallet file name " + dbFile.getName());
        }

        //The database name must be one that H2 opens as the file named here
        File dbName = new File(dbFile.getParentFile(), walletName);
        try {
            Path dbPath = Path.of(dbName.getPath() + "." + getType().getExtension());
            String h2Name = new ConnectionInfo(dbName.getPath()).getName();
            Path h2NamePath = Path.of(h2Name);
            Path h2RealPath = Path.of(FileUtils.toRealPath(h2Name));
            boolean samePath = Path.of(h2Name + Constants.SUFFIX_MV_FILE).equals(getRealPath(dbPath));
            if(Files.isSymbolicLink(dbPath) && (!Files.exists(dbPath) || !samePath)) {
                throw new StorageException("Wallet file " + dbFile.getName() + " is a link to a file that cannot be opened as a wallet");
            } else if(!h2RealPath.equals(h2NamePath) && !(Files.exists(dbPath) && isSameEntry(h2NamePath, h2RealPath))) {
                throw new StorageException("Wallet file " + dbFile.getName() + " cannot be opened while " + h2NamePath.getFileName() + " is in the same folder");
            } else if(!samePath) {
                throw new StorageException("Wallet file path contains invalid characters");
            }
        } catch(InvalidPathException | DbException e) {
            throw new StorageException("Wallet file path contains invalid characters", e);
        }

        return dbName;
    }

    //A file system that ignores case returns the name of an entry as it is stored, which is still the same entry
    private boolean isSameEntry(Path path, Path realPath) {
        try {
            Object fileKey = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
            return fileKey != null && Objects.equals(path.getParent(), realPath.getParent())
                    && fileKey.equals(Files.readAttributes(realPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey());
        } catch(IOException e) {
            return false;
        }
    }

    private Path getRealPath(Path path) {
        try {
            return path.toRealPath();
        } catch(IOException e) {
            Path absolutePath = path.toAbsolutePath().normalize();
            return absolutePath.getParent() == null ? absolutePath : getRealPath(absolutePath.getParent()).resolve(absolutePath.getFileName());
        }
    }

    private String getUrl(File dbName, String password) {
        return "jdbc:h2:" + dbName.getPath() + ";INIT=SET TRACE_LEVEL_FILE=4;TRACE_LEVEL_FILE=4;DEFRAG_ALWAYS=true;MAX_COMPACT_TIME=5000;DATABASE_TO_UPPER=false" + (password == null ? "" : ";CIPHER=AES");
    }

    private boolean persistsFor(Wallet wallet) {
        if(masterWallet != null) {
            if(wallet == masterWallet) {
                return true;
            }

            return masterWallet.getChildWallets().contains(wallet);
        }

        return false;
    }

    @Subscribe
    public void walletDeleted(WalletDeletedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).deleteAccount = true);
        }
    }

    @Subscribe
    public void walletHistoryCleared(WalletHistoryClearedEvent event) {
        if(persistsFor(event.getWallet())) {
            //The next scan starts from the stored block height, so it is reset along with the history rather than once that has been fetched again
            Integer blockHeight = event.getWallet().getStoredBlockHeight();
            updateExecutor.execute(() -> {
                DirtyPersistables dirtyPersistables = dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables());
                dirtyPersistables.clearHistory = true;
                dirtyPersistables.blockHeight = blockHeight;
            });
        }
    }

    @Subscribe
    public void walletHistoryChanged(WalletHistoryChangedEvent event) {
        if(persistsFor(event.getWallet()) && !event.getHistoryChangedNodes().isEmpty()) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).historyNodes.addAll(event.getHistoryChangedNodes()));
        }
    }

    @Subscribe
    public void walletLabelChanged(WalletLabelChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).label = event.getLabel());
        }
    }

    @Subscribe
    public void walletBlockHeightChanged(WalletBlockHeightChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).blockHeight = event.getBlockHeight());
        }
    }

    @Subscribe
    public void walletGapLimitChanged(WalletGapLimitChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).gapLimit = event.getGapLimit());
        }
    }

    @Subscribe
    public void walletEntryLabelsChanged(WalletEntryLabelsChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).labelEntries.addAll(event.getEntries()));
        }
    }

    @Subscribe
    public void walletUtxoStatusChanged(WalletUtxoStatusChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).utxoStatuses.addAll(event.getUtxos()));
        }
    }

    @Subscribe
    public void walletConfigChanged(WalletConfigChangedEvent event) {
        if(persistsFor(event.getWallet()) && event.getWallet().getWalletConfig() != null) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).walletConfig = true);
        }
    }

    @Subscribe
    public void walletTableChanged(WalletTableChangedEvent event) {
        if(persistsFor(event.getWallet()) && event.getTableType() != null && event.getWallet().getWalletTable(event.getTableType()) != null) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).walletTable = event.getWalletTable());
        }
    }

    @Subscribe
    public void keystoreLabelsChanged(KeystoreLabelsChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).labelKeystores.addAll(event.getChangedKeystores()));
        }
    }

    @Subscribe
    public void keystoreEncryptionChanged(KeystoreEncryptionChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            //These may be written later, when the open wallet can be decrypted to add accounts to it
            List<Keystore> changedKeystores = event.getChangedKeystores().stream().map(Keystore::copy).toList();
            updateExecutor.execute(() -> encryptionKeystoresMap.computeIfAbsent(event.getWallet(), key -> new ArrayList<>()).addAll(changedKeystores));
        }
    }

    @Subscribe
    public void keystoreDeviceRegistrationsChanged(KeystoreDeviceRegistrationsChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).registrationKeystores.addAll(event.getChangedKeystores()));
        }
    }

    @Subscribe
    public void walletWatchLastChanged(WalletWatchLastChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).watchLast = event.getWatchLast());
        }
    }

    @Subscribe
    public void walletSilentPaymentAddressesChanged(WalletSilentPaymentAddressesChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).silentPaymentAddresses = true);
        }
    }

    @Subscribe
    public void walletExternalOutputLabelsChanged(WalletExternalOutputLabelsChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).externalOutputLabels.putAll(event.getChangedLabels()));
        }
    }

    @Subscribe
    public void walletTransactionsRemoved(WalletTransactionsRemovedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).removedTransactions.addAll(event.getTxids()));
        }
    }

    @Subscribe
    public void walletFiatRatesChanged(WalletFiatRatesChangedEvent event) {
        if(persistsFor(event.getWallet())) {
            updateExecutor.execute(() -> dirtyPersistablesMap.computeIfAbsent(event.getWallet(), key -> new DirtyPersistables()).fiatRates.putAll(event.getChangedRates()));
        }
    }

    private static class DirtyPersistables {
        public boolean deleteAccount;
        public boolean clearHistory;
        public final List<WalletNode> historyNodes = new ArrayList<>();
        public final Set<Sha256Hash> removedTransactions = new HashSet<>();
        public String label;
        public Integer blockHeight = null;
        public Integer gapLimit = null;
        public Integer watchLast = null;
        public final List<Entry> labelEntries = new ArrayList<>();
        public final List<BlockTransactionHashIndex> utxoStatuses = new ArrayList<>();
        public boolean walletConfig;
        public WalletTable walletTable = null;
        public boolean mixConfig;
        public final Map<Sha256Hash, UtxoMixData> changedUtxoMixes = new HashMap<>();
        public final Map<Sha256Hash, UtxoMixData> removedUtxoMixes = new HashMap<>();
        public final List<Keystore> labelKeystores = new ArrayList<>();
        public final List<Keystore> registrationKeystores = new ArrayList<>();
        public boolean silentPaymentAddresses;
        public final Map<HashIndex, String> externalOutputLabels = new HashMap<>();
        public final Map<FiatRate.Key, FiatRate> fiatRates = new HashMap<>();

        public String toString() {
            return "Dirty Persistables" +
                    "\nDelete account:" + deleteAccount +
                    "\nClear history:" + clearHistory +
                    "\nNodes:" + historyNodes +
                    "\nRemoved txs:" + removedTransactions +
                    "\nLabel:" + label +
                    "\nBlockHeight:" + blockHeight +
                    "\nGap limit:" + gapLimit +
                    "\nWatch last:" + watchLast +
                    "\nTx labels:" + labelEntries.stream().filter(entry -> entry instanceof TransactionEntry).map(entry -> ((TransactionEntry)entry).getBlockTransaction().getHash().toString()).collect(Collectors.toList()) +
                    "\nAddress labels:" + labelEntries.stream().filter(entry -> entry instanceof NodeEntry).map(entry -> ((NodeEntry)entry).getNode().toString() + " " + entry.getLabel()).collect(Collectors.toList()) +
                    "\nUTXO labels:" + labelEntries.stream().filter(entry -> entry instanceof HashIndexEntry).map(entry -> ((HashIndexEntry)entry).getHashIndex().toString()).collect(Collectors.toList()) +
                    "\nUTXO statuses:" + utxoStatuses +
                    "\nWallet config:" + walletConfig +
                    "\nWallet table:" + walletTable +
                    "\nMix config:" + mixConfig +
                    "\nUTXO mixes changed:" + changedUtxoMixes +
                    "\nUTXO mixes removed:" + removedUtxoMixes +
                    "\nKeystore labels:" + labelKeystores.stream().map(Keystore::getLabel).collect(Collectors.toList()) +
                    "\nKeystore registrations:" + registrationKeystores.stream().map(Keystore::getDeviceRegistration).collect(Collectors.toList()) +
                    "\nSilent payment addresses:" + silentPaymentAddresses +
                    "\nExternal output labels:" + externalOutputLabels.keySet() +
                    "\nFiat rates:" + fiatRates.keySet();
        }
    }

    private static class UndoRecords extends BasicDataType<Integer> {
        private final MVStore store;
        private final MVMap<String, DataType<?>> typeRegistry;
        private final Set<Integer> mapIds = new HashSet<>();

        public UndoRecords(MVStore store) {
            this.store = store;
            this.typeRegistry = store.openMap(H2_TYPE_REGISTRY_MAP, new MVMap.Builder<String, DataType<?>>().keyType(StringDataType.INSTANCE).valueType(new MetaType<>(null, store.backgroundExceptionHandler)));
        }

        @Override
        public Integer read(ByteBuffer buff) {
            int mapId = DataUtils.readVarInt(buff);
            if(mapId >= 0) {
                String mapName = store.getMapName(mapId);
                if(mapName == null || !(mapName.startsWith(H2_TABLE_MAP_PREFIX) || mapName.startsWith(H2_INDEX_MAP_PREFIX))) {
                    throw new IllegalArgumentException("Unexpected undo log map " + mapName);
                }

                getKeyType(mapId).read(buff);
                if(buff.get() == 1) {
                    getValueType(mapId).read(buff);
                }
                mapIds.add(mapId);
            }

            return mapId;
        }

        public DataType<?> getKeyType(int mapId) {
            return getDataType(mapId, "key", new ValueDataType());
        }

        public DataType<?> getValueType(int mapId) {
            return getDataType(mapId, "val", new VersionedValueType<>(new ValueDataType()));
        }

        private DataType<?> getDataType(int mapId, String configKey, DataType<?> defaultType) {
            String typeKey = DataUtils.parseMap(store.getMetaMap().get(DataUtils.META_MAP + Integer.toHexString(mapId))).get(configKey);
            if(typeKey == null) {
                return defaultType;
            }

            DataType<?> dataType = typeRegistry.get(typeKey);
            if(dataType == null) {
                throw new IllegalArgumentException("Unknown data type " + typeKey);
            }

            return dataType;
        }

        @Override
        public int getMemory(Integer obj) {
            return 0;
        }

        @Override
        public void write(WriteBuffer buff, Integer obj) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Integer[] createStorage(int size) {
            return new Integer[size];
        }
    }

    private static class DataTypeNames extends BasicDataType<String> {
        @Override
        public String read(ByteBuffer buff) {
            return readDataType(buff, false);
        }

        private static String readDataType(ByteBuffer buff, boolean nested) {
            int length = DataUtils.readVarInt(buff);
            if(length < 0 || length > MAX_DATA_TYPE_NAME_LENGTH) {
                throw new IllegalArgumentException("Invalid data type name length " + length);
            }

            String className = DataUtils.readString(buff, length);
            if(!VALID_STORE_DATA_TYPES.contains(className) || (nested && className.equals(H2_VERSIONED_VALUE_TYPE))) {
                throw new IllegalArgumentException("Unexpected data type " + className);
            }

            if(className.equals(H2_ROW_DATA_TYPE)) {
                DataUtils.readVarInt(buff);
                skipIntArray(buff);
                skipIntArray(buff);
                buff.get();
            } else if(className.equals(H2_VALUE_DATA_TYPE)) {
                skipIntArray(buff);
                DataUtils.readVarInt(buff);
                skipIntArray(buff);
                buff.get();
            } else if(className.equals(H2_VERSIONED_VALUE_TYPE)) {
                readDataType(buff, true);
            }

            return className;
        }

        private static void skipIntArray(ByteBuffer buff) {
            for(int i = DataUtils.readVarInt(buff) - 1; i > 0; i--) {
                DataUtils.readVarInt(buff);
            }
        }

        @Override
        public int getMemory(String obj) {
            return 0;
        }

        @Override
        public void write(WriteBuffer buff, String obj) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String[] createStorage(int size) {
            return new String[size];
        }
    }

    private static class NoDeserializationSerializer implements JavaObjectSerializer {
        @Override
        public byte[] serialize(Object obj) {
            throw new UnsupportedOperationException("Serialization of Java objects is not supported in wallet files.");
        }

        @Override
        public Object deserialize(byte[] bytes) {
            throw new UnsupportedOperationException("Deserialization of Java objects is not supported in wallet files.");
        }
    }
}
