package com.sparrowwallet.sparrow.net;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.SparrowWallet;
import com.sparrowwallet.sparrow.event.ExchangeRatesUpdatedEvent;
import javafx.concurrent.ScheduledService;
import javafx.concurrent.Service;
import javafx.concurrent.Task;
import org.girod.javafx.svgimage.SVGImage;
import org.girod.javafx.svgimage.SVGLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URL;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public enum ExchangeSource {
    NONE("None", null) {
        @Override
        public List<Currency> getSupportedCurrencies() {
            return Collections.emptyList();
        }

        @Override
        public Double getExchangeRate(Currency currency) {
            return null;
        }

        @Override
        public Map<LocalDate, Double> getHistoricalExchangeRates(Currency currency, SortedSet<LocalDate> heldDays) {
            return Collections.emptyMap();
        }
    },
    COINBASE("Coinbase", "No historical rates") {
        @Override
        public List<Currency> getSupportedCurrencies() {
            return getRates().data.rates.keySet().stream().filter(code -> isValidISO4217Code(code.toUpperCase(Locale.ROOT)))
                    .map(code -> Currency.getInstance(code.toUpperCase(Locale.ROOT))).collect(Collectors.toList());
        }

        @Override
        public Double getExchangeRate(Currency currency) {
            String currencyCode = currency.getCurrencyCode();
            OptionalDouble optRate = getRates().data.rates.entrySet().stream().filter(rate -> currencyCode.equalsIgnoreCase(rate.getKey())).mapToDouble(Map.Entry::getValue).findFirst();
            if(optRate.isPresent()) {
                return optRate.getAsDouble();
            }

            return null;
        }

        private CoinbaseRates getRates() {
            String url = "https://api.coinbase.com/v2/exchange-rates?currency=BTC";

            if(log.isInfoEnabled()) {
                log.info("Requesting exchange rates from " + url);
            }

            HttpClientService httpClientService = AppServices.getHttpClientService();
            try {
                return httpClientService.requestJson(url, CoinbaseRates.class, null);
            } catch (Exception e) {
                if(log.isDebugEnabled()) {
                    log.warn("Error retrieving currency rates", e);
                } else {
                    log.warn("Error retrieving currency rates (" + e.getMessage() + ")");
                }
                return new CoinbaseRates();
            }
        }

        @Override
        public Map<LocalDate, Double> getHistoricalExchangeRates(Currency currency, SortedSet<LocalDate> heldDays) {
            return Collections.emptyMap();
        }
    },
    COINGECKO("Coingecko", "Historical rates for the last 365 days") {
        @Override
        public List<Currency> getSupportedCurrencies() {
            return getRates().rates.entrySet().stream().filter(rate -> "fiat".equals(rate.getValue().type) && isValidISO4217Code(rate.getKey().toUpperCase(Locale.ROOT)))
                    .map(rate -> Currency.getInstance(rate.getKey().toUpperCase(Locale.ROOT))).collect(Collectors.toList());
        }

        @Override
        public Double getExchangeRate(Currency currency) {
            String currencyCode = currency.getCurrencyCode();
            OptionalDouble optRate = getRates().rates.entrySet().stream().filter(rate -> currencyCode.equalsIgnoreCase(rate.getKey())).mapToDouble(rate -> rate.getValue().value).findFirst();
            if(optRate.isPresent()) {
                return optRate.getAsDouble();
            }

            return null;
        }

        private CoinGeckoRates getRates() {
            String url = "https://api.coingecko.com/api/v3/exchange_rates";

            if(log.isInfoEnabled()) {
                log.info("Requesting exchange rates from " + url);
            }

            HttpClientService httpClientService = AppServices.getHttpClientService();
            try {
                return httpClientService.requestJson(url, CoinGeckoRates.class, HTTP_HEADERS);
            } catch(Exception e) {
                if(log.isDebugEnabled()) {
                    log.warn("Error retrieving currency rates", e);
                } else {
                    log.warn("Error retrieving currency rates (" + e.getMessage() + ")");
                }
                return new CoinGeckoRates();
            }
        }

        @Override
        public Map<LocalDate, Double> getHistoricalExchangeRates(Currency currency, SortedSet<LocalDate> heldDays) {
            //Requested from the first whole UTC day within the last 365, the earliest provided. A range of this length is returned as one rate a day, at 00:00 UTC
            long daySeconds = TimeUnit.DAYS.toSeconds(1);
            long now = System.currentTimeMillis() / 1000;
            long startDate = Math.ceilDiv(now - 365 * daySeconds, daySeconds) * daySeconds;

            String url = "https://api.coingecko.com/api/v3/coins/bitcoin/market_chart/range?vs_currency=" + currency.getCurrencyCode() + "&from=" + startDate + "&to=" + now;

            if(log.isInfoEnabled()) {
                log.info("Requesting historical exchange rates from " + url);
            }

            HttpClientService httpClientService = AppServices.getHttpClientService();
            try {
                CoinGeckoHistoricalRates coinGeckoHistoricalRates = httpClientService.requestJson(url, CoinGeckoHistoricalRates.class, HTTP_HEADERS);
                List<TimedRate> timedRates = new ArrayList<>();
                for(List<Number> historicalRate : coinGeckoHistoricalRates.prices) {
                    timedRates.add(new TimedRate(Math.floorDiv(historicalRate.get(0).longValue(), 1000), historicalRate.get(1).doubleValue()));
                }

                return getDailyRates(timedRates);
            } catch(Exception e) {
                if(log.isDebugEnabled()) {
                    log.warn("Error retrieving historical currency rates", e);
                } else {
                    log.warn("Error retrieving historical currency rates (" + e.getMessage() + ")");
                }
            }

            return Collections.emptyMap();
        }
    },
    MEMPOOL_SPACE("mempool.space", "Historical rates from Apr 2023") {
        @Override
        public List<Currency> getSupportedCurrencies() {
            return getRates().rates.entrySet().stream().filter(price -> isValidISO4217Code(price.getKey().toUpperCase(Locale.ROOT)))
                    .map(rate -> Currency.getInstance(rate.getKey().toUpperCase(Locale.ROOT))).collect(Collectors.toList());
        }

        @Override
        public Double getExchangeRate(Currency currency) {
            String currencyCode = currency.getCurrencyCode();
            OptionalDouble optRate = getRates().rates.entrySet().stream().filter(price -> currencyCode.equalsIgnoreCase(price.getKey())).mapToDouble(Map.Entry::getValue).findFirst();
            if(optRate.isPresent()) {
                return optRate.getAsDouble();
            }

            return null;
        }

        private MempoolSpaceRates getRates() {
            String url = AppServices.isUsingProxy() ? "http://mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion/api/v1/prices" : "https://mempool.space/api/v1/prices";

            if(log.isInfoEnabled()) {
                log.info("Requesting exchange rates from " + url);
            }

            HttpClientService httpClientService = AppServices.getHttpClientService();
            try {
                return httpClientService.requestJson(url, MempoolSpaceRates.class, null);
            } catch(Exception e) {
                if(log.isDebugEnabled()) {
                    log.warn("Error retrieving currency rates", e);
                } else {
                    log.warn("Error retrieving currency rates (" + e.getMessage() + ")");
                }
                return new MempoolSpaceRates();
            }
        }

        @Override
        public Map<LocalDate, Double> getHistoricalExchangeRates(Currency currency, SortedSet<LocalDate> heldDays) {
            String url = AppServices.isUsingProxy() ? "http://mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion/api/v1/historical-price" : "https://mempool.space/api/v1/historical-price";

            try {
                return getDailyRates(heldDays, LocalDate.now(ZoneOffset.UTC), day -> getTimedRates(url + "?timestamp=" + day.atStartOfDay().toEpochSecond(ZoneOffset.UTC), currency),
                        () -> getTimedRates(url + "?currency=" + currency.getCurrencyCode(), currency));
            } catch(Exception e) {
                if(log.isDebugEnabled()) {
                    log.warn("Error retrieving historical currency rates", e);
                } else {
                    log.warn("Error retrieving historical currency rates (" + e.getMessage() + ")");
                }
            }

            return Collections.emptyMap();
        }

        private List<TimedRate> getTimedRates(String url, Currency currency) throws Exception {
            if(log.isInfoEnabled()) {
                log.info("Requesting historical exchange rates from " + url);
            }

            MempoolSpaceHistoricalRates mempoolSpaceHistoricalRates = AppServices.getHttpClientService().requestJson(url, MempoolSpaceHistoricalRates.class, null);
            List<TimedRate> timedRates = new ArrayList<>();
            for(MempoolSpaceRates historicalRate : mempoolSpaceHistoricalRates.prices) {
                timedRates.add(new TimedRate(historicalRate.time, historicalRate.rates.get(currency.getCurrencyCode())));
            }

            return timedRates;
        }
    };

    private static final Logger log = LoggerFactory.getLogger(ExchangeSource.class);
    private static final long MAX_EPOCH_SECOND = 253402300799L;
    private static final int MAX_DAY_REQUESTS = 7;
    private static final Map<String, String> HTTP_HEADERS = Map.of("User-Agent", "Mozilla/4.0 (compatible; MSIE 9.0; Windows NT 6.1)", "Accept", "*/*");

    private final String name;
    private final String description;

    ExchangeSource(String name, String description) {
        this.name = name;
        this.description = description;
    }

    public abstract List<Currency> getSupportedCurrencies();

    public abstract Double getExchangeRate(Currency currency);

    /**
     * Returns the daily rates the source provides, by UTC day. The request does not depend on the dates the rates are wanted for.
     * It may be limited to recent days that are not among those a rate is already held for.
     */
    public abstract Map<LocalDate, Double> getHistoricalExchangeRates(Currency currency, SortedSet<LocalDate> heldDays);

    /**
     * Returns the rate of each UTC day from rates at points in time, which is the first of the day: that at 00:00 UTC, where the source has one.
     * A source reports a rate it does not have as zero or less, and these are left out.
     */
    static Map<LocalDate, Double> getDailyRates(List<TimedRate> timedRates) {
        Map<LocalDate, TimedRate> firstRates = new HashMap<>();
        for(TimedRate timedRate : timedRates) {
            if(HistoricalRateCache.isValidRate(timedRate.rate()) && timedRate.epochSecond() >= 0 && timedRate.epochSecond() <= MAX_EPOCH_SECOND) {
                firstRates.merge(LocalDate.ofEpochDay(timedRate.epochSecond() / TimeUnit.DAYS.toSeconds(1)), timedRate, (first, other) -> other.epochSecond() < first.epochSecond() ? other : first);
            }
        }

        Map<LocalDate, Double> dailyRates = new TreeMap<>();
        firstRates.forEach((day, timedRate) -> dailyRates.put(day, timedRate.rate()));

        return dailyRates;
    }

    /**
     * Returns the daily rates of a source for which all of the rates are a large response, and the rate at a given time a small one.
     * Once rates are held, the rate of each recent day without one is requested by the time the day started. Which days these are depends only on the rates already held.
     * All of the rates are requested where none are held, where the last day held is further back than the days requested singly, for which that is also quicker,
     * or where the source has no rate at the time a day started.
     */
    static Map<LocalDate, Double> getDailyRates(SortedSet<LocalDate> heldDays, LocalDate today, DayRequest dayRequest, RatesRequest allRequest) throws Exception {
        LocalDate firstDay = today.minusDays(MAX_DAY_REQUESTS);
        if(heldDays.isEmpty() || heldDays.last().isBefore(firstDay.minusDays(1)) || !heldDays.last().isBefore(today)) {
            return getDailyRates(allRequest.getTimedRates());
        }

        Map<LocalDate, Double> dailyRates = new TreeMap<>();
        for(LocalDate day = firstDay; day.isBefore(today); day = day.plusDays(1)) {
            if(!heldDays.contains(day)) {
                Double dailyRate = getDailyRates(dayRequest.getTimedRates(day)).get(day);
                if(dailyRate == null) {
                    //The source has no rate at the time the day started, and returns an earlier one. The first rate it has for the day is among all of its rates
                    return getDailyRates(allRequest.getTimedRates());
                }

                dailyRates.put(day, dailyRate);
            }
        }

        return dailyRates;
    }

    interface DayRequest {
        List<TimedRate> getTimedRates(LocalDate day) throws Exception;
    }

    interface RatesRequest {
        List<TimedRate> getTimedRates() throws Exception;
    }

    record TimedRate(long epochSecond, Double rate) {}

    private static boolean isValidISO4217Code(String code) {
        try {
            Currency currency = Currency.getInstance(code);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    @Override
    public String toString() {
        return name;
    }

    public SVGImage getSVGImage() {
        try {
            URL url = AppServices.class.getResource("/image/exchangesource/" + name.toLowerCase(Locale.ROOT) + "-icon.svg");
            if(url != null) {
                return SVGLoader.load(url);
            }
        } catch(Exception e) {
            log.error("Could not load exchange source image for " + name);
        }

        return null;
    }

    public static class CurrenciesService extends Service<List<Currency>> {
        private final ExchangeSource exchangeSource;

        public CurrenciesService(ExchangeSource exchangeSource) {
            this.exchangeSource = exchangeSource;
        }

        @Override
        protected Task<List<Currency>> createTask() {
            return new Task<>() {
                protected List<Currency> call() {
                    return exchangeSource.getSupportedCurrencies();
                }
            };
        }
    }

    public static class RatesService extends ScheduledService<ExchangeRatesUpdatedEvent> {
        private final ExchangeSource exchangeSource;
        private final Currency selectedCurrency;

        public RatesService(ExchangeSource exchangeSource, Currency selectedCurrency) {
            this.exchangeSource = exchangeSource;
            this.selectedCurrency = selectedCurrency;
        }

        protected Task<ExchangeRatesUpdatedEvent> createTask() {
            return new Task<>() {
                protected ExchangeRatesUpdatedEvent call() {
                    Double rate = exchangeSource.getExchangeRate(selectedCurrency);
                    return new ExchangeRatesUpdatedEvent(selectedCurrency, rate);
                }
            };
        }

        public ExchangeSource getExchangeSource() {
            return exchangeSource;
        }
    }

    /**
     * Brings the daily rates held for an exchange source and currency up to date, which requests them from the source no more than once a day.
     */
    public static class HistoricalRatesService extends Service<Void> {
        private final ExchangeSource exchangeSource;
        private final Currency selectedCurrency;

        public HistoricalRatesService(ExchangeSource exchangeSource, Currency selectedCurrency) {
            this.exchangeSource = exchangeSource;
            this.selectedCurrency = selectedCurrency;
        }

        @Override
        protected Task<Void> createTask() {
            return new Task<>() {
                protected Void call() {
                    HistoricalRateCache.get().update(exchangeSource, selectedCurrency);
                    return null;
                }
            };
        }
    }

    private static class CoinbaseRates {
        public CoinbaseData data = new CoinbaseData();
    }

    private static class CoinbaseData {
        public String currency;
        public Map<String, Double> rates = new LinkedHashMap<>();
    }

    private static class CoinGeckoRates {
        public Map<String, CoinGeckoRate> rates = new LinkedHashMap<>();
    }

    private static class CoinGeckoRate {
        public String name;
        public String unit;
        public Double value;
        public String type;
    }

    private static class CoinGeckoHistoricalRates {
        public List<List<Number>> prices = new ArrayList<>();
    }

    private static class MempoolSpaceRates {
        public long time;
        public final Map<String, Double> rates = new LinkedHashMap<>();

        // Capture all other fields that Jackson do not match other members
        @JsonAnyGetter
        public Map<String, Double> getPrices() {
            return rates;
        }

        @JsonAnySetter
        public void setPrice(String name, Double value) {
            rates.put(name, value);
        }
    }

    private static class MempoolSpaceHistoricalRates {
        public List<MempoolSpaceRates> prices = new ArrayList<>();
    }
}
