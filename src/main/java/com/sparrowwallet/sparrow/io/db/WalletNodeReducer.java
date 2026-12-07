package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.WalletNode;
import org.jdbi.v3.core.result.LinkedHashMapRowReducer;
import org.jdbi.v3.core.result.RowView;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

public class WalletNodeReducer implements LinkedHashMapRowReducer<Long, WalletNode> {
    @Override
    public Map<Long, WalletNode> container() {
        return new WalletNodeMap();
    }

    @Override
    public void accumulate(Map<Long, WalletNode> map, RowView rowView) {
        Long walletNodeId = rowView.getColumn("walletNode.id", Long.class);
        WalletNode walletNode = map.computeIfAbsent(walletNodeId, id -> rowView.getRow(WalletNode.class));

        if(rowView.getColumn("walletNode.parent", Long.class) != null) {
            WalletNode parentNode = map.get(rowView.getColumn("walletNode.parent", Long.class));
            parentNode.getChildren().add(walletNode);
        }

        if(rowView.getColumn("blockTransactionHashIndex.node", Long.class) != null) {
            BlockTransactionHashIndex blockTransactionHashIndex = rowView.getRow(BlockTransactionHashIndex.class);
            Long spentById = rowView.getColumn("blockTransactionHashIndex.spentBy", Long.class);
            if(spentById != null) {
                Map<Long, BlockTransactionHashIndex> nodeTxos = ((WalletNodeMap)map).unspentTxosById.get(walletNodeId);
                BlockTransactionHashIndex spentBy = nodeTxos == null ? null : nodeTxos.remove(spentById);
                if(spentBy == null) {
                    throw new IllegalStateException("Cannot find transaction output for " + spentById);
                }
                blockTransactionHashIndex.setSpentBy(spentBy);
                walletNode.getTransactionOutputs().add(blockTransactionHashIndex);
            } else {
                //A row without a spend is either an unspent output or the input of a spent output, which may equal an unspent output of the same transaction
                //Its spent output follows it, so only the rows left once all are read are unspent outputs
                ((WalletNodeMap)map).unspentTxosById.computeIfAbsent(walletNodeId, id -> new HashMap<>()).put(blockTransactionHashIndex.getId(), blockTransactionHashIndex);
            }
        }
    }

    @Override
    public Stream<WalletNode> stream(Map<Long, WalletNode> map) {
        ((WalletNodeMap)map).unspentTxosById.forEach((walletNodeId, unspentTxos) -> map.get(walletNodeId).getTransactionOutputs().addAll(unspentTxos.values()));
        return map.values().stream();
    }

    //The reducer may be shared between queries, so each node's rows without a spend, its inputs and unspent outputs, are held on the container
    private static class WalletNodeMap extends LinkedHashMap<Long, WalletNode> {
        private final Map<Long, Map<Long, BlockTransactionHashIndex>> unspentTxosById = new HashMap<>();
    }
}
