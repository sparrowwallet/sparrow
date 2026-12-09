package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.wallet.Wallet;

import java.util.Map;

/**
 * Posted when the labels of outputs paid to others by a wallet's transactions have changed. The changed labels are keyed by output, with a null or blank label for one that was removed.
 */
public class WalletExternalOutputLabelsChangedEvent extends WalletChangedEvent {
    private final Map<HashIndex, String> changedLabels;

    public WalletExternalOutputLabelsChangedEvent(Wallet wallet, Map<HashIndex, String> changedLabels) {
        super(wallet.resolveMasterWallet());
        this.changedLabels = changedLabels;
    }

    public Map<HashIndex, String> getChangedLabels() {
        return changedLabels;
    }
}
