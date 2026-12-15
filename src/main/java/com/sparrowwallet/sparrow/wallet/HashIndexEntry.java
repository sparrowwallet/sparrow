package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.Status;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.control.DateLabel;
import com.sparrowwallet.sparrow.event.WalletEntryLabelsChangedEvent;
import com.sparrowwallet.sparrow.io.Config;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

public class HashIndexEntry extends Entry implements Comparable<HashIndexEntry> {
    private final Wallet owningWallet;
    private final BlockTransactionHashIndex hashIndex;
    private final Type type;
    private final KeyPurpose keyPurpose;
    //An entry can be shown for longer than the wallet holds its transaction
    private BlockTransaction blockTransaction;

    public HashIndexEntry(Wallet wallet, BlockTransactionHashIndex hashIndex, Type type, KeyPurpose keyPurpose) {
        super(wallet.isNested() ? wallet.getMasterWallet() : wallet, hashIndex.getLabel(), hashIndex.getSpentBy() != null ? List.of(new HashIndexEntry(wallet, hashIndex.getSpentBy(), Type.INPUT, keyPurpose)) : Collections.emptyList());
        this.owningWallet = wallet;
        this.hashIndex = hashIndex;
        this.type = type;
        this.keyPurpose = keyPurpose;
        this.blockTransaction = getWallet().getWalletTransaction(hashIndex.getHash());

        labelProperty().addListener((observable, oldValue, newValue) -> {
            if(!Objects.equals(hashIndex.getLabel(), newValue)) {
                hashIndex.setLabel(newValue);
                EventManager.get().post(new WalletEntryLabelsChangedEvent(wallet, this));
            }
        });
    }

    @Override
    public Wallet getOwningWallet() {
        return owningWallet;
    }

    public BlockTransactionHashIndex getHashIndex() {
        return hashIndex;
    }

    public Type getType() {
        return type;
    }

    public KeyPurpose getKeyPurpose() {
        return keyPurpose;
    }

    public BlockTransaction getBlockTransaction() {
        BlockTransaction walletTransaction = getWallet().getWalletTransaction(hashIndex.getHash());
        if(walletTransaction != null) {
            blockTransaction = walletTransaction;
        }

        return blockTransaction;
    }

    public String getDescription() {
        return (type.equals(Type.INPUT) ? "Spent by input " : "Received from output ") +
                getHashIndex().getHash().toString().substring(0, 8) + "..:" +
                getHashIndex().getIndex() +
                (getHashIndex().getHeight() <= 0 ? " (Unconfirmed)" : " on " + DateLabel.getShortDateFormat(getHashIndex().getDate()));
    }

    public boolean isSpent() {
        return getType().equals(HashIndexEntry.Type.INPUT) || getHashIndex().getSpentBy() != null;
    }

    public boolean isSpendable() {
        return !isSpent() && (hashIndex.getHeight() > 0 || Config.get().isIncludeMempoolOutputs()) && (hashIndex.getStatus() == null || hashIndex.getStatus() != Status.FROZEN);
    }

    @Override
    protected String getUpdatedLabel(Entry entry) {
        return entry instanceof HashIndexEntry hashIndexEntry && hashIndexEntry.hashIndex == hashIndex ? hashIndex.getLabel() : entry.getLabel();
    }

    @Override
    public Long getValue() {
        return hashIndex.getValue();
    }

    @Override
    public String getEntryType() {
        return type == Type.INPUT ? "Input" : "Output";
    }

    @Override
    public Function getWalletFunction() {
        return Function.ADDRESSES;
    }

    public enum Type {
        INPUT, OUTPUT
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof HashIndexEntry)) return false;
        HashIndexEntry that = (HashIndexEntry) o;
        return super.equals(that) &&
                hashIndex == that.hashIndex &&
                type == that.type &&
                keyPurpose == that.keyPurpose;
    }

    @Override
    public int hashCode() {
        return Objects.hash(getWallet(), System.identityHashCode(hashIndex), type, keyPurpose);
    }

    @Override
    public int compareTo(HashIndexEntry o) {
        if(!getType().equals(o.getType())) {
            return o.getType().ordinal() - getType().ordinal();
        }

        if(getHashIndex().getHeight() != o.getHashIndex().getHeight()) {
            return o.getHashIndex().compareHeight(getHashIndex());
        }

        return Long.compare(o.getHashIndex().getIndex(), (int)getHashIndex().getIndex());
    }
}
