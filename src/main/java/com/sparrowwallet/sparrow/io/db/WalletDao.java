package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.*;
import org.jdbi.v3.sqlobject.CreateSqlObject;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public interface WalletDao {
    @CreateSqlObject
    PolicyDao createPolicyDao();

    @CreateSqlObject
    KeystoreDao createKeystoreDao();

    @CreateSqlObject
    WalletNodeDao createWalletNodeDao();

    @CreateSqlObject
    BlockTransactionDao createBlockTransactionDao();

    @CreateSqlObject
    DetachedLabelDao createDetachedLabelDao();

    @CreateSqlObject
    SilentPaymentAddressDao createSilentPaymentAddressDao();

    @CreateSqlObject
    ExternalOutputLabelDao createExternalOutputLabelDao();

    @CreateSqlObject
    FiatRateDao createFiatRateDao();

    @CreateSqlObject
    WalletConfigDao createWalletConfigDao();

    @CreateSqlObject
    WalletTableDao createWalletTableDao();

    @CreateSqlObject
    MixConfigDao createMixConfigDao();

    @CreateSqlObject
    UtxoMixDataDao createUtxoMixDataDao();

    @SqlQuery("select wallet.id, wallet.name, wallet.label, wallet.network, wallet.policyType, wallet.scriptType, wallet.storedBlockHeight, wallet.gapLimit, wallet.watchLast, wallet.birthDate, wallet.birthHeight, policy.id, policy.name, policy.script from wallet left join policy on wallet.defaultPolicy = policy.id")
    @RegisterRowMapper(WalletMapper.class)
    List<Wallet> loadAllWallets();

    @SqlQuery("select wallet.id, wallet.name, wallet.label, wallet.network, wallet.policyType, wallet.scriptType, wallet.storedBlockHeight, wallet.gapLimit, wallet.watchLast, wallet.birthDate, wallet.birthHeight, policy.id, policy.name, policy.script from wallet left join policy on wallet.defaultPolicy = policy.id where wallet.id = 1")
    @RegisterRowMapper(WalletMapper.class)
    Wallet loadMainWallet();

    @SqlQuery("select wallet.id, wallet.name, wallet.label, wallet.network, wallet.policyType, wallet.scriptType, wallet.storedBlockHeight, wallet.gapLimit, wallet.watchLast, wallet.birthDate, wallet.birthHeight, policy.id, policy.name, policy.script from wallet left join policy on wallet.defaultPolicy = policy.id where wallet.id != 1")
    @RegisterRowMapper(WalletMapper.class)
    List<Wallet> loadChildWallets();

    @SqlQuery("select exists (select 1 from wallet inner join keystore on keystore.wallet = wallet.id where wallet.id = 1)")
    boolean mainWalletExists();

    @SqlUpdate("insert into wallet (name, label, network, policyType, scriptType, storedBlockHeight, gapLimit, watchLast, birthDate, birthHeight, defaultPolicy) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
    @GetGeneratedKeys("id")
    long insert(String name, String label, int network, int policyType, int scriptType, Integer storedBlockHeight, Integer gapLimit, Integer watchLast, Date birthDate, Integer birthHeight, long defaultPolicy);

    @SqlUpdate("update wallet set name = :name where id = :id")
    void updateName(@Bind("id") long id, @Bind("name") String name);

    @SqlUpdate("update wallet set label = :label where id = :id")
    void updateLabel(@Bind("id") long id, @Bind("label") String label);

    @SqlUpdate("update wallet set storedBlockHeight = :blockHeight where id = :id")
    void updateStoredBlockHeight(@Bind("id") long id, @Bind("blockHeight") Integer blockHeight);

    @SqlUpdate("update wallet set gapLimit = :gapLimit where id = :id")
    void updateGapLimit(@Bind("id") long id, @Bind("gapLimit") Integer gapLimit);

    @SqlUpdate("update wallet set watchLast = :watchLast where id = :id")
    void updateWatchLast(@Bind("id") long id, @Bind("watchLast") Integer watchLast);

    @SqlUpdate("set schema ?")
    int setSchema(String schema);

    default Wallet getMainWallet(String schema, String walletName, Set<Sha256Hash> removedTxids) {
        try {
            setSchema(schema);
            Wallet mainWallet = loadMainWallet();
            if(mainWallet != null) {
                loadWallet(mainWallet, removedTxids);

                if(walletName != null && !walletName.equals(mainWallet.getName())) {
                    mainWallet.setName(walletName);
                    updateName(mainWallet.getId(), walletName);
                }
            }

            return mainWallet;
        } finally {
            setSchema(DbPersistence.DEFAULT_SCHEMA);
        }
    }

    default boolean hasMainWallet(String schema) {
        try {
            setSchema(schema);
            return mainWalletExists();
        } finally {
            setSchema(DbPersistence.DEFAULT_SCHEMA);
        }
    }

    default List<Wallet> getChildWallets(String schema) {
        try {
            List<Wallet> childWallets = loadChildWallets();
            for(Wallet childWallet : childWallets) {
                loadWallet(childWallet, new HashSet<>());
            }

            return childWallets;
        } finally {
            setSchema(DbPersistence.DEFAULT_SCHEMA);
        }
    }

    default void loadWallet(Wallet wallet, Set<Sha256Hash> removedTxids) {
        wallet.getKeystores().addAll(createKeystoreDao().getForWalletId(wallet.getId()));

        List<WalletNode> walletNodes = createWalletNodeDao().getForWalletId(wallet.getScriptType().ordinal(), wallet.getId());
        wallet.getPurposeNodes().addAll(walletNodes.stream().filter(WalletNode::isPurposeNode).collect(Collectors.toList()));
        wallet.getPurposeNodes().forEach(walletNode -> walletNode.setWallet(wallet));

        //A transaction no output refers to is not loaded. It is read only where a label is kept or is to be kept for it, to see whether the label was taken
        //from the address it pays, which gives it again
        BlockTransactionDao blockTransactionDao = createBlockTransactionDao();
        DetachedLabelDao detachedLabelDao = createDetachedLabelDao();
        Map<String, String> detachedLabels = new HashMap<>(detachedLabelDao.getAll());
        Map<Sha256Hash, BlockTransaction> unusedTransactions = blockTransactionDao.getUnused(wallet);
        Set<String> labelledOutputTxids = detachedLabels.keySet().stream().filter(entry -> entry.indexOf('<') > 0)
                .map(entry -> entry.substring(0, entry.indexOf('<'))).collect(Collectors.toSet());
        boolean detachedLabelsChanged = wallet.detachLabels(unusedTransactions.entrySet().stream()
                .filter(entry -> entry.getValue().getHash().equals(entry.getKey()))
                .filter(entry -> (entry.getValue().getLabel() != null && !entry.getValue().getLabel().isEmpty()) || labelledOutputTxids.contains(entry.getKey().toString()))
                .map(entry -> {
                    try {
                        return blockTransactionDao.getForTxId(entry.getKey().getBytes()).getOrDefault(entry.getKey(), entry.getValue());
                    } catch(RuntimeException e) {
                        return entry.getValue();
                    }
                }), detachedLabels);
        if(!unusedTransactions.isEmpty()) {
            blockTransactionDao.deleteBlockTransactions(unusedTransactions.keySet().stream().map(Sha256Hash::getBytes).toList(), wallet.getId());
        }
        unusedTransactions.entrySet().stream().filter(entry -> entry.getValue().getHeight() <= 0).forEach(entry -> removedTxids.add(entry.getKey()));

        Map<Sha256Hash, BlockTransaction> blockTransactions = blockTransactionDao.getForWalletId(wallet.getId());
        wallet.updateTransactions(blockTransactions);

        wallet.getDetachedLabels().putAll(detachedLabels);
        if(detachedLabelsChanged) {
            detachedLabelDao.update(wallet);
        }

        wallet.getSilentPaymentAddresses().putAll(createSilentPaymentAddressDao().getAll());

        wallet.getExternalOutputLabels().putAll(createExternalOutputLabelDao().getAll());

        wallet.getFiatRates().putAll(createFiatRateDao().getAll());

        wallet.setWalletConfig(createWalletConfigDao().getForWalletId(wallet.getId()));

        Map<TableType, WalletTable> walletTables = createWalletTableDao().getForWalletId(wallet.getId());
        wallet.getWalletTables().putAll(walletTables);

        wallet.setMixConfig(createMixConfigDao().getForWalletId(wallet.getId()));

        Map<Sha256Hash, UtxoMixData> utxoMixes = createUtxoMixDataDao().getForWalletId(wallet.getId());
        wallet.getUtxoMixes().putAll(utxoMixes);
    }

    //Adds what the addresses of the wallet are derived from. A wallet with only some of its keystores can be valid with other addresses, so this is called in a transaction
    default void addWalletKeystores(String schema, Wallet wallet) {
        try {
            setSchema(schema);
            createPolicyDao().addPolicy(wallet.getDefaultPolicy());

            long id = insert(truncate(wallet.getName()), truncate(wallet.getLabel()), wallet.getNetwork().ordinal(), wallet.getPolicyType().ordinal(), wallet.getScriptType().ordinal(), wallet.getStoredBlockHeight(), wallet.gapLimit(), wallet.getWatchLast(), wallet.getBirthDate(), wallet.getBirthHeight(), wallet.getDefaultPolicy().getId());
            wallet.setId(id);

            createKeystoreDao().addKeystores(wallet);
        } finally {
            setSchema(DbPersistence.DEFAULT_SCHEMA);
        }
    }

    default void addWalletData(String schema, Wallet wallet) {
        try {
            setSchema(schema);
            createWalletNodeDao().addWalletNodes(wallet);
            createBlockTransactionDao().addBlockTransactions(wallet);
            createDetachedLabelDao().clearAndAddAll(wallet);
            createSilentPaymentAddressDao().clearAndAddAll(wallet);
            createExternalOutputLabelDao().clearAndAddAll(wallet);
            createFiatRateDao().clearAndAddAll(wallet);
            createWalletConfigDao().addWalletConfig(wallet);
            createWalletTableDao().addWalletTables(wallet);
            createMixConfigDao().addMixConfig(wallet);
            createUtxoMixDataDao().addUtxoMixData(wallet);
        } finally {
            setSchema(DbPersistence.DEFAULT_SCHEMA);
        }
    }

    default String truncate(String label) {
        return (label != null && label.length() > Wallet.MAX_LABEL_LENGTH ? label.substring(0, Wallet.MAX_LABEL_LENGTH) : label);
    }
}
