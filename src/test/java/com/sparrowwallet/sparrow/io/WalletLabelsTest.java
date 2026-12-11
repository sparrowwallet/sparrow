package com.sparrowwallet.sparrow.io;

import com.google.common.eventbus.Subscribe;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentScanAddress;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.CurrencyRate;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.event.WalletEntryLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletExternalOutputLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletFiatRatesChangedEvent;
import com.sparrowwallet.sparrow.net.ExchangeSource;
import com.sparrowwallet.sparrow.net.HistoricalRateCache;
import com.sparrowwallet.sparrow.wallet.TransactionEntry;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.stream.Collectors;

public class WalletLabelsTest {
    //BIP84 test vector account key at m/84'/0'/0'
    private static final String XPUB = "xpub6CatWdiZiodmUeTDp8LT5or8nmbKNcuyvz7WyksVFkKB4RHwCD3XyuvPEbvqAQY3rAPshWcMLoP2fMFMKHPJ4ZeZXYVUhLv1VMrjPC7PW6V";
    private static final String MASTER_FINGERPRINT = "73c5da0a";
    private static final String ORIGIN = "wpkh([73c5da0a/84h/0h/0h])";
    //Silent payments scan address at m/352'/0'/0' of the BIP39 mnemonic with fingerprint 60bcd3a7
    private static final String SP_SCAN_ADDRESS = "spscan1qu6d9s9lfd3a99nckpjw7as602lg0950wvcfwg7g4kakhsp32r57qx4853d0ylm42uewydgx6xgz0v20hgthsk2kr84f96jls3q0jywktrv8us5";
    private static final String SP_MASTER_FINGERPRINT = "60bcd3a7";
    private static final String EXTERNAL_ADDRESS = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4";
    private static final byte[] SP_TWEAK = Utils.hexToBytes("1111111111111111111111111111111111111111111111111111111111111111");

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    @BeforeAll
    public static void setup() {
        //Isolate Config.get() from the developer's config, whose settings can otherwise change entry construction (e.g. hiding empty used addresses)
        testHome = TestHome.use(tempHome);
        Network.set(Network.MAINNET);
    }

    @AfterAll
    public static void tearDown() {
        testHome.restore();
    }

    @Test
    public void testExport() throws Exception {
        TestWallet testWallet = createTestWallet();
        applyLabels(testWallet);
        Assertions.assertEquals("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", testWallet.receiveNode0.getAddress().toString());

        WalletLabels walletLabels = new WalletLabels(List.of(testWallet.walletForm));
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        walletLabels.exportWallet(testWallet.wallet, outputStream, null);

        Map<String, JsonObject> labels = parseLabels(outputStream);
        String fundingTxid = testWallet.fundingBlkTx.getHashAsString();
        String spendingTxid = testWallet.spendingBlkTx.getHashAsString();

        JsonObject xpubLabel = labels.get("xpub:" + testWallet.wallet.getKeystores().get(0).getExtendedPublicKey().toString());
        Assertions.assertEquals("Test Keystore", xpubLabel.get("label").getAsString());

        JsonObject fundingTxLabel = labels.get("tx:" + fundingTxid);
        Assertions.assertEquals("Funding transaction", fundingTxLabel.get("label").getAsString());
        Assertions.assertEquals(ORIGIN, fundingTxLabel.get("origin").getAsString());
        Assertions.assertEquals(850000, fundingTxLabel.get("height").getAsInt());
        Assertions.assertEquals("2023-11-14T22:13:20Z", fundingTxLabel.get("time").getAsString());
        Assertions.assertEquals(300000L, fundingTxLabel.get("value").getAsLong());
        Assertions.assertFalse(fundingTxLabel.has("fee"));

        JsonObject spendingTxLabel = labels.get("tx:" + spendingTxid);
        Assertions.assertEquals("Spending transaction", spendingTxLabel.get("label").getAsString());
        Assertions.assertEquals(850001, spendingTxLabel.get("height").getAsInt());
        Assertions.assertEquals(10000L, spendingTxLabel.get("fee").getAsLong());
        Assertions.assertEquals(-100000L, spendingTxLabel.get("value").getAsLong());

        JsonObject addr0Label = labels.get("addr:" + testWallet.receiveNode0.getAddress());
        Assertions.assertEquals("Primary address", addr0Label.get("label").getAsString());
        Assertions.assertEquals("/0/0", addr0Label.get("keypath").getAsString());
        List<Integer> addr0Heights = addr0Label.get("heights").getAsJsonArray().asList().stream().map(JsonElement::getAsInt).toList();
        Assertions.assertEquals(List.of(850000, 850001), addr0Heights);

        JsonObject addr1Label = labels.get("addr:" + testWallet.receiveNode1.getAddress());
        Assertions.assertEquals("Savings address", addr1Label.get("label").getAsString());
        Assertions.assertEquals("/0/1", addr1Label.get("keypath").getAsString());
        Assertions.assertEquals(List.of(850000), addr1Label.get("heights").getAsJsonArray().asList().stream().map(JsonElement::getAsInt).toList());

        JsonObject spentOutputLabel = labels.get("output:" + fundingTxid + ":0");
        Assertions.assertEquals("Received coins", spentOutputLabel.get("label").getAsString());
        Assertions.assertEquals("/0/0", spentOutputLabel.get("keypath").getAsString());
        Assertions.assertEquals(100000L, spentOutputLabel.get("value").getAsLong());
        Assertions.assertFalse(spentOutputLabel.has("spendable"), "Spendable should be omitted for a spent output");

        JsonObject frozenOutputLabel = labels.get("output:" + fundingTxid + ":1");
        Assertions.assertEquals("Frozen coins", frozenOutputLabel.get("label").getAsString());
        Assertions.assertEquals(200000L, frozenOutputLabel.get("value").getAsLong());
        Assertions.assertFalse(frozenOutputLabel.get("spendable").getAsBoolean(), "Spendable should be false for a frozen output");

        JsonObject inputLabel = labels.get("input:" + spendingTxid + ":0");
        Assertions.assertEquals("Spent input", inputLabel.get("label").getAsString());
        Assertions.assertEquals("/0/0", inputLabel.get("keypath").getAsString());
        Assertions.assertEquals(100000L, inputLabel.get("value").getAsLong());
        Assertions.assertEquals(850001, inputLabel.get("height").getAsInt());
    }

    /**
     * The funding transaction confirmed at 2023-11-14 22:13:20 UTC, and the spending transaction a day later. In a time zone ahead of UTC both are on the following local day.
     */
    @Test
    public void exportTakesFiatRatesFromThoseHeldForTheUtcDayOfEachTransaction() throws Exception {
        TestWallet testWallet = createTestWallet();
        String fundingTxid = testWallet.fundingBlkTx.getHashAsString();
        String spendingTxid = testWallet.spendingBlkTx.getHashAsString();

        //Rates last requested on the day of the export are not requested again
        Clock clock = Clock.fixed(Instant.parse("2026-12-09T11:00:00Z"), ZoneOffset.UTC);
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2023-11-14\":36000.0,\"2023-11-15\":37000.5,\"2023-11-16\":99999.0}}");
        File partRatesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(partRatesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2023-11-13\":35000.0,\"2023-11-15\":37000.5}}");

        TimeZone defaultTimeZone = TimeZone.getDefault();
        Config.get().setExchangeSource(ExchangeSource.COINGECKO);
        Config.get().setFiatCurrency(Currency.getInstance("USD"));
        AppServices.onlineProperty().set(true);
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"));

            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(testWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(testWallet.wallet, outputStream, null);
            Map<String, JsonObject> labels = parseLabels(outputStream);
            Assertions.assertEquals("{\"USD\":36000.00}", labels.get("tx:" + fundingTxid).get("rate").toString());
            Assertions.assertEquals("{\"USD\":37000.50}", labels.get("tx:" + spendingTxid).get("rate").toString());
            Assertions.assertEquals("{\"USD\":36.00}", labels.get("output:" + fundingTxid + ":0").get("fmv").toString());
            Assertions.assertEquals("{\"USD\":72.00}", labels.get("output:" + fundingTxid + ":1").get("fmv").toString());
            Assertions.assertEquals("{\"USD\":37.00}", labels.get("input:" + spendingTxid + ":0").get("fmv").toString());

            //A transaction on a day no rate is held for has no rate, whatever is held for the days around it
            outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(testWallet.walletForm), new HistoricalRateCache(partRatesDir, clock), () -> null).exportWallet(testWallet.wallet, outputStream, null);
            labels = parseLabels(outputStream);
            Assertions.assertFalse(labels.get("tx:" + fundingTxid).has("rate"));
            Assertions.assertFalse(labels.get("output:" + fundingTxid + ":0").has("fmv"));
            Assertions.assertEquals("{\"USD\":37000.50}", labels.get("tx:" + spendingTxid).get("rate").toString());
        } finally {
            TimeZone.setDefault(defaultTimeZone);
            AppServices.onlineProperty().set(false);
            Config.get().setFiatCurrency(null);
            Config.get().setExchangeSource(null);
        }
    }

    @Test
    public void transactionsExportTakesFiatValuesFromTheRatesHeldForTheUtcDayOfEachTransaction() throws Exception {
        TestWallet testWallet = createTestWallet();

        Clock clock = Clock.fixed(Instant.parse("2026-12-09T11:00:00Z"), ZoneOffset.UTC);
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "mempool_space_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2023-11-14\":36000.0,\"2023-11-16\":99999.0}}");

        TimeZone defaultTimeZone = TimeZone.getDefault();
        Config.get().setExchangeSource(ExchangeSource.MEMPOOL_SPACE);
        Config.get().setFiatCurrency(Currency.getInstance("USD"));
        AppServices.onlineProperty().set(true);
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"));

            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            new WalletTransactions(testWallet.walletForm, new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(testWallet.wallet, outputStream, null);
            List<String> lines = outputStream.toString(StandardCharsets.UTF_8).lines().toList();
            Assertions.assertTrue(lines.getFirst().endsWith(",Value (USD),Cost Basis (USD),Gain (USD),Txid"), lines.getFirst());

            //300,000 sats were received at a rate of 36,000, and no rate is held for the day 100,000 of them were spent: they have their cost, and no value or gain
            String fundingLine = lines.stream().filter(line -> line.endsWith(testWallet.fundingBlkTx.getHashAsString())).findFirst().orElseThrow();
            String spendingLine = lines.stream().filter(line -> line.endsWith(testWallet.spendingBlkTx.getHashAsString())).findFirst().orElseThrow();
            Assertions.assertTrue(fundingLine.startsWith("2023-11-14 22:13:20,") && fundingLine.endsWith(",108.00,,," + testWallet.fundingBlkTx.getHashAsString()), fundingLine);
            Assertions.assertTrue(spendingLine.startsWith("2023-11-15 22:13:20,") && spendingLine.endsWith(",,36.00,," + testWallet.spendingBlkTx.getHashAsString()), spendingLine);
        } finally {
            TimeZone.setDefault(defaultTimeZone);
            AppServices.onlineProperty().set(false);
            Config.get().setFiatCurrency(null);
            Config.get().setExchangeSource(null);
        }
    }

    @Test
    public void transactionsExportTakesTheFiatValueOfATransactionFromTheRateStoredForIt() throws Exception {
        TestWallet testWallet = createTestWallet();
        String fundingTxid = testWallet.fundingBlkTx.getHashAsString();
        String spendingTxid = testWallet.spendingBlkTx.getHashAsString();
        Currency usd = Currency.getInstance("USD");
        Currency jpy = Currency.getInstance("JPY");

        Clock clock = Clock.fixed(Instant.parse("2026-12-09T11:00:00Z"), ZoneOffset.UTC);
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "mempool_space_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2023-11-14\":36000.0,\"2023-11-15\":37000.0}}");
        Files.writeString(new File(ratesDir, "mempool_space_JPY.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2023-11-15\":5500000.0}}");

        testWallet.wallet.setFiatRate(testWallet.fundingBlkTx.getHash(), usd, new FiatRate(new BigDecimal("40000.005"), FiatRate.Source.USER));
        testWallet.wallet.setFiatRate(testWallet.fundingBlkTx.getHash(), jpy, new FiatRate(new BigDecimal("5400180.4"), FiatRate.Source.IMPORTED));

        Config.get().setExchangeSource(ExchangeSource.MEMPOOL_SPACE);
        Config.get().setFiatCurrency(usd);
        AppServices.onlineProperty().set(true);
        try {
            //300,000 sats were received at the stored rate of 40,000.005, and the transaction without a stored rate keeps the rate of its day
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            new WalletTransactions(testWallet.walletForm, new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(testWallet.wallet, outputStream, null);
            List<String> lines = outputStream.toString(StandardCharsets.UTF_8).lines().toList();
            String fundingLine = lines.stream().filter(line -> line.endsWith(fundingTxid)).findFirst().orElseThrow();
            String spendingLine = lines.stream().filter(line -> line.endsWith(spendingTxid)).findFirst().orElseThrow();
            Assertions.assertTrue(fundingLine.endsWith(",120.00,,," + fundingTxid), fundingLine);
            long spendingSats = testWallet.walletForm.getWalletTransactionsEntry().getChildren().stream()
                    .filter(entry -> ((TransactionEntry)entry).getBlockTransaction().getHash().equals(testWallet.spendingBlkTx.getHash())).findFirst().orElseThrow().getValue();
            BigDecimal spendingValue = new BigDecimal("37000").multiply(BigDecimal.valueOf(spendingSats)).movePointLeft(8).setScale(2, RoundingMode.HALF_UP);
            //The 100,000 sats spent cost 40.00 at the stored rate they were received at, and were worth 37.00 on the day they were spent
            Assertions.assertEquals(-100000L, spendingSats);
            Assertions.assertTrue(spendingLine.endsWith("," + spendingValue.toPlainString() + ",40.00,-3.00," + spendingTxid), spendingLine);

            //A value is written with the decimal places of its currency, and a rate stored for one currency is not the rate of another
            Config.get().setFiatCurrency(jpy);
            outputStream = new ByteArrayOutputStream();
            new WalletTransactions(testWallet.walletForm, new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(testWallet.wallet, outputStream, null);
            lines = outputStream.toString(StandardCharsets.UTF_8).lines().toList();
            Assertions.assertTrue(lines.getFirst().endsWith(",Value (JPY),Cost Basis (JPY),Gain (JPY),Txid"), lines.getFirst());
            fundingLine = lines.stream().filter(line -> line.endsWith(fundingTxid)).findFirst().orElseThrow();
            Assertions.assertTrue(fundingLine.endsWith(",16201,,," + fundingTxid), fundingLine);

            //The rate recorded when a transaction was first seen is the rate of the transaction, not the rate of the day it went on to confirm
            testWallet.wallet.setFiatRate(testWallet.spendingBlkTx.getHash(), jpy, new FiatRate(new BigDecimal("5600000"), FiatRate.Source.RECORDED));
            outputStream = new ByteArrayOutputStream();
            new WalletTransactions(testWallet.walletForm, new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(testWallet.wallet, outputStream, null);
            spendingLine = outputStream.toString(StandardCharsets.UTF_8).lines().filter(line -> line.endsWith(spendingTxid)).findFirst().orElseThrow();
            BigDecimal recordedValue = new BigDecimal("5600000").multiply(BigDecimal.valueOf(spendingSats)).movePointLeft(8).setScale(0, RoundingMode.HALF_UP);
            Assertions.assertTrue(spendingLine.endsWith("," + recordedValue.toPlainString() + ",5400,200," + spendingTxid), spendingLine);
        } finally {
            AppServices.onlineProperty().set(false);
            Config.get().setFiatCurrency(null);
            Config.get().setExchangeSource(null);
        }
    }

    /**
     * The rates service can be retrieving the rate of another currency than the one configured, for a time after the currency is changed or where the currencies of the
     * exchange source could not be retrieved.
     */
    @Test
    public void exportsUseTheCurrentRateOnlyWhereItIsInTheFiatCurrency() throws Exception {
        TestWallet testWallet = createTestWallet();
        String fundingTxid = testWallet.fundingBlkTx.getHashAsString();
        String spendingTxid = testWallet.spendingBlkTx.getHashAsString();
        Currency eur = Currency.getInstance("EUR");

        //The spending transaction confirmed on the current day
        Clock clock = Clock.fixed(Instant.parse("2023-11-15T23:00:00Z"), ZoneOffset.UTC);
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "coingecko_EUR.json").toPath(), "{\"fetched\":\"2023-11-15\",\"rates\":{\"2023-11-14\":33000.0}}");

        Config.get().setExchangeSource(ExchangeSource.COINGECKO);
        Config.get().setFiatCurrency(eur);
        AppServices.onlineProperty().set(true);
        try {
            CurrencyRate usdRate = new CurrencyRate(Currency.getInstance("USD"), 37000.0);
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(testWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> usdRate).exportWallet(testWallet.wallet, outputStream, null);
            Map<String, JsonObject> labels = parseLabels(outputStream);
            Assertions.assertEquals("{\"EUR\":33000.00}", labels.get("tx:" + fundingTxid).get("rate").toString());
            Assertions.assertFalse(labels.get("tx:" + spendingTxid).has("rate"));
            Assertions.assertFalse(labels.get("input:" + spendingTxid + ":0").has("fmv"));

            outputStream = new ByteArrayOutputStream();
            new WalletTransactions(testWallet.walletForm, new HistoricalRateCache(ratesDir, clock), () -> usdRate).exportWallet(testWallet.wallet, outputStream, null);
            List<String> lines = outputStream.toString(StandardCharsets.UTF_8).lines().toList();
            Assertions.assertTrue(lines.stream().anyMatch(line -> line.endsWith(",99.00,,," + fundingTxid)), lines.toString());
            //What was spent has its cost, and neither a value nor a gain without a rate in the fiat currency
            Assertions.assertTrue(lines.stream().anyMatch(line -> line.endsWith(",,33.00,," + spendingTxid)), lines.toString());

            //The current rate in the fiat currency is used for the transaction confirmed today
            CurrencyRate eurRate = new CurrencyRate(eur, 34000.0);
            outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(testWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> eurRate).exportWallet(testWallet.wallet, outputStream, null);
            labels = parseLabels(outputStream);
            Assertions.assertEquals("{\"EUR\":33000.00}", labels.get("tx:" + fundingTxid).get("rate").toString());
            Assertions.assertEquals("{\"EUR\":34000.00}", labels.get("tx:" + spendingTxid).get("rate").toString());
            Assertions.assertEquals("{\"EUR\":34.00}", labels.get("input:" + spendingTxid + ":0").get("fmv").toString());

            outputStream = new ByteArrayOutputStream();
            new WalletTransactions(testWallet.walletForm, new HistoricalRateCache(ratesDir, clock), () -> eurRate).exportWallet(testWallet.wallet, outputStream, null);
            lines = outputStream.toString(StandardCharsets.UTF_8).lines().toList();
            Assertions.assertTrue(lines.stream().anyMatch(line -> line.endsWith(",-34.00,33.00,1.00," + spendingTxid)), lines.toString());
        } finally {
            AppServices.onlineProperty().set(false);
            Config.get().setFiatCurrency(null);
            Config.get().setExchangeSource(null);
        }
    }

    @Test
    public void exportLeavesOutARateTooLargeToBeOne() throws Exception {
        TestWallet testWallet = createTestWallet();
        String fundingTxid = testWallet.fundingBlkTx.getHashAsString();
        String spendingTxid = testWallet.spendingBlkTx.getHashAsString();

        Clock clock = Clock.fixed(Instant.parse("2026-12-09T11:00:00Z"), ZoneOffset.UTC);
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2023-11-14\":1e301,\"2023-11-15\":37000.5}}");

        Config.get().setExchangeSource(ExchangeSource.COINGECKO);
        Config.get().setFiatCurrency(Currency.getInstance("USD"));
        AppServices.onlineProperty().set(true);
        try {
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(testWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(testWallet.wallet, outputStream, null);
            Map<String, JsonObject> labels = parseLabels(outputStream);
            Assertions.assertFalse(labels.get("tx:" + fundingTxid).has("rate"));
            Assertions.assertFalse(labels.get("output:" + fundingTxid + ":0").has("fmv"));
            Assertions.assertEquals("{\"USD\":37000.50}", labels.get("tx:" + spendingTxid).get("rate").toString());

            outputStream = new ByteArrayOutputStream();
            new WalletTransactions(testWallet.walletForm, new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(testWallet.wallet, outputStream, null);
            List<String> lines = outputStream.toString(StandardCharsets.UTF_8).lines().toList();
            Assertions.assertTrue(lines.stream().anyMatch(line -> line.endsWith(",," + fundingTxid)), lines.toString());
        } finally {
            AppServices.onlineProperty().set(false);
            Config.get().setFiatCurrency(null);
            Config.get().setExchangeSource(null);
        }
    }

    /**
     * A rate stored for a transaction is the rate of the transaction whatever exchange source and currency are selected, and is written as it is held.
     * The fiat values of the inputs and outputs of the transaction are those at its rates.
     */
    @Test
    public void exportWritesEveryRateStoredForATransactionInFullAndTheFiatValuesAtIt() throws Exception {
        TestWallet testWallet = createTestWallet();
        Sha256Hash fundingTxid = testWallet.fundingBlkTx.getHash();
        Sha256Hash spendingTxid = testWallet.spendingBlkTx.getHash();
        Currency usd = Currency.getInstance("USD");

        Clock clock = Clock.fixed(Instant.parse("2026-12-09T11:00:00Z"), ZoneOffset.UTC);
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2023-11-14\":36000.0,\"2023-11-15\":37000.5}}");

        testWallet.wallet.setFiatRate(fundingTxid, usd, new FiatRate(new BigDecimal("41234.56789012"), FiatRate.Source.USER));
        testWallet.wallet.setFiatRate(fundingTxid, Currency.getInstance("GBP"), new FiatRate(BigDecimal.ZERO, FiatRate.Source.USER));
        testWallet.wallet.setFiatRate(spendingTxid, Currency.getInstance("EUR"), new FiatRate(new BigDecimal("34000.1"), FiatRate.Source.RECORDED));
        testWallet.wallet.setFiatRate(spendingTxid, Currency.getInstance("JPY"), new FiatRate(new BigDecimal("0.00000001"), FiatRate.Source.IMPORTED));

        Config.get().setExchangeSource(ExchangeSource.COINGECKO);
        Config.get().setFiatCurrency(usd);
        AppServices.onlineProperty().set(true);
        try {
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(testWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(testWallet.wallet, outputStream, null);
            Map<String, JsonObject> labels = parseLabels(outputStream);
            Assertions.assertEquals("{\"GBP\":0,\"USD\":41234.56789012}", labels.get("tx:" + fundingTxid).get("rate").toString());
            Assertions.assertEquals("{\"EUR\":34000.1,\"JPY\":0.00000001,\"USD\":37000.50}", labels.get("tx:" + spendingTxid).get("rate").toString());
            Assertions.assertEquals("{\"GBP\":0.00,\"USD\":41.23}", labels.get("output:" + fundingTxid + ":0").get("fmv").toString());
            Assertions.assertEquals("{\"GBP\":0.00,\"USD\":82.47}", labels.get("output:" + fundingTxid + ":1").get("fmv").toString());
            Assertions.assertEquals("{\"EUR\":34.00,\"JPY\":0,\"USD\":37.00}", labels.get("input:" + spendingTxid + ":0").get("fmv").toString());

            //The rates of the exchange source are not written while it cannot be asked for them, and the rates stored still are
            AppServices.onlineProperty().set(false);
            outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(testWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(testWallet.wallet, outputStream, null);
            labels = parseLabels(outputStream);
            Assertions.assertEquals("{\"GBP\":0,\"USD\":41234.56789012}", labels.get("tx:" + fundingTxid).get("rate").toString());
            Assertions.assertEquals("{\"EUR\":34000.1,\"JPY\":0.00000001}", labels.get("tx:" + spendingTxid).get("rate").toString());
            Assertions.assertEquals("{\"EUR\":34.00,\"JPY\":0}", labels.get("input:" + spendingTxid + ":0").get("fmv").toString());
        } finally {
            AppServices.onlineProperty().set(false);
            Config.get().setFiatCurrency(null);
            Config.get().setExchangeSource(null);
        }
    }

    /**
     * The file does not say where a rate came from, so every rate stored in the wallet it was written from is an imported rate in the wallet it is read into.
     * The rates its writer took from the exchange source are those the reader has from it already.
     */
    @Test
    public void ratesStoredForTransactionsRoundTripAsImportedRates() throws Exception {
        TestWallet sourceWallet = createTestWallet();
        Sha256Hash fundingTxid = sourceWallet.fundingBlkTx.getHash();
        Sha256Hash spendingTxid = sourceWallet.spendingBlkTx.getHash();
        Currency usd = Currency.getInstance("USD");
        Currency eur = Currency.getInstance("EUR");

        Clock clock = Clock.fixed(Instant.parse("2026-12-09T11:00:00Z"), ZoneOffset.UTC);
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2023-11-14\":36000.0,\"2023-11-15\":37000.126456}}");

        sourceWallet.wallet.setFiatRate(fundingTxid, usd, new FiatRate(new BigDecimal("12345.67890123"), FiatRate.Source.USER));
        sourceWallet.wallet.setFiatRate(spendingTxid, eur, new FiatRate(new BigDecimal("34000.1"), FiatRate.Source.RECORDED));

        List<WalletFiatRatesChangedEvent> events = new ArrayList<>();
        Object subscriber = new Object() {
            @Subscribe
            public void walletFiatRatesChanged(WalletFiatRatesChangedEvent event) {
                events.add(event);
            }
        };

        Config.get().setExchangeSource(ExchangeSource.COINGECKO);
        Config.get().setFiatCurrency(usd);
        AppServices.onlineProperty().set(true);
        EventManager.get().register(subscriber);
        try {
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(sourceWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(sourceWallet.wallet, outputStream, null);
            Map<String, JsonObject> exportedLabels = parseLabels(outputStream);
            Assertions.assertEquals("{\"EUR\":34000.1,\"USD\":37000.13}", exportedLabels.get("tx:" + spendingTxid).get("rate").toString());
            String exported = outputStream.toString(StandardCharsets.UTF_8).lines().filter(line -> !line.contains("\"type\":\"xpub\"")).collect(Collectors.joining("\n"));

            TestWallet destinationWallet = createTestWallet();
            new WalletLabels(List.of(destinationWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> null)
                    .importWallet(new ByteArrayInputStream(exported.getBytes(StandardCharsets.UTF_8)), null);

            Map<FiatRate.Key, FiatRate> importedRates = Map.of(new FiatRate.Key(fundingTxid, usd), new FiatRate(new BigDecimal("12345.67890123"), FiatRate.Source.IMPORTED),
                    new FiatRate.Key(spendingTxid, eur), new FiatRate(new BigDecimal("34000.1"), FiatRate.Source.IMPORTED));
            Assertions.assertEquals(importedRates, destinationWallet.wallet.getFiatRates());
            Assertions.assertEquals(1, events.size());
            Assertions.assertSame(destinationWallet.wallet, events.getFirst().getWallet());
            Assertions.assertEquals(importedRates, events.getFirst().getChangedRates());

            outputStream = new ByteArrayOutputStream();
            WalletLabels walletLabels = new WalletLabels(List.of(destinationWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> null);
            walletLabels.exportWallet(destinationWallet.wallet, outputStream, null);
            Map<String, JsonObject> labels = parseLabels(outputStream);
            Assertions.assertEquals(exportedLabels.get("tx:" + fundingTxid).get("rate"), labels.get("tx:" + fundingTxid).get("rate"));
            Assertions.assertEquals(exportedLabels.get("tx:" + spendingTxid).get("rate"), labels.get("tx:" + spendingTxid).get("rate"));

            //A second import of the file changes nothing
            new WalletLabels(List.of(destinationWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> null)
                    .importWallet(new ByteArrayInputStream(exported.getBytes(StandardCharsets.UTF_8)), null);
            Assertions.assertEquals(importedRates, destinationWallet.wallet.getFiatRates());
            Assertions.assertEquals(1, events.size());
        } finally {
            EventManager.get().unregister(subscriber);
            AppServices.onlineProperty().set(false);
            Config.get().setFiatCurrency(null);
            Config.get().setExchangeSource(null);
        }
    }

    /**
     * Two rates can give the same fiat value for the net amount of a transaction where it is small, as it is for a transfer within the wallet, whose net amount is its fee.
     * The rate stored for the transaction is still the rate of the amounts it moved.
     */
    @Test
    public void rateStoredForATransactionRoundTripsWhereItGivesTheValueOfTheExchangeSourceRateForItsNetAmount() throws Exception {
        TestWallet sourceWallet = createTestWallet();
        Sha256Hash fundingTxid = sourceWallet.fundingBlkTx.getHash();
        Currency usd = Currency.getInstance("USD");

        Clock clock = Clock.fixed(Instant.parse("2026-12-09T11:00:00Z"), ZoneOffset.UTC);
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2023-11-14\":36000.0,\"2023-11-15\":37000.5}}");

        //300,000 sats were received, which is 108.00 at the rate of the exchange source and at the rate recorded
        sourceWallet.wallet.setFiatRate(fundingTxid, usd, new FiatRate(new BigDecimal("36001"), FiatRate.Source.RECORDED));

        Config.get().setExchangeSource(ExchangeSource.COINGECKO);
        Config.get().setFiatCurrency(usd);
        AppServices.onlineProperty().set(true);
        try {
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(sourceWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> null).exportWallet(sourceWallet.wallet, outputStream, null);
            Map<String, JsonObject> exportedLabels = parseLabels(outputStream);
            Assertions.assertEquals("{\"USD\":36001}", exportedLabels.get("tx:" + fundingTxid).get("rate").toString());
            String exported = outputStream.toString(StandardCharsets.UTF_8).lines().filter(line -> !line.contains("\"type\":\"xpub\"")).collect(Collectors.joining("\n"));

            TestWallet destinationWallet = createTestWallet();
            WalletLabels walletLabels = new WalletLabels(List.of(destinationWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> null);
            walletLabels.importWallet(new ByteArrayInputStream(exported.getBytes(StandardCharsets.UTF_8)), null);
            FiatRate importedRate = new FiatRate(new BigDecimal("36001"), FiatRate.Source.IMPORTED);
            Assertions.assertEquals(Map.of(new FiatRate.Key(fundingTxid, usd), importedRate), destinationWallet.wallet.getFiatRates());

            outputStream = new ByteArrayOutputStream();
            walletLabels.exportWallet(destinationWallet.wallet, outputStream, null);
            Assertions.assertEquals(exportedLabels.get("tx:" + fundingTxid).get("rate"), parseLabels(outputStream).get("tx:" + fundingTxid).get("rate"));
        } finally {
            AppServices.onlineProperty().set(false);
            Config.get().setFiatCurrency(null);
            Config.get().setExchangeSource(null);
        }
    }

    /**
     * A transaction that is unconfirmed or was confirmed on the day of the export is written with the current rate, as the exchange source has no other for it yet.
     * A wallet the file is read into later keeps that rate for it, as the rate the file has for the transaction, where the daily rate of the day would be
     * the rate of its first moment.
     */
    @Test
    public void currentRateWrittenForATransactionOfTheDayIsAnImportedRateWhereTheFileIsReadLater() throws Exception {
        TestWallet sourceWallet = createTestWallet();
        Sha256Hash fundingTxid = sourceWallet.fundingBlkTx.getHash();
        Sha256Hash spendingTxid = sourceWallet.spendingBlkTx.getHash();
        Currency usd = Currency.getInstance("USD");

        //The spending transaction confirmed on the day of the export
        Clock clock = Clock.fixed(Instant.parse("2023-11-15T23:00:00Z"), ZoneOffset.UTC);
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(ratesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2023-11-15\",\"rates\":{\"2023-11-14\":36000.0}}");
        Clock nextDayClock = Clock.fixed(Instant.parse("2023-11-16T12:00:00Z"), ZoneOffset.UTC);
        File nextDayRatesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        Files.writeString(new File(nextDayRatesDir, "coingecko_USD.json").toPath(), "{\"fetched\":\"2023-11-16\",\"rates\":{\"2023-11-14\":36000.0,\"2023-11-15\":37000.5}}");

        Config.get().setExchangeSource(ExchangeSource.COINGECKO);
        Config.get().setFiatCurrency(usd);
        AppServices.onlineProperty().set(true);
        try {
            CurrencyRate currentRate = new CurrencyRate(usd, 37500.0);
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(sourceWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> currentRate).exportWallet(sourceWallet.wallet, outputStream, null);
            Map<String, JsonObject> labels = parseLabels(outputStream);
            Assertions.assertEquals("{\"USD\":36000.00}", labels.get("tx:" + fundingTxid).get("rate").toString());
            Assertions.assertEquals("{\"USD\":37500.00}", labels.get("tx:" + spendingTxid).get("rate").toString());
            Assertions.assertEquals("{\"USD\":37.50}", labels.get("input:" + spendingTxid + ":0").get("fmv").toString());
            String exported = outputStream.toString(StandardCharsets.UTF_8).lines().filter(line -> !line.contains("\"type\":\"xpub\"")).collect(Collectors.joining("\n"));

            //Read the next day, the rate of the file is not the daily rate the day now has
            TestWallet destinationWallet = createTestWallet();
            new WalletLabels(List.of(destinationWallet.walletForm), new HistoricalRateCache(nextDayRatesDir, nextDayClock), () -> currentRate)
                    .importWallet(new ByteArrayInputStream(exported.getBytes(StandardCharsets.UTF_8)), null);
            FiatRate importedRate = new FiatRate(new BigDecimal("37500"), FiatRate.Source.IMPORTED);
            Assertions.assertEquals(Map.of(new FiatRate.Key(spendingTxid, usd), importedRate), destinationWallet.wallet.getFiatRates());

            //The rate recorded when the transaction was first seen is written in place of the current rate
            sourceWallet.wallet.setFiatRate(spendingTxid, usd, new FiatRate(new BigDecimal("37400"), FiatRate.Source.RECORDED));
            outputStream = new ByteArrayOutputStream();
            new WalletLabels(List.of(sourceWallet.walletForm), new HistoricalRateCache(ratesDir, clock), () -> currentRate).exportWallet(sourceWallet.wallet, outputStream, null);
            labels = parseLabels(outputStream);
            Assertions.assertEquals("{\"USD\":37400}", labels.get("tx:" + spendingTxid).get("rate").toString());
            Assertions.assertEquals("{\"USD\":37.40}", labels.get("input:" + spendingTxid + ":0").get("fmv").toString());
        } finally {
            AppServices.onlineProperty().set(false);
            Config.get().setFiatCurrency(null);
            Config.get().setExchangeSource(null);
        }
    }

    @Test
    public void importIgnoresARateThatCannotBeStoredAndKeepsTheLabelOfItsRecord() throws Exception {
        TestWallet testWallet = createTestWallet();
        Sha256Hash fundingTxid = testWallet.fundingBlkTx.getHash();
        Sha256Hash spendingTxid = testWallet.spendingBlkTx.getHash();

        String unusableRates = String.join(",", "\"USD\":1E999999999", "\"EUR\":-5", "\"ZZZ\":100", "\"usd\":100", "\"\":100", "\"GBP\":1E-999999999", "\"JPY\":null",
                "\"CHF\":{\"a\":1}", "\"CAD\":[1]", "\"AUD\":true", "\"NZD\":1E-20", "\"SEK\":\"abc\"", "\"NOK\":1.000000000000000000000000000000000000000");
        String jsonl = String.join("\n",
                "{\"type\":\"tx\",\"ref\":\"" + fundingTxid + "\",\"label\":\"Funding transaction\",\"rate\":{" + unusableRates + ",\"DKK\":9.5E4,\"PLN\":0}}",
                "{\"type\":\"tx\",\"ref\":\"" + spendingTxid + "\",\"label\":\"Rate that is a list\",\"rate\":[1]}",
                "{\"type\":\"tx\",\"ref\":\"" + spendingTxid + "\",\"rate\":\"USD\"}",
                "{\"type\":\"tx\",\"ref\":\"" + spendingTxid + "\",\"label\":\"Spending transaction\",\"rate\":5}",
                "{\"type\":\"addr\",\"ref\":\"" + testWallet.receiveNode0.getAddress() + "\",\"label\":\"Primary address\",\"rate\":{\"USD\":1}}");

        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        WalletLabels walletLabels = new WalletLabels(List.of(testWallet.walletForm), new HistoricalRateCache(ratesDir, Clock.systemUTC()), () -> null);
        Assertions.assertTimeoutPreemptively(Duration.ofSeconds(20), () -> walletLabels.importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null));

        Assertions.assertEquals("Funding transaction", testWallet.fundingBlkTx.getLabel());
        Assertions.assertEquals("Spending transaction", testWallet.spendingBlkTx.getLabel());
        Assertions.assertEquals("Primary address", testWallet.receiveNode0.getLabel());

        //A rate written with an exponent is stored as any other, and a rate of zero is a rate
        FiatRate.Key exponentKey = new FiatRate.Key(fundingTxid, Currency.getInstance("DKK"));
        Assertions.assertEquals(Map.of(exponentKey, new FiatRate(new BigDecimal("95000"), FiatRate.Source.IMPORTED),
                new FiatRate.Key(fundingTxid, Currency.getInstance("PLN")), new FiatRate(BigDecimal.ZERO, FiatRate.Source.IMPORTED)), testWallet.wallet.getFiatRates());
        Assertions.assertEquals("95000.00000000", testWallet.wallet.getFiatRates().get(exponentKey).rate().toString());
    }

    /**
     * A file has a record for every transaction, whether or not it has a label.
     */
    @Test
    public void importStoresTheRateOfARecordWithNoLabelAndLeavesTheLabelOfTheTransaction() throws Exception {
        TestWallet testWallet = createTestWallet();
        Sha256Hash fundingTxid = testWallet.fundingBlkTx.getHash();
        Sha256Hash spendingTxid = testWallet.spendingBlkTx.getHash();
        Currency usd = Currency.getInstance("USD");
        testWallet.fundingBlkTx.setLabel("Existing label");

        String jsonl = String.join("\n",
                "{\"type\":\"tx\",\"ref\":\"" + fundingTxid + "\",\"rate\":{\"USD\":50000}}",
                "{\"type\":\"tx\",\"ref\":\"" + spendingTxid + "\",\"label\":\" \",\"rate\":{\"USD\":51000.5}}",
                "{\"type\":\"tx\",\"ref\":\"" + spendingTxid + "\",\"label\":\"\"}",
                "{\"type\":\"tx\",\"ref\":\"" + spendingTxid + "\",\"origin\":\"wpkh([00000001/84h/0h/0h])\",\"rate\":{\"EUR\":1}}");

        List<Object> labelEvents = new ArrayList<>();
        List<WalletFiatRatesChangedEvent> rateEvents = new ArrayList<>();
        Object subscriber = new Object() {
            @Subscribe
            public void walletEntryLabelsChanged(WalletEntryLabelsChangedEvent event) {
                labelEvents.add(event);
            }

            @Subscribe
            public void walletFiatRatesChanged(WalletFiatRatesChangedEvent event) {
                rateEvents.add(event);
            }
        };

        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        EventManager.get().register(subscriber);
        try {
            new WalletLabels(List.of(testWallet.walletForm), new HistoricalRateCache(ratesDir, Clock.systemUTC()), () -> null)
                    .importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null);
        } finally {
            EventManager.get().unregister(subscriber);
        }

        Assertions.assertEquals("Existing label", testWallet.fundingBlkTx.getLabel());
        Assertions.assertNull(testWallet.spendingBlkTx.getLabel());
        Map<FiatRate.Key, FiatRate> importedRates = Map.of(new FiatRate.Key(fundingTxid, usd), new FiatRate(new BigDecimal("50000"), FiatRate.Source.IMPORTED),
                new FiatRate.Key(spendingTxid, usd), new FiatRate(new BigDecimal("51000.5"), FiatRate.Source.IMPORTED));
        Assertions.assertEquals(importedRates, testWallet.wallet.getFiatRates());
        Assertions.assertEquals(List.of(), labelEvents);
        Assertions.assertEquals(1, rateEvents.size());
        Assertions.assertEquals(importedRates, rateEvents.getFirst().getChangedRates());
    }

    /**
     * The transactions of a nested wallet are among those of its master wallet, which holds the rates of both.
     */
    @Test
    public void rateOfATransactionOfANestedWalletIsImportedToAndExportedFromItsMasterWallet() throws Exception {
        Wallet wallet = createNestedSpendWallet("nested-rates.json");
        Sha256Hash spendingTxid = wallet.getChildWallets().getFirst().getTransactions().values().stream()
                .filter(blkTx -> wallet.isWalletTxo(blkTx.getTransaction().getInputs().getFirst())).findFirst().orElseThrow().getHash();
        Assertions.assertFalse(wallet.getTransactions().containsKey(spendingTxid));

        String jsonl = "{\"type\":\"tx\",\"ref\":\"" + spendingTxid + "\",\"rate\":{\"USD\":50000.25}}";
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        WalletLabels walletLabels = new WalletLabels(List.of(nestedSpendWalletForm), new HistoricalRateCache(ratesDir, Clock.systemUTC()), () -> null);
        walletLabels.importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null);
        FiatRate importedRate = new FiatRate(new BigDecimal("50000.25"), FiatRate.Source.IMPORTED);
        Assertions.assertEquals(Map.of(new FiatRate.Key(spendingTxid, Currency.getInstance("USD")), importedRate), wallet.getFiatRates());

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        walletLabels.exportWallet(wallet, outputStream, null);
        Map<String, JsonObject> labels = parseLabels(outputStream);
        Assertions.assertEquals("{\"USD\":50000.25}", labels.get("tx:" + spendingTxid).get("rate").toString());
        Assertions.assertEquals("{\"USD\":50.00}", labels.get("input:" + spendingTxid + ":0").get("fmv").toString());
    }

    /**
     * An output paid to another is valued at the rate of its transaction, as the transaction's inputs and outputs of the wallet are. Its label and the rate of its transaction
     * are both kept by the master wallet, and its fiat value in a file is not taken as a rate.
     */
    @Test
    public void outputPaidToAnotherIsValuedAtTheRateOfItsTransaction() throws Exception {
        Wallet wallet = createNestedSpendWallet("nested-external-rates.json");
        Sha256Hash spendingTxid = wallet.getChildWallets().getFirst().getTransactions().values().stream()
                .filter(blkTx -> wallet.isWalletTxo(blkTx.getTransaction().getInputs().getFirst())).findFirst().orElseThrow().getHash();

        String jsonl = String.join("\n",
                "{\"type\":\"tx\",\"ref\":\"" + spendingTxid + "\",\"rate\":{\"USD\":50000.25}}",
                "{\"type\":\"output\",\"ref\":\"" + spendingTxid + ":0\",\"label\":\"Supplier\",\"value\":90000,\"fmv\":{\"EUR\":99.99,\"USD\":12.34}}");
        File ratesDir = Files.createTempDirectory(tempHome, "rates").toFile();
        WalletLabels walletLabels = new WalletLabels(List.of(nestedSpendWalletForm), new HistoricalRateCache(ratesDir, Clock.systemUTC()), () -> null);
        walletLabels.importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null);
        Assertions.assertEquals(Map.of(new HashIndex(spendingTxid, 0), "Supplier"), wallet.getExternalOutputLabels());
        Assertions.assertEquals(Map.of(new FiatRate.Key(spendingTxid, Currency.getInstance("USD")), new FiatRate(new BigDecimal("50000.25"), FiatRate.Source.IMPORTED)),
                wallet.getFiatRates());

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        walletLabels.exportWallet(wallet, outputStream, null);
        Map<String, JsonObject> labels = parseLabels(outputStream);
        Assertions.assertEquals("Supplier", labels.get("output:" + spendingTxid + ":0").get("label").getAsString());
        Assertions.assertEquals("{\"USD\":45.00}", labels.get("output:" + spendingTxid + ":0").get("fmv").toString());
        Assertions.assertEquals("{\"USD\":50.00}", labels.get("input:" + spendingTxid + ":0").get("fmv").toString());
    }

    @Test
    public void testImport() throws Exception {
        TestWallet testWallet = createTestWallet();
        testWallet.fundingTxo1.setStatus(Status.FROZEN);

        String fundingTxid = testWallet.fundingBlkTx.getHashAsString();
        String spendingTxid = testWallet.spendingBlkTx.getHashAsString();
        String jsonl = String.join("\n",
                "{\"type\":\"tx\",\"ref\":\"" + fundingTxid + "\",\"label\":\"Funding transaction\",\"origin\":\"wpkh([73c5da0a/84h/0h/0h])\"}",
                "{\"type\":\"tx\",\"ref\":\"" + spendingTxid + "\",\"label\":\"Wrong origin\",\"origin\":\"wpkh([00000001/84h/0h/0h])\"}",
                "{\"type\":\"addr\",\"ref\":\"" + testWallet.receiveNode0.getAddress() + "\",\"label\":\"Primary address\",\"origin\":\"wpkh([73C5DA0A/84'/0'/0'])\"}",
                "{\"type\":\"output\",\"ref\":\"" + fundingTxid + ":1\",\"spendable\":true}",
                "{\"type\":\"output\",\"ref\":\"" + fundingTxid + ":0\",\"label\":\"Received coins\"}",
                "{\"type\":\"input\",\"ref\":\"" + spendingTxid + ":0\",\"label\":\"Spent input\"}",
                "this line is not valid json or csv",
                spendingTxid + ",Spending transaction");

        WalletLabels walletLabels = new WalletLabels(List.of(testWallet.walletForm));
        Wallet imported = walletLabels.importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null);

        Assertions.assertEquals(testWallet.wallet, imported);
        Assertions.assertEquals("Funding transaction", testWallet.fundingBlkTx.getLabel());
        Assertions.assertEquals("Spending transaction", testWallet.spendingBlkTx.getLabel(), "CSV fallback label should be applied, mismatched origin label should not");
        Assertions.assertEquals("Primary address", testWallet.receiveNode0.getLabel());
        Assertions.assertEquals("Received coins", testWallet.fundingTxo0.getLabel());
        Assertions.assertEquals("Spent input", testWallet.spendingTxi.getLabel());
        Assertions.assertNull(testWallet.fundingTxo1.getStatus(), "Spendable true should thaw a frozen output");
    }

    @Test
    public void testImportSilentPayments() throws Exception {
        SpTestWallet testWallet = createSpTestWallet();

        String fundingTxid = testWallet.fundingBlkTx.getHashAsString();
        String jsonl = String.join("\n",
                "{\"type\":\"tx\",\"ref\":\"" + fundingTxid + "\",\"label\":\"Funding transaction\",\"origin\":\"sp([60bcd3a7/352h/0h/0h])\"}",
                "{\"type\":\"addr\",\"ref\":\"" + testWallet.receiveNode.getAddress() + "\",\"label\":\"Primary address\",\"origin\":\"sp([60BCD3A7/352'/0'/0'])\"}",
                "{\"type\":\"output\",\"ref\":\"" + fundingTxid + ":0\",\"label\":\"Received coins\",\"origin\":\"sp([00000001/352h/0h/0h])\"}");

        WalletLabels walletLabels = new WalletLabels(List.of(testWallet.walletForm));
        walletLabels.importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null);

        Assertions.assertEquals("Funding transaction", testWallet.fundingBlkTx.getLabel());
        Assertions.assertEquals("Primary address", testWallet.receiveNode.getLabel());
        Assertions.assertNull(testWallet.fundingTxo.getLabel(), "Mismatched fingerprint should not apply");
    }

    @Test
    public void testSilentPaymentsRoundTrip() throws Exception {
        SpTestWallet sourceWallet = createSpTestWallet();
        sourceWallet.fundingBlkTx.setLabel("Funding transaction");
        sourceWallet.receiveNode.setLabel("Primary address");
        sourceWallet.fundingTxo.setLabel("Received coins");

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        new WalletLabels(List.of(sourceWallet.walletForm)).exportWallet(sourceWallet.wallet, outputStream, null);

        //Importing a keystore label requires the AppServices singleton, which is not available outside the UI
        String exported = outputStream.toString(StandardCharsets.UTF_8).lines().filter(line -> !line.contains("\"type\":\"spscan\"")).collect(Collectors.joining("\n"));
        Assertions.assertTrue(exported.contains("\"origin\":\"sp([60bcd3a7/352h/0h/0h])\""), "Exported labels should carry the silent payments origin");

        SpTestWallet destinationWallet = createSpTestWallet();
        new WalletLabels(List.of(destinationWallet.walletForm)).importWallet(new ByteArrayInputStream(exported.getBytes(StandardCharsets.UTF_8)), null);

        Assertions.assertEquals("Funding transaction", destinationWallet.fundingBlkTx.getLabel());
        Assertions.assertEquals("Primary address", destinationWallet.receiveNode.getLabel());
        Assertions.assertEquals("Received coins", destinationWallet.fundingTxo.getLabel());
    }

    @Test
    public void testRoundTrip() throws Exception {
        TestWallet sourceWallet = createTestWallet();
        applyLabels(sourceWallet);

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        new WalletLabels(List.of(sourceWallet.walletForm)).exportWallet(sourceWallet.wallet, outputStream, null);

        //Importing an xpub label requires the AppServices singleton, which is not available outside the UI
        String exported = outputStream.toString(StandardCharsets.UTF_8).lines().filter(line -> !line.contains("\"type\":\"xpub\"")).collect(Collectors.joining("\n"));

        TestWallet destinationWallet = createTestWallet();
        Assertions.assertNull(destinationWallet.fundingBlkTx.getLabel());
        new WalletLabels(List.of(destinationWallet.walletForm)).importWallet(new ByteArrayInputStream(exported.getBytes(StandardCharsets.UTF_8)), null);

        Assertions.assertEquals("Funding transaction", destinationWallet.fundingBlkTx.getLabel());
        Assertions.assertEquals("Spending transaction", destinationWallet.spendingBlkTx.getLabel());
        Assertions.assertEquals("Primary address", destinationWallet.receiveNode0.getLabel());
        Assertions.assertEquals("Savings address", destinationWallet.receiveNode1.getLabel());
        Assertions.assertEquals("Received coins", destinationWallet.fundingTxo0.getLabel());
        Assertions.assertEquals("Frozen coins", destinationWallet.fundingTxo1.getLabel());
        Assertions.assertEquals("Spent input", destinationWallet.spendingTxi.getLabel());
        Assertions.assertEquals(Status.FROZEN, destinationWallet.fundingTxo1.getStatus(), "Frozen status should be restored on import");
        Assertions.assertNull(destinationWallet.fundingTxo0.getStatus());
    }

    @Test
    public void testExportExternalOutputs() throws Exception {
        TestWallet testWallet = createTestWallet();
        applyLabels(testWallet);
        Sha256Hash fundingTxid = testWallet.fundingBlkTx.getHash();
        Sha256Hash spendingTxid = testWallet.spendingBlkTx.getHash();
        Sha256Hash unknownTxid = Sha256Hash.wrap("0000000000000000000000000000000000000000000000000000000000000002");
        testWallet.wallet.setExternalOutputLabel(new HashIndex(spendingTxid, 0), "Supplier");
        testWallet.wallet.setExternalOutputLabel(new HashIndex(spendingTxid, 1), "No such output");
        testWallet.wallet.setExternalOutputLabel(new HashIndex(unknownTxid, 0), "No such transaction");
        testWallet.wallet.setExternalOutputLabel(new HashIndex(fundingTxid, 0), "Since found to be received");

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        new WalletLabels(List.of(testWallet.walletForm)).exportWallet(testWallet.wallet, outputStream, null);

        //Parsing fails on a duplicate, so that an output of the wallet is known to be exported once
        Map<String, JsonObject> labels = parseLabels(outputStream);

        JsonObject externalOutputLabel = labels.get("output:" + spendingTxid + ":0");
        Assertions.assertEquals("Supplier", externalOutputLabel.get("label").getAsString());
        Assertions.assertEquals(ORIGIN, externalOutputLabel.get("origin").getAsString());
        Assertions.assertEquals(90000L, externalOutputLabel.get("value").getAsLong());
        Assertions.assertEquals(850001, externalOutputLabel.get("height").getAsInt());
        Assertions.assertEquals("2023-11-15T22:13:20Z", externalOutputLabel.get("time").getAsString());
        Assertions.assertFalse(externalOutputLabel.has("keypath"), "An output paid to another has no keypath");
        Assertions.assertFalse(externalOutputLabel.has("spendable"), "An output paid to another is not spendable or frozen");

        Assertions.assertFalse(labels.containsKey("output:" + spendingTxid + ":1"));
        Assertions.assertFalse(labels.containsKey("output:" + unknownTxid + ":0"));
        Assertions.assertEquals("Received coins", labels.get("output:" + fundingTxid + ":0").get("label").getAsString());
    }

    @Test
    public void testImportExternalOutputs() throws Exception {
        TestWallet testWallet = createTestWallet();
        String fundingTxid = testWallet.fundingBlkTx.getHashAsString();
        String spendingTxid = testWallet.spendingBlkTx.getHashAsString();
        String jsonl = String.join("\n",
                "{\"type\":\"output\",\"ref\":\"" + spendingTxid + ":0\",\"label\":\"" + "a".repeat(300) + "\",\"origin\":\"wpkh([73c5da0a/84h/0h/0h])\"}",
                "{\"type\":\"output\",\"ref\":\"" + spendingTxid + ":0\",\"label\":\"Wrong origin\",\"origin\":\"wpkh([00000001/84h/0h/0h])\"}",
                "{\"type\":\"output\",\"ref\":\"" + spendingTxid + ":0\",\"spendable\":false}",
                "{\"type\":\"output\",\"ref\":\"" + spendingTxid + ":1\",\"label\":\"No such output\"}",
                "{\"type\":\"output\",\"ref\":\"" + spendingTxid + ":-1\",\"label\":\"No such output\"}",
                "{\"type\":\"output\",\"ref\":\"" + spendingTxid + "\",\"label\":\"Not an output\"}",
                "{\"type\":\"output\",\"ref\":\"" + spendingTxid + ":zero\",\"label\":\"Not an output\"}",
                "{\"type\":\"input\",\"ref\":\"" + spendingTxid + ":0\",\"label\":\"Spent input\"}",
                "{\"type\":\"output\",\"ref\":\"" + fundingTxid + ":0\",\"label\":\"Received coins\"}",
                "{\"type\":\"output\",\"ref\":\"" + fundingTxid + ":2\",\"label\":\"Change of the sender\"}",
                "{\"type\":\"output\",\"ref\":\"0000000000000000000000000000000000000000000000000000000000000002:0\",\"label\":\"No such transaction\"}");

        new WalletLabels(List.of(testWallet.walletForm)).importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null);

        //Only an output of a transaction the wallet funded, which the wallet does not itself own, takes a label here
        Assertions.assertEquals(Map.of(new HashIndex(testWallet.spendingBlkTx.getHash(), 0), "a".repeat(255)), testWallet.wallet.getExternalOutputLabels());
        Assertions.assertEquals("Received coins", testWallet.fundingTxo0.getLabel());
        Assertions.assertEquals("Spent input", testWallet.spendingTxi.getLabel());
    }

    /**
     * An import reports the labels it stored on an event, without which they are not saved.
     */
    @Test
    public void testImportReportsExternalOutputLabels() throws Exception {
        TestWallet testWallet = createTestWallet();
        Sha256Hash spendingTxid = testWallet.spendingBlkTx.getHash();
        String jsonl = String.join("\n",
                "{\"type\":\"output\",\"ref\":\"" + spendingTxid + ":0\",\"label\":\"Supplier\"}",
                "{\"type\":\"output\",\"ref\":\"" + testWallet.fundingBlkTx.getHashAsString() + ":2\",\"label\":\"Change of the sender\"}");

        List<WalletExternalOutputLabelsChangedEvent> events = new ArrayList<>();
        Object subscriber = new Object() {
            @Subscribe
            public void walletExternalOutputLabelsChanged(WalletExternalOutputLabelsChangedEvent event) {
                events.add(event);
            }
        };

        EventManager.get().register(subscriber);
        try {
            new WalletLabels(List.of(testWallet.walletForm)).importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null);
        } finally {
            EventManager.get().unregister(subscriber);
        }

        Assertions.assertEquals(1, events.size());
        Assertions.assertSame(testWallet.wallet, events.getFirst().getWallet());
        Assertions.assertEquals(Map.of(new HashIndex(spendingTxid, 0), "Supplier"), events.getFirst().getChangedLabels());
    }

    @Test
    public void testOutputOfTheWalletIsNotExternal() throws Exception {
        TestWallet testWallet = createTestWallet();
        Sha256Hash spendingTxid = testWallet.spendingBlkTx.getHash();

        //Record the output of the transaction the wallet funded as one of its own, as its change is
        BlockTransactionHashIndex changeTxo = new BlockTransactionHashIndex(spendingTxid, 850001, testWallet.spendingBlkTx.getDate(), null, 0, 90000L);
        testWallet.receiveNode1.getTransactionOutputs().add(changeTxo);

        String jsonl = "{\"type\":\"output\",\"ref\":\"" + spendingTxid + ":0\",\"label\":\"Change\"}";
        new WalletLabels(List.of(testWallet.walletForm)).importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null);

        Assertions.assertEquals("Change", changeTxo.getLabel());
        Assertions.assertTrue(testWallet.wallet.getExternalOutputLabels().isEmpty());

        //A label stored for the output before the wallet found it to be its own is not exported alongside that of the coin
        testWallet.wallet.setExternalOutputLabel(new HashIndex(spendingTxid, 0), "Supplier");
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        new WalletLabels(List.of(testWallet.walletForm)).exportWallet(testWallet.wallet, outputStream, null);
        long exported = outputStream.toString(StandardCharsets.UTF_8).lines()
                .filter(line -> line.contains("\"ref\":\"" + spendingTxid + ":0\"") && line.contains("\"type\":\"output\"")).count();
        Assertions.assertEquals(1, exported);
        Assertions.assertEquals("Change", parseLabels(outputStream).get("output:" + spendingTxid + ":0").get("label").getAsString());
    }

    /**
     * A transaction the server listed but did not return is held by the wallet without its contents.
     */
    @Test
    public void testExternalOutputOfAnUnfetchedTransaction() throws Exception {
        TestWallet testWallet = createTestWallet();
        Sha256Hash unfetchedTxid = Sha256Hash.wrap("0000000000000000000000000000000000000000000000000000000000000002");
        testWallet.wallet.updateTransactions(Map.of(unfetchedTxid, new BlockTransaction(Sha256Hash.ZERO_HASH, 0, null, null, null)));

        String fundingTxid = testWallet.fundingBlkTx.getHashAsString();
        String spendingTxid = testWallet.spendingBlkTx.getHashAsString();
        String jsonl = String.join("\n",
                "{\"type\":\"tx\",\"ref\":\"" + fundingTxid + "\",\"label\":\"Funding transaction\"}",
                "{\"type\":\"output\",\"ref\":\"" + unfetchedTxid + ":0\",\"label\":\"Unfetched\"}",
                "{\"type\":\"output\",\"ref\":\"" + spendingTxid + ":0\",\"label\":\"Supplier\"}");
        new WalletLabels(List.of(testWallet.walletForm)).importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null);

        Assertions.assertEquals("Funding transaction", testWallet.fundingBlkTx.getLabel());
        Assertions.assertEquals(Map.of(new HashIndex(testWallet.spendingBlkTx.getHash(), 0), "Supplier"), testWallet.wallet.getExternalOutputLabels());

        testWallet.wallet.setExternalOutputLabel(new HashIndex(unfetchedTxid, 0), "Unfetched");
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        new WalletLabels(List.of(testWallet.walletForm)).exportWallet(testWallet.wallet, outputStream, null);

        Map<String, JsonObject> labels = parseLabels(outputStream);
        Assertions.assertFalse(labels.containsKey("output:" + unfetchedTxid + ":0"));
        Assertions.assertEquals("Supplier", labels.get("output:" + spendingTxid + ":0").get("label").getAsString());
    }

    /**
     * A transaction that was replaced stays among those the wallet holds, though the coin it spent is now recorded as spent by its replacement.
     */
    @Test
    public void testExternalOutputOfAReplacedTransaction() throws Exception {
        TestWallet testWallet = createTestWallet();
        Transaction replacedTx = new Transaction();
        replacedTx.addInput(testWallet.fundingBlkTx.getHash(), 0, new Script(new byte[0]));
        replacedTx.addOutput(95000L, Address.fromString(EXTERNAL_ADDRESS));
        Sha256Hash replacedTxid = replacedTx.getTxId();
        testWallet.wallet.updateTransactions(Map.of(replacedTxid, new BlockTransaction(replacedTxid, 0, null, null, replacedTx)));
        Assertions.assertEquals(testWallet.spendingBlkTx.getHash(), testWallet.fundingTxo0.getSpentBy().getHash());

        String jsonl = "{\"type\":\"output\",\"ref\":\"" + replacedTxid + ":0\",\"label\":\"Supplier\"}";
        new WalletLabels(List.of(testWallet.walletForm)).importWallet(new ByteArrayInputStream(jsonl.getBytes(StandardCharsets.UTF_8)), null);
        Assertions.assertTrue(testWallet.wallet.getExternalOutputLabels().isEmpty());

        //A label recorded before the transaction was replaced is still stored
        testWallet.wallet.setExternalOutputLabel(new HashIndex(replacedTxid, 0), "Supplier");
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        new WalletLabels(List.of(testWallet.walletForm)).exportWallet(testWallet.wallet, outputStream, null);
        Assertions.assertFalse(parseLabels(outputStream).containsKey("output:" + replacedTxid + ":0"));
    }

    @Test
    public void testExternalOutputsRoundTrip() throws Exception {
        TestWallet sourceWallet = createTestWallet();
        HashIndex externalOutput = new HashIndex(sourceWallet.spendingBlkTx.getHash(), 0);
        sourceWallet.wallet.setExternalOutputLabel(externalOutput, "Supplier");

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        new WalletLabels(List.of(sourceWallet.walletForm)).exportWallet(sourceWallet.wallet, outputStream, null);

        //Importing an xpub label requires the AppServices singleton, which is not available outside the UI
        String exported = outputStream.toString(StandardCharsets.UTF_8).lines().filter(line -> !line.contains("\"type\":\"xpub\"")).collect(Collectors.joining("\n"));

        TestWallet destinationWallet = createTestWallet();
        Assertions.assertTrue(destinationWallet.wallet.getExternalOutputLabels().isEmpty());
        new WalletLabels(List.of(destinationWallet.walletForm)).importWallet(new ByteArrayInputStream(exported.getBytes(StandardCharsets.UTF_8)), null);

        Assertions.assertEquals(Map.of(externalOutput, "Supplier"), destinationWallet.wallet.getExternalOutputLabels());
    }

    /**
     * A coin received to a payment code is held by a nested wallet, as is the transaction that spends it where no change returns to the master wallet.
     */
    @Test
    public void testNestedWalletExternalOutputsRoundTrip() throws Exception {
        Wallet sourceWallet = createNestedSpendWallet("nested-labels-source.json");
        Sha256Hash spendingTxid = sourceWallet.getChildWallets().getFirst().getTransactions().values().stream()
                .filter(blkTx -> sourceWallet.isWalletTxo(blkTx.getTransaction().getInputs().getFirst())).findFirst().orElseThrow().getHash();
        Assertions.assertFalse(sourceWallet.getTransactions().containsKey(spendingTxid));
        HashIndex externalOutput = new HashIndex(spendingTxid, 0);
        sourceWallet.setExternalOutputLabel(externalOutput, "Supplier");

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        new WalletLabels(List.of(nestedSpendWalletForm)).exportWallet(sourceWallet, outputStream, null);
        Assertions.assertEquals("Supplier", parseLabels(outputStream).get("output:" + spendingTxid + ":0").get("label").getAsString());

        String exported = outputStream.toString(StandardCharsets.UTF_8).lines().filter(line -> !line.contains("\"type\":\"xpub\"")).collect(Collectors.joining("\n"));

        Wallet destinationWallet = createNestedSpendWallet("nested-labels-destination.json");
        new WalletLabels(List.of(nestedSpendWalletForm)).importWallet(new ByteArrayInputStream(exported.getBytes(StandardCharsets.UTF_8)), null);

        Assertions.assertEquals(Map.of(externalOutput, "Supplier"), destinationWallet.getExternalOutputLabels());
        Assertions.assertEquals("Supplier", destinationWallet.getChildWallets().getFirst().getExternalOutputLabel(externalOutput));
    }

    private void applyLabels(TestWallet testWallet) {
        testWallet.fundingBlkTx.setLabel("Funding transaction");
        testWallet.spendingBlkTx.setLabel("Spending transaction");
        testWallet.receiveNode0.setLabel("Primary address");
        testWallet.receiveNode1.setLabel("Savings address");
        testWallet.fundingTxo0.setLabel("Received coins");
        testWallet.fundingTxo1.setLabel("Frozen coins");
        testWallet.spendingTxi.setLabel("Spent input");
        testWallet.fundingTxo1.setStatus(Status.FROZEN);
    }

    private Map<String, JsonObject> parseLabels(ByteArrayOutputStream outputStream) {
        return outputStream.toString(StandardCharsets.UTF_8).lines().map(line -> JsonParser.parseString(line).getAsJsonObject())
                .collect(Collectors.toMap(json -> json.get("type").getAsString() + ":" + json.get("ref").getAsString(), json -> json));
    }

    private TestWallet createTestWallet() throws Exception {
        Wallet wallet = new Wallet("Labels Test");
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);

        Keystore keystore = new Keystore("Test Keystore");
        keystore.setSource(KeystoreSource.SW_WATCH);
        keystore.setWalletModel(WalletModel.SPARROW);
        //Use hardened notation to ensure origin matching normalizes the wallet-side derivation
        keystore.setKeyDerivation(new KeyDerivation(MASTER_FINGERPRINT, "m/84h/0h/0h"));
        keystore.setExtendedPublicKey(ExtendedKey.fromDescriptor(XPUB));
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), null));
        wallet.setStoredBlockHeight(850010);
        Assertions.assertTrue(wallet.isValid());

        Iterator<WalletNode> receiveNodes = wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator();
        WalletNode receiveNode0 = receiveNodes.next();
        WalletNode receiveNode1 = receiveNodes.next();

        Date fundingDate = new Date(1700000000000L);
        Transaction fundingTx = new Transaction();
        fundingTx.addInput(Sha256Hash.wrap("0000000000000000000000000000000000000000000000000000000000000001"), 0, new Script(new byte[0]));
        fundingTx.addOutput(100000L, receiveNode0.getAddress());
        fundingTx.addOutput(200000L, receiveNode1.getAddress());
        fundingTx.addOutput(50000L, Address.fromString(EXTERNAL_ADDRESS));
        BlockTransaction fundingBlkTx = new BlockTransaction(fundingTx.getTxId(), 850000, fundingDate, null, fundingTx);

        Date spendingDate = new Date(1700086400000L);
        Transaction spendingTx = new Transaction();
        spendingTx.addInput(fundingTx.getTxId(), 0, new Script(new byte[0]));
        spendingTx.addOutput(90000L, Address.fromString(EXTERNAL_ADDRESS));
        BlockTransaction spendingBlkTx = new BlockTransaction(spendingTx.getTxId(), 850001, spendingDate, null, spendingTx);

        wallet.updateTransactions(Map.of(fundingTx.getTxId(), fundingBlkTx, spendingTx.getTxId(), spendingBlkTx));

        BlockTransactionHashIndex fundingTxo0 = new BlockTransactionHashIndex(fundingTx.getTxId(), 850000, fundingDate, null, 0, 100000L);
        BlockTransactionHashIndex spendingTxi = new BlockTransactionHashIndex(spendingTx.getTxId(), 850001, spendingDate, null, 0, 100000L);
        fundingTxo0.setSpentBy(spendingTxi);
        receiveNode0.getTransactionOutputs().add(fundingTxo0);

        BlockTransactionHashIndex fundingTxo1 = new BlockTransactionHashIndex(fundingTx.getTxId(), 850000, fundingDate, null, 1, 200000L);
        receiveNode1.getTransactionOutputs().add(fundingTxo1);

        Storage storage = new Storage(PersistenceType.JSON, new File(tempHome.toFile(), "labels-test.json"));
        WalletForm walletForm = new WalletForm(storage, wallet);

        return new TestWallet(walletForm, wallet, receiveNode0, receiveNode1, fundingBlkTx, spendingBlkTx, fundingTxo0, fundingTxo1, spendingTxi);
    }

    private WalletForm nestedSpendWalletForm;

    private Wallet createNestedSpendWallet(String fileName) throws Exception {
        DeterministicSeed seed = new DeterministicSeed("absent essay fox snake vast pumpkin height crouch silent bulb excuse razor", "", 0, DeterministicSeed.Type.BIP39);
        Wallet wallet = new Wallet("Nested Labels Test");
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        wallet.getKeystores().add(Keystore.fromSeed(seed, PolicyType.SINGLE_HD, wallet.getScriptType().getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), null));
        wallet.setStoredBlockHeight(850010);
        Assertions.assertTrue(wallet.isValid());

        PaymentCode externalPaymentCode = new PaymentCode("PM8TJS2JxQ5ztXUpBBRnpTbcUXbUHy2T1abfrb3KkAAtMEGNbey4oumH7Hc578WgQJhPjBxteQ5GHHToTYHE3A1w6p7tU6KSoFmWBVbFGjKPisZDbP97");
        Wallet nestedWallet = wallet.addChildWallet(externalPaymentCode, ScriptType.P2WPKH, "Nested");
        Assertions.assertTrue(nestedWallet.isNested());
        WalletNode nestedNode = nestedWallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator().next();

        Date fundingDate = new Date(1700000000000L);
        Transaction fundingTx = new Transaction();
        fundingTx.addInput(Sha256Hash.wrap("0000000000000000000000000000000000000000000000000000000000000001"), 0, new Script(new byte[0]));
        fundingTx.addOutput(100000L, nestedNode.getOutputScript());
        BlockTransaction fundingBlkTx = new BlockTransaction(fundingTx.getTxId(), 850000, fundingDate, null, fundingTx);

        Date spendingDate = new Date(1700086400000L);
        Transaction spendingTx = new Transaction();
        spendingTx.addInput(fundingTx.getTxId(), 0, new Script(new byte[0]));
        spendingTx.addOutput(90000L, Address.fromString(EXTERNAL_ADDRESS));
        BlockTransaction spendingBlkTx = new BlockTransaction(spendingTx.getTxId(), 850001, spendingDate, null, spendingTx);

        nestedWallet.updateTransactions(Map.of(fundingTx.getTxId(), fundingBlkTx, spendingTx.getTxId(), spendingBlkTx));

        BlockTransactionHashIndex fundingTxo = new BlockTransactionHashIndex(fundingTx.getTxId(), 850000, fundingDate, null, 0, 100000L);
        fundingTxo.setSpentBy(new BlockTransactionHashIndex(spendingTx.getTxId(), 850001, spendingDate, null, 0, 100000L));
        nestedNode.getTransactionOutputs().add(fundingTxo);

        nestedSpendWalletForm = new WalletForm(new Storage(PersistenceType.JSON, new File(tempHome.toFile(), fileName)), wallet);

        return wallet;
    }

    private SpTestWallet createSpTestWallet() throws Exception {
        Wallet wallet = new Wallet("SP Labels Test");
        wallet.setPolicyType(PolicyType.SINGLE_SP);
        wallet.setScriptType(ScriptType.P2TR);

        Keystore keystore = new Keystore("Test Keystore");
        keystore.setSource(KeystoreSource.SW_WATCH);
        keystore.setWalletModel(WalletModel.SPARROW);
        //Use hardened notation to ensure origin matching normalizes the wallet-side derivation
        keystore.setKeyDerivation(new KeyDerivation(SP_MASTER_FINGERPRINT, "m/352h/0h/0h"));
        keystore.setSilentPaymentScanAddress(SilentPaymentScanAddress.fromKeyString(SP_SCAN_ADDRESS));
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_SP, ScriptType.P2TR, wallet.getKeystores(), null));
        wallet.setStoredBlockHeight(850010);
        Assertions.assertTrue(wallet.isValid());

        WalletNode receiveNode = wallet.getNode(KeyPurpose.RECEIVE).addSilentPaymentChild(wallet, 0, SP_TWEAK);

        Date fundingDate = new Date(1700000000000L);
        Transaction fundingTx = new Transaction();
        fundingTx.addInput(Sha256Hash.wrap("0000000000000000000000000000000000000000000000000000000000000001"), 0, new Script(new byte[0]));
        fundingTx.addOutput(100000L, receiveNode.getAddress());
        BlockTransaction fundingBlkTx = new BlockTransaction(fundingTx.getTxId(), 850000, fundingDate, null, fundingTx);
        wallet.updateTransactions(Map.of(fundingTx.getTxId(), fundingBlkTx));

        BlockTransactionHashIndex fundingTxo = new BlockTransactionHashIndex(fundingTx.getTxId(), 850000, fundingDate, null, 0, 100000L);
        receiveNode.getTransactionOutputs().add(fundingTxo);

        Storage storage = new Storage(PersistenceType.JSON, new File(tempHome.toFile(), "sp-labels-test.json"));
        WalletForm walletForm = new WalletForm(storage, wallet);

        return new SpTestWallet(walletForm, wallet, receiveNode, fundingBlkTx, fundingTxo);
    }

    private record SpTestWallet(WalletForm walletForm, Wallet wallet, WalletNode receiveNode, BlockTransaction fundingBlkTx, BlockTransactionHashIndex fundingTxo) {
    }

    private static class TestWallet {
        final WalletForm walletForm;
        final Wallet wallet;
        final WalletNode receiveNode0;
        final WalletNode receiveNode1;
        final BlockTransaction fundingBlkTx;
        final BlockTransaction spendingBlkTx;
        final BlockTransactionHashIndex fundingTxo0;
        final BlockTransactionHashIndex fundingTxo1;
        final BlockTransactionHashIndex spendingTxi;

        TestWallet(WalletForm walletForm, Wallet wallet, WalletNode receiveNode0, WalletNode receiveNode1, BlockTransaction fundingBlkTx, BlockTransaction spendingBlkTx,
                   BlockTransactionHashIndex fundingTxo0, BlockTransactionHashIndex fundingTxo1, BlockTransactionHashIndex spendingTxi) {
            this.walletForm = walletForm;
            this.wallet = wallet;
            this.receiveNode0 = receiveNode0;
            this.receiveNode1 = receiveNode1;
            this.fundingBlkTx = fundingBlkTx;
            this.spendingBlkTx = spendingBlkTx;
            this.fundingTxo0 = fundingTxo0;
            this.fundingTxo1 = fundingTxo1;
            this.spendingTxi = spendingTxi;
        }
    }
}
