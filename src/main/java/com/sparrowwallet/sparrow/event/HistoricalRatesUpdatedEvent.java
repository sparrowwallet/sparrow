package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.sparrow.net.ExchangeSource;

import java.util.Currency;

/**
 * Posted when daily rates have been added to those held for an exchange source and currency.
 */
public class HistoricalRatesUpdatedEvent {
    private final ExchangeSource exchangeSource;
    private final Currency currency;

    public HistoricalRatesUpdatedEvent(ExchangeSource exchangeSource, Currency currency) {
        this.exchangeSource = exchangeSource;
        this.currency = currency;
    }

    public ExchangeSource getExchangeSource() {
        return exchangeSource;
    }

    public Currency getCurrency() {
        return currency;
    }
}
