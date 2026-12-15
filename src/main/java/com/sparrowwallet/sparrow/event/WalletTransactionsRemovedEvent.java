package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.Wallet;

import java.util.Set;

/**
 * Posted when a wallet no longer holds unconfirmed transactions it held before an update of its history, as none of its outputs refer to them any longer.
 */
public class WalletTransactionsRemovedEvent extends WalletChangedEvent {
    private final Set<Sha256Hash> txids;

    public WalletTransactionsRemovedEvent(Wallet wallet, Set<Sha256Hash> txids) {
        super(wallet);
        this.txids = txids;
    }

    public Set<Sha256Hash> getTxids() {
        return txids;
    }
}
