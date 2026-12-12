package com.github.exchange.view;

import java.math.BigDecimal;

public final class MarketSnapshot {
    private final BigDecimal yesterdayClose;
    private final BigDecimal todayOpen;
    private final BigDecimal currentPrice;
    private final BigDecimal high;
    private final BigDecimal low;
    private final BigDecimal changePercent;

    public MarketSnapshot(BigDecimal yesterdayClose, BigDecimal todayOpen,
                          BigDecimal currentPrice, BigDecimal high, BigDecimal low,
                          BigDecimal changePercent) {
        this.yesterdayClose = yesterdayClose;
        this.todayOpen = todayOpen;
        this.currentPrice = currentPrice;
        this.high = high;
        this.low = low;
        this.changePercent = changePercent;
    }

    public BigDecimal getYesterdayClose() { return yesterdayClose; }
    public BigDecimal getTodayOpen() { return todayOpen; }
    public BigDecimal getCurrentPrice() { return currentPrice; }
    public BigDecimal getHigh() { return high; }
    public BigDecimal getLow() { return low; }
    public BigDecimal getChangePercent() { return changePercent; }
}
