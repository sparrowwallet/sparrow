package com.sparrowwallet.sparrow.net;

import com.sparrowwallet.sparrow.CurrencyRate;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;

public class HistoricalRateCacheTest {
    private static final Currency USD = Currency.getInstance("USD");
    private static final Currency EUR = Currency.getInstance("EUR");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 9);

    @TempDir
    private Path tempDir;

    private static class TestClock extends Clock {
        private Instant instant;

        private TestClock(String instant) {
            this.instant = Instant.parse(instant);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private File ratesDir() {
        return tempDir.resolve("rates").toFile();
    }

    @Test
    public void ratesAreRequestedOnceEachUtcDay() {
        TestClock clock = new TestClock("2026-12-09T00:00:00Z");
        HistoricalRateCache cache = new HistoricalRateCache(ratesDir(), clock);
        AtomicInteger requests = new AtomicInteger();

        for(int i = 0; i < 3; i++) {
            cache.update(ExchangeSource.COINGECKO, USD, heldDays -> {
                requests.incrementAndGet();
                return Map.of(TODAY.minusDays(1), 47000.5);
            });
        }
        Assertions.assertEquals(1, requests.get());

        //Each currency and each source has its own rates
        cache.update(ExchangeSource.COINGECKO, EUR, heldDays -> {
            requests.incrementAndGet();
            return Map.of(TODAY.minusDays(1), 43000.0);
        });
        cache.update(ExchangeSource.MEMPOOL_SPACE, USD, heldDays -> {
            requests.incrementAndGet();
            return Map.of(TODAY.minusDays(1), 47100.0);
        });
        Assertions.assertEquals(3, requests.get());
        Assertions.assertEquals(47000.5, cache.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY.minusDays(1)));
        Assertions.assertEquals(43000.0, cache.getDailyRate(ExchangeSource.COINGECKO, EUR, TODAY.minusDays(1)));
        Assertions.assertEquals(47100.0, cache.getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY.minusDays(1)));

        clock.instant = Instant.parse("2026-12-09T23:59:59Z");
        cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Assertions.fail("Rates were already requested today"));

        //A new cache reads what the last one stored, including when the rates were last requested
        HistoricalRateCache reopened = new HistoricalRateCache(ratesDir(), clock);
        reopened.update(ExchangeSource.COINGECKO, USD, heldDays -> Assertions.fail("Rates were already requested today"));
        Assertions.assertEquals(47000.5, reopened.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY.minusDays(1)));

        clock.instant = Instant.parse("2026-12-10T00:00:00Z");
        reopened.update(ExchangeSource.COINGECKO, USD, heldDays -> {
            requests.incrementAndGet();
            return Map.of(TODAY, 48000.0);
        });
        Assertions.assertEquals(4, requests.get());
        Assertions.assertEquals(48000.0, reopened.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY));
    }

    @Test
    public void sourceIsToldTheDaysHeld() {
        TestClock clock = new TestClock("2026-12-09T11:00:00Z");
        HistoricalRateCache cache = new HistoricalRateCache(ratesDir(), clock);
        List<Set<LocalDate>> heldDaysTold = new ArrayList<>();

        cache.update(ExchangeSource.MEMPOOL_SPACE, USD, heldDays -> {
            heldDaysTold.add(heldDays);
            return Map.of(TODAY.minusDays(400), 90000.0, TODAY.minusDays(4), 46000.0, TODAY, 48000.0);
        });

        //A day the source had no rate for is not hidden by a later day that it did
        clock.instant = Instant.parse("2026-12-10T11:00:00Z");
        new HistoricalRateCache(ratesDir(), clock).update(ExchangeSource.MEMPOOL_SPACE, USD, heldDays -> {
            heldDaysTold.add(heldDays);
            return Map.of(TODAY.minusDays(1), 47000.0);
        });

        clock.instant = Instant.parse("2026-12-11T11:00:00Z");
        cache.update(ExchangeSource.MEMPOOL_SPACE, EUR, heldDays -> {
            heldDaysTold.add(heldDays);
            return Map.of();
        });
        new HistoricalRateCache(ratesDir(), clock).update(ExchangeSource.MEMPOOL_SPACE, USD, heldDays -> {
            heldDaysTold.add(heldDays);
            return Map.of();
        });

        Assertions.assertEquals(List.of(Set.of(), Set.of(TODAY.minusDays(400), TODAY.minusDays(4)), Set.of(), Set.of(TODAY.minusDays(400), TODAY.minusDays(4), TODAY.minusDays(1))), heldDaysTold);
    }

    @Test
    public void ratesStoredByAnotherInstanceAreNotRequestedAgainOrReplaced() throws Exception {
        TestClock clock = new TestClock("2026-12-09T11:00:00Z");
        HistoricalRateCache first = new HistoricalRateCache(ratesDir(), clock);
        HistoricalRateCache second = new HistoricalRateCache(ratesDir(), clock);
        Assertions.assertNull(first.getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY.minusDays(1)));
        Assertions.assertNull(second.getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY.minusDays(1)));

        //The instances for different networks share the rates, so one has no need to request what another has today
        first.update(ExchangeSource.MEMPOOL_SPACE, USD, heldDays -> Map.of(TODAY.minusDays(1), 47000.0));
        second.update(ExchangeSource.MEMPOOL_SPACE, USD, heldDays -> Assertions.fail("Requested rates another instance has stored today"));
        Assertions.assertEquals(47000.0, second.getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY.minusDays(1)));

        //Where both request the rates at once, the rate stored first for a day is the one both hold
        clock.instant = Instant.parse("2026-12-10T11:00:00Z");
        second.update(ExchangeSource.MEMPOOL_SPACE, USD, heldDays -> {
            first.update(ExchangeSource.MEMPOOL_SPACE, USD, firstHeldDays -> Map.of(TODAY, 48000.0));
            return Map.of(TODAY, 48999.0, TODAY.minusDays(2), 46000.0);
        });

        for(HistoricalRateCache held : new HistoricalRateCache[] {second, new HistoricalRateCache(ratesDir(), clock)}) {
            Assertions.assertEquals(48000.0, held.getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY));
            Assertions.assertEquals(47000.0, held.getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY.minusDays(1)));
            Assertions.assertEquals(46000.0, held.getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY.minusDays(2)));
        }

        //A file another instance is part way through writing is left alone
        File otherTempFile = new File(ratesDir(), "mempool_space_USD.json.tmp");
        Files.writeString(otherTempFile.toPath(), "{\"fetched\":");
        clock.instant = Instant.parse("2026-12-11T11:00:00Z");
        first.update(ExchangeSource.MEMPOOL_SPACE, USD, heldDays -> Map.of(TODAY.plusDays(1), 49000.0));
        Assertions.assertEquals("{\"fetched\":", Files.readString(otherTempFile.toPath()));
        Assertions.assertEquals(49000.0, new HistoricalRateCache(ratesDir(), clock).getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY.plusDays(1)));
    }

    @Test
    public void updateReportsWhetherTheRateOfAnyDayWasAdded() throws Exception {
        TestClock clock = new TestClock("2026-12-09T11:00:00Z");
        HistoricalRateCache cache = new HistoricalRateCache(ratesDir(), clock);

        Assertions.assertFalse(cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Map.of()));
        Assertions.assertFalse(cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Map.of(TODAY, 48000.0)));

        clock.instant = Instant.parse("2026-12-10T11:00:00Z");
        Assertions.assertTrue(cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Map.of(TODAY.minusDays(1), 47000.0, TODAY, 48000.0)));
        Assertions.assertFalse(cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Map.of(TODAY.minusDays(2), 46000.0)));

        //A request that returns only rates already held adds none
        clock.instant = Instant.parse("2026-12-11T11:00:00Z");
        Assertions.assertFalse(cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Map.of(TODAY.minusDays(1), 47999.0, TODAY, 48999.0)));

        //Rates another instance has stored are added without a request
        HistoricalRateCache other = new HistoricalRateCache(ratesDir(), clock);
        clock.instant = Instant.parse("2026-12-12T11:00:00Z");
        Assertions.assertTrue(other.update(ExchangeSource.COINGECKO, USD, heldDays -> Map.of(TODAY.plusDays(2), 49000.0)));
        Assertions.assertTrue(cache.update(ExchangeSource.COINGECKO, USD, heldDays -> {
            throw new AssertionError("Rates requested again");
        }));
        Assertions.assertEquals(49000.0, cache.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY.plusDays(2)));
        Assertions.assertFalse(cache.update(ExchangeSource.COINGECKO, USD, heldDays -> {
            throw new AssertionError("Rates requested again");
        }));
    }

    @Test
    public void onlyDaysThatHaveEndedAreHeld() {
        TestClock clock = new TestClock("2026-12-09T11:00:00Z");
        HistoricalRateCache cache = new HistoricalRateCache(ratesDir(), clock);
        cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Map.of(TODAY.minusDays(1), 47000.0, TODAY, 48000.0, TODAY.plusDays(1), 49000.0));

        Assertions.assertEquals(47000.0, cache.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY.minusDays(1)));
        Assertions.assertNull(cache.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY));
        Assertions.assertNull(cache.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY.plusDays(1)));
        Assertions.assertNull(new HistoricalRateCache(ratesDir(), clock).getDailyRate(ExchangeSource.COINGECKO, USD, TODAY));
    }

    @Test
    public void heldRatesAreNeitherReplacedNorDropped() {
        TestClock clock = new TestClock("2026-12-09T11:00:00Z");
        HistoricalRateCache cache = new HistoricalRateCache(ratesDir(), clock);
        cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Map.of(TODAY.minusDays(365), 92000.0, TODAY.minusDays(1), 47000.0));

        //The next day the source no longer provides the earliest day, and reports another differently
        clock.instant = Instant.parse("2026-12-10T11:00:00Z");
        cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Map.of(TODAY.minusDays(1), 47999.0, TODAY, 48000.0));

        for(HistoricalRateCache held : new HistoricalRateCache[] {cache, new HistoricalRateCache(ratesDir(), clock)}) {
            Assertions.assertEquals(92000.0, held.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY.minusDays(365)));
            Assertions.assertEquals(47000.0, held.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY.minusDays(1)));
            Assertions.assertEquals(48000.0, held.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY));
        }
    }

    @Test
    public void requestReturningNoRatesIsMadeAgain() {
        TestClock clock = new TestClock("2026-12-09T11:00:00Z");
        HistoricalRateCache cache = new HistoricalRateCache(ratesDir(), clock);
        AtomicInteger requests = new AtomicInteger();

        cache.update(ExchangeSource.COINGECKO, USD, heldDays -> {
            requests.incrementAndGet();
            return Map.of();
        });
        Assertions.assertFalse(new File(ratesDir(), "coingecko_USD.json").exists());

        cache.update(ExchangeSource.COINGECKO, USD, heldDays -> {
            requests.incrementAndGet();
            return Map.of(TODAY.minusDays(1), 47000.0);
        });
        Assertions.assertEquals(2, requests.get());
        Assertions.assertEquals(47000.0, cache.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY.minusDays(1)));
    }

    @Test
    public void invalidRatesFromASourceAreNotHeld() {
        TestClock clock = new TestClock("2026-12-09T11:00:00Z");
        HistoricalRateCache cache = new HistoricalRateCache(ratesDir(), clock);
        Map<LocalDate, Double> fetched = new java.util.HashMap<>();
        fetched.put(TODAY.minusDays(1), -1.0);
        fetched.put(TODAY.minusDays(2), 0.0);
        fetched.put(TODAY.minusDays(3), Double.NaN);
        fetched.put(TODAY.minusDays(4), Double.POSITIVE_INFINITY);
        fetched.put(TODAY.minusDays(5), null);
        fetched.put(TODAY.minusDays(7), 1e301);
        fetched.put(TODAY.minusDays(6), 46000.0);
        cache.update(ExchangeSource.MEMPOOL_SPACE, USD, heldDays -> fetched);

        for(int days = 1; days <= 5; days++) {
            Assertions.assertNull(cache.getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY.minusDays(days)));
        }
        Assertions.assertNull(cache.getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY.minusDays(7)));
        Assertions.assertEquals(46000.0, cache.getDailyRate(ExchangeSource.MEMPOOL_SPACE, USD, TODAY.minusDays(6)));
    }

    @Test
    public void storedFileIsReadBackAndLeavesNoTemporaryFile() throws Exception {
        TestClock clock = new TestClock("2026-12-09T11:00:00Z");
        new HistoricalRateCache(ratesDir(), clock).update(ExchangeSource.MEMPOOL_SPACE, EUR, heldDays -> Map.of(LocalDate.of(2026, 12, 8), 43000.25, LocalDate.of(2023, 11, 14), 33500.0));

        File file = new File(ratesDir(), "mempool_space_EUR.json");
        Assertions.assertEquals("{\"fetched\":\"2026-12-09\",\"rates\":{\"2023-11-14\":33500.0,\"2026-12-08\":43000.25}}", Files.readString(file.toPath()));
        Assertions.assertArrayEquals(new String[] {"mempool_space_EUR.json"}, ratesDir().list());
    }

    @Test
    public void unreadableFileContentIsIgnored() throws Exception {
        TestClock clock = new TestClock("2026-12-09T11:00:00Z");
        Files.createDirectories(ratesDir().toPath());
        File file = new File(ratesDir(), "coingecko_USD.json");
        AtomicInteger requests = new AtomicInteger();

        for(String content : new String[] {"", "not json", "[]", "{}", "{\"fetched\":\"2026-12-09\"}", "{\"fetched\":\"2026-12-09\",\"rates\":[]}", "{\"fetched\":\"2026-12-09\",\"rates\":{\"2026-12-08\":"}) {
            Files.writeString(file.toPath(), content);
            HistoricalRateCache cache = new HistoricalRateCache(ratesDir(), clock);
            Assertions.assertNull(cache.getDailyRate(ExchangeSource.COINGECKO, USD, TODAY.minusDays(1)), content);

            requests.set(0);
            cache.update(ExchangeSource.COINGECKO, USD, heldDays -> {
                requests.incrementAndGet();
                return Map.of(TODAY.minusDays(1), 47000.0);
            });
            Assertions.assertEquals(1, requests.get(), content);
            Assertions.assertEquals(47000.0, new HistoricalRateCache(ratesDir(), clock).getDailyRate(ExchangeSource.COINGECKO, USD, TODAY.minusDays(1)), content);
        }

        //Rates that cannot be used are left out, and the others kept
        Files.writeString(file.toPath(), "{\"fetched\":\"2026-12-09\",\"rates\":{\"2026-12-01\":-1,\"2026-12-02\":0,\"2026-12-03\":1E999999999,\"2026-12-04\":\"abc\",\"2026-12-05\":null," +
                "\"2026-12-06\":{},\"not a date\":5,\"2026-12-07\":46000.5,\"2026-12-08\":\"47000\"}}");
        HistoricalRateCache cache = new HistoricalRateCache(ratesDir(), clock);
        for(int day = 1; day <= 6; day++) {
            Assertions.assertNull(cache.getDailyRate(ExchangeSource.COINGECKO, USD, LocalDate.of(2026, 12, day)));
        }
        Assertions.assertEquals(46000.5, cache.getDailyRate(ExchangeSource.COINGECKO, USD, LocalDate.of(2026, 12, 7)));
        Assertions.assertEquals(47000.0, cache.getDailyRate(ExchangeSource.COINGECKO, USD, LocalDate.of(2026, 12, 8)));
        cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Assertions.fail("Rates were already requested today"));

        //Rates are kept where the date they were last requested cannot be read, and are then requested again
        Files.writeString(file.toPath(), "{\"fetched\":\"yesterday\",\"rates\":{\"2026-12-07\":46000.5}}");
        cache = new HistoricalRateCache(ratesDir(), clock);
        Assertions.assertEquals(46000.5, cache.getDailyRate(ExchangeSource.COINGECKO, USD, LocalDate.of(2026, 12, 7)));
        requests.set(0);
        cache.update(ExchangeSource.COINGECKO, USD, heldDays -> {
            requests.incrementAndGet();
            return Map.of(LocalDate.of(2026, 12, 7), 1.0, LocalDate.of(2026, 12, 8), 47000.0);
        });
        Assertions.assertEquals(1, requests.get());
        Assertions.assertEquals(46000.5, cache.getDailyRate(ExchangeSource.COINGECKO, USD, LocalDate.of(2026, 12, 7)));
    }

    @Test
    public void transactionRateIsTheDailyRateOfItsUtcDayOnceThatDayHasEnded() {
        TestClock clock = new TestClock("2026-12-09T11:00:00Z");
        HistoricalRateCache cache = new HistoricalRateCache(ratesDir(), clock);
        cache.update(ExchangeSource.COINGECKO, USD, heldDays -> Map.of(LocalDate.of(2026, 12, 7), 46000.0, LocalDate.of(2026, 12, 8), 47000.0));
        CurrencyRate currentRate = new CurrencyRate(USD, 48000.0);
        CurrencyRate otherRate = new CurrencyRate(EUR, 44000.0);

        TimeZone defaultTimeZone = TimeZone.getDefault();
        try {
            for(String zone : new String[] {"Pacific/Auckland", "UTC", "America/Los_Angeles"}) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                Assertions.assertEquals(46000.0, cache.getRate(ExchangeSource.COINGECKO, USD, Date.from(Instant.parse("2026-12-07T23:59:59Z")), currentRate), zone);
                Assertions.assertEquals(47000.0, cache.getRate(ExchangeSource.COINGECKO, USD, Date.from(Instant.parse("2026-12-08T00:00:00Z")), currentRate), zone);
                Assertions.assertEquals(47000.0, cache.getRate(ExchangeSource.COINGECKO, USD, Date.from(Instant.parse("2026-12-08T23:59:59Z")), currentRate), zone);

                //An unconfirmed transaction, or one confirmed today, has the current rate
                Assertions.assertEquals(48000.0, cache.getRate(ExchangeSource.COINGECKO, USD, null, currentRate), zone);
                Assertions.assertEquals(48000.0, cache.getRate(ExchangeSource.COINGECKO, USD, Date.from(Instant.parse("2026-12-09T00:00:00Z")), currentRate), zone);
                Assertions.assertEquals(48000.0, cache.getRate(ExchangeSource.COINGECKO, USD, Date.from(Instant.parse("2026-12-09T10:59:59Z")), currentRate), zone);
                Assertions.assertNull(cache.getRate(ExchangeSource.COINGECKO, USD, Date.from(Instant.parse("2026-12-09T10:59:59Z")), null), zone);

                //The current rate of another currency is not a rate for the transaction, and does not affect the daily rate of a day that has ended
                Assertions.assertNull(cache.getRate(ExchangeSource.COINGECKO, USD, null, otherRate), zone);
                Assertions.assertNull(cache.getRate(ExchangeSource.COINGECKO, USD, Date.from(Instant.parse("2026-12-09T10:59:59Z")), otherRate), zone);
                Assertions.assertEquals(47000.0, cache.getRate(ExchangeSource.COINGECKO, USD, Date.from(Instant.parse("2026-12-08T23:59:59Z")), otherRate), zone);

                //A day that has ended without a rate held for it has no rate, and never the current one
                Assertions.assertNull(cache.getRate(ExchangeSource.COINGECKO, USD, Date.from(Instant.parse("2026-12-06T12:00:00Z")), currentRate), zone);
                Assertions.assertNull(cache.getRate(ExchangeSource.MEMPOOL_SPACE, USD, Date.from(Instant.parse("2026-12-08T12:00:00Z")), currentRate), zone);
            }
        } finally {
            TimeZone.setDefault(defaultTimeZone);
        }
    }
}
