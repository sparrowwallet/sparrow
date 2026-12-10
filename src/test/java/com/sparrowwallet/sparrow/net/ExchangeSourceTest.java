package com.sparrowwallet.sparrow.net;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TimeZone;
import java.util.TreeSet;

public class ExchangeSourceTest {
    private static ExchangeSource.TimedRate rate(String time, Double rate) {
        return new ExchangeSource.TimedRate(Instant.parse(time).getEpochSecond(), rate);
    }

    @Test
    public void dailyRateIsTheFirstOfEachUtcDay() {
        //Hourly rates are provided latest first
        List<ExchangeSource.TimedRate> hourly = new ArrayList<>();
        for(int hour = 23; hour >= 0; hour--) {
            hourly.add(rate(String.format("2026-12-08T%02d:00:00Z", hour), 47000.0 + hour));
        }
        for(int hour = 23; hour >= 0; hour--) {
            hourly.add(rate(String.format("2026-12-07T%02d:00:00Z", hour), 46000.0 + hour));
        }
        //A day with a single rate later in the day, and a rate at the last second of a day
        hourly.add(rate("2022-02-25T13:00:00Z", 39000.0));
        hourly.add(rate("2022-02-24T23:59:59Z", 38000.0));

        Map<LocalDate, Double> expected = Map.of(LocalDate.of(2026, 12, 8), 47000.0, LocalDate.of(2026, 12, 7), 46000.0, LocalDate.of(2022, 2, 25), 39000.0, LocalDate.of(2022, 2, 24), 38000.0);

        TimeZone defaultTimeZone = TimeZone.getDefault();
        try {
            for(String zone : new String[] {"Pacific/Auckland", "UTC", "America/Los_Angeles"}) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                Assertions.assertEquals(expected, ExchangeSource.getDailyRates(hourly), zone);
                Assertions.assertEquals(expected, ExchangeSource.getDailyRates(hourly.reversed()), zone);
            }
        } finally {
            TimeZone.setDefault(defaultTimeZone);
        }
    }

    @Test
    public void ratesASourceDoesNotHaveAreLeftOut() {
        List<ExchangeSource.TimedRate> rates = List.of(rate("2026-12-08T00:00:00Z", -1.0), rate("2026-12-08T01:00:00Z", 0.0), rate("2026-12-08T02:00:00Z", null),
                rate("2026-12-08T03:00:00Z", Double.NaN), rate("2026-12-08T04:00:00Z", 47004.0), rate("2026-12-08T05:00:00Z", 47005.0),
                rate("2026-12-07T00:00:00Z", -1.0), new ExchangeSource.TimedRate(-1, 5.0), new ExchangeSource.TimedRate(Long.MAX_VALUE, 5.0), new ExchangeSource.TimedRate(Long.MIN_VALUE, 5.0));

        Assertions.assertEquals(Map.of(LocalDate.of(2026, 12, 8), 47004.0), ExchangeSource.getDailyRates(rates));
        Assertions.assertTrue(ExchangeSource.getDailyRates(List.of()).isEmpty());

        //A rate with more digits than can be recorded for a transaction is not a rate, though one at the limit is
        Assertions.assertTrue(ExchangeSource.getDailyRates(List.of(rate("2026-12-08T00:00:00Z", 1e301), rate("2026-12-07T00:00:00Z", 1e24), rate("2026-12-06T00:00:00Z", Double.MAX_VALUE))).isEmpty());
        Assertions.assertEquals(Map.of(LocalDate.of(2026, 12, 8), 9.99e23), ExchangeSource.getDailyRates(List.of(rate("2026-12-08T00:00:00Z", 9.99e23))));
    }

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 9);

    private static ExchangeSource.TimedRate startOfDay(LocalDate day, Double rate) {
        return new ExchangeSource.TimedRate(day.atStartOfDay().toEpochSecond(ZoneOffset.UTC), rate);
    }

    private static SortedSet<LocalDate> held(int... daysAgo) {
        SortedSet<LocalDate> heldDays = new TreeSet<>();
        for(int days : daysAgo) {
            heldDays.add(TODAY.minusDays(days));
        }

        return heldDays;
    }

    @Test
    public void recentDaysWithoutARateAreRequestedByTheStartOfEachDay() throws Exception {
        List<LocalDate> requested = new ArrayList<>();
        ExchangeSource.DayRequest dayRequest = day -> {
            requested.add(day);
            return List.of(startOfDay(day, 40000.0 + day.getDayOfMonth()));
        };
        ExchangeSource.RatesRequest allRequest = () -> Assertions.fail("Requested all of the rates");

        //Only yesterday is requested where the rates were last requested the day before
        Assertions.assertEquals(Map.of(TODAY.minusDays(1), 40008.0), ExchangeSource.getDailyRates(held(400, 8, 7, 6, 5, 4, 3, 2), TODAY, dayRequest, allRequest));
        Assertions.assertEquals(List.of(TODAY.minusDays(1)), requested);

        //A day the source had no rate for when it was requested is requested again, though a later day is held. A day that is held is not
        requested.clear();
        Assertions.assertEquals(Map.of(TODAY.minusDays(3), 40006.0, TODAY.minusDays(2), 40007.0), ExchangeSource.getDailyRates(held(400, 7, 6, 5, 4, 1), TODAY, dayRequest, allRequest));
        Assertions.assertEquals(List.of(TODAY.minusDays(3), TODAY.minusDays(2)), requested);

        //Nothing is requested where no recent day is without a rate, and the current day is never requested
        requested.clear();
        Assertions.assertTrue(ExchangeSource.getDailyRates(held(8, 7, 6, 5, 4, 3, 2, 1), TODAY, dayRequest, allRequest).isEmpty());
        Assertions.assertTrue(requested.isEmpty());

        //The last 7 days are requested where the last day held is the day before them
        Assertions.assertEquals(7, ExchangeSource.getDailyRates(held(400, 8), TODAY, dayRequest, allRequest).size());
        Assertions.assertEquals(List.of(TODAY.minusDays(7), TODAY.minusDays(6), TODAY.minusDays(5), TODAY.minusDays(4), TODAY.minusDays(3), TODAY.minusDays(2), TODAY.minusDays(1)), requested);
    }

    @Test
    public void allRatesAreRequestedWhereRequestingRecentDaysWouldLeaveADayWithoutARate() throws Exception {
        List<ExchangeSource.TimedRate> allRates = List.of(startOfDay(TODAY.minusDays(1), 47000.0), rate("2026-12-07T01:00:00Z", 46001.0), startOfDay(TODAY.minusDays(9), 44000.0));
        Map<LocalDate, Double> allDailyRates = Map.of(TODAY.minusDays(1), 47000.0, TODAY.minusDays(2), 46001.0, TODAY.minusDays(9), 44000.0);
        ExchangeSource.DayRequest noDayRequest = day -> Assertions.fail("Requested a day");

        //None are held, the last day held is further back than the days requested singly, or is not in the past
        Assertions.assertEquals(allDailyRates, ExchangeSource.getDailyRates(held(), TODAY, noDayRequest, () -> allRates));
        Assertions.assertEquals(allDailyRates, ExchangeSource.getDailyRates(held(400, 9), TODAY, noDayRequest, () -> allRates));
        Assertions.assertEquals(allDailyRates, ExchangeSource.getDailyRates(held(400, 0), TODAY, noDayRequest, () -> allRates));

        //The source has no rate at the start of a day requested, and returns that of the day before or one it does not have. Its first rate of the day is among all of its rates
        for(ExchangeSource.TimedRate noRate : List.of(rate("2026-12-06T23:00:00Z", 45900.0), startOfDay(TODAY.minusDays(2), -1.0))) {
            List<LocalDate> requested = new ArrayList<>();
            Assertions.assertEquals(allDailyRates, ExchangeSource.getDailyRates(held(400, 7, 6, 5, 4, 3), TODAY, day -> {
                requested.add(day);
                return List.of(noRate);
            }, () -> allRates));
            Assertions.assertEquals(List.of(TODAY.minusDays(2)), requested);
        }

        //A request that fails leaves all of the days to be requested again
        Assertions.assertThrows(IOException.class, () -> ExchangeSource.getDailyRates(held(400, 7, 6, 5, 4), TODAY, day -> {
            if(day.equals(TODAY.minusDays(2))) {
                throw new IOException("Request failed");
            }

            return List.of(startOfDay(day, 45000.0));
        }, () -> Assertions.fail("Requested all of the rates")));
    }
}
