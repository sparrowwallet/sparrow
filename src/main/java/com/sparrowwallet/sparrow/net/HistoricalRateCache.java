package com.sparrowwallet.sparrow.net;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.sparrow.CurrencyRate;
import com.sparrowwallet.sparrow.io.Storage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * The daily exchange rates of each exchange source and currency, by UTC day, kept in a file for each so that they are requested from the source at most once a day.
 *
 * A source may only provide rates for a recent period, so the rate of a day is kept once it is held, and is never replaced.
 * Only the rates of days that have ended are held. The rate of the current day is the current exchange rate.
 */
public class HistoricalRateCache {
    private static final Logger log = LoggerFactory.getLogger(HistoricalRateCache.class);
    private static final String RATES_DIR = "rates";
    private static final String FETCHED_PROPERTY = "fetched";
    private static final String RATES_PROPERTY = "rates";
    private static final double MAX_RATE = Math.pow(10, FiatRate.MAX_INTEGER_DIGITS);

    private static HistoricalRateCache instance;

    private final File ratesDir;
    private final Clock clock;
    private final Map<Key, DailyRates> cache = new HashMap<>();
    private final Object fetchLock = new Object();

    public HistoricalRateCache(File ratesDir, Clock clock) {
        this.ratesDir = ratesDir;
        this.clock = clock;
    }

    public static synchronized HistoricalRateCache get() {
        if(instance == null) {
            //The rates are kept with the application data rather than its caches, as those a source no longer provides cannot be requested again
            //They are the same for every network, so are not kept in a network's directory
            instance = new HistoricalRateCache(new File(Storage.getDataHome(), RATES_DIR), Clock.systemUTC());
        }

        return instance;
    }

    /**
     * Requests the daily rates from the exchange source if they have not yet been requested today, and adds those of any days not already held.
     * The request depends only on the rates the source provides and the days a rate is already held for, and so says nothing of the transactions they are used for.
     *
     * @return whether the rate of any day was added to those held
     */
    public boolean update(ExchangeSource exchangeSource, Currency currency) {
        return update(exchangeSource, currency, heldDays -> exchangeSource.getHistoricalExchangeRates(currency, heldDays));
    }

    boolean update(ExchangeSource exchangeSource, Currency currency, Function<SortedSet<LocalDate>, Map<LocalDate, Double>> fetcher) {
        //A second caller waits for a request already in progress, and then has no need to make its own
        synchronized(fetchLock) {
            SortedSet<LocalDate> heldDays = getHeldDays(exchangeSource, currency);
            LocalDate today = getToday();
            if(!today.equals(getFetched(exchangeSource, currency)) && !today.equals(getStoredFetched(exchangeSource, currency))) {
                Map<LocalDate, Double> fetchedRates = fetcher.apply(getHeldDays(exchangeSource, currency));
                if(!fetchedRates.isEmpty()) {
                    add(exchangeSource, currency, fetchedRates, today);
                }
            }

            return !heldDays.equals(getHeldDays(exchangeSource, currency));
        }
    }

    /**
     * Returns the rate to use for a transaction with the given date: the daily rate held for its UTC day once that day has ended, which is null if none is held,
     * or otherwise the current rate provided, for a transaction that is unconfirmed or was confirmed today.
     * The current rate is that of the currency last selected, and is only a rate for the transaction if that is the currency asked for.
     */
    public Double getRate(ExchangeSource exchangeSource, Currency currency, Date date, CurrencyRate currentRate) {
        LocalDate day = getEndedDay(date);
        if(day == null) {
            return currentRate != null && currency.equals(currentRate.getCurrency()) ? currentRate.getBtcRate() : null;
        }

        return getDailyRate(exchangeSource, currency, day);
    }

    /**
     * Returns the UTC day of the given date where that day has ended, and so has a daily rate, or null for no date and for a date that is today or later.
     */
    public LocalDate getEndedDay(Date date) {
        LocalDate day = date == null ? null : date.toInstant().atOffset(ZoneOffset.UTC).toLocalDate();
        return day != null && day.isBefore(getToday()) ? day : null;
    }

    public synchronized Double getDailyRate(ExchangeSource exchangeSource, Currency currency, LocalDate day) {
        return getDailyRates(exchangeSource, currency).rates.get(day);
    }

    private synchronized SortedSet<LocalDate> getHeldDays(ExchangeSource exchangeSource, Currency currency) {
        return new TreeSet<>(getDailyRates(exchangeSource, currency).rates.keySet());
    }

    private synchronized LocalDate getFetched(ExchangeSource exchangeSource, Currency currency) {
        return getDailyRates(exchangeSource, currency).fetched;
    }

    /**
     * Takes the rates stored since they were read, and returns the day they were last requested on.
     * The instances of the application for different networks share the rates, so another may have requested and stored them, and the rate it stored for a day is the one held.
     */
    private synchronized LocalDate getStoredFetched(ExchangeSource exchangeSource, Currency currency) {
        DailyRates dailyRates = getDailyRates(exchangeSource, currency);
        DailyRates storedRates = load(exchangeSource, currency);
        dailyRates.rates.putAll(storedRates.rates);
        if(storedRates.fetched != null && (dailyRates.fetched == null || storedRates.fetched.isAfter(dailyRates.fetched))) {
            dailyRates.fetched = storedRates.fetched;
        }

        return dailyRates.fetched;
    }

    private synchronized void add(ExchangeSource exchangeSource, Currency currency, Map<LocalDate, Double> fetchedRates, LocalDate today) {
        getStoredFetched(exchangeSource, currency);
        DailyRates dailyRates = getDailyRates(exchangeSource, currency);
        for(Map.Entry<LocalDate, Double> fetchedRate : fetchedRates.entrySet()) {
            if(fetchedRate.getKey().isBefore(today) && isValidRate(fetchedRate.getValue())) {
                dailyRates.rates.putIfAbsent(fetchedRate.getKey(), fetchedRate.getValue());
            }
        }

        dailyRates.fetched = today;
        store(exchangeSource, currency, dailyRates);
    }

    private DailyRates getDailyRates(ExchangeSource exchangeSource, Currency currency) {
        return cache.computeIfAbsent(new Key(exchangeSource, currency), key -> load(exchangeSource, currency));
    }

    private DailyRates load(ExchangeSource exchangeSource, Currency currency) {
        DailyRates dailyRates = new DailyRates();
        File file = getFile(exchangeSource, currency);
        if(file.exists()) {
            try(Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
                JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                for(Map.Entry<String, JsonElement> rateEntry : json.getAsJsonObject(RATES_PROPERTY).entrySet()) {
                    try {
                        double rate = rateEntry.getValue().getAsDouble();
                        if(isValidRate(rate)) {
                            dailyRates.rates.put(LocalDate.parse(rateEntry.getKey()), rate);
                        }
                    } catch(RuntimeException e) {
                        log.warn("Ignoring invalid rate for " + rateEntry.getKey() + " in " + file.getAbsolutePath());
                    }
                }

                dailyRates.fetched = LocalDate.parse(json.get(FETCHED_PROPERTY).getAsString());
            } catch(Exception e) {
                //Whatever rates could be read are used, and are requested again as the date of the last request could not be
                log.warn("Could not read historical rates from " + file.getAbsolutePath() + " (" + e.getMessage() + ")");
            }
        }

        return dailyRates;
    }

    private void store(ExchangeSource exchangeSource, Currency currency, DailyRates dailyRates) {
        JsonObject rates = new JsonObject();
        for(Map.Entry<LocalDate, Double> rateEntry : dailyRates.rates.entrySet()) {
            rates.addProperty(rateEntry.getKey().toString(), rateEntry.getValue());
        }

        JsonObject json = new JsonObject();
        json.addProperty(FETCHED_PROPERTY, dailyRates.fetched.toString());
        json.add(RATES_PROPERTY, rates);

        //Written to a temporary file first, so that the rates already held are not lost if the write does not complete
        //The file is named for this process, as another instance may be writing its own
        File file = getFile(exchangeSource, currency);
        File tempFile = new File(ratesDir, file.getName() + "." + ProcessHandle.current().pid() + ".tmp");
        try {
            if(!ratesDir.exists()) {
                Storage.createOwnerOnlyDirectory(ratesDir);
            }

            Files.deleteIfExists(tempFile.toPath());
            Storage.createOwnerOnlyFile(tempFile);
            Files.writeString(tempFile.toPath(), json.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(tempFile.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch(AtomicMoveNotSupportedException e) {
                Files.move(tempFile.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch(Exception e) {
            log.warn("Could not store historical rates to " + file.getAbsolutePath() + " (" + e.getMessage() + ")");
            tempFile.delete();
        }
    }

    private File getFile(ExchangeSource exchangeSource, Currency currency) {
        return new File(ratesDir, exchangeSource.name().toLowerCase(Locale.ROOT) + "_" + currency.getCurrencyCode() + ".json");
    }

    private LocalDate getToday() {
        return clock.instant().atOffset(ZoneOffset.UTC).toLocalDate();
    }

    /**
     * A source reports a rate it does not have as zero or less. A rate with more integer digits than can be recorded for a transaction is not a rate either,
     * and the fiat value of an amount at such a rate may not be a number.
     */
    public static boolean isValidRate(Double rate) {
        return rate != null && rate > 0.0 && rate < MAX_RATE;
    }

    private record Key(ExchangeSource exchangeSource, Currency currency) {}

    private static class DailyRates {
        private LocalDate fetched;
        private final TreeMap<LocalDate, Double> rates = new TreeMap<>();
    }
}
