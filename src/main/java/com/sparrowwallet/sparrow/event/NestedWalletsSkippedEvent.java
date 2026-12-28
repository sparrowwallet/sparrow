package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.drongo.wallet.Wallet;

/**
 * Posted when a wallet is opened or imported without some of its nested wallets, as their keys cannot be derived from it.
 */
public class NestedWalletsSkippedEvent {
    private final Wallet masterWallet;

    public NestedWalletsSkippedEvent(Wallet masterWallet) {
        this.masterWallet = masterWallet;
    }

    public Wallet getMasterWallet() {
        return masterWallet;
    }
}
