package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.StandardAccount;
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
import java.nio.ByteBuffer;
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
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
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
    public void recordedRateIsRemovedWithATransactionNoWalletHoldsAnyLonger() {
        BlockTransaction replaced = transaction(1, 0, null);
        BlockTransaction transfer = transaction(2, 0, null);
        BlockTransaction entered = transaction(3, 0, null);
        Wallet master = wallet(transfer);
        master.setName("master");
        Wallet account = wallet();
        account.setMasterWallet(master);
        master.getChildWallets().add(account);

        FiatRate recordedRate = new FiatRate(new BigDecimal("48000.25"), FiatRate.Source.RECORDED);
        FiatRate enteredRate = new FiatRate(new BigDecimal("48100"), FiatRate.Source.USER);
        master.setFiatRate(replaced.getHash(), USD, recordedRate);
        master.setFiatRate(replaced.getHash(), EUR, recordedRate);
        master.setFiatRate(transfer.getHash(), USD, recordedRate);
        master.setFiatRate(entered.getHash(), USD, enteredRate);

        //The account held all three, of which the master wallet still holds the transfer
        Map<FiatRate.Key, FiatRate> expectedRates = new HashMap<>();
        expectedRates.put(new FiatRate.Key(replaced.getHash(), USD), null);
        expectedRates.put(new FiatRate.Key(replaced.getHash(), EUR), null);
        Map<FiatRate.Key, FiatRate> removedRates = FiatValues.removeRecordedRates(account, Set.of(replaced.getHash(), transfer.getHash(), entered.getHash()));
        Assertions.assertEquals(expectedRates, removedRates);
        Assertions.assertThrows(UnsupportedOperationException.class, () -> removedRates.put(new FiatRate.Key(TXID, USD), recordedRate));
        Assertions.assertEquals(Map.of(new FiatRate.Key(transfer.getHash(), USD), recordedRate, new FiatRate.Key(entered.getHash(), USD), enteredRate), master.getFiatRates());

        Assertions.assertEquals(Map.of(), FiatValues.removeRecordedRates(master, Set.of()));
        Assertions.assertEquals(Map.of(), FiatValues.removeRecordedRates(master, Set.of(transfer.getHash())));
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

    private static final long BTC = 100_000_000L;

    private static Wallet coinWallet() throws Exception {
        DeterministicSeed seed = new DeterministicSeed("absent essay fox snake vast pumpkin height crouch silent bulb excuse razor", "", 0, DeterministicSeed.Type.BIP39);
        Wallet wallet = new Wallet("coins");
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        wallet.getKeystores().add(Keystore.fromSeed(seed, PolicyType.SINGLE_HD, wallet.getScriptType().getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), null));
        Assertions.assertTrue(wallet.isValid());

        return wallet;
    }

    private static Sha256Hash txid(int id) {
        return Sha256Hash.of(ByteBuffer.allocate(4).putInt(id).array());
    }

    /**
     * Adds a coin of the wallet created by the transaction of the given id, which is unconfirmed where it has no date.
     */
    private static BlockTransactionHashIndex coin(Wallet wallet, int id, int index, long value, String date) {
        return coin(wallet, id, date == null ? 0 : 850000 + id, index, value, date);
    }

    private static BlockTransactionHashIndex coin(Wallet wallet, int id, int height, int index, long value, String date) {
        BlockTransactionHashIndex txo = new BlockTransactionHashIndex(txid(id), height, date == null ? null : Date.from(Instant.parse(date)), null, index, value);
        wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator().next().getTransactionOutputs().add(txo);
        return txo;
    }

    private static void spend(int id, String date, BlockTransactionHashIndex... coins) {
        spend(id, date == null ? 0 : 850000 + id, date, coins);
    }

    private static void spend(int id, int height, String date, BlockTransactionHashIndex... coins) {
        Date confirmed = date == null ? null : Date.from(Instant.parse(date));
        for(int i = 0; i < coins.length; i++) {
            coins[i].setSpentBy(new BlockTransactionHashIndex(txid(id), height, confirmed, null, i, coins[i].getValue()));
        }
    }

    private static void setRate(Wallet wallet, int id, String rate) {
        wallet.setFiatRate(txid(id), USD, new FiatRate(new BigDecimal(rate), FiatRate.Source.USER));
    }

    private static void assertAcquisitionRate(String rate, boolean received, boolean carried, FiatValues.AcquisitionRate acquisitionRate) {
        Assertions.assertNotNull(acquisitionRate);
        Assertions.assertEquals(0, new BigDecimal(rate).compareTo(acquisitionRate.rate()), acquisitionRate.rate().toPlainString());
        Assertions.assertEquals(received, acquisitionRate.transactionRate() != null);
        Assertions.assertEquals(carried, acquisitionRate.carried());
    }

    /**
     * Change is not bought on the day it is made. 1 BTC bought at 10,000 of which 0.1 is spent at 50,000 leaves 0.9 that cost 9,000, and not 45,000.
     */
    @Test
    public void costBasisOfChangeIsThatOfTheCoinsItIsTheChangeOf() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        Wallet wallet = coinWallet();
        BlockTransactionHashIndex received = coin(wallet, 1, 0, BTC, "2026-11-01T12:00:00Z");
        setRate(wallet, 1, "10000");
        BlockTransactionHashIndex change = coin(wallet, 2, 1, 90_000_000L, "2026-11-02T12:00:00Z");
        spend(2, "2026-11-02T12:00:00Z", received);
        setRate(wallet, 2, "50000");
        //The whole of a coin returned to the wallet, as by a mix with the coins of others, and what is left of it after that
        BlockTransactionHashIndex mixed = coin(wallet, 3, 4, 90_000_000L, "2026-11-03T12:00:00Z");
        spend(3, "2026-11-03T12:00:00Z", change);
        BlockTransactionHashIndex remainder = coin(wallet, 4, 0, 12_345_678L, null);
        spend(4, null, mixed);

        Map<Sha256Hash, FiatValues.AcquisitionRate> acquisitionRates = fiatValues.getAcquisitionRates(wallet, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(4, acquisitionRates.size());
        assertAcquisitionRate("10000", true, false, acquisitionRates.get(txid(1)));
        Assertions.assertEquals(FiatRate.Source.USER, acquisitionRates.get(txid(1)).transactionRate().source());
        assertAcquisitionRate("10000", false, true, acquisitionRates.get(txid(2)));
        assertAcquisitionRate("10000", false, true, acquisitionRates.get(txid(3)));
        assertAcquisitionRate("10000", false, true, acquisitionRates.get(txid(4)));
        Assertions.assertEquals(new BigDecimal("9000.00"), FiatValues.getValue(acquisitionRates.get(change.getHash()).rate(), change.getValue(), USD));
        Assertions.assertEquals(new BigDecimal("1234.57"), FiatValues.getValue(acquisitionRates.get(remainder.getHash()).rate(), remainder.getValue(), USD));
    }

    @Test
    public void costBasisOfCoinsSpentTogetherIsSharedByTheCoinsReturnedInProportionToTheirAmounts() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        Wallet wallet = coinWallet();
        BlockTransactionHashIndex first = coin(wallet, 1, 0, BTC, "2026-11-01T12:00:00Z");
        BlockTransactionHashIndex second = coin(wallet, 1, 1, BTC, "2026-11-01T12:00:00Z");
        setRate(wallet, 1, "10000");
        BlockTransactionHashIndex third = coin(wallet, 2, 0, 2 * BTC, "2026-11-02T12:00:00Z");
        setRate(wallet, 2, "20000.5");
        //4 BTC that cost 60,001 are spent, of which 3 BTC return as two coins
        BlockTransactionHashIndex larger = coin(wallet, 3, 0, 2 * BTC, "2026-11-03T12:00:00Z");
        BlockTransactionHashIndex smaller = coin(wallet, 3, 2, BTC, "2026-11-03T12:00:00Z");
        spend(3, "2026-11-03T12:00:00Z", first, second, third);
        setRate(wallet, 3, "99999");

        Map<Sha256Hash, FiatValues.AcquisitionRate> acquisitionRates = fiatValues.getAcquisitionRates(wallet, ExchangeSource.COINGECKO, USD);
        assertAcquisitionRate("15000.25", false, true, acquisitionRates.get(txid(3)));
        Assertions.assertEquals(new BigDecimal("30000.50"), FiatValues.getValue(acquisitionRates.get(larger.getHash()).rate(), larger.getValue(), USD));
        Assertions.assertEquals(new BigDecimal("15000.25"), FiatValues.getValue(acquisitionRates.get(smaller.getHash()).rate(), smaller.getValue(), USD));
    }

    /**
     * A transaction that another party has added inputs to can return more to the wallet than it spent of the wallet's, as it does where the wallet is paid by a payjoin.
     */
    @Test
    public void amountReturnedInExcessOfTheCoinsSpentIsAcquiredAtTheRateOfTheTransaction() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        Wallet wallet = coinWallet();
        BlockTransactionHashIndex received = coin(wallet, 1, 0, BTC, "2026-11-01T12:00:00Z");
        setRate(wallet, 1, "10000");
        BlockTransactionHashIndex paid = coin(wallet, 2, 0, 150_000_000L, "2026-11-02T12:00:00Z");
        spend(2, "2026-11-02T12:00:00Z", received);

        //Without a rate for the transaction there is none for the part received in it
        Map<Sha256Hash, FiatValues.AcquisitionRate> acquisitionRates = fiatValues.getAcquisitionRates(wallet, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(Set.of(txid(1)), acquisitionRates.keySet());

        //1 BTC that cost 10,000 and 0.5 BTC at 50,000
        setRate(wallet, 2, "50000");
        acquisitionRates = fiatValues.getAcquisitionRates(wallet, ExchangeSource.COINGECKO, USD);
        assertAcquisitionRate("23333.33333333333333333333333333333", true, true, acquisitionRates.get(txid(2)));
        Assertions.assertEquals(new BigDecimal("35000.00"), FiatValues.getValue(acquisitionRates.get(paid.getHash()).rate(), paid.getValue(), USD));
    }

    @Test
    public void coinHasNoCostBasisWhereARateItFollowsFromIsNotKnownAndOneOfNothingWhereThatRateIsNothing() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        Wallet wallet = coinWallet();
        BlockTransactionHashIndex unknown = coin(wallet, 1, 0, BTC, "2026-11-01T12:00:00Z");
        BlockTransactionHashIndex known = coin(wallet, 2, 0, BTC, "2026-11-02T12:00:00Z");
        setRate(wallet, 2, "20000");
        BlockTransactionHashIndex gift = coin(wallet, 3, 0, BTC, "2026-11-02T12:00:00Z");
        setRate(wallet, 3, "0");
        BlockTransactionHashIndex unknownChange = coin(wallet, 4, 0, 50_000_000L, "2026-11-03T12:00:00Z");
        spend(4, "2026-11-03T12:00:00Z", unknown);
        setRate(wallet, 4, "40000");
        coin(wallet, 5, 0, BTC, "2026-11-04T12:00:00Z");
        spend(5, "2026-11-04T12:00:00Z", unknownChange, known);
        setRate(wallet, 5, "40000");
        BlockTransactionHashIndex giftChange = coin(wallet, 6, 0, 50_000_000L, "2026-11-04T12:00:00Z");
        spend(6, "2026-11-04T12:00:00Z", gift);

        Map<Sha256Hash, FiatValues.AcquisitionRate> acquisitionRates = fiatValues.getAcquisitionRates(wallet, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(Set.of(txid(2), txid(3), txid(6)), acquisitionRates.keySet());
        Assertions.assertEquals(new BigDecimal("0.00"), FiatValues.getValue(acquisitionRates.get(giftChange.getHash()).rate(), giftChange.getValue(), USD));

        //The rate entered for the transaction the coin was received in gives every coin that follows from it a cost basis
        setRate(wallet, 1, "10000");
        acquisitionRates = fiatValues.getAcquisitionRates(wallet, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(6, acquisitionRates.size());
        assertAcquisitionRate("10000", false, true, acquisitionRates.get(txid(4)));
        assertAcquisitionRate("16666.66666666666666666666666666667", false, true, acquisitionRates.get(txid(5)));
    }

    @Test
    public void coinIsAcquiredAtTheDailyRateOfTheDayItWasReceivedOrTheCurrentRateWhereNoRateIsStoredForItsTransaction() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> new CurrencyRate(USD, 48000.25));
        Wallet wallet = coinWallet();
        coin(wallet, 1, 0, BTC, "2026-12-07T12:00:00Z");
        BlockTransactionHashIndex unconfirmed = coin(wallet, 2, 0, BTC, null);
        coin(wallet, 3, 0, BTC, null);
        spend(3, null, unconfirmed);

        Map<Sha256Hash, FiatValues.AcquisitionRate> acquisitionRates = fiatValues.getAcquisitionRates(wallet, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(new FiatValues.AcquisitionRate(new BigDecimal("46000.0"), DAILY_RATE_7TH, false), acquisitionRates.get(txid(1)));
        FiatValues.Rate currentRate = new FiatValues.Rate(new BigDecimal("48000.25"), null, null);
        Assertions.assertEquals(new FiatValues.AcquisitionRate(new BigDecimal("48000.25"), currentRate, false), acquisitionRates.get(txid(2)));
        assertAcquisitionRate("48000.25", false, true, acquisitionRates.get(txid(3)));

        Assertions.assertEquals(Map.of(), fiatValues.getAcquisitionRates(wallet, ExchangeSource.COINGECKO, EUR));
    }

    /**
     * The accounts of a wallet file are one wallet to its owner, and a transfer from one to another is neither a sale of the coins nor a purchase of them.
     */
    @Test
    public void costBasisIsCarriedBetweenTheAccountsAndNestedWalletsOfAWalletFile() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        Wallet master = coinWallet();
        Wallet account = master.addChildWallet(StandardAccount.ACCOUNT_1);
        Wallet otherAccount = master.addChildWallet(StandardAccount.ACCOUNT_2);
        BlockTransactionHashIndex received = coin(master, 1, 0, BTC, "2026-11-01T12:00:00Z");
        setRate(master, 1, "10000");
        BlockTransactionHashIndex transferred = coin(account, 2, 0, 60_000_000L, "2026-11-02T12:00:00Z");
        BlockTransactionHashIndex change = coin(master, 2, 1, 39_000_000L, "2026-11-02T12:00:00Z");
        spend(2, "2026-11-02T12:00:00Z", received);
        setRate(account, 2, "50000");
        BlockTransactionHashIndex returned = coin(otherAccount, 3, 0, 99_000_000L, "2026-11-03T12:00:00Z");
        spend(3, "2026-11-03T12:00:00Z", transferred, change);

        //A coin received to a payment code of the wallet is spent with one of an account, and both are returned to another account
        PaymentCode paymentCode = new PaymentCode("PM8TJS2JxQ5ztXUpBBRnpTbcUXbUHy2T1abfrb3KkAAtMEGNbey4oumH7Hc578WgQJhPjBxteQ5GHHToTYHE3A1w6p7tU6KSoFmWBVbFGjKPisZDbP97");
        Wallet nested = master.addChildWallet(paymentCode, ScriptType.P2WPKH, "Nested");
        Assertions.assertTrue(nested.isNested());
        BlockTransactionHashIndex paid = coin(nested, 4, 0, BTC, "2026-11-04T12:00:00Z");
        setRate(master, 4, "30000");
        BlockTransactionHashIndex combined = coin(account, 5, 0, 150_000_000L, "2026-11-05T12:00:00Z");
        spend(5, "2026-11-05T12:00:00Z", returned, paid);

        for(Wallet wallet : new Wallet[] {master, account, otherAccount, nested}) {
            Map<Sha256Hash, FiatValues.AcquisitionRate> acquisitionRates = fiatValues.getAcquisitionRates(wallet, ExchangeSource.COINGECKO, USD);
            Assertions.assertEquals(5, acquisitionRates.size(), wallet.getName());
            assertAcquisitionRate("10000", false, true, acquisitionRates.get(txid(2)));
            assertAcquisitionRate("10000", false, true, acquisitionRates.get(txid(3)));
            assertAcquisitionRate("30000", true, false, acquisitionRates.get(txid(4)));
            Assertions.assertEquals(new BigDecimal("9900.00"), FiatValues.getValue(acquisitionRates.get(returned.getHash()).rate(), returned.getValue(), USD));
            //1.99 BTC that cost 39,900, of which 1.5 BTC return
            Assertions.assertEquals(new BigDecimal("30075.38"), FiatValues.getValue(acquisitionRates.get(combined.getHash()).rate(), combined.getValue(), USD));
        }
    }

    @Test
    public void costBasisFollowsAChainOfTransactionsOfAnyLength() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        Wallet wallet = coinWallet();
        int length = 30000;
        BlockTransactionHashIndex coin = coin(wallet, 1, 0, BTC, "2026-11-01T12:00:00Z");
        setRate(wallet, 1, "12345.67891234");
        //The coins of a wallet are in the order of their heights, so heights that fall along the chain have it followed back from its end
        BlockTransactionHashIndex[] coins = new BlockTransactionHashIndex[length + 1];
        coins[1] = coin;
        for(int id = 2; id <= length; id++) {
            coins[id] = coin(wallet, id, 850000 - id, 0, BTC - id, "2026-11-01T12:00:00Z");
            spend(id, 850000 - id, "2026-11-01T12:00:00Z", coins[id - 1]);
        }
        Assertions.assertEquals(txid(length), wallet.getWalletTxos().keySet().iterator().next().getHash());

        Map<Sha256Hash, FiatValues.AcquisitionRate> acquisitionRates = Assertions.assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> fiatValues.getAcquisitionRates(wallet, ExchangeSource.COINGECKO, USD));
        Assertions.assertEquals(length, acquisitionRates.size());
        assertAcquisitionRate("12345.67891234", false, true, acquisitionRates.get(txid(length)));
    }

    private static void assertDisposal(String amount, String costBasis, String gain, FiatValues.Disposal disposal) {
        Assertions.assertNotNull(disposal);
        Assertions.assertEquals(0, new BigDecimal(amount).compareTo(disposal.amount()), disposal.amount().toPlainString());
        Assertions.assertEquals(new BigDecimal(costBasis), disposal.costBasis());
        Assertions.assertEquals(gain == null ? null : new BigDecimal(gain), disposal.gain());
    }

    /**
     * 1 BTC bought at 10,000 of which 0.1 is spent at 50,000, the fee included: what was spent cost 1,000 and was worth 5,000.
     */
    @Test
    public void gainOfASpendIsTheValueOfWhatLeftTheWalletAtTheRateOfTheTransactionLessItsCostBasis() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        Wallet wallet = coinWallet();
        BlockTransactionHashIndex received = coin(wallet, 1, 0, BTC, "2026-11-01T12:00:00Z");
        setRate(wallet, 1, "10000");
        BlockTransactionHashIndex change = coin(wallet, 2, 1, 90_000_000L, "2026-11-02T12:00:00Z");
        spend(2, "2026-11-02T12:00:00Z", received);
        setRate(wallet, 2, "50000");
        //The change is spent for less than it cost, with a second coin that cost more
        BlockTransactionHashIndex second = coin(wallet, 3, 0, 10_000_000L, "2026-11-03T12:00:00Z");
        setRate(wallet, 3, "60000");
        spend(4, "2026-11-04T12:00:00Z", change, second);
        setRate(wallet, 4, "12345.67");
        //A transaction that returns all it spent, and one that returns more, have nothing that left the wallet
        BlockTransactionHashIndex third = coin(wallet, 5, 0, BTC, "2026-11-05T12:00:00Z");
        setRate(wallet, 5, "20000");
        BlockTransactionHashIndex returned = coin(wallet, 6, 0, BTC, "2026-11-06T12:00:00Z");
        spend(6, "2026-11-06T12:00:00Z", third);
        setRate(wallet, 6, "30000");
        coin(wallet, 7, 0, 2 * BTC, "2026-11-07T12:00:00Z");
        spend(7, "2026-11-07T12:00:00Z", returned);
        setRate(wallet, 7, "30000");

        Map<Sha256Hash, FiatValues.Disposal> disposals = fiatValues.getDisposals(wallet, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(Set.of(txid(2), txid(4)), disposals.keySet());
        assertDisposal("10000000", "1000.00", "4000.00", disposals.get(txid(2)));
        //1 BTC that cost 9,000 and 6,000, worth 12,345.67
        assertDisposal("100000000", "15000.00", "-2654.33", disposals.get(txid(4)));
    }

    @Test
    public void spendHasACostBasisAndNoGainWithoutARateForItsTransactionAndNeitherWhereARateTheCoinsFollowFromIsNotKnown() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        Wallet wallet = coinWallet();
        BlockTransactionHashIndex received = coin(wallet, 1, 0, BTC, "2026-11-01T12:00:00Z");
        setRate(wallet, 1, "10000");
        BlockTransactionHashIndex change = coin(wallet, 2, 0, 75_000_000L, "2026-11-02T12:00:00Z");
        spend(2, "2026-11-02T12:00:00Z", received);
        BlockTransactionHashIndex unknown = coin(wallet, 3, 0, BTC, "2026-11-03T12:00:00Z");
        spend(4, "2026-11-04T12:00:00Z", change, unknown);
        setRate(wallet, 4, "50000");
        BlockTransactionHashIndex gift = coin(wallet, 5, 0, BTC, "2026-11-05T12:00:00Z");
        setRate(wallet, 5, "0");
        spend(6, "2026-11-06T12:00:00Z", gift);
        setRate(wallet, 6, "50000");

        Map<Sha256Hash, FiatValues.Disposal> disposals = fiatValues.getDisposals(wallet, ExchangeSource.COINGECKO, USD);
        Assertions.assertEquals(Set.of(txid(2), txid(6)), disposals.keySet());
        assertDisposal("25000000", "2500.00", null, disposals.get(txid(2)));
        //What cost nothing is all gain
        assertDisposal("100000000", "0.00", "50000.00", disposals.get(txid(6)));

        setRate(wallet, 3, "30000");
        disposals = fiatValues.getDisposals(wallet, ExchangeSource.COINGECKO, USD);
        assertDisposal("175000000", "37500.00", "50000.00", disposals.get(txid(4)));
    }

    /**
     * A transfer to another account of the wallet file is not a sale, so only its fee left the wallet. It is counted for the account that paid it.
     */
    @Test
    public void whatLeftTheWalletIsCountedOnceAcrossTheAccountsThatSpentCoinsInTheTransaction() throws Exception {
        FiatValues fiatValues = new FiatValues(rateCache(), () -> null);
        Wallet master = coinWallet();
        Wallet account = master.addChildWallet(StandardAccount.ACCOUNT_1);
        BlockTransactionHashIndex received = coin(master, 1, 0, BTC, "2026-11-01T12:00:00Z");
        setRate(master, 1, "10000");
        BlockTransactionHashIndex transferred = coin(account, 2, 0, 60_000_000L, "2026-11-02T12:00:00Z");
        BlockTransactionHashIndex change = coin(master, 2, 1, 39_000_000L, "2026-11-02T12:00:00Z");
        spend(2, "2026-11-02T12:00:00Z", received);
        setRate(master, 2, "50000");

        Map<Sha256Hash, FiatValues.Disposal> disposals = fiatValues.getDisposals(master, ExchangeSource.COINGECKO, USD);
        assertDisposal("1000000", "100.00", "400.00", disposals.get(txid(2)));
        Assertions.assertEquals(Map.of(), fiatValues.getDisposals(account, ExchangeSource.COINGECKO, USD));

        //Coins of both accounts are spent together, of which a third are those of the first account. 0.3 BTC leaves the wallet
        BlockTransactionHashIndex added = coin(account, 3, 0, 18_000_000L, "2026-11-03T12:00:00Z");
        setRate(master, 3, "20000");
        coin(account, 4, 0, 87_000_000L, "2026-11-04T12:00:00Z");
        spend(4, "2026-11-04T12:00:00Z", transferred, change, added);
        setRate(master, 4, "40000");

        FiatValues.Disposal masterDisposal = fiatValues.getDisposals(master, ExchangeSource.COINGECKO, USD).get(txid(4));
        FiatValues.Disposal accountDisposal = fiatValues.getDisposals(account, ExchangeSource.COINGECKO, USD).get(txid(4));
        //1.17 BTC that cost 13,500 are spent: 0.3 BTC of it cost 3,461.54 and is worth 12,000
        assertDisposal("10000000", "1153.85", "2846.15", masterDisposal);
        assertDisposal("20000000", "2307.69", "5692.31", accountDisposal);
        Assertions.assertEquals(new BigDecimal("3461.54"), masterDisposal.costBasis().add(accountDisposal.costBasis()));
    }
}
