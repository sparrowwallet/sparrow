package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.sparrow.CurrencyRate;

import java.time.Instant;
import java.util.Currency;

public class ExchangeRatesUpdatedEvent {
    private final Currency currency;
    private final Double btcRate;
    //The event is created as the rate is retrieved, and the rate is held for as long as no later one arrives
    private final Instant fetched = Instant.now();

    public ExchangeRatesUpdatedEvent(Currency currency, Double btcRate) {
        this.currency = currency;
        this.btcRate = btcRate;
    }

    public Currency getCurrency() {
        return currency;
    }

    public Double getBtcRate() {
        return btcRate;
    }

    public CurrencyRate getCurrencyRate() {
        return new CurrencyRate(currency, btcRate, fetched);
    }
}
