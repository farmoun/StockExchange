package com.github.exchange.view;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.ItemStatus;
import com.github.exchange.model.Trade;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

public class MarketViewService {

    private final StockExchangePlugin plugin;
    private final ZoneId zoneId;

    public MarketViewService(StockExchangePlugin plugin) {
        this(plugin, ZoneId.systemDefault());
    }

    MarketViewService(StockExchangePlugin plugin, ZoneId zoneId) {
        this.plugin = plugin;
        this.zoneId = zoneId;
    }

    public MarketSnapshot getSnapshot(int itemId) {
        LocalDate today = LocalDate.now(zoneId);
        List<Trade> itemTrades = plugin.getStorageManager()
                .getTradesByItem(itemId, Integer.MAX_VALUE);
        Trade lastTrade = plugin.getTradeManager().getLastTrade(itemId);
        ItemStatus status = plugin.getItemManager().getItemStatus(itemId);
        return calculateSnapshot(itemTrades, lastTrade, status, today, zoneId);
    }

    static MarketSnapshot calculateSnapshot(List<Trade> itemTrades, Trade lastTrade,
                                            ItemStatus status, LocalDate today,
                                            ZoneId zoneId) {
        Trade previousCloseTrade = findLatestTradeBefore(itemTrades, today, zoneId);
        Trade todayFirstTrade = findFirstTradeOnDate(itemTrades, today, zoneId);
        Trade latestTrade = lastTrade != null
                ? lastTrade : findLatestTrade(itemTrades);

        BigDecimal yesterdayClose = valueOrZero(
                previousCloseTrade == null ? null : previousCloseTrade.getPrice());
        BigDecimal todayOpen = valueOrZero(
                todayFirstTrade == null ? null : todayFirstTrade.getPrice());
        BigDecimal currentPrice = valueOrZero(
                latestTrade == null ? null : latestTrade.getPrice());
        if (currentPrice.compareTo(BigDecimal.ZERO) <= 0) {
            currentPrice = todayOpen.compareTo(BigDecimal.ZERO) > 0
                    ? todayOpen : yesterdayClose;
        }

        BigDecimal high = status == null ? BigDecimal.ZERO : valueOrZero(status.getHighToday());
        BigDecimal low = status == null ? BigDecimal.ZERO : valueOrZero(status.getLowToday());
        BigDecimal changePercent = BigDecimal.ZERO;
        if (yesterdayClose.compareTo(BigDecimal.ZERO) > 0) {
            changePercent = currentPrice
                    .divide(yesterdayClose, 6, RoundingMode.HALF_UP)
                    .subtract(BigDecimal.ONE)
                    .multiply(BigDecimal.valueOf(100))
                    .setScale(2, RoundingMode.HALF_UP);
        }
        return new MarketSnapshot(yesterdayClose, todayOpen, currentPrice,
                high, low, changePercent);
    }

    static Trade findLatestTradeBefore(List<Trade> trades, LocalDate today,
                                       ZoneId zoneId) {
        if (trades == null || today == null || zoneId == null) return null;
        Trade latest = null;
        for (Trade trade : trades) {
            if (trade == null || trade.getTradedAt() == null) continue;
            LocalDate tradeDate = trade.getTradedAt().toInstant()
                    .atZone(zoneId).toLocalDate();
            if (!tradeDate.isBefore(today)) continue;
            if (latest == null || trade.getTradedAt().after(latest.getTradedAt())) {
                latest = trade;
            }
        }
        return latest;
    }

    static Trade findFirstTradeOnDate(List<Trade> trades, LocalDate date,
                                      ZoneId zoneId) {
        if (trades == null || date == null || zoneId == null) return null;
        Trade first = null;
        for (Trade trade : trades) {
            if (trade == null || trade.getTradedAt() == null) continue;
            LocalDate tradeDate = trade.getTradedAt().toInstant()
                    .atZone(zoneId).toLocalDate();
            if (!date.equals(tradeDate)) continue;
            if (first == null || trade.getTradedAt().before(first.getTradedAt())) {
                first = trade;
            }
        }
        return first;
    }

    private static Trade findLatestTrade(List<Trade> trades) {
        if (trades == null) return null;
        Trade latest = null;
        for (Trade trade : trades) {
            if (trade == null || trade.getTradedAt() == null) continue;
            if (latest == null || trade.getTradedAt().after(latest.getTradedAt())) {
                latest = trade;
            }
        }
        return latest;
    }

    private static BigDecimal valueOrZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
