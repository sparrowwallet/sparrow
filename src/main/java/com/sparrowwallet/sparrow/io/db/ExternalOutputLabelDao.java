package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.wallet.Persistable;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.statement.SqlBatch;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public interface ExternalOutputLabelDao {
    @SqlQuery("select txid, index, label from externalOutputLabel")
    @RegisterRowMapper(ExternalOutputLabelMapper.class)
    Map<HashIndex, String> getAll();

    @SqlBatch("insert into externalOutputLabel (txid, index, label) values (?, ?, ?)")
    void insertExternalOutputLabels(List<byte[]> txids, List<Long> indexes, List<String> labels);

    @SqlUpdate("merge into externalOutputLabel (txid, index, label) key (txid, index) values (?, ?, ?)")
    void mergeExternalOutputLabel(byte[] txid, long index, String label);

    @SqlUpdate("delete from externalOutputLabel where txid = ? and index = ?")
    void delete(byte[] txid, long index);

    @SqlUpdate("delete from externalOutputLabel")
    void clear();

    default void addOrUpdate(HashIndex output, String label) {
        if(label == null || label.isBlank()) {
            delete(output.getHash().getBytes(), output.getIndex());
        } else {
            mergeExternalOutputLabel(output.getHash().getBytes(), output.getIndex(), truncate(label));
        }
    }

    default void clearAndAddAll(Wallet wallet) {
        clear();

        //The labels of a nested wallet are those of its master wallet, and are stored there only
        if(!wallet.isNested()) {
            List<byte[]> txids = new ArrayList<>();
            List<Long> indexes = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            for(Map.Entry<HashIndex, String> labelEntry : new HashMap<>(wallet.getExternalOutputLabels()).entrySet()) {
                txids.add(labelEntry.getKey().getHash().getBytes());
                indexes.add(labelEntry.getKey().getIndex());
                labels.add(truncate(labelEntry.getValue()));
            }

            if(!txids.isEmpty()) {
                insertExternalOutputLabels(txids, indexes, labels);
            }
        }
    }

    default String truncate(String label) {
        return (label != null && label.length() > Persistable.MAX_LABEL_LENGTH ? label.substring(0, Persistable.MAX_LABEL_LENGTH) : label);
    }
}
