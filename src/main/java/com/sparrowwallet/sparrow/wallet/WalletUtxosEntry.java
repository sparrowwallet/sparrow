package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.sparrow.io.Config;

import java.util.*;
import java.util.stream.Collectors;

public class WalletUtxosEntry extends Entry {
    public static final int DUST_ATTACK_THRESHOLD_SATS = 1000;
    public static final int DUST_ATTACK_THRESHOLD_SP_SATS = 5000;

    public WalletUtxosEntry(Wallet wallet) {
        super(wallet, wallet.getName(), wallet.getWalletUtxos().entrySet().stream().map(entry -> new UtxoEntry(entry.getValue().getWallet(), entry.getKey(), HashIndexEntry.Type.OUTPUT, entry.getValue())).collect(Collectors.toList()));
        calculateDuplicates();
        calculateDust();
        calculatePublicKeyExposure();
    }

    @Override
    public Long getValue() {
        return 0L;
    }

    @Override
    public String getEntryType() {
        return "Wallet UTXOs";
    }

    @Override
    public Function getWalletFunction() {
        return Function.UTXOS;
    }

    protected void calculateDuplicates() {
        Map<String, UtxoEntry> addressMap = new HashMap<>();

        for(Entry entry : getChildren()) {
            UtxoEntry utxoEntry = (UtxoEntry)entry;
            String address = utxoEntry.getAddress().toString();

            UtxoEntry duplicate = addressMap.get(address);
            if(duplicate != null) {
                duplicate.setDuplicateAddress(true);
                utxoEntry.setDuplicateAddress(true);
            } else {
                addressMap.put(address, utxoEntry);
                utxoEntry.setDuplicateAddress(false);
            }
        }
    }

    protected void calculateDust() {
        Map<Wallet, Map<Sha256Hash, BlockTransaction>> walletTransactions = new HashMap<>();
        Map<Wallet, Map<BlockTransactionHashIndex, WalletNode>> walletTxos = new HashMap<>();
        if(getWallet().getPolicyType() == PolicyType.SINGLE_SP) {
            long dustAttackThreshold = Config.get().getDustAttackThresholdSp();
            for(Entry entry : getChildren()) {
                UtxoEntry utxoEntry = (UtxoEntry) entry;
                utxoEntry.setDustAttack(utxoEntry.getValue() <= dustAttackThreshold && !allInputsFromWallet(utxoEntry, walletTransactions, walletTxos));
            }
        } else {
            long dustAttackThreshold = Config.get().getDustAttackThreshold();
            Set<WalletNode> duplicateNodes = getWallet().getWalletTxos().values().stream()
                    .collect(Collectors.groupingBy(e -> e, Collectors.counting()))
                    .entrySet().stream().filter(e -> e.getValue() > 1).map(Map.Entry::getKey).collect(Collectors.toSet());

            for(Entry entry : getChildren()) {
                UtxoEntry utxoEntry = (UtxoEntry) entry;
                utxoEntry.setDustAttack(utxoEntry.getValue() <= dustAttackThreshold && duplicateNodes.contains(utxoEntry.getNode()) && !allInputsFromWallet(utxoEntry, walletTransactions, walletTxos));
            }
        }
    }

    private static boolean allInputsFromWallet(UtxoEntry utxoEntry, Map<Wallet, Map<Sha256Hash, BlockTransaction>> walletTransactions,
                                               Map<Wallet, Map<BlockTransactionHashIndex, WalletNode>> walletTxos) {
        Wallet wallet = utxoEntry.getWallet();
        return wallet.allInputsFromWallet(walletTransactions.computeIfAbsent(wallet, Wallet::getWalletTransactions), walletTxos.computeIfAbsent(wallet, Wallet::getWalletTxos),
                utxoEntry.getHashIndex().getHash());
    }

    /**
     * Marks the utxos whose address public key is already onchain: the output script holds the key itself, or an earlier spend from the address revealed it
     */
    protected void calculatePublicKeyExposure() {
        Map<WalletNode, Boolean> spentFromNodes = new HashMap<>();

        for(Entry entry : getChildren()) {
            UtxoEntry utxoEntry = (UtxoEntry)entry;
            ScriptType scriptType = utxoEntry.getAddress().getScriptType();
            if(scriptType == ScriptType.P2PK || scriptType == ScriptType.P2TR) {
                utxoEntry.setPublicKeyExposure(UtxoEntry.PublicKeyExposure.SCRIPT_TYPE);
            } else if(spentFromNodes.computeIfAbsent(utxoEntry.getNode(), node -> node.getTransactionOutputs().stream().anyMatch(BlockTransactionHashIndex::isSpent))) {
                utxoEntry.setPublicKeyExposure(UtxoEntry.PublicKeyExposure.SPENT_FROM);
            } else {
                utxoEntry.setPublicKeyExposure(UtxoEntry.PublicKeyExposure.HIDDEN);
            }
        }
    }

    public void updateUtxos() {
        List<Entry> current = getWallet().getWalletUtxos().entrySet().stream().map(entry -> new UtxoEntry(entry.getValue().getWallet(), entry.getKey(), HashIndexEntry.Type.OUTPUT, entry.getValue())).collect(Collectors.toList());
        List<Entry> previous = new ArrayList<>(getChildren());

        List<Entry> entriesAdded = new ArrayList<>(current);
        entriesAdded.removeAll(previous);
        getChildren().addAll(entriesAdded);

        List<Entry> entriesRemoved = new ArrayList<>(previous);
        entriesRemoved.removeAll(current);
        getChildren().removeAll(entriesRemoved);

        calculateDuplicates();
        calculateDust();
        calculatePublicKeyExposure();
    }

    public long getBalance() {
        return getChildren().stream().mapToLong(Entry::getValue).sum();
    }

    public long getMempoolBalance() {
        return getChildren().stream().filter(entry -> ((UtxoEntry)entry).getHashIndex().getHeight() <= 0).mapToLong(Entry::getValue).sum();
    }
}
