package com.github.exchange.domain;

import com.github.exchange.model.Order;

import java.math.BigDecimal;

/**
 * Pure matching rules independent of Bukkit, storage, and economy providers.
 */
public final class MatchingPolicy {

    private MatchingPolicy() {
    }

    public static boolean canSelfTrade(Order first, Order second) {
        return first.getPlayerUuid() != null
                && first.getPlayerUuid().equals(second.getPlayerUuid());
    }

    public static boolean canMatch(Order taker, Order maker) {
        if (taker == null || maker == null || !taker.isActive() || !maker.isActive()) {
            return false;
        }
        if (taker.getOrderType() == maker.getOrderType()) return false;
        if (canSelfTrade(taker, maker)) return false;
        if (taker.getOrderType() == Order.OrderType.BUY) {
            return maker.getOrderType() == Order.OrderType.SELL
                    && maker.getPrice().compareTo(taker.getPrice()) <= 0;
        }
        return maker.getOrderType() == Order.OrderType.BUY
                && maker.getPrice().compareTo(taker.getPrice()) >= 0;
    }

    public static BigDecimal passivePrice(Order buyOrder, Order sellOrder) {
        if (buyOrder.getCreatedAt().before(sellOrder.getCreatedAt())) {
            return buyOrder.getPrice();
        }
        return sellOrder.getPrice();
    }
}
