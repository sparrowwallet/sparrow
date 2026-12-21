package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.drongo.wallet.Wallet;

import java.util.List;

/**
 * Posted when a wallet file is opened without some of the accounts in it, as they were not completely saved.
 */
public class WalletAccountsSkippedEvent {
    private final Wallet masterWallet;
    private final List<String> accountNames;

    public WalletAccountsSkippedEvent(Wallet masterWallet, List<String> accountNames) {
        this.masterWallet = masterWallet;
        this.accountNames = accountNames;
    }

    public Wallet getMasterWallet() {
        return masterWallet;
    }

    public List<String> getAccountNames() {
        return accountNames;
    }
}
