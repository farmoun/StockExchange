package com.github.exchange.service;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.manager.OrderManager;
import com.github.exchange.model.EscrowEntry;
import com.github.exchange.model.Order;
import com.github.exchange.util.ItemSerializer;

import java.math.BigDecimal;
import java.util.List;

public class ReconciliationService {

    private final StockExchangePlugin plugin;

    public ReconciliationService(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    public ReconciliationReport reconcile() {
        List<Order> activeOrders = plugin.getStorageManager().getAllActiveOrders();
        List<EscrowEntry> escrowEntries = plugin.getStorageManager().getAllEscrowEntries();
        ReconciliationReport report = new ReconciliationReport(
                activeOrders.size(), escrowEntries.size());

        for (Order order : activeOrders) {
            EscrowEntry.AssetType expected = order.getOrderType() == Order.OrderType.BUY
                    ? EscrowEntry.AssetType.MONEY : EscrowEntry.AssetType.ITEM;
            EscrowEntry escrow = plugin.getStorageManager().getEscrow(
                    order.getId(), expected);
            if (escrow == null) {
                report.issue("订单 #" + order.getId() + " 缺少 " + expected + " 托管。");
                continue;
            }
            if (!order.getPlayerUuid().equals(escrow.getPlayerUuid())) {
                report.issue("订单 #" + order.getId() + " 托管玩家UUID不一致。");
            }
            if (expected == EscrowEntry.AssetType.MONEY) {
                String issue = buyEscrowIssue(
                        order,
                        escrow,
                        BigDecimal.valueOf(plugin.getBuyFeePercent()),
                        BigDecimal.valueOf(plugin.getBuyFeeFixed()));
                if (issue != null) {
                    report.issue(issue);
                }
            } else {
                if (escrow.getQuantity() < order.getRemainingQty()) {
                    report.issue("卖单 #" + order.getId() + " 托管数量不足。");
                }
                if (escrow.getItemBase64() == null
                        || escrow.getItemBase64().isEmpty()
                        || ItemSerializer.itemFromBase64(escrow.getItemBase64()) == null) {
                    report.issue("卖单 #" + order.getId() + " 托管物品快照为空。");
                }
            }
        }

        for (EscrowEntry escrow : escrowEntries) {
            Order order = plugin.getStorageManager().getOrder(escrow.getOrderId());
            if (order == null || !order.isActive()) {
                report.issue("托管记录 " + escrow.getOrderId() + "/"
                        + escrow.getAssetType() + " 没有对应活动订单。");
                continue;
            }
            EscrowEntry.AssetType expected = order.getOrderType() == Order.OrderType.BUY
                    ? EscrowEntry.AssetType.MONEY : EscrowEntry.AssetType.ITEM;
            if (escrow.getAssetType() != expected) {
                report.issue("订单 #" + order.getId() + " 托管类型错误。");
            }
            if (escrow.getAmount() != null
                    && escrow.getAmount().compareTo(BigDecimal.ZERO) < 0) {
                report.issue("托管记录 " + escrow.getOrderId() + " 金额为负数。");
            }
            if (escrow.getQuantity() < 0) {
                report.issue("托管记录 " + escrow.getOrderId() + " 数量为负数。");
            }
        }
        return report;
    }

    static String buyEscrowIssue(Order order, EscrowEntry escrow,
                                 BigDecimal buyFeeRate, BigDecimal buyFeeFixed) {
        OrderManager.BuyEscrowRequirement requirement =
                OrderManager.buyEscrowRequirement(order, buyFeeRate, buyFeeFixed);
        if (!requirement.isValid()) {
            return requirement.getError();
        }
        BigDecimal minimum = requirement.getMinimumAmount();
        if (escrow == null || escrow.getAmount() == null
                || escrow.getAmount().compareTo(minimum) < 0) {
            return "买单 #" + order.getId() + " 托管金额不足：至少 "
                    + minimum.stripTrailingZeros().toPlainString()
                    + "（含未结手续费预留），实际 "
                    + (escrow == null || escrow.getAmount() == null
                    ? "null"
                    : escrow.getAmount().stripTrailingZeros().toPlainString())
                    + "。";
        }
        return null;
    }
}
