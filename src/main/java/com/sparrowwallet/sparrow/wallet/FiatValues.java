package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.CurrencyRate;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.net.ExchangeSource;
import com.sparrowwallet.sparrow.net.HistoricalRateCache;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Currency;
import java.util.function.Supplier;

/**
 * The fiat rates and values of wallet transactions.
 *
 * The rate of a transaction is the rate stored for it in the wallet where there is one. Otherwise it is the daily rate of the exchange source for the UTC day
 * the transaction was confirmed on, or the current rate where it is unconfirmed or was confirmed today.
 */
public class FiatValues {
    private static final int DEFAULT_FRACTION_DIGITS = 2;

    private final HistoricalRateCache historicalRateCache;
    private final Supplier<CurrencyRate> currentRate;

    public FiatValues() {
        this(HistoricalRateCache.get(), AppServices::getFiatCurrencyExchangeRate);
    }

    public FiatValues(HistoricalRateCache historicalRateCache, Supplier<CurrencyRate> currentRate) {
        this.historicalRateCache = historicalRateCache;
        this.currentRate = currentRate;
    }

    /**
     * Returns the exchange source rates are taken from, which is the one the current rate is requested from until a source has been selected.
     */
    public static ExchangeSource getExchangeSource() {
        return Config.get().getExchangeSource() == null ? AppServices.DEFAULT_EXCHANGE_SOURCE : Config.get().getExchangeSource();
    }

    /**
     * Returns the currency fiat values are shown in, or null where they are not shown.
     * Until a currency has been selected this is the currency the current rate is requested in, whether or not a rate has arrived yet.
     */
    public static Currency getCurrency() {
        if(getExchangeSource() == ExchangeSource.NONE) {
            return null;
        }

        return Config.get().getFiatCurrency() == null ? AppServices.DEFAULT_FIAT_CURRENCY : Config.get().getFiatCurrency();
    }

    /**
     * Returns the price of one bitcoin in the given currency for a transaction of the given wallet, or null where there is none.
     */
    public Rate getRate(Wallet wallet, BlockTransaction blockTransaction, ExchangeSource exchangeSource, Currency currency) {
        FiatRate fiatRate = wallet.getFiatRate(blockTransaction.getHash(), currency);
        if(fiatRate != null) {
            return new Rate(fiatRate.rate(), fiatRate.source(), null);
        }

        //The day is determined once, so that the rate returned is that of the day it is returned with
        LocalDate day = historicalRateCache.getEndedDay(blockTransaction.getDate());
        Double rate;
        if(day != null) {
            rate = historicalRateCache.getDailyRate(exchangeSource, currency, day);
        } else {
            //The current rate is that of the currency last selected, and is only a rate for the transaction if that is the currency asked for
            CurrencyRate currencyRate = currentRate.get();
            rate = currencyRate != null && currency.equals(currencyRate.getCurrency()) ? currencyRate.getBtcRate() : null;
        }

        return HistoricalRateCache.isValidRate(rate) ? new Rate(BigDecimal.valueOf(rate), null, day) : null;
    }

    /**
     * Returns the fiat value of an amount in satoshis at the given rate, with the sign of the amount, rounded to the number of decimal places the currency is written with.
     */
    public static BigDecimal getValue(BigDecimal rate, long amount, Currency currency) {
        return round(rate.multiply(BigDecimal.valueOf(amount)).movePointLeft(8), currency);
    }

    public static BigDecimal round(BigDecimal value, Currency currency) {
        //A currency that is not money, such as a precious metal, has no number of decimal places of its own
        int fractionDigits = currency.getDefaultFractionDigits() < 0 ? DEFAULT_FRACTION_DIGITS : currency.getDefaultFractionDigits();
        return value.setScale(fractionDigits, RoundingMode.HALF_UP);
    }

    /**
     * The price of one bitcoin for a transaction. A rate stored in the wallet has its source, which is null for a rate of the exchange source.
     * A daily rate of the exchange source has the UTC day it is the rate of, which is null for a stored rate and for the current rate.
     */
    public record Rate(BigDecimal rate, FiatRate.Source source, LocalDate day) {}
}
