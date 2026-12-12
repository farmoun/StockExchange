package com.github.exchange.manager;

import com.github.exchange.model.EscrowEntry;
import com.github.exchange.model.ItemStatus;
import com.github.exchange.model.Order;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderManagerSafetyTest {

    private static final String PLAYER_UUID = "00000000-0000-0000-0000-000000000001";

    @Test
    void rejectsFixedBuyFeeAboveOrderPrincipal() {
        OrderManager.BuyOrderQuote quote = OrderManager.quoteBuyOrder(
                new BigDecimal("1.00"),
                BigDecimal.ZERO,
                new BigDecimal("5.00"));

        assertFalse(quote.isValid());
        assertNull(quote.getFee());
        assertNull(quote.getEscrowTotal());
        assertTrue(quote.getError().contains("固定手续费"));
        assertTrue(quote.getError().contains("无法预留"));
    }

    @Test
    void rejectsCombinedBuyFeeAboveOrderPrincipal() {
        OrderManager.BuyOrderQuote quote = OrderManager.quoteBuyOrder(
                new BigDecimal("100.00"),
                new BigDecimal("0.50"),
                new BigDecimal("50.01"));

        assertFalse(quote.isValid());
        assertTrue(quote.getError().contains("手续费合计"));
    }

    @Test
    void preservesValidBuyPercentageFeeCalculation() {
        OrderManager.BuyOrderQuote quote = OrderManager.quoteBuyOrder(
                new BigDecimal("10.00"),
                new BigDecimal("0.001"),
                BigDecimal.ZERO);

        assertTrue(quote.isValid());
        assertAmount("0.01", quote.getFee());
        assertAmount("10.01", quote.getEscrowTotal());
    }

    @Test
    void buyEscrowRequirementIncludesUnusedFeeReserve() {
        Order order = activeBuyOrder(10, "10.00", 2);

        OrderManager.BuyEscrowRequirement requirement =
                OrderManager.buyEscrowRequirement(
                        order, new BigDecimal("0.01"), BigDecimal.ZERO);

        assertTrue(requirement.isValid());
        assertAmount("20.20", requirement.getMinimumAmount());
        EscrowEntry principalOnly = moneyEscrow(order, "20.00");
        assertFalse(OrderManager.validateEscrowForReturn(
                order, principalOnly, requirement.getMinimumAmount()).isValid());
        assertTrue(OrderManager.validateEscrowForReturn(
                order, moneyEscrow(order, "20.20"),
                requirement.getMinimumAmount()).isValid());
    }

    @Test
    void missingEscrowFailsClosed() {
        Order order = activeBuyOrder(1, "10.00", 1);

        OrderManager.EscrowReturnValidation validation =
                OrderManager.validateEscrowForReturn(
                        order, null, new BigDecimal("10.01"));

        assertFalse(validation.isValid());
        assertTrue(validation.getError().contains("缺少 MONEY 托管"));
    }

    @Test
    void insufficientSellEscrowFailsClosed() {
        Order order = activeSellOrder(2, "10.00", 3);
        order.setFilledQty(1);

        EscrowEntry insufficient = new EscrowEntry(
                order.getId(), PLAYER_UUID, EscrowEntry.AssetType.ITEM,
                BigDecimal.ZERO, "snapshot", 1);
        EscrowEntry exact = new EscrowEntry(
                order.getId(), PLAYER_UUID, EscrowEntry.AssetType.ITEM,
                BigDecimal.ZERO, "snapshot", 2);

        assertFalse(OrderManager.validateEscrowForReturn(
                order, insufficient, null).isValid());
        assertTrue(OrderManager.validateEscrowForReturn(
                order, exact, null).isValid());
    }

    @Test
    void inactiveOrderCannotReturnEscrowAgain() {
        Order order = activeBuyOrder(3, "10.00", 1);
        order.setStatus(Order.OrderStatus.CANCELLED);

        OrderManager.EscrowReturnValidation validation =
                OrderManager.validateEscrowForReturn(
                        order, moneyEscrow(order, "10.01"),
                        new BigDecimal("10.01"));

        assertFalse(validation.isValid());
        assertTrue(validation.getError().contains("拒绝重复退回"));
    }

    @Test
    void tradeOnStaleTradingDateResetsDailyStatisticsBeforeApplyingFill() {
        LocalDate yesterday = LocalDate.of(2026, 12, 5);
        LocalDate today = LocalDate.of(2026, 12, 6);
        ItemStatus status = new ItemStatus();
        status.setItemId(9);
        status.setTradingDate(yesterday);
        status.setLastClose(new BigDecimal("100.00"));
        status.setLastOpen(new BigDecimal("8.00"));
        status.setHighToday(new BigDecimal("9.00"));
        status.setLowToday(new BigDecimal("7.00"));
        status.setVolumeToday(4);

        OrderManager.applyTradeToItemStatus(
                status, today, new BigDecimal("12.00"), 3);

        assertEquals(today, status.getTradingDate());
        assertAmount("100.00", status.getLastClose());
        assertAmount("12.00", status.getLastOpen());
        assertAmount("12.00", status.getHighToday());
        assertAmount("12.00", status.getLowToday());
        assertEquals(3, status.getVolumeToday());

        OrderManager.applyTradeToItemStatus(
                status, today, new BigDecimal("11.00"), 2);

        assertEquals(today, status.getTradingDate());
        assertAmount("12.00", status.getHighToday());
        assertAmount("11.00", status.getLowToday());
        assertEquals(5, status.getVolumeToday());
    }

    private static Order activeBuyOrder(int id, String price, int quantity) {
        Order order = new Order();
        order.setId(id);
        order.setOrderType(Order.OrderType.BUY);
        order.setPlayerUuid(PLAYER_UUID);
        order.setPrice(new BigDecimal(price));
        order.setQuantity(quantity);
        order.setFilledQty(0);
        order.setStatus(Order.OrderStatus.OPEN);
        return order;
    }

    private static Order activeSellOrder(int id, String price, int quantity) {
        Order order = activeBuyOrder(id, price, quantity);
        order.setOrderType(Order.OrderType.SELL);
        return order;
    }

    private static EscrowEntry moneyEscrow(Order order, String amount) {
        return new EscrowEntry(
                order.getId(), PLAYER_UUID, EscrowEntry.AssetType.MONEY,
                new BigDecimal(amount), null, 0);
    }

    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                () -> "expected " + expected + " but was " + actual);
    }
}
