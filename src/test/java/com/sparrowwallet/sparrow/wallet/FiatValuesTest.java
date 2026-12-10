package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.CurrencyRate;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.net.ExchangeSource;
import com.sparrowwallet.sparrow.net.HistoricalRateCache;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Date;

public class FiatValuesTest {
    private static final Currency USD = Currency.getInstance("USD");
    private static final Currency EUR = Currency.getInstance("EUR");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T11:00:00Z"), ZoneOffset.UTC);
    private static final Sha256Hash TXID = Sha256Hash.of(new byte[] {1});
    private static final FiatValues.Rate DAILY_RATE_7TH = new FiatValues.Rate(new BigDecimal("46000.0"), null, LocalDate.of(2026, 12, 7));
    private static final FiatValues.Rate DAILY_RATE_8TH = new FiatValues.Rate(new BigDecimal("47000.5"), null, LocalDate.of(2026, 12, 8));

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    @BeforeAll
    public static void setup() {
        testHome = TestHome.use(tempHome);
    }

    @AfterAll
    public static void tearDown() {
        testHome.restore();
    }

    private HistoricalRateCache rateCache() throws Exception {
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2026-12-07\":46000.0,\"2026-12-08\":47000.5}}");
        return new HistoricalRateCache(ratesDir, CLOCK);
    }

    private static BlockTransaction transaction(String date) {
        return new BlockTransaction(TXID, date == null ? 0 : 850000, date == null ? null : Date.from(Instant.parse(date)), null, null);
    }

    @Test
    public void rateIsTheDailyRateOfTheDayATransactionWasConfirmedAndOtherwiseTheCurrentRate() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        Wallet wallet = new Wallet("wallet");

        ExchangeSource source = ExchangeSource.COINGECKO;
        Assertions.assertEquals(DAILY_RATE_7TH, fiatValues.getRate(wallet, transaction("2026-12-07T23:59:59Z"), source, USD));
        Assertions.assertEquals(DAILY_RATE_8TH, fiatValues.getRate(wallet, transaction("2026-12-08T00:00:00Z"), source, USD));
        Assertions.assertEquals(new FiatValues.Rate(new BigDecimal("48000.25"), null, null), fiatValues.getRate(wallet, transaction("2026-12-09T00:00:00Z"), source, USD));
        Assertions.assertEquals(new FiatValues.Rate(new BigDecimal("48000.25"), null, null), fiatValues.getRate(wallet, transaction(null), source, USD));

        //A transaction has no rate where none is held for its day, for its currency or for the exchange source, which is never shown as a rate of zero
        Assertions.assertNull(fiatValues.getRate(wallet, transaction("2026-12-06T12:00:00Z"), ExchangeSource.COINGECKO, USD));
        Assertions.assertNull(fiatValues.getRate(wallet, transaction("2026-12-08T12:00:00Z"), ExchangeSource.COINGECKO, EUR));
        Assertions.assertNull(fiatValues.getRate(wallet, transaction("2026-12-08T12:00:00Z"), ExchangeSource.MEMPOOL_SPACE, USD));
        Assertions.assertNull(fiatValues.getRate(wallet, transaction(null), ExchangeSource.COINGECKO, EUR));
    }

    @Test
    public void currentRateIsOnlyARateWhereItIsAvailableInTheCurrency() throws Exception {
        HistoricalRateCache rateCache = rateCache();
        Wallet wallet = new Wallet("wallet");

        Assertions.assertNull(new FiatValues(rateCache, () -> null).getRate(wallet, transaction(null), ExchangeSource.COINGECKO, USD));
        Assertions.assertNull(new FiatValues(rateCache, () -> new CurrencyRate(USD, null)).getRate(wallet, transaction(null), ExchangeSource.COINGECKO, USD));
        Assertions.assertNull(new FiatValues(rateCache, () -> new CurrencyRate(USD, 0.0)).getRate(wallet, transaction(null), ExchangeSource.COINGECKO, USD));
        Assertions.assertNull(new FiatValues(rateCache, () -> new CurrencyRate(USD, -48000.0)).getRate(wallet, transaction(null), ExchangeSource.COINGECKO, USD));
        Assertions.assertNull(new FiatValues(rateCache, () -> new CurrencyRate(USD, Double.NaN)).getRate(wallet, transaction(null), ExchangeSource.COINGECKO, USD));
        Assertions.assertNull(new FiatValues(rateCache, () -> new CurrencyRate(USD, Double.POSITIVE_INFINITY)).getRate(wallet, transaction(null), ExchangeSource.COINGECKO, USD));
        Assertions.assertNull(new FiatValues(rateCache, () -> new CurrencyRate(EUR, 44000.0)).getRate(wallet, transaction(null), ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(DAILY_RATE_8TH,
                new FiatValues(rateCache, () -> new CurrencyRate(EUR, 44000.0)).getRate(wallet, transaction("2026-12-08T12:00:00Z"), ExchangeSource.COINGECKO, USD));
    }

    @Test
    public void rateStoredForATransactionIsUsedInPlaceOfAnyOther() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));

        for(FiatRate.Source source : FiatRate.Source.values()) {
            Wallet wallet = new Wallet("wallet");
            wallet.setFiatRate(TXID, USD, new FiatRate(new BigDecimal("95000.12"), source));

            FiatValues.Rate storedRate = new FiatValues.Rate(new BigDecimal("95000.12000000"), source, null);
            Assertions.assertEquals(storedRate, fiatValues.getRate(wallet, transaction("2026-12-08T12:00:00Z"), ExchangeSource.COINGECKO, USD));
            Assertions.assertEquals(storedRate, fiatValues.getRate(wallet, transaction("2026-12-06T12:00:00Z"), ExchangeSource.COINGECKO, USD));
            Assertions.assertEquals(storedRate, fiatValues.getRate(wallet, transaction(null), ExchangeSource.COINGECKO, USD));
            Assertions.assertEquals(storedRate, fiatValues.getRate(wallet, transaction("2026-12-08T12:00:00Z"), ExchangeSource.NONE, USD));

            //The rate is that of the currency it was stored for, and of the transaction it was stored for
            Assertions.assertNull(fiatValues.getRate(wallet, transaction("2026-12-08T12:00:00Z"), ExchangeSource.COINGECKO, EUR));
            BlockTransaction otherTransaction = new BlockTransaction(Sha256Hash.of(new byte[] {2}), 850000, Date.from(Instant.parse("2026-12-08T12:00:00Z")), null, null);
            Assertions.assertEquals(DAILY_RATE_8TH, fiatValues.getRate(wallet, otherTransaction, ExchangeSource.COINGECKO, USD));
        }
    }

    @Test
    public void storedRateOfZeroIsARateAndNotTheAbsenceOfOne() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        Wallet wallet = new Wallet("wallet");
        wallet.setFiatRate(TXID, USD, new FiatRate(BigDecimal.ZERO, FiatRate.Source.USER));

        FiatValues.Rate rate = fiatValues.getRate(wallet, transaction("2026-12-08T12:00:00Z"), ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(new FiatValues.Rate(new BigDecimal("0.00000000"), FiatRate.Source.USER, null), rate);
        Assertions.assertEquals("0.00", FiatValues.getValue(rate.rate(), -300_000L, USD).toPlainString());
    }

    @Test
    public void rateStoredInTheMasterWalletIsThatOfItsAccountsAndNestedWallets() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        Wallet master = new Wallet("master");
        Wallet account = new Wallet("account");
        account.setMasterWallet(master);
        master.setFiatRate(TXID, USD, new FiatRate(new BigDecimal("95000.12"), FiatRate.Source.IMPORTED));

        Assertions.assertEquals(new FiatValues.Rate(new BigDecimal("95000.12000000"), FiatRate.Source.IMPORTED, null),
                fiatValues.getRate(account, transaction("2026-12-08T12:00:00Z"), ExchangeSource.COINGECKO, USD));
    }

    @Test
    public void valueHasTheSignOfTheAmountAndIsRoundedForTheCurrency() {
        Assertions.assertEquals("108.00", FiatValues.getValue(new BigDecimal("36000.0"), 300_000L, USD).toPlainString());
        Assertions.assertEquals("-108.00", FiatValues.getValue(new BigDecimal("36000.0"), -300_000L, USD).toPlainString());
        Assertions.assertEquals("0.00", FiatValues.getValue(new BigDecimal("36000.0"), 0L, USD).toPlainString());

        //Half a cent is rounded away from zero, which a value calculated in binary floating point would not do reliably
        Assertions.assertEquals("0.01", FiatValues.getValue(new BigDecimal("50000"), 10L, USD).toPlainString());
        Assertions.assertEquals("-0.01", FiatValues.getValue(new BigDecimal("50000"), -10L, USD).toPlainString());
        Assertions.assertEquals("0.00", FiatValues.getValue(new BigDecimal("49999.99999999"), 10L, USD).toPlainString());
        Assertions.assertEquals("1.01", FiatValues.getValue(new BigDecimal("1.005"), 100_000_000L, USD).toPlainString());
        Assertions.assertEquals(0, FiatValues.getValue(new BigDecimal("49999"), -10L, USD).signum());

        Assertions.assertEquals("5400", FiatValues.getValue(new BigDecimal("5400000.4"), 100_000L, Currency.getInstance("JPY")).toPlainString());
        Assertions.assertEquals("29.235", FiatValues.getValue(new BigDecimal("29234.5"), 100_000L, Currency.getInstance("KWD")).toPlainString());
        Assertions.assertEquals("29.23", FiatValues.getValue(new BigDecimal("29.2349"), 100_000_000L, Currency.getInstance("XAU")).toPlainString());

        //All the bitcoin there can be at the highest rate that can be stored
        Assertions.assertEquals("20999999999999999999999979000000.00", FiatValues.getValue(new BigDecimal("9".repeat(24)), 2_100_000_000_000_000L, USD).toPlainString());
    }

    @Test
    public void currencyIsTheOneSelectedAndTheOneRatesAreRequestedInUntilOneIs() {
        try {
            Config.get().setExchangeSource(null);
            Config.get().setFiatCurrency(null);
            Assertions.assertEquals(ExchangeSource.COINGECKO, FiatValues.getExchangeSource());
            //Before the first rate has arrived the currency is already the one it will be in, so the fiat value column is not hidden and then shown
            Assertions.assertEquals(USD, FiatValues.getCurrency());

            Config.get().setExchangeSource(ExchangeSource.MEMPOOL_SPACE);
            Config.get().setFiatCurrency(EUR);
            Assertions.assertEquals(ExchangeSource.MEMPOOL_SPACE, FiatValues.getExchangeSource());
            Assertions.assertEquals(EUR, FiatValues.getCurrency());

            Config.get().setExchangeSource(ExchangeSource.NONE);
            Assertions.assertNull(FiatValues.getCurrency());
        } finally {
            Config.get().setFiatCurrency(null);
            Config.get().setExchangeSource(null);
        }
    }
}
