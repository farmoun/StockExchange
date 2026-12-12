package com.github.exchange.service;

import com.github.exchange.model.EscrowEntry;
import com.github.exchange.model.Order;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReconciliationServiceTest {

    private static final String PLAYER_UUID = "00000000-0000-0000-0000-000000000001";

    @Test
    void flagsBuyEscrowThatOnlyCoversOrderPrincipal() {
        Order order = activeBuyOrder(10, "10.00", 10);
        EscrowEntry escrow = moneyEscrow(order, "100.00");

        String issue = ReconciliationService.buyEscrowIssue(
                order, escrow, new BigDecimal("0.01"), BigDecimal.ZERO);

        assertNotNull(issue);
        assertTrue(issue.contains("手续费预留"));
        assertTrue(issue.contains("101"));
    }

    @Test
    void acceptsPrincipalPlusFullBuyerFeeReserve() {
        Order order = activeBuyOrder(11, "10.00", 10);
        EscrowEntry escrow = moneyEscrow(order, "101.00");

        assertNull(ReconciliationService.buyEscrowIssue(
                order, escrow, new BigDecimal("0.01"), BigDecimal.ZERO));
    }

    @Test
    void subtractsFeeAlreadyPaidFromPartialFillReserve() {
        Order order = activeBuyOrder(12, "10.00", 10);
        order.setFilledQty(5);
        order.setFeePaid(new BigDecimal("0.50"));

        EscrowEntry tooLow = moneyEscrow(order, "50.00");
        EscrowEntry exact = moneyEscrow(order, "50.50");

        assertNotNull(ReconciliationService.buyEscrowIssue(
                order, tooLow, new BigDecimal("0.01"), BigDecimal.ZERO));
        assertNull(ReconciliationService.buyEscrowIssue(
                order, exact, new BigDecimal("0.01"), BigDecimal.ZERO));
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

    private static EscrowEntry moneyEscrow(Order order, String amount) {
        return new EscrowEntry(
                order.getId(), PLAYER_UUID, EscrowEntry.AssetType.MONEY,
                new BigDecimal(amount), null, 0);
    }
}
