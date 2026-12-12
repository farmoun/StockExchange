
package com.github.exchange.manager;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.Trade;

import java.util.List;

public class TradeManager {

    private final StockExchangePlugin plugin;

    public TradeManager(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    public List<Trade> getPlayerTrades(String playerUuid, int page) {
        return getPlayerTrades(playerUuid, page, 20);
    }

    public List<Trade> getPlayerTrades(String playerUuid, int page, int pageSize) {
        int safePage = Math.max(1, page);
        int safePageSize = Math.max(1, pageSize);
        long rawOffset = (long) (safePage - 1) * safePageSize;
        int offset = rawOffset > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) rawOffset;
        return plugin.getStorageManager().getTradesByPlayer(
                playerUuid, safePageSize + 1, offset);
    }

    public List<Trade> getItemTrades(int itemId, int limit) {
        return plugin.getStorageManager().getTradesByItem(itemId, limit);
    }

    public Trade getLastTrade(int itemId) {
        return plugin.getStorageManager().getLastTrade(itemId);
    }
}
