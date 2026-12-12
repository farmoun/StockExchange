package com.github.exchange.domain;

import com.github.exchange.model.Order;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MatchingPolicyTest {

    private final Timestamp early = new Timestamp(1_000L);
    private final Timestamp late = new Timestamp(2_000L);

    @Test
    void matchesBuyAndSellAtCrossingLimit() {
        Order buy = order(Order.OrderType.BUY, "a", "10.00", early);
        Order sell = order(Order.OrderType.SELL, "b", "9.50", late);

        assertTrue(MatchingPolicy.canMatch(buy, sell));
        assertTrue(MatchingPolicy.canMatch(sell, buy));
        assertEquals(new BigDecimal("10.00"), MatchingPolicy.passivePrice(buy, sell));
    }

    @Test
    void rejectsSelfTrade() {
        Order buy = order(Order.OrderType.BUY, "same", "10.00", early);
        Order sell = order(Order.OrderType.SELL, "same", "9.50", late);

        assertFalse(MatchingPolicy.canMatch(buy, sell));
        assertFalse(MatchingPolicy.canMatch(sell, buy));
    }

    @Test
    void rejectsNonCrossingOrders() {
        Order buy = order(Order.OrderType.BUY, "a", "9.00", early);
        Order sell = order(Order.OrderType.SELL, "b", "9.50", late);

        assertFalse(MatchingPolicy.canMatch(buy, sell));
        assertFalse(MatchingPolicy.canMatch(sell, buy));
    }

    @Test
    void usesNewerSideWhenBuyOrderIsPassive() {
        Order buy = order(Order.OrderType.BUY, "a", "10.00", early);
        Order sell = order(Order.OrderType.SELL, "b", "9.50", late);

        assertEquals(new BigDecimal("10.00"), MatchingPolicy.passivePrice(buy, sell));
    }

    private static Order order(Order.OrderType type, String player, String price,
                               Timestamp createdAt) {
        Order order = new Order();
        order.setOrderType(type);
        order.setPlayerUuid(player);
        order.setPrice(new BigDecimal(price));
        order.setQuantity(10);
        order.setFilledQty(0);
        order.setStatus(Order.OrderStatus.OPEN);
        order.setCreatedAt(createdAt);
        return order;
    }
}
