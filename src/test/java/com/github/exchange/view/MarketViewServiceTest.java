package com.github.exchange.view;

import com.github.exchange.model.Trade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MarketViewServiceTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void usesLatestActualTradeAcrossWeekendAndNoTradeDays() {
        LocalDate today = LocalDate.of(2026, 12, 7);
        Trade wednesday = trade(1, "9.80",
                at(SHANGHAI, 2026, 12, 2, 10, 0));
        Trade friday = trade(2, "10.25",
                at(SHANGHAI, 2026, 12, 4, 15, 0));

        MarketSnapshot snapshot = MarketViewService.calculateSnapshot(
                Arrays.asList(friday, wednesday), friday, null, today, SHANGHAI);

        assertEquals(new BigDecimal("10.25"), snapshot.getYesterdayClose());
        assertEquals(new BigDecimal("10.25"), snapshot.getCurrentPrice());
        assertEquals(0, snapshot.getTodayOpen().compareTo(BigDecimal.ZERO));
    }

    @Test
    void separatesPreviousCloseAndTodayOpenAtMidnight() {
        LocalDate today = LocalDate.of(2026, 12, 7);
        Trade previousClose = trade(1, "10.00",
                at(SHANGHAI, 2026, 12, 6, 23, 59));
        Trade todayOpen = trade(2, "11.00",
                at(SHANGHAI, 2026, 12, 7, 0, 1));
        Trade latest = trade(3, "12.00",
                at(SHANGHAI, 2026, 12, 7, 14, 0));

        MarketSnapshot snapshot = MarketViewService.calculateSnapshot(
                Arrays.asList(latest, todayOpen, previousClose), latest,
                null, today, SHANGHAI);

        assertEquals(new BigDecimal("10.00"), snapshot.getYesterdayClose());
        assertEquals(new BigDecimal("11.00"), snapshot.getTodayOpen());
        assertEquals(new BigDecimal("12.00"), snapshot.getCurrentPrice());
        assertEquals(new BigDecimal("20.00"), snapshot.getChangePercent());
    }

    @Test
    void appliesServerTimeZoneWhenClassifyingTradingDates() {
        LocalDate today = LocalDate.of(2026, 12, 7);
        Trade lateUtcTrade = trade(1, "10.00",
                at(ZoneId.of("UTC"), 2026, 12, 6, 23, 30));

        MarketSnapshot shanghai = MarketViewService.calculateSnapshot(
                Collections.singletonList(lateUtcTrade), lateUtcTrade,
                null, today, SHANGHAI);
        MarketSnapshot utc = MarketViewService.calculateSnapshot(
                Collections.singletonList(lateUtcTrade), lateUtcTrade,
                null, today, ZoneId.of("UTC"));

        assertEquals(0, shanghai.getYesterdayClose().compareTo(BigDecimal.ZERO));
        assertEquals(new BigDecimal("10.00"), shanghai.getTodayOpen());
        assertEquals(new BigDecimal("10.00"), utc.getYesterdayClose());
        assertEquals(0, utc.getTodayOpen().compareTo(BigDecimal.ZERO));
    }

    @Test
    void returnsSafeZeroSnapshotWithoutHistory() {
        MarketSnapshot snapshot = MarketViewService.calculateSnapshot(
                Collections.<Trade>emptyList(), null, null,
                LocalDate.of(2026, 12, 7), SHANGHAI);

        assertEquals(0, snapshot.getYesterdayClose().compareTo(BigDecimal.ZERO));
        assertEquals(0, snapshot.getTodayOpen().compareTo(BigDecimal.ZERO));
        assertEquals(0, snapshot.getCurrentPrice().compareTo(BigDecimal.ZERO));
        assertEquals(0, snapshot.getHigh().compareTo(BigDecimal.ZERO));
        assertEquals(0, snapshot.getLow().compareTo(BigDecimal.ZERO));
        assertEquals(0, snapshot.getChangePercent().compareTo(BigDecimal.ZERO));
    }

    private static Trade trade(int id, String price, Timestamp tradedAt) {
        BigDecimal value = new BigDecimal(price);
        return new Trade(id, 1, "buyer", "seller", value, 1, value,
                BigDecimal.ZERO, BigDecimal.ZERO, id, id + 100, tradedAt);
    }

    private static Timestamp at(ZoneId zone, int year, int month, int day,
                                int hour, int minute) {
        ZonedDateTime time = ZonedDateTime.of(
                LocalDateTime.of(year, month, day, hour, minute), zone);
        return Timestamp.from(time.toInstant());
    }
}
