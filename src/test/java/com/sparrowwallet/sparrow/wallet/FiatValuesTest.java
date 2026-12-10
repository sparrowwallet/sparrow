package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.Currency;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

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
    public void enteredValueIsStoredAsTheRateItImpliesSetByTheUser() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        BlockTransaction transaction = transaction("2026-12-08T12:00:00Z");
        FiatRate.Key key = new FiatRate.Key(TXID, USD);
        FiatRate enteredRate = new FiatRate(new BigDecimal("50000"), FiatRate.Source.USER);

        //The sign of the value is ignored, as the value shown has the sign of the amount
        for(String value : new String[] {"150", "-150", "150.00"}) {
            Wallet wallet = new Wallet("wallet");
            Map<FiatRate.Key, FiatRate> changedRates = fiatValues.setValue(wallet, transaction, -300_000L, new BigDecimal(value), null, ExchangeSource.COINGECKO, USD);
            Assertions.assertEquals(Map.of(key, enteredRate), changedRates);
            Assertions.assertThrows(UnsupportedOperationException.class, () -> changedRates.put(key, null));
            Assertions.assertEquals(Map.of(key, enteredRate), wallet.getFiatRates());

            FiatValues.Rate rate = fiatValues.getRate(wallet, transaction, ExchangeSource.COINGECKO, USD);
            Assertions.assertEquals(new FiatValues.Rate(new BigDecimal("50000.00000000"), FiatRate.Source.USER, null), rate);
            Assertions.assertEquals("-150.00", FiatValues.getValue(rate.rate(), -300_000L, USD).toPlainString());
        }

        //A rate that does not terminate is rounded to the places a rate is stored with
        Wallet wallet = new Wallet("wallet");
        fiatValues.setValue(wallet, transaction, 300L, new BigDecimal("100"), null, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(new BigDecimal("33333333.33333333"), wallet.getFiatRate(TXID, USD).rate());

        //A rate is stored for a transaction the exchange source has none for, and for the currency the value was entered in alone
        BlockTransaction earlyTransaction = transaction("2026-12-06T12:00:00Z");
        Assertions.assertEquals(Map.of(key, enteredRate), fiatValues.setValue(new Wallet("wallet"), earlyTransaction, 300_000L, new BigDecimal("150"), null, ExchangeSource.COINGECKO, USD));
        Assertions.assertNull(wallet.getFiatRate(TXID, EUR));
    }

    @Test
    public void enteredValueReplacesAStoredRateOfAnySource() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        FiatRate.Key key = new FiatRate.Key(TXID, USD);

        for(FiatRate.Source source : FiatRate.Source.values()) {
            Wallet wallet = new Wallet("wallet");
            wallet.setFiatRate(TXID, USD, new FiatRate(new BigDecimal("95000.12"), source));

            FiatRate enteredRate = new FiatRate(new BigDecimal("50000"), FiatRate.Source.USER);
            Assertions.assertEquals(Map.of(key, enteredRate), fiatValues.setValue(wallet, transaction("2026-12-08T12:00:00Z"), -300_000L, new BigDecimal("150"), null, ExchangeSource.COINGECKO, USD));
            Assertions.assertEquals(enteredRate, wallet.getFiatRate(TXID, USD));
        }
    }

    @Test
    public void enteredValueOfZeroIsStoredAsARateOfZero() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        Wallet wallet = new Wallet("wallet");
        FiatRate zeroRate = new FiatRate(BigDecimal.ZERO, FiatRate.Source.USER);

        Map<FiatRate.Key, FiatRate> changedRates = fiatValues.setValue(wallet, transaction("2026-12-08T12:00:00Z"), -300_000L, BigDecimal.ZERO, null, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(Map.of(new FiatRate.Key(TXID, USD), zeroRate), changedRates);
        Assertions.assertEquals(zeroRate, wallet.getFiatRate(TXID, USD));

        //Entering it again changes nothing
        Assertions.assertEquals(Map.of(), fiatValues.setValue(wallet, transaction("2026-12-08T12:00:00Z"), -300_000L, new BigDecimal("0.00"), null, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(zeroRate, wallet.getFiatRate(TXID, USD));
    }

    @Test
    public void enteredValueThatIsAlreadyTheValueChangesNothing() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        BlockTransaction transaction = transaction("2026-12-08T12:00:00Z");

        //At the daily rate of 47000.5 the value shown is 141.00, and entering it does not store that rate as one set by the user
        Wallet wallet = new Wallet("wallet");
        for(String value : new String[] {"141", "-141.00", "141.0"}) {
            Assertions.assertEquals(Map.of(), fiatValues.setValue(wallet, transaction, -300_000L, new BigDecimal(value), null, ExchangeSource.COINGECKO, USD));
            Assertions.assertEquals(Map.of(), wallet.getFiatRates());
        }

        //A stored rate is kept with its source where the value shown for it is entered, as when an edit is started and left unchanged
        for(FiatRate.Source source : FiatRate.Source.values()) {
            FiatRate storedRate = new FiatRate(new BigDecimal("95000.12"), source);
            wallet.setFiatRate(TXID, USD, storedRate);
            BigDecimal shownValue = new BigDecimal("-285.00");
            Assertions.assertEquals(Map.of(), fiatValues.setValue(wallet, transaction, -300_000L, new BigDecimal("285.00"), shownValue, ExchangeSource.COINGECKO, USD));
            Assertions.assertEquals(storedRate, wallet.getFiatRate(TXID, USD));

            //It is kept for a transaction the exchange source has no rate for as well
            Assertions.assertEquals(Map.of(), fiatValues.setValue(wallet, transaction("2026-12-06T12:00:00Z"), -300_000L, new BigDecimal("285"), shownValue, ExchangeSource.COINGECKO, USD));
            Assertions.assertEquals(storedRate, wallet.getFiatRate(TXID, USD));

            //It is kept where the rate of the exchange source gives the value shown too, as nothing was entered
            FiatRate sameValueRate = new FiatRate(new BigDecimal("47000.4"), source);
            wallet.setFiatRate(TXID, USD, sameValueRate);
            Assertions.assertEquals(Map.of(), fiatValues.setValue(wallet, transaction, -300_000L, new BigDecimal("-141.00"), new BigDecimal("-141.00"), ExchangeSource.COINGECKO, USD));
            Assertions.assertEquals(sameValueRate, wallet.getFiatRate(TXID, USD));
        }
    }

    @Test
    public void valueLeftAsItWasShownChangesNothingThoughTheRateOfTheExchangeSourceHasChanged() throws Exception {
        AtomicReference<CurrencyRate> currentRate = new AtomicReference<>(new CurrencyRate(USD, 47000.0));
        FiatValues fiatValues = new FiatValues(rateCache(), currentRate::get);
        BlockTransaction unconfirmed = transaction(null);
        Wallet wallet = new Wallet("wallet");

        //The value shown at the start of the edit is 141.00 at the current rate, which has changed by the time the edit ends
        BigDecimal shownValue = FiatValues.getValue(fiatValues.getRate(wallet, unconfirmed, ExchangeSource.COINGECKO, USD).rate(), -300_000L, USD);
        Assertions.assertEquals("-141.00", shownValue.toPlainString());
        currentRate.set(new CurrencyRate(USD, 47123.33));
        Assertions.assertEquals("-141.37", FiatValues.getValue(fiatValues.getRate(wallet, unconfirmed, ExchangeSource.COINGECKO, USD).rate(), -300_000L, USD).toPlainString());

        for(String value : new String[] {"-141.00", "141.00", "141"}) {
            Assertions.assertEquals(Map.of(), fiatValues.setValue(wallet, unconfirmed, -300_000L, new BigDecimal(value), shownValue, ExchangeSource.COINGECKO, USD));
            Assertions.assertEquals(Map.of(), wallet.getFiatRates());
        }

        //It changes nothing where the current rate has been lost as well
        currentRate.set(null);
        Assertions.assertEquals(Map.of(), fiatValues.setValue(wallet, unconfirmed, -300_000L, new BigDecimal("-141.00"), shownValue, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(Map.of(), wallet.getFiatRates());

        //Another value is stored, and the value shown of a rate that was stored leaves that rate as it is
        currentRate.set(new CurrencyRate(USD, 47123.33));
        FiatRate enteredRate = new FiatRate(new BigDecimal("50000"), FiatRate.Source.USER);
        Assertions.assertEquals(Map.of(new FiatRate.Key(TXID, USD), enteredRate), fiatValues.setValue(wallet, unconfirmed, -300_000L, new BigDecimal("150"), shownValue, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(Map.of(), fiatValues.setValue(wallet, unconfirmed, -300_000L, new BigDecimal("150.00"), new BigDecimal("-150.00"), ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(enteredRate, wallet.getFiatRate(TXID, USD));
    }

    @Test
    public void storedRateIsRemovedByNoValueAndByTheValueAtTheRateOfTheExchangeSource() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        BlockTransaction transaction = transaction("2026-12-08T12:00:00Z");
        FiatRate.Key key = new FiatRate.Key(TXID, USD);

        for(FiatRate.Source source : FiatRate.Source.values()) {
            for(BigDecimal value : new BigDecimal[] {null, new BigDecimal("141.00"), new BigDecimal("-141")}) {
                Wallet wallet = new Wallet("wallet");
                wallet.setFiatRate(TXID, USD, new FiatRate(new BigDecimal("95000.12"), source));
                wallet.setFiatRate(TXID, EUR, new FiatRate(new BigDecimal("88000"), source));

                Map<FiatRate.Key, FiatRate> changedRates = fiatValues.setValue(wallet, transaction, -300_000L, value, null, ExchangeSource.COINGECKO, USD);
                Assertions.assertEquals(Collections.singletonMap(key, null), changedRates);
                Assertions.assertThrows(UnsupportedOperationException.class, () -> changedRates.put(key, null));
                Assertions.assertNull(wallet.getFiatRate(TXID, USD));
                Assertions.assertEquals(DAILY_RATE_8TH, fiatValues.getRate(wallet, transaction, ExchangeSource.COINGECKO, USD));

                //The rate in another currency is not that of the currency shown
                Assertions.assertNotNull(wallet.getFiatRate(TXID, EUR));
            }
        }

        //A stored rate that gives the same value as the rate of the exchange source is removed by entering that value
        Wallet sameValueWallet = new Wallet("wallet");
        sameValueWallet.setFiatRate(TXID, USD, new FiatRate(new BigDecimal("47000.4"), FiatRate.Source.USER));
        Assertions.assertEquals(Collections.singletonMap(key, null), fiatValues.setValue(sameValueWallet, transaction, -300_000L, new BigDecimal("141.00"), null, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(Map.of(), sameValueWallet.getFiatRates());

        //With no rate stored there is nothing to remove, and with no rate of the exchange source the transaction is left without one
        Wallet wallet = new Wallet("wallet");
        Assertions.assertEquals(Map.of(), fiatValues.setValue(wallet, transaction, -300_000L, null, null, ExchangeSource.COINGECKO, USD));
        BlockTransaction earlyTransaction = transaction("2026-12-06T12:00:00Z");
        wallet.setFiatRate(TXID, USD, new FiatRate(new BigDecimal("95000.12"), FiatRate.Source.IMPORTED));
        Assertions.assertEquals(Collections.singletonMap(key, null), fiatValues.setValue(wallet, earlyTransaction, -300_000L, null, null, ExchangeSource.COINGECKO, USD));
        Assertions.assertNull(fiatValues.getRate(wallet, earlyTransaction, ExchangeSource.COINGECKO, USD));
    }

    @Test
    public void enteredValueOfAnAccountIsStoredInItsMasterWallet() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        BlockTransaction transaction = transaction("2026-12-08T12:00:00Z");
        Wallet master = new Wallet("master");
        Wallet account = new Wallet("account");
        account.setMasterWallet(master);

        fiatValues.setValue(account, transaction, -300_000L, new BigDecimal("150"), null, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(new FiatRate(new BigDecimal("50000"), FiatRate.Source.USER), master.getFiatRate(TXID, USD));

        //The other side of a transfer between the accounts is at the same rate, and can remove it
        Assertions.assertEquals("149.50", FiatValues.getValue(fiatValues.getRate(master, transaction, ExchangeSource.COINGECKO, USD).rate(), 299_000L, USD).toPlainString());
        fiatValues.setValue(master, transaction, 299_000L, null, null, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(DAILY_RATE_8TH, fiatValues.getRate(account, transaction, ExchangeSource.COINGECKO, USD));
    }

    @Test
    public void enteredValueThatGivesNoRateThatCanBeStoredIsRefused() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        BlockTransaction transaction = transaction("2026-12-08T12:00:00Z");
        FiatRate storedRate = new FiatRate(new BigDecimal("95000.12"), FiatRate.Source.IMPORTED);
        Wallet wallet = new Wallet("wallet");
        wallet.setFiatRate(TXID, USD, storedRate);

        //There is no rate for a transaction of no net amount, and a rate has a limited number of digits
        Assertions.assertThrows(IllegalArgumentException.class, () -> fiatValues.setValue(wallet, transaction, 0L, new BigDecimal("150"), null, ExchangeSource.COINGECKO, USD));
        Assertions.assertThrows(IllegalArgumentException.class, () -> fiatValues.setValue(wallet, transaction, 1L, new BigDecimal("1E17"), null, ExchangeSource.COINGECKO, USD));
        Assertions.assertThrows(IllegalArgumentException.class, () -> fiatValues.setValue(wallet, transaction, 1L, new BigDecimal("9".repeat(60)), null, ExchangeSource.COINGECKO, USD));
        Assertions.assertThrows(IllegalArgumentException.class, () -> fiatValues.setValue(wallet, transaction, Long.MAX_VALUE, new BigDecimal("0.01"), null, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(Map.of(new FiatRate.Key(TXID, USD), storedRate), wallet.getFiatRates());
    }

    private static BlockTransaction transaction(int id, int height, String date) {
        return new BlockTransaction(Sha256Hash.of(new byte[] {(byte)id}), height, date == null ? null : Date.from(Instant.parse(date)), null, null);
    }

    private static Wallet wallet(BlockTransaction... blockTransactions) {
        Wallet wallet = new Wallet("wallet");
        wallet.updateTransactions(Arrays.stream(blockTransactions).collect(Collectors.toMap(BlockTransaction::getHash, Function.identity())));
        return wallet;
    }

    @Test
    public void currentRateIsRecordedForATransactionFirstSeenUnconfirmed() throws Exception {
        Instant now = CLOCK.instant();
        CurrencyRate currentRate = new CurrencyRate(USD, 48000.25, now.minusSeconds(60));
        BlockTransaction unconfirmed = transaction(1, 0, null);
        BlockTransaction unconfirmedParent = transaction(2, -1, null);
        BlockTransaction confirmedToday = transaction(3, 850000, "2026-12-09T10:30:00Z");
        BlockTransaction confirmedEarlier = transaction(4, 849000, "2026-12-08T12:00:00Z");
        Wallet previousWallet = wallet(confirmedEarlier);
        Wallet wallet = wallet(unconfirmed, unconfirmedParent, confirmedToday, confirmedEarlier);

        FiatRate recordedRate = new FiatRate(new BigDecimal("48000.25"), FiatRate.Source.RECORDED);
        FiatRate.Key parentKey = new FiatRate.Key(unconfirmedParent.getHash(), USD);
        Map<FiatRate.Key, FiatRate> expectedRates = Map.of(new FiatRate.Key(unconfirmed.getHash(), USD), recordedRate, parentKey, recordedRate);
        Map<FiatRate.Key, FiatRate> recordedRates = FiatValues.recordRates(wallet, previousWallet, currentRate, USD, now);
        Assertions.assertEquals(expectedRates, recordedRates);
        Assertions.assertThrows(UnsupportedOperationException.class, () -> recordedRates.put(new FiatRate.Key(TXID, USD), recordedRate));

        //A transaction first seen confirmed has no rate recorded, though it was confirmed today
        Assertions.assertEquals(expectedRates, wallet.getFiatRates());

        //The rate is that of the transaction once it has confirmed and on later days, whatever the current and daily rates then are
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 51000.0));
        FiatValues.Rate rate = new FiatValues.Rate(new BigDecimal("48000.25000000"), FiatRate.Source.RECORDED, null);
        Assertions.assertEquals(rate, fiatValues.getRate(wallet, unconfirmed, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(rate, fiatValues.getRate(wallet, transaction(1, 850001, "2026-12-09T10:45:00Z"), ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(rate, fiatValues.getRate(wallet, transaction(1, 849500, "2026-12-08T10:45:00Z"), ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(new FiatValues.Rate(new BigDecimal("51000.0"), null, null), fiatValues.getRate(wallet, confirmedToday, ExchangeSource.COINGECKO, USD));

        //It is recorded in the currency selected alone
        Assertions.assertNull(wallet.getFiatRate(unconfirmed.getHash(), EUR));
    }

    @Test
    public void rateIsRecordedOnceForATransactionAndReplacesNoRateStoredForIt() {
        Instant now = CLOCK.instant();
        BlockTransaction unconfirmed = transaction(1, 0, null);
        BlockTransaction arrived = transaction(2, 0, null);
        FiatRate.Key key = new FiatRate.Key(arrived.getHash(), USD);

        //A transaction the wallet already had is not first seen now, whether or not a rate was recorded for it then
        Wallet previousWallet = wallet(unconfirmed);
        Wallet wallet = wallet(unconfirmed, arrived);
        FiatRate firstRate = new FiatRate(new BigDecimal("48000.25"), FiatRate.Source.RECORDED);
        Assertions.assertEquals(Map.of(key, firstRate), FiatValues.recordRates(wallet, previousWallet, new CurrencyRate(USD, 48000.25, now), USD, now));
        Assertions.assertEquals(Map.of(key, firstRate), wallet.getFiatRates());

        //The first rate recorded is kept where the transaction is seen again, as when it leaves the mempool and returns
        Assertions.assertEquals(Map.of(), FiatValues.recordRates(wallet, wallet(unconfirmed), new CurrencyRate(USD, 49000.0, now), USD, now));
        Assertions.assertEquals(Map.of(), FiatValues.recordRates(wallet, wallet, new CurrencyRate(USD, 49000.0, now), USD, now));
        Assertions.assertEquals(Map.of(key, firstRate), wallet.getFiatRates());

        //A rate stored for the transaction from any source is kept, and one stored in another currency is not a rate in the one selected
        for(FiatRate.Source source : FiatRate.Source.values()) {
            Wallet storedWallet = wallet(arrived);
            FiatRate storedRate = new FiatRate(new BigDecimal("95000.12"), source);
            storedWallet.setFiatRate(arrived.getHash(), USD, storedRate);
            Assertions.assertEquals(Map.of(), FiatValues.recordRates(storedWallet, new Wallet("wallet"), new CurrencyRate(USD, 49000.0, now), USD, now));
            Assertions.assertEquals(storedRate, storedWallet.getFiatRate(arrived.getHash(), USD));

            FiatRate euroRate = new FiatRate(new BigDecimal("45000"), FiatRate.Source.RECORDED);
            Map<FiatRate.Key, FiatRate> euroRates = FiatValues.recordRates(storedWallet, new Wallet("wallet"), new CurrencyRate(EUR, 45000.0, now), EUR, now);
            Assertions.assertEquals(Map.of(new FiatRate.Key(arrived.getHash(), EUR), euroRate), euroRates);
            Assertions.assertEquals(storedRate, storedWallet.getFiatRate(arrived.getHash(), USD));
        }
    }

    @Test
    public void rateIsNotRecordedWithoutACurrentRateInTheCurrencyThatWasRetrievedRecently() {
        Instant now = CLOCK.instant();
        Wallet previousWallet = new Wallet("wallet");
        Duration maxAge = Duration.ofSeconds(2L * AppServices.RATES_PERIOD_SECS);

        //No currency is selected where there is no exchange source
        Wallet wallet = wallet(transaction(1, 0, null));
        Assertions.assertEquals(Map.of(), FiatValues.recordRates(wallet, previousWallet, new CurrencyRate(USD, 48000.25, now), null, now));
        Assertions.assertEquals(Map.of(), FiatValues.recordRates(wallet, previousWallet, null, USD, now));
        Assertions.assertEquals(Map.of(), FiatValues.recordRates(wallet, previousWallet, new CurrencyRate(EUR, 45000.0, now), USD, now));
        for(Double rate : new Double[] {null, 0.0, -48000.25, Double.NaN, Double.POSITIVE_INFINITY, 1e30, 1e-12}) {
            Assertions.assertEquals(Map.of(), FiatValues.recordRates(wallet, previousWallet, new CurrencyRate(USD, rate, now), USD, now), String.valueOf(rate));
        }

        //A rate that has not been replaced for two periods of the rates service is no longer the current rate, as when the source cannot be reached or Sparrow has gone offline
        Assertions.assertEquals(Map.of(), FiatValues.recordRates(wallet, previousWallet, new CurrencyRate(USD, 48000.25, now.minus(maxAge).minusSeconds(1)), USD, now));
        Assertions.assertEquals(Map.of(), FiatValues.recordRates(wallet, previousWallet, new CurrencyRate(USD, 48000.25, now.minus(Duration.ofDays(1))), USD, now));
        Assertions.assertEquals(Map.of(), wallet.getFiatRates());

        Assertions.assertEquals(1, FiatValues.recordRates(wallet, previousWallet, new CurrencyRate(USD, 48000.25, now.minus(maxAge)), USD, now).size());
        Assertions.assertEquals(1, FiatValues.recordRates(wallet(transaction(1, 0, null)), previousWallet, new CurrencyRate(USD, 48000.25, now.plusSeconds(30)), USD, now).size());
    }

    @Test
    public void rateRecordedForAnAccountOrNestedWalletIsStoredInTheMasterWalletForBothSidesOfATransfer() throws Exception {
        Instant now = CLOCK.instant();
        BlockTransaction transfer = transaction(1, 0, null);
        FiatRate.Key key = new FiatRate.Key(transfer.getHash(), USD);
        Wallet master = wallet(transfer);
        master.setName("master");
        Wallet account = wallet(transfer);
        account.setMasterWallet(master);
        Wallet nested = wallet(transaction(2, 0, null));
        nested.setMasterWallet(master);

        //The account sees the transfer first, and the master a little later at another rate
        FiatRate recordedRate = new FiatRate(new BigDecimal("48000.25"), FiatRate.Source.RECORDED);
        Assertions.assertEquals(Map.of(key, recordedRate), FiatValues.recordRates(account, new Wallet("account"), new CurrencyRate(USD, 48000.25, now), USD, now));
        Assertions.assertEquals(Map.of(), FiatValues.recordRates(master, new Wallet("master"), new CurrencyRate(USD, 48100.0, now), USD, now));
        Assertions.assertEquals(Map.of(key, recordedRate), master.getFiatRates());

        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48100.0));
        FiatValues.Rate rate = new FiatValues.Rate(new BigDecimal("48000.25000000"), FiatRate.Source.RECORDED, null);
        Assertions.assertEquals(rate, fiatValues.getRate(master, transfer, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(rate, fiatValues.getRate(account, transfer, ExchangeSource.COINGECKO, USD));

        Assertions.assertEquals(1, FiatValues.recordRates(nested, new Wallet("nested"), new CurrencyRate(USD, 48100.0, now), USD, now).size());
        Assertions.assertEquals(2, master.getFiatRates().size());
    }

    @Test
    public void recordedRateIsReplacedByAnEnteredValueAndRemovedByNoValue() throws Exception {
        Instant now = CLOCK.instant();
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48100.0));
        BlockTransaction unconfirmed = transaction(1, 0, null);
        FiatRate.Key key = new FiatRate.Key(unconfirmed.getHash(), USD);
        Wallet wallet = wallet(unconfirmed);
        FiatValues.recordRates(wallet, new Wallet("wallet"), new CurrencyRate(USD, 48000.25, now), USD, now);

        FiatRate enteredRate = new FiatRate(new BigDecimal("50000"), FiatRate.Source.USER);
        BigDecimal shownValue = new BigDecimal("-144.00");
        Assertions.assertEquals(Map.of(key, enteredRate), fiatValues.setValue(wallet, unconfirmed, -300_000L, new BigDecimal("150"), shownValue, ExchangeSource.COINGECKO, USD));

        //Once removed the transaction is at the current rate, and is not first seen again
        shownValue = new BigDecimal("-150.00");
        Assertions.assertEquals(Collections.singletonMap(key, null), fiatValues.setValue(wallet, unconfirmed, -300_000L, null, shownValue, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(new FiatValues.Rate(new BigDecimal("48100.0"), null, null), fiatValues.getRate(wallet, unconfirmed, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(Map.of(), FiatValues.recordRates(wallet, wallet(unconfirmed), new CurrencyRate(USD, 48200.0, now), USD, now));
    }

    /**
     * A labels file has the rates its writer took from an exchange source beside those stored for its transactions, at the decimal places of the currency
     * or however many more its writer chose.
     */
    @Test
    public void importedRateIsStoredUnlessItIsTheDailyRateOfTheExchangeSourceAtTheDecimalPlacesItWasWrittenWith() throws Exception {
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2026-12-07\":46000.126456,\"2026-12-08\":47000.0}}");
        Files.writeString(new File(ratesDir, "coingecko_JPY.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2026-12-07\":7150400.5}}");
        FiatValues fiatValues = new FiatValues(new HistoricalRateCache(ratesDir, CLOCK), () -> new CurrencyRate(USD, 48000.25));
        ExchangeSource source = ExchangeSource.COINGECKO;
        BlockTransaction transaction = transaction("2026-12-07T12:00:00Z");
        BlockTransaction nextDayTransaction = transaction("2026-12-08T12:00:00Z");
        Currency jpy = Currency.getInstance("JPY");
        Wallet wallet = new Wallet("wallet");

        for(String rate : new String[] {"46000.13", "46000.126", "46000.1265", "46000.126456", "46000.12645600", "4600012.6456E-2"}) {
            Assertions.assertEquals(Map.of(), fiatValues.importRate(wallet, transaction, new BigDecimal(rate), source, USD), rate);
        }
        for(String rate : new String[] {"47000", "47000.00", "4.7E4"}) {
            Assertions.assertEquals(Map.of(), fiatValues.importRate(wallet, nextDayTransaction, new BigDecimal(rate), source, USD), rate);
        }
        Assertions.assertEquals(Map.of(), fiatValues.importRate(wallet, transaction, new BigDecimal("7150401"), source, jpy));
        Assertions.assertEquals(Map.of(), wallet.getFiatRates());

        //Any other rate is a rate of the transaction's own, however close: a value of 10 BTC changed by one cent moves the rate by 0.001
        for(String rate : new String[] {"46000.12", "46000.14", "46000.1", "46000", "4.6E4", "46000.127", "46000.127456", "0"}) {
            Wallet storedWallet = new Wallet("wallet");
            FiatRate importedRate = new FiatRate(new BigDecimal(rate), FiatRate.Source.IMPORTED);
            Assertions.assertEquals(Map.of(new FiatRate.Key(TXID, USD), importedRate), fiatValues.importRate(storedWallet, transaction, new BigDecimal(rate), source, USD), rate);
            Assertions.assertEquals(Map.of(new FiatRate.Key(TXID, USD), importedRate), storedWallet.getFiatRates(), rate);
        }
        Assertions.assertEquals(1, fiatValues.importRate(wallet, nextDayTransaction, new BigDecimal("47000.001"), source, USD).size());
        Assertions.assertEquals(1, fiatValues.importRate(wallet, transaction, new BigDecimal("7150400"), source, jpy).size());
    }

    /**
     * Earlier releases wrote the daily rate held for the local day of a transaction, having kept the daily rates of the exchange source by the local day they began in.
     * West of UTC that is the rate of the day after the UTC day of most transactions, and east of UTC of those made in the first hours of the local day.
     */
    @Test
    public void importedRateThatIsTheDailyRateOfTheDayAfterTheTransactionIsNotStored() throws Exception {
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        String rates = "{\"2026-12-06\":45000.0,\"2026-12-07\":46000.0,\"2026-12-08\":47000.126456}";
        Files.writeString(new File(ratesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":" + rates + "}");
        FiatValues fiatValues = new FiatValues(new HistoricalRateCache(ratesDir, CLOCK), () -> null);
        BlockTransaction transaction = transaction("2026-12-07T12:00:00Z");
        FiatRate.Key key = new FiatRate.Key(TXID, USD);
        Wallet wallet = new Wallet("wallet");

        Assertions.assertEquals(Map.of(), fiatValues.importRate(wallet, transaction, new BigDecimal("47000.13"), ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(Map.of(), wallet.getFiatRates());

        //An imported rate is removed by it as it is by the rate of the day
        wallet.setFiatRate(TXID, USD, new FiatRate(new BigDecimal("50000"), FiatRate.Source.IMPORTED));
        Assertions.assertEquals(Collections.singletonMap(key, null), fiatValues.importRate(wallet, transaction, new BigDecimal("47000.13"), ExchangeSource.COINGECKO, USD));

        //The rate of the day before was never written for a transaction, nor is that of the day after where none is held for the day of the transaction to take its place
        FiatRate dayBeforeRate = new FiatRate(new BigDecimal("45000"), FiatRate.Source.IMPORTED);
        Assertions.assertEquals(Map.of(key, dayBeforeRate), fiatValues.importRate(wallet, transaction, new BigDecimal("45000.00"), ExchangeSource.COINGECKO, USD));
        BlockTransaction earlier = transaction("2026-12-05T12:00:00Z");
        Assertions.assertEquals(Map.of(key, dayBeforeRate), fiatValues.importRate(new Wallet("wallet"), earlier, new BigDecimal("45000.00"), ExchangeSource.COINGECKO, USD));
    }

    @Test
    public void importedRateIsStoredWhereTheExchangeSourceHasNoDailyRateForTheTransaction() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        BlockTransaction transaction = transaction("2026-12-07T12:00:00Z");
        BigDecimal rate = new BigDecimal("46000.00");
        FiatRate importedRate = new FiatRate(rate, FiatRate.Source.IMPORTED);

        //As on a day it has no rate for, in another currency, and with no exchange source
        BlockTransaction earlier = transaction("2026-12-01T12:00:00Z");
        Assertions.assertEquals(Map.of(new FiatRate.Key(TXID, USD), importedRate), fiatValues.importRate(new Wallet("wallet"), earlier, rate, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(Map.of(new FiatRate.Key(TXID, EUR), importedRate), fiatValues.importRate(new Wallet("wallet"), transaction, rate, ExchangeSource.COINGECKO, EUR));
        Assertions.assertEquals(Map.of(new FiatRate.Key(TXID, USD), importedRate), fiatValues.importRate(new Wallet("wallet"), transaction, rate, ExchangeSource.NONE, USD));

        //The current rate is the rate of no transaction, so a rate equal to it is still that of a transaction that is unconfirmed or was confirmed today
        FiatRate currentRate = new FiatRate(new BigDecimal("48000.25"), FiatRate.Source.IMPORTED);
        for(BlockTransaction current : new BlockTransaction[] {transaction(null), transaction("2026-12-09T10:00:00Z")}) {
            Map<FiatRate.Key, FiatRate> changedRates = fiatValues.importRate(new Wallet("wallet"), current, new BigDecimal("48000.25"), ExchangeSource.COINGECKO, USD);
            Assertions.assertEquals(Map.of(new FiatRate.Key(TXID, USD), currentRate), changedRates);
        }
    }

    @Test
    public void importedRateReplacesAnImportedRateAndNoRateSetByTheUserOrRecorded() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        BlockTransaction transaction = transaction("2026-12-07T12:00:00Z");
        FiatRate.Key key = new FiatRate.Key(TXID, USD);

        for(FiatRate.Source source : FiatRate.Source.values()) {
            Wallet wallet = new Wallet("wallet");
            FiatRate storedRate = new FiatRate(new BigDecimal("95000.12"), source);
            wallet.setFiatRate(TXID, USD, storedRate);

            FiatRate importedRate = new FiatRate(new BigDecimal("50000"), FiatRate.Source.IMPORTED);
            Map<FiatRate.Key, FiatRate> changedRates = fiatValues.importRate(wallet, transaction, new BigDecimal("50000"), ExchangeSource.COINGECKO, USD);
            Assertions.assertEquals(source == FiatRate.Source.IMPORTED ? Map.of(key, importedRate) : Map.of(), changedRates, source.toString());
            Assertions.assertEquals(source == FiatRate.Source.IMPORTED ? importedRate : storedRate, wallet.getFiatRate(TXID, USD), source.toString());

            //The rate already stored changes nothing
            Assertions.assertEquals(Map.of(), fiatValues.importRate(wallet, transaction, new BigDecimal("50000.0"), ExchangeSource.COINGECKO, USD), source.toString());

            //The daily rate of the exchange source in the file removes an imported rate alone
            changedRates = fiatValues.importRate(wallet, transaction, new BigDecimal("46000.00"), ExchangeSource.COINGECKO, USD);
            Assertions.assertEquals(source == FiatRate.Source.IMPORTED ? Collections.singletonMap(key, null) : Map.of(), changedRates, source.toString());
            Assertions.assertEquals(source == FiatRate.Source.IMPORTED ? null : storedRate, wallet.getFiatRate(TXID, USD), source.toString());
        }
    }

    /**
     * A transfer between two accounts of a wallet is one transaction with one rate, whichever account the file is read into first.
     */
    @Test
    public void importedRateOfAnAccountIsStoredInItsMasterWallet() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        BlockTransaction transaction = transaction("2026-12-07T12:00:00Z");
        FiatRate.Key key = new FiatRate.Key(TXID, USD);
        BigDecimal rate = new BigDecimal("46000.4");
        FiatRate importedRate = new FiatRate(rate, FiatRate.Source.IMPORTED);

        Wallet master = new Wallet("master");
        Wallet account = new Wallet("account");
        account.setMasterWallet(master);
        Assertions.assertEquals(Map.of(key, importedRate), fiatValues.importRate(account, transaction, rate, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(Map.of(), fiatValues.importRate(master, transaction, rate, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(Map.of(key, importedRate), master.getFiatRates());
        Assertions.assertEquals(importedRate, account.getFiatRate(TXID, USD));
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
