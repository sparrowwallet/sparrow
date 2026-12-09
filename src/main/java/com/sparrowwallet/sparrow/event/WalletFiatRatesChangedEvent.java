package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.drongo.wallet.Wallet;

import java.util.Map;

/**
 * Posted when the fiat rates recorded for a wallet's transactions have changed. The changed rates are keyed by transaction and currency, with a null rate for one that was removed.
 * The rates of an account or a nested wallet are those of its master wallet, which is the wallet of this event.
 */
public class WalletFiatRatesChangedEvent extends WalletChangedEvent {
    private final Map<FiatRate.Key, FiatRate> changedRates;

    public WalletFiatRatesChangedEvent(Wallet wallet, Map<FiatRate.Key, FiatRate> changedRates) {
        super(wallet.isMasterWallet() ? wallet : wallet.getMasterWallet());
        this.changedRates = changedRates;
    }

    public Map<FiatRate.Key, FiatRate> getChangedRates() {
        return changedRates;
    }
}
