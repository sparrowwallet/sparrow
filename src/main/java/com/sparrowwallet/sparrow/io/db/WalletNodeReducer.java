package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.WalletNode;
import org.jdbi.v3.core.result.LinkedHashMapRowReducer;
import org.jdbi.v3.core.result.RowView;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

public class WalletNodeReducer implements LinkedHashMapRowReducer<Long, WalletNode> {
    private static final BlockTransactionHashIndex INPUT_MARKER = new BlockTransactionHashIndex(Sha256Hash.ZERO_HASH, 0, null, null, 0, 0);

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
            //Look up the spending row by id rather than scanning the node's outputs, which is quadratic for a heavily used address
            Map<Long, BlockTransactionHashIndex> nodeTxos = ((WalletNodeMap)map).nodeTxosById.computeIfAbsent(walletNodeId, id -> new HashMap<>());
            Long spentById = rowView.getColumn("blockTransactionHashIndex.spentBy", Long.class);
            if(spentById != null) {
                BlockTransactionHashIndex spentBy = nodeTxos.remove(spentById);
                if(spentBy == null) {
                    throw new IllegalStateException("Cannot find transaction output for " + spentById);
                }
                blockTransactionHashIndex.setSpentBy(spentBy);
                walletNode.getTransactionOutputs().remove(spentBy);
                spentBy.setSpentBy(null);
            }
            nodeTxos.put(blockTransactionHashIndex.getId(), blockTransactionHashIndex);
            if(!walletNode.getTransactionOutputs().add(blockTransactionHashIndex)) {
                //Can only happen if we add an input with the same hash, index, height etc as an existing output
                //Set a marker we will clear when adding the output
                blockTransactionHashIndex.setSpentBy(INPUT_MARKER);
                walletNode.getTransactionOutputs().add(blockTransactionHashIndex);
            }
        }
    }

    //The reducer may be shared between queries, so the per-query index of each node's outputs is held on the container
    private static class WalletNodeMap extends LinkedHashMap<Long, WalletNode> {
        private final Map<Long, Map<Long, BlockTransactionHashIndex>> nodeTxosById = new HashMap<>();
    }
}
