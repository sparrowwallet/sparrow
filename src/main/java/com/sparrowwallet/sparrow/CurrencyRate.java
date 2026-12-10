package com.sparrowwallet.sparrow;

import java.time.Instant;
import java.util.Currency;

public class CurrencyRate {
    private final Currency currency;
    private final Double btcRate;
    private final Instant fetched;

    public CurrencyRate(Currency currency, Double btcRate) {
        this(currency, btcRate, Instant.now());
    }

    /**
     * @param fetched when the rate was retrieved from the exchange source
     */
    public CurrencyRate(Currency currency, Double btcRate, Instant fetched) {
        this.currency = currency;
        this.btcRate = btcRate;
        this.fetched = fetched;
    }

    public Currency getCurrency() {
        return currency;
    }

    public boolean isAvailable() {
        return btcRate != null && btcRate > 0.0;
    }

    public Double getBtcRate() {
        return btcRate;
    }

    public Instant getFetched() {
        return fetched;
    }
}
