package com.github.exchange.storage;

import com.github.exchange.model.Trade;

import java.time.LocalDate;
import java.util.List;

public interface TradeRepository {
    int insertTrade(Trade trade);
    List<Trade> getTradesByPlayer(String playerUuid, int limit, int offset);
    List<Trade> getTradesByItem(int itemId, int limit);
    Trade getLastTrade(int itemId);
    Trade getFirstTradeOfDate(int itemId, LocalDate date);
    Trade getLastTradeOfDate(int itemId, LocalDate date);
}
