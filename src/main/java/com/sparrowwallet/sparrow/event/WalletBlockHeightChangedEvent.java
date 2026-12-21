package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.drongo.wallet.Wallet;

/**
 * This event is posted if the current block height has changed for a wallet, and carries the block height the wallet has stored.
 * That is the current block height, except where a silent payments wallet has yet to verify the block headers to it.
 */
public class WalletBlockHeightChangedEvent extends WalletChangedEvent {
    private final Integer blockHeight;

    public WalletBlockHeightChangedEvent(Wallet wallet, Integer blockHeight) {
        super(wallet);
        this.blockHeight = blockHeight;
    }

    public Integer getBlockHeight() {
        return blockHeight;
    }
}
