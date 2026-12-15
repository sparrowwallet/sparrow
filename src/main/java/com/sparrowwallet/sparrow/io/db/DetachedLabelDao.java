package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.wallet.Persistable;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.statement.SqlBatch;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

import java.util.*;

public interface DetachedLabelDao {
    @SqlQuery("select entry, label from detachedLabel")
    @RegisterRowMapper(DetachedLabelMapper.class)
    Map<String, String> getAll();

    @SqlBatch("insert into detachedLabel (entry, label) values (?, ?)")
    void insertDetachedLabels(List<String> entries, List<String> labels);

    @SqlBatch("merge into detachedLabel (entry, label) key (entry) values (?, ?)")
    void mergeDetachedLabels(List<String> entries, List<String> labels);

    @SqlBatch("delete from detachedLabel where entry = ?")
    void deleteDetachedLabels(List<String> entries);

    @SqlUpdate("delete from detachedLabel")
    void clear();

    /**
     * Stores the detached labels of the wallet, writing only those that differ from what is stored
     */
    default void update(Wallet wallet) {
        Map<String, String> detachedLabels = new HashMap<>();
        for(Map.Entry<String, String> labelEntry : new HashSet<>(wallet.getDetachedLabels().entrySet())) {
            detachedLabels.put(truncate(labelEntry.getKey(), 80), truncate(labelEntry.getValue(), Persistable.MAX_LABEL_LENGTH));
        }

        Map<String, String> stored = getAll();
        List<String> removed = stored.keySet().stream().filter(entry -> !detachedLabels.containsKey(entry)).toList();
        if(!removed.isEmpty()) {
            deleteDetachedLabels(removed);
        }

        List<String> entries = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for(Map.Entry<String, String> labelEntry : detachedLabels.entrySet()) {
            if(!labelEntry.getValue().equals(stored.get(labelEntry.getKey()))) {
                entries.add(labelEntry.getKey());
                labels.add(labelEntry.getValue());
            }
        }

        if(!entries.isEmpty()) {
            mergeDetachedLabels(entries, labels);
        }
    }

    default void clearAndAddAll(Wallet wallet) {
        clear();

        List<String> entries = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for(Map.Entry<String, String> labelEntry : new HashSet<>(wallet.getDetachedLabels().entrySet())) {
            entries.add(truncate(labelEntry.getKey(), 80));
            labels.add(truncate(labelEntry.getValue(), Persistable.MAX_LABEL_LENGTH));
        }

        insertDetachedLabels(entries, labels);
    }

    default String truncate(String label, int length) {
        return (label != null && label.length() > length ? label.substring(0, length) : label);
    }
}
