package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys;
import org.jdbi.v3.sqlobject.statement.SqlBatch;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public interface BlockTransactionDao {
    @SqlQuery("select id, txid, hash, height, date, fee, label, transaction, blockHash from blockTransaction where wallet = ? order by id")
    @RegisterRowMapper(BlockTransactionMapper.class)
    Map<Sha256Hash, BlockTransaction> getForWalletId(Long id);

    @SqlQuery("select id, txid, hash, height, date, fee, label, null as transaction, blockHash from blockTransaction where wallet = ? order by id")
    @RegisterRowMapper(BlockTransactionMapper.class)
    Map<Sha256Hash, BlockTransaction> getHashesForWalletId(Long id);

    @SqlQuery("select id, txid, hash, height, date, fee, label, transaction, blockHash from blockTransaction where txid = ?")
    @RegisterRowMapper(BlockTransactionMapper.class)
    Map<Sha256Hash, BlockTransaction> getForTxId(byte[] id);

    @SqlUpdate("insert into blockTransaction (txid, hash, height, date, fee, label, transaction, blockHash, wallet) values (?, ?, ?, ?, ?, ?, ?, ?, ?)")
    @GetGeneratedKeys("id")
    long insertBlockTransaction(byte[] txid, byte[] hash, int height, Date date, Long fee, String label, byte[] transaction, byte[] blockHash, long wallet);

    @SqlUpdate("update blockTransaction set txid = ?, hash = ?, height = ?, date = ?, fee = ?, label = ?, transaction = ?, blockHash = ?, wallet = ? where id = ?")
    void updateBlockTransaction(byte[] txid, byte[] hash, int height, Date date, Long fee, String label, byte[] transaction, byte[] blockHash, long wallet, long id);

    @SqlUpdate("update blockTransaction set label = :label where txid = :txid")
    void updateLabel(@Bind("txid") byte[] txid, @Bind("label") String label);

    @SqlUpdate("delete from blockTransaction where wallet = ?")
    void clear(long wallet);

    @SqlBatch("delete from blockTransaction where txid = ? and wallet = ?")
    void deleteBlockTransactions(List<byte[]> txids, long wallet);

    /**
     * The stored transactions that none of the outputs loaded for the wallet refer to, by txid and without the transaction of each
     */
    default Map<Sha256Hash, BlockTransaction> getUnused(Wallet wallet) {
        Set<Sha256Hash> outputTransactions = wallet.getOutputTransactionHashes();
        Map<Sha256Hash, BlockTransaction> unused = new HashMap<>(getHashesForWalletId(wallet.getId()));
        unused.keySet().removeAll(outputTransactions);

        return unused;
    }

    default void addBlockTransactions(Wallet wallet) {
        Map<Sha256Hash, BlockTransaction> walletTransactions = new HashMap<>(wallet.getTransactions());
        for(Map.Entry<Sha256Hash, BlockTransaction> blkTxEntry : walletTransactions.entrySet()) {
            blkTxEntry.getValue().setId(null);
            addOrUpdate(wallet, blkTxEntry.getKey(), blkTxEntry.getValue());
        }
    }

    default void addOrUpdate(Wallet wallet, Sha256Hash txid, BlockTransaction blkTx) {
        Map<Sha256Hash, BlockTransaction> existing = getForTxId(txid.getBytes());

        //The transaction may be held by a copy of the wallet saved to another file, or by another wallet in this one, so its id may be that of a row elsewhere
        if(existing.isEmpty()) {
            long id = insertBlockTransaction(txid.getBytes(), blkTx.getHash().getBytes(), blkTx.getHeight(), blkTx.getDate(), blkTx.getFee(), truncate(blkTx.getLabel()),
                    blkTx.getTransaction() == null ? null : blkTx.getTransaction().bitcoinSerialize(),
                    blkTx.getBlockHash() == null ? null : blkTx.getBlockHash().getBytes(), wallet.getId());
            blkTx.setId(id);
        } else {
            Long existingId = existing.get(txid).getId();
            updateBlockTransaction(txid.getBytes(), blkTx.getHash().getBytes(), blkTx.getHeight(), blkTx.getDate(), blkTx.getFee(), truncate(blkTx.getLabel()),
                    blkTx.getTransaction() == null ? null : blkTx.getTransaction().bitcoinSerialize(),
                    blkTx.getBlockHash() == null ? null : blkTx.getBlockHash().getBytes(), wallet.getId(), existingId);
            blkTx.setId(existingId);
        }
    }

    default String truncate(String label) {
        return (label != null && label.length() > BlockTransaction.MAX_LABEL_LENGTH ? label.substring(0, BlockTransaction.MAX_LABEL_LENGTH) : label);
    }
}
