package com.github.exchange.manager;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.domain.ExchangeRules;
import com.github.exchange.domain.FeeAllocator;
import com.github.exchange.domain.MatchingPolicy;
import com.github.exchange.model.*;
import com.github.exchange.service.ExternalOperationJournal;
import com.github.exchange.util.EconomyUtil;
import com.github.exchange.util.ItemSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class OrderManager {

    private enum CommitOutcome {
        COMMITTED,
        FAILED,
        UNCERTAIN
    }

    static final class BuyOrderQuote {
        private final BigDecimal fee;
        private final BigDecimal escrowTotal;
        private final String error;

        private BuyOrderQuote(BigDecimal fee, BigDecimal escrowTotal, String error) {
            this.fee = fee;
            this.escrowTotal = escrowTotal;
            this.error = error;
        }

        boolean isValid() {
            return error == null;
        }

        BigDecimal getFee() {
            return fee;
        }

        BigDecimal getEscrowTotal() {
            return escrowTotal;
        }

        String getError() {
            return error;
        }
    }

    public static final class BuyEscrowRequirement {
        private final BigDecimal minimumAmount;
        private final String error;

        private BuyEscrowRequirement(BigDecimal minimumAmount, String error) {
            this.minimumAmount = minimumAmount;
            this.error = error;
        }

        public boolean isValid() {
            return error == null;
        }

        public BigDecimal getMinimumAmount() {
            return minimumAmount;
        }

        public String getError() {
            return error;
        }
    }

    static final class EscrowReturnValidation {
        private final String error;

        private EscrowReturnValidation(String error) {
            this.error = error;
        }

        boolean isValid() {
            return error == null;
        }

        String getError() {
            return error;
        }
    }

    static final class EscrowReturnResult {
        private final String error;

        private EscrowReturnResult(String error) {
            this.error = error;
        }

        boolean isSuccess() {
            return error == null;
        }

        String getError() {
            return error;
        }
    }

    public static class PriceLevel {
        private final BigDecimal price;
        private final int totalQuantity;

        public PriceLevel(BigDecimal price, int totalQuantity) {
            this.price = price;
            this.totalQuantity = totalQuantity;
        }

        public BigDecimal getPrice() {
            return price;
        }

        public int getTotalQuantity() {
            return totalQuantity;
        }
    }

    private final StockExchangePlugin plugin;
    private final ThreadLocal<BigDecimal> pendingSystemFees =
            ThreadLocal.withInitial(() -> BigDecimal.ZERO);
    private final Map<UUID, Long> lastOrderTimes = new ConcurrentHashMap<>();

    public OrderManager(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    private boolean beginTransaction() {
        if (!plugin.getStorageManager().beginTransaction()) return false;
        pendingSystemFees.set(BigDecimal.ZERO);
        return true;
    }

    private CommitOutcome commitTransaction() {
        if (!plugin.getStorageManager().commitTransaction()) {
            boolean uncertain = plugin.getStorageManager().isLastCommitUncertain();
            pendingSystemFees.remove();
            return uncertain ? CommitOutcome.UNCERTAIN : CommitOutcome.FAILED;
        }
        BigDecimal fees = pendingSystemFees.get();
        pendingSystemFees.remove();
        creditSystemFees(fees);
        return CommitOutcome.COMMITTED;
    }

    private void rollbackTransaction() {
        plugin.getStorageManager().rollbackTransaction();
        pendingSystemFees.remove();
    }

    /**
     * Place a sell order. Items are taken from player's inventory and held in escrow.
     */
    public synchronized String placeSellOrder(Player player, ExchangeItem exchangeItem, BigDecimal price, int quantity) {
        ExchangeRules.ValidationResult priceValidation = validatePrice(price);
        if (!priceValidation.isValid()) return "§c" + priceValidation.getMessage();
        ExchangeRules.ValidationResult quantityValidation =
                ExchangeRules.validateQuantity(quantity, plugin.getMaxOrderQuantity());
        if (!quantityValidation.isValid()) return "§c" + quantityValidation.getMessage();
        String limitError = validateOrderLimits(player);
        if (limitError != null) return limitError;
        BigDecimal expectedAmount = price.multiply(BigDecimal.valueOf(quantity));
        ExchangeRules.FeeResult expectedSellerFee = ExchangeRules.calculateSellFee(
                expectedAmount,
                BigDecimal.valueOf(plugin.getSellFeePercent()),
                BigDecimal.valueOf(plugin.getSellFeeFixed()));
        if (!expectedSellerFee.isValid()) {
            return "§c无法创建卖单：" + expectedSellerFee.getMessage();
        }

        // Check if item is suspended
        ItemStatus status = plugin.getItemManager().getItemStatus(exchangeItem.getId());
        if (status != null && status.isSuspended()) {
            return "§c该品种已停牌，无法挂单。";
        }

        // Check price limit
        if (status != null && !plugin.getItemManager().isPriceWithinLimit(status, price)) {
            BigDecimal limitUp = plugin.getItemManager().getLimitUpPrice(status);
            BigDecimal limitDown = plugin.getItemManager().getLimitDownPrice(status);
            return "§c价格超出涨跌停限制！允许范围: " + limitDown + " ~ " + limitUp;
        }

        // Check if player has enough items
        ItemStack itemStack = ItemSerializer.itemFromBase64(exchangeItem.getItemBase64());
        if (itemStack == null) {
            return "§c物品反序列化失败。";
        }
        if (countSimilarItems(player, itemStack) < quantity) {
            return "§c背包中没有足够的物品。";
        }
        String snapshotBase64 = findConsistentSnapshotBase64(player, itemStack);
        if (snapshotBase64 == null) {
            return "§c背包内同品种物品的实例数据不一致，请拆分后重试。";
        }

        if (!beginTransaction()) {
            return "§c交易存储正忙，请稍后重试。";
        }
        ExternalOperationJournal journal = plugin.getExternalOperationJournal();
        String operationId = journal.beginSell(
                player.getUniqueId(), snapshotBase64, quantity);
        if (operationId == null) {
            rollbackTransaction();
            return "§c无法记录交易操作，请稍后重试。";
        }
        removeSimilarItems(player, itemStack, quantity);
        boolean transactionSettled = false;
        try {
            Order order = new Order();
            order.setOrderType(Order.OrderType.SELL);
            order.setItemId(exchangeItem.getId());
            order.setPlayerUuid(player.getUniqueId().toString());
            order.setPlayerName(player.getName());
            order.setPrice(price);
            order.setQuantity(quantity);
            order.setFilledQty(0);
            order.setStatus(Order.OrderStatus.OPEN);
            order.setCreatedAt(new Timestamp(System.currentTimeMillis()));
            order.setUpdatedAt(new Timestamp(System.currentTimeMillis()));

            int orderId = plugin.getStorageManager().insertOrder(order);
            if (orderId <= 0) {
                rollbackTransaction();
                if (!restoreItems(player, snapshotBase64, quantity)) {
                    return "§c创建订单失败且物品补偿失败，待处理记录已保留。";
                }
                journal.completeCompensated(operationId);
                return "§c创建订单失败，请重试。";
            }
            order.setId(orderId);
            if (!journal.setOrderId(operationId, orderId)) {
                rollbackTransaction();
                if (!restoreItems(player, snapshotBase64, quantity)) {
                    return "§c交易日志更新失败且物品补偿失败，待处理记录已保留。";
                }
                journal.completeCompensated(operationId);
                return "§c无法更新交易日志，资产已退回。";
            }

            EscrowEntry escrow = new EscrowEntry();
            escrow.setOrderId(orderId);
            escrow.setPlayerUuid(player.getUniqueId().toString());
            escrow.setAssetType(EscrowEntry.AssetType.ITEM);
            escrow.setAmount(BigDecimal.ZERO);
            escrow.setItemBase64(snapshotBase64);
            escrow.setQuantity(quantity);
            if (!plugin.getStorageManager().insertEscrow(escrow)) {
                rollbackTransaction();
                if (!restoreItems(player, snapshotBase64, quantity)) {
                    return "§c托管物品保存失败且物品补偿失败，待处理记录已保留。";
                }
                journal.completeCompensated(operationId);
                return "§c托管物品保存失败，卖单未创建。";
            }

            if (!matchOrder(order)) {
                rollbackTransaction();
                if (!restoreItems(player, snapshotBase64, quantity)) {
                    return "§c卖单结算失败且物品补偿失败，待处理记录已保留。";
                }
                journal.completeCompensated(operationId);
                return "§c卖单结算失败，资产已退回。";
            }
            CommitOutcome outcome = commitTransaction();
            if (outcome == CommitOutcome.FAILED) {
                rollbackTransaction();
                if (!restoreItems(player, snapshotBase64, quantity)) {
                    return "§c卖单提交失败且物品补偿失败，待处理记录已保留。";
                }
                journal.completeCompensated(operationId);
                return "§c卖单结算失败，资产已退回。";
            }
            if (outcome == CommitOutcome.UNCERTAIN) {
                transactionSettled = true;
                plugin.getLogger().severe("Sell order #" + orderId
                        + " commit outcome is uncertain; operation " + operationId
                        + " retained for reconciliation.");
                return "§e卖单提交结果未知，已停止自动补偿，请联系管理员核对。";
            }
            transactionSettled = true;
            journal.complete(operationId);
            markOrderPlaced(player);
            return orderOutcome(order) + " 卖单 #" + orderId + " | 单价: "
                    + price + " | 数量: " + quantity;
        } catch (RuntimeException exception) {
            if (!transactionSettled) {
                rollbackTransaction();
                if (restoreItems(player, snapshotBase64, quantity)) {
                    journal.completeCompensated(operationId);
                }
            }
            plugin.getLogger().severe("Sell order settlement failed: "
                    + exception.getMessage());
            return transactionSettled
                    ? "§e卖单已提交，但后续处理异常，请重新打开订单与仓库确认。"
                    : "§c卖单结算异常，资产已退回。";
        }
    }

    /**
     * Place a buy order. Money is taken from player's account and held in escrow.
     */
    public synchronized String placeBuyOrder(Player player, ExchangeItem exchangeItem, BigDecimal price, int quantity) {
        ExchangeRules.ValidationResult priceValidation = validatePrice(price);
        if (!priceValidation.isValid()) return "§c" + priceValidation.getMessage();
        ExchangeRules.ValidationResult quantityValidation =
                ExchangeRules.validateQuantity(quantity, plugin.getMaxOrderQuantity());
        if (!quantityValidation.isValid()) return "§c" + quantityValidation.getMessage();
        String limitError = validateOrderLimits(player);
        if (limitError != null) return limitError;

        // Check if item is suspended
        ItemStatus status = plugin.getItemManager().getItemStatus(exchangeItem.getId());
        if (status != null && status.isSuspended()) {
            return "§c该品种已停牌，无法挂单。";
        }

        // Check price limit
        if (status != null && !plugin.getItemManager().isPriceWithinLimit(status, price)) {
            BigDecimal limitUp = plugin.getItemManager().getLimitUpPrice(status);
            BigDecimal limitDown = plugin.getItemManager().getLimitDownPrice(status);
            return "§c价格超出涨跌停限制！允许范围: " + limitDown + " ~ " + limitUp;
        }

        // Calculate total cost + reserve buyer fee in escrow
        BigDecimal totalCost = price.multiply(BigDecimal.valueOf(quantity));
        BuyOrderQuote buyQuote = quoteBuyOrder(
                totalCost,
                BigDecimal.valueOf(plugin.getBuyFeePercent()),
                BigDecimal.valueOf(plugin.getBuyFeeFixed()));
        if (!buyQuote.isValid()) {
            return "§c无法创建买单：" + buyQuote.getError();
        }
        BigDecimal reservedBuyerFee = buyQuote.getFee();
        BigDecimal escrowTotal = buyQuote.getEscrowTotal();

        // Check if player has enough money
        UUID playerUuid = player.getUniqueId();
        if (!EconomyUtil.hasBalance(playerUuid, escrowTotal)) {
            return "§c余额不足！需要: " + escrowTotal + "(含手续费预留), 当前: " + EconomyUtil.getBalance(playerUuid);
        }

        if (!beginTransaction()) {
            return "§c交易存储正忙，请稍后重试。";
        }
        ExternalOperationJournal journal = plugin.getExternalOperationJournal();
        String operationId = journal.beginBuy(playerUuid, escrowTotal);
        if (operationId == null) {
            rollbackTransaction();
            return "§c无法记录交易操作，请稍后重试。";
        }
        if (!EconomyUtil.withdraw(playerUuid, escrowTotal)) {
            rollbackTransaction();
            journal.complete(operationId);
            return "§c扣款失败，请重试。";
        }
        boolean transactionSettled = false;
        try {
            Order order = new Order();
            order.setOrderType(Order.OrderType.BUY);
            order.setItemId(exchangeItem.getId());
            order.setPlayerUuid(player.getUniqueId().toString());
            order.setPlayerName(player.getName());
            order.setPrice(price);
            order.setQuantity(quantity);
            order.setFilledQty(0);
            order.setStatus(Order.OrderStatus.OPEN);
            order.setCreatedAt(new Timestamp(System.currentTimeMillis()));
            order.setUpdatedAt(new Timestamp(System.currentTimeMillis()));

            int orderId = plugin.getStorageManager().insertOrder(order);
            if (orderId <= 0) {
                rollbackTransaction();
                if (!refundMoney(playerUuid, escrowTotal, "order insert failed")) {
                    return "§c创建订单失败且资金补偿失败，待处理记录已保留。";
                }
                journal.completeCompensated(operationId);
                return "§c创建订单失败，请重试。";
            }
            order.setId(orderId);
            if (!journal.setOrderId(operationId, orderId)) {
                rollbackTransaction();
                if (!refundMoney(playerUuid, escrowTotal, "operation journal update failed")) {
                    return "§c交易日志更新失败且资金补偿失败，待处理记录已保留。";
                }
                journal.completeCompensated(operationId);
                return "§c无法更新交易日志，资金已退回。";
            }

            EscrowEntry escrow = new EscrowEntry();
            escrow.setOrderId(orderId);
            escrow.setPlayerUuid(player.getUniqueId().toString());
            escrow.setAssetType(EscrowEntry.AssetType.MONEY);
            escrow.setAmount(escrowTotal);
            escrow.setItemBase64(null);
            escrow.setQuantity(0);
            if (!plugin.getStorageManager().insertEscrow(escrow)) {
                rollbackTransaction();
                if (!refundMoney(playerUuid, escrowTotal, "escrow insert failed")) {
                    return "§c资金托管保存失败且资金补偿失败，待处理记录已保留。";
                }
                journal.completeCompensated(operationId);
                return "§c资金托管保存失败，买单未创建。";
            }

            if (!matchOrder(order)) {
                rollbackTransaction();
                if (!refundMoney(playerUuid, escrowTotal, "settlement failed")) {
                    return "§c买单结算失败且资金补偿失败，待处理记录已保留。";
                }
                journal.completeCompensated(operationId);
                return "§c买单结算失败，资金已退回。";
            }
            CommitOutcome outcome = commitTransaction();
            if (outcome == CommitOutcome.FAILED) {
                rollbackTransaction();
                if (!refundMoney(playerUuid, escrowTotal, "settlement failed")) {
                    return "§c买入提交失败且资金补偿失败，待处理记录已保留。";
                }
                journal.completeCompensated(operationId);
                return "§c买单结算失败，资金已退回。";
            }
            if (outcome == CommitOutcome.UNCERTAIN) {
                transactionSettled = true;
                plugin.getLogger().severe("Buy order #" + orderId
                        + " commit outcome is uncertain; operation " + operationId
                        + " retained for reconciliation.");
                return "§e买单提交结果未知，已停止自动补偿，请联系管理员核对。";
            }
            transactionSettled = true;
            journal.complete(operationId);
            markOrderPlaced(player);
            return orderOutcome(order) + " 买单 #" + orderId + " | 单价: "
                    + price + " | 数量: " + quantity + " | 手续费预留: "
                    + reservedBuyerFee;
        } catch (RuntimeException exception) {
            if (!transactionSettled) {
                rollbackTransaction();
                if (refundMoney(playerUuid, escrowTotal, "settlement exception")) {
                    journal.completeCompensated(operationId);
                }
            }
            plugin.getLogger().severe("Buy order settlement failed: "
                    + exception.getMessage());
            return transactionSettled
                    ? "§e买单已提交，但后续处理异常，请重新打开订单与仓库确认。"
                    : "§c买单结算异常，资金已退回。";
        }
    }

    /**
     * Execute a market buy order at the best available sell prices.
     */
    public synchronized String marketBuy(Player player, ExchangeItem exchangeItem, int quantity) {
        ExchangeRules.ValidationResult quantityValidation =
                ExchangeRules.validateQuantity(quantity, plugin.getMaxOrderQuantity());
        if (!quantityValidation.isValid()) return "§c" + quantityValidation.getMessage();

        ItemStatus status = plugin.getItemManager().getItemStatus(exchangeItem.getId());
        if (status != null && status.isSuspended()) {
            return "§c该品种已停牌，无法市价交易。";
        }

        BigDecimal limitPrice = findMarketBuyLimit(player, exchangeItem.getId(), quantity);
        if (limitPrice == null) {
            return "§c卖盘可成交数量不足，市价买入未提交。";
        }
        return placeBuyOrder(player, exchangeItem, limitPrice, quantity);
    }

    /**
     * Execute a market sell order at the best available buy prices.
     */
    public synchronized String marketSell(Player player, ExchangeItem exchangeItem, int quantity) {
        ExchangeRules.ValidationResult quantityValidation =
                ExchangeRules.validateQuantity(quantity, plugin.getMaxOrderQuantity());
        if (!quantityValidation.isValid()) return "§c" + quantityValidation.getMessage();

        ItemStatus status = plugin.getItemManager().getItemStatus(exchangeItem.getId());
        if (status != null && status.isSuspended()) {
            return "§c该品种已停牌，无法市价交易。";
        }

        BigDecimal limitPrice = findMarketSellLimit(player, exchangeItem.getId(), quantity);
        if (limitPrice == null) {
            return "§c买盘可成交数量不足，市价卖出未提交。";
        }
        return placeSellOrder(player, exchangeItem, limitPrice, quantity);
    }

    private BigDecimal findMarketBuyLimit(Player player, int itemId, int quantity) {
        int available = 0;
        BigDecimal limit = null;
        for (Order sellOrder : plugin.getStorageManager().getActiveOrdersByItem(
                itemId, Order.OrderType.SELL)) {
            if (sellOrder.getPlayerUuid().equals(player.getUniqueId().toString())) continue;
            available += sellOrder.getRemainingQty();
            limit = sellOrder.getPrice();
            if (available >= quantity) return limit;
        }
        return null;
    }

    private String orderOutcome(Order order) {
        if (order.getStatus() == Order.OrderStatus.CLOSED) return "§a已全部成交";
        if (order.getStatus() == Order.OrderStatus.PARTIAL) return "§e部分成交";
        return "§a已挂单";
    }

    private BigDecimal findMarketSellLimit(Player player, int itemId, int quantity) {
        int available = 0;
        BigDecimal limit = null;
        for (Order buyOrder : plugin.getStorageManager().getActiveOrdersByItem(
                itemId, Order.OrderType.BUY)) {
            if (buyOrder.getPlayerUuid().equals(player.getUniqueId().toString())) continue;
            available += buyOrder.getRemainingQty();
            limit = buyOrder.getPrice();
            if (available >= quantity) return limit;
        }
        return null;
    }

    private int countSimilarItems(Player player, ItemStack target) {
        String targetHash = ItemSerializer.calculateNbtHash(target);
        boolean strictHash = targetHash != null && !targetHash.isEmpty();
        int total = 0;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack == null) continue;
            if (isSameTradableItem(stack, target, targetHash, strictHash)) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    private void removeSimilarItems(Player player, ItemStack target, int quantity) {
        String targetHash = ItemSerializer.calculateNbtHash(target);
        boolean strictHash = targetHash != null && !targetHash.isEmpty();
        int remaining = quantity;
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack stack = contents[i];
            if (stack == null || !isSameTradableItem(stack, target, targetHash, strictHash)) continue;
            int take = Math.min(stack.getAmount(), remaining);
            stack.setAmount(stack.getAmount() - take);
            if (stack.getAmount() <= 0) {
                contents[i] = null;
            } else {
                contents[i] = stack;
            }
            remaining -= take;
        }
        player.getInventory().setContents(contents);
    }

    private String findConsistentSnapshotBase64(Player player, ItemStack target) {
        String targetHash = ItemSerializer.calculateNbtHash(target);
        boolean strictHash = targetHash != null && !targetHash.isEmpty();
        String snapshot = null;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack == null || !isSameTradableItem(
                    stack, target, targetHash, strictHash)) {
                continue;
            }
            ItemStack single = stack.clone();
            single.setAmount(1);
            String current = ItemSerializer.itemToBase64(single);
            if (current == null || current.isEmpty()) return null;
            if (snapshot == null) {
                snapshot = current;
            } else if (!snapshot.equals(current)) {
                return null;
            }
        }
        return snapshot;
    }

    private boolean isSameTradableItem(ItemStack stack, ItemStack target, String targetHash, boolean strictHash) {
        if (stack == null || target == null) return false;
        if (stack.getType() != target.getType()) return false;
        // An unidentifiable target must never match every stack of the same
        // Material. That fallback could consume a plain item in place of a
        // custom item whose serializer failed.
        if (!strictHash) return false;

        String stackHash = ItemSerializer.calculateNbtHash(stack);
        if (targetHash.equals(stackHash)) {
            return true;
        }

        // Some custom items serialize slightly differently across adapters/versions.
        // Fall back to normalized serialized content (ignoring stack amount) so
        // custom name/lore items can still be matched reliably.
        ItemStack normalizedTarget = target.clone();
        ItemStack normalizedStack = stack.clone();
        normalizedTarget.setAmount(1);
        normalizedStack.setAmount(1);
        String targetBase64 = ItemSerializer.itemToBase64(normalizedTarget);
        String stackBase64 = ItemSerializer.itemToBase64(normalizedStack);
        return targetBase64 != null && targetBase64.equals(stackBase64);
    }

    /**
     * Cancel an order and return escrowed assets.
     */
    public synchronized String cancelOrder(Player player, int orderId) {
        Order order = plugin.getStorageManager().getOrder(orderId);
        if (order == null) {
            return "§c订单不存在。";
        }

        if (!order.getPlayerUuid().equals(player.getUniqueId().toString()) && !player.hasPermission("exchange.admin")) {
            return "§c这不是你的订单。";
        }

        if (!order.isActive()) {
            return "§c订单已结束，无法取消。";
        }

        if (!beginTransaction()) {
            return "§c交易存储正忙，请稍后重试。";
        }
        boolean transactionSettled = false;
        try {
            EscrowReturnResult escrowResult = returnEscrow(order);
            if (!escrowResult.isSuccess()) {
                rollbackTransaction();
                plugin.getLogger().severe("Cancel order #" + orderId
                        + " failed closed: " + escrowResult.getError());
                return "§c撤单失败：" + escrowResult.getError()
                        + " 订单保持活动状态，请联系管理员对账。";
            }
            order.setStatus(Order.OrderStatus.CANCELLED);
            if (!plugin.getStorageManager().updateOrder(order)) {
                rollbackTransaction();
                return "§c撤单保存失败，订单保持不变。";
            }
            CommitOutcome outcome = commitTransaction();
            if (outcome == CommitOutcome.FAILED) {
                rollbackTransaction();
                return "§c撤单提交失败，订单保持不变。";
            }
            if (outcome == CommitOutcome.UNCERTAIN) {
                transactionSettled = true;
                plugin.getLogger().severe("Cancel order #" + orderId
                        + " commit outcome is uncertain; manual reconciliation required.");
                return "§e撤单提交结果未知，请稍后核对订单和仓库，联系管理员处理。";
            }
            transactionSettled = true;
            return "§a订单 #" + orderId + " 已取消，资产已退回。";
        } catch (RuntimeException exception) {
            if (!transactionSettled) rollbackTransaction();
            plugin.getLogger().severe("Cancel order failed: " + exception.getMessage());
            return transactionSettled
                    ? "§e撤单已提交，但后续处理异常，请重新打开订单确认。"
                    : "§c撤单异常，订单保持不变。";
        }
    }

    /**
     * Core matching engine: match a new order against existing orders.
     * Trade price is always the passive order's price (the one already in the book).
     */
    private boolean matchOrder(Order newOrder) {
        if (newOrder.getOrderType() == Order.OrderType.BUY) {
            // Match buy order against sell orders (price ascending)
            // Trade price = sell order's price (passive)
            List<Order> sellOrders = plugin.getStorageManager().getActiveOrdersByItem(
                    newOrder.getItemId(), Order.OrderType.SELL);

            for (Order sellOrder : sellOrders) {
                if (!newOrder.isActive()) break;
                if (MatchingPolicy.canSelfTrade(newOrder, sellOrder)) continue;
                // Buy order can match if its price >= sell order's price
                if (sellOrder.getPrice().compareTo(newOrder.getPrice()) > 0) break;

                int matchQty = Math.min(newOrder.getRemainingQty(), sellOrder.getRemainingQty());
                if (matchQty <= 0) continue;

                // Execute trade at sell order's price (passive order's price)
                if (!executeMatch(newOrder, sellOrder, matchQty)) return false;
            }
        } else {
            // Match sell order against buy orders (price descending)
            // Trade price = buy order's price (passive)
            List<Order> buyOrders = plugin.getStorageManager().getActiveOrdersByItem(
                    newOrder.getItemId(), Order.OrderType.BUY);

            for (Order buyOrder : buyOrders) {
                if (!newOrder.isActive()) break;
                if (MatchingPolicy.canSelfTrade(newOrder, buyOrder)) continue;
                // Sell order can match if its price <= buy order's price
                if (buyOrder.getPrice().compareTo(newOrder.getPrice()) < 0) break;

                int matchQty = Math.min(newOrder.getRemainingQty(), buyOrder.getRemainingQty());
                if (matchQty <= 0) continue;

                // Execute trade at buy order's price (passive order's price)
                if (!executeMatch(buyOrder, newOrder, matchQty)) return false;
            }
        }
        return true;
    }

    /**
     * Execute a match between two orders.
     * Trade price = passive order's price (the one already in the book).
     * Bug 8: All items and money go to warehouse first.
     * Bug 9: Buyer fee is taken from escrow, not from buyer's account separately.
     */
    private boolean executeMatch(Order buyOrder, Order sellOrder, int quantity) {
        // Trade price = passive order's price
        BigDecimal tradePrice = MatchingPolicy.passivePrice(buyOrder, sellOrder);

        BigDecimal totalAmount = tradePrice.multiply(BigDecimal.valueOf(quantity));
        BigDecimal buyerFee = calculateBuyerFeeForFill(buyOrder, totalAmount);
        BigDecimal sellerFee = calculateSellerFeeForFill(sellOrder, totalAmount);
        if (sellerFee.compareTo(totalAmount) > 0) {
            plugin.getLogger().severe("Settlement aborted: seller fee "
                    + formatAmount(sellerFee) + " exceeds fill amount "
                    + formatAmount(totalAmount) + " for sell order #"
                    + sellOrder.getId());
            return false;
        }

        EscrowEntry buyerEscrow = plugin.getStorageManager().getEscrow(
                buyOrder.getId(), EscrowEntry.AssetType.MONEY);
        EscrowEntry sellerEscrow = plugin.getStorageManager().getEscrow(
                sellOrder.getId(), EscrowEntry.AssetType.ITEM);
        if (buyerEscrow == null
                || buyerEscrow.getAmount().compareTo(totalAmount.add(buyerFee)) < 0) {
            plugin.getLogger().severe("Settlement aborted: missing buyer escrow for order "
                    + buyOrder.getId());
            return false;
        }
        if (sellerEscrow == null || sellerEscrow.getQuantity() < quantity
                || sellerEscrow.getItemBase64() == null
                || sellerEscrow.getItemBase64().isEmpty()) {
            plugin.getLogger().severe("Settlement aborted: missing seller item escrow for order "
                    + sellOrder.getId());
            return false;
        }

        BigDecimal matchedMoney = totalAmount.add(buyerFee);
        buyerEscrow.setAmount(buyerEscrow.getAmount().subtract(matchedMoney));
        if (buyerEscrow.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            if (!plugin.getStorageManager().deleteEscrow(
                    buyOrder.getId(), EscrowEntry.AssetType.MONEY)) {
                return false;
            }
        } else if (!plugin.getStorageManager().insertEscrow(buyerEscrow)) {
            return false;
        }

        BigDecimal sellerReceives = totalAmount.subtract(sellerFee);
        if (sellerReceives.compareTo(BigDecimal.ZERO) > 0
                && !plugin.getStorageManager().addToMoneyWarehouse(
                sellOrder.getPlayerUuid(), sellerReceives)) {
            plugin.getLogger().severe("Settlement aborted: could not credit seller warehouse "
                    + sellOrder.getPlayerUuid());
            return false;
        }

        sellerEscrow.setQuantity(sellerEscrow.getQuantity() - quantity);
        if (sellerEscrow.getQuantity() <= 0) {
            if (!plugin.getStorageManager().deleteEscrow(
                    sellOrder.getId(), EscrowEntry.AssetType.ITEM)) {
                return false;
            }
        } else if (!plugin.getStorageManager().insertEscrow(sellerEscrow)) {
            return false;
        }

        if (!plugin.getStorageManager().addToWarehouse(
                buyOrder.getPlayerUuid(), sellerEscrow.getItemBase64(), quantity)) {
            plugin.getLogger().severe("Settlement aborted: could not credit buyer warehouse "
                    + buyOrder.getPlayerUuid());
            return false;
        }

        buyOrder.setFilledQty(buyOrder.getFilledQty() + quantity);
        sellOrder.setFilledQty(sellOrder.getFilledQty() + quantity);

        if (buyOrder.getFilledQty() >= buyOrder.getQuantity()) {
            buyOrder.setStatus(Order.OrderStatus.CLOSED);
            EscrowEntry remainingEscrow = plugin.getStorageManager().getEscrow(
                    buyOrder.getId(), EscrowEntry.AssetType.MONEY);
            if (remainingEscrow != null && remainingEscrow.getAmount().compareTo(BigDecimal.ZERO) > 0) {
                if (!plugin.getStorageManager().addToMoneyWarehouse(
                        buyOrder.getPlayerUuid(), remainingEscrow.getAmount())) {
                    return false;
                }
                if (!plugin.getStorageManager().deleteEscrow(
                        buyOrder.getId(), EscrowEntry.AssetType.MONEY)) {
                    return false;
                }
            }
        } else {
            buyOrder.setStatus(Order.OrderStatus.PARTIAL);
        }

        // Update sell order status
        if (sellOrder.getFilledQty() >= sellOrder.getQuantity()) {
            sellOrder.setStatus(Order.OrderStatus.CLOSED);
        } else {
            sellOrder.setStatus(Order.OrderStatus.PARTIAL);
        }

        if (!plugin.getStorageManager().updateOrder(buyOrder)
                || !plugin.getStorageManager().updateOrder(sellOrder)) {
            return false;
        }

        if (!recordTrade(buyOrder.getItemId(), buyOrder.getPlayerUuid(),
                sellOrder.getPlayerUuid(), tradePrice, quantity, totalAmount,
                buyerFee, sellerFee, buyOrder.getId(), sellOrder.getId())) {
            return false;
        }

        pendingSystemFees.set(pendingSystemFees.get()
                .add(buyerFee).add(sellerFee));
        return updateItemStatusAfterTrade(buyOrder.getItemId(), tradePrice, quantity);
    }

    private boolean recordTrade(int itemId, String buyerUuid, String sellerUuid,
                                BigDecimal price, int quantity, BigDecimal totalAmount,
                                BigDecimal buyerFee, BigDecimal sellerFee,
                                int buyOrderId, int sellOrderId) {
        Trade trade = new Trade();
        trade.setItemId(itemId);
        trade.setBuyerUuid(buyerUuid);
        trade.setSellerUuid(sellerUuid);
        trade.setPrice(price);
        trade.setQuantity(quantity);
        trade.setTotalAmount(totalAmount);
        trade.setBuyerFee(buyerFee);
        trade.setSellerFee(sellerFee);
        trade.setBuyOrderId(buyOrderId);
        trade.setSellOrderId(sellOrderId);
        trade.setTradedAt(new Timestamp(System.currentTimeMillis()));
        return plugin.getStorageManager().insertTrade(trade) > 0;
    }

    static BuyOrderQuote quoteBuyOrder(BigDecimal principal, BigDecimal feeRate,
                                       BigDecimal fixedFee) {
        if (principal == null || principal.compareTo(BigDecimal.ZERO) <= 0) {
            return invalidBuyQuote("订单本金必须大于 0。");
        }
        if (feeRate == null
                || feeRate.compareTo(BigDecimal.ZERO) < 0
                || feeRate.compareTo(BigDecimal.ONE) > 0) {
            return invalidBuyQuote("买入手续费率必须在 0 到 1 之间。");
        }
        if (fixedFee == null || fixedFee.compareTo(BigDecimal.ZERO) < 0) {
            return invalidBuyQuote("买入固定手续费不能为负数。");
        }
        if (fixedFee.compareTo(principal) > 0) {
            return invalidBuyQuote("固定手续费 " + formatAmount(fixedFee)
                    + " 高于订单本金 " + formatAmount(principal)
                    + "，无法预留足额托管资金。");
        }

        BigDecimal fee = principal.multiply(feeRate).add(fixedFee);
        if (fee.compareTo(principal) > 0) {
            return invalidBuyQuote("手续费合计 " + formatAmount(fee)
                    + " 超过订单本金 " + formatAmount(principal)
                    + "，无法预留足额托管资金。");
        }
        fee = fee.setScale(2, BigDecimal.ROUND_CEILING);
        if (fee.compareTo(principal) > 0) {
            return invalidBuyQuote("手续费合计 " + formatAmount(fee)
                    + " 超过订单本金 " + formatAmount(principal)
                    + "，无法预留足额托管资金。");
        }
        return new BuyOrderQuote(fee, principal.add(fee), null);
    }

    private static BuyOrderQuote invalidBuyQuote(String error) {
        return new BuyOrderQuote(null, null, error);
    }

    private static String formatAmount(BigDecimal amount) {
        return amount.stripTrailingZeros().toPlainString();
    }

    public static BuyEscrowRequirement buyEscrowRequirement(Order order,
                                                             BigDecimal feeRate,
                                                             BigDecimal fixedFee) {
        if (order == null) {
            return new BuyEscrowRequirement(null, "买单不存在。");
        }
        if (!order.isActive()) {
            return new BuyEscrowRequirement(null, "订单 #" + order.getId() + " 不是活动订单。");
        }
        if (order.getOrderType() != Order.OrderType.BUY) {
            return new BuyEscrowRequirement(null, "订单 #" + order.getId() + " 不是买单。");
        }
        if (order.getPrice() == null || order.getPrice().compareTo(BigDecimal.ZERO) <= 0) {
            return new BuyEscrowRequirement(null, "买单 #" + order.getId() + " 价格无效。");
        }
        int remainingQuantity = order.getRemainingQty();
        if (remainingQuantity <= 0) {
            return new BuyEscrowRequirement(null, "买单 #" + order.getId() + " 剩余数量无效。");
        }

        BigDecimal fullPrincipal = order.getPrice()
                .multiply(BigDecimal.valueOf(order.getQuantity()));
        BuyOrderQuote fullQuote = quoteBuyOrder(fullPrincipal, feeRate, fixedFee);
        if (!fullQuote.isValid()) {
            return new BuyEscrowRequirement(null, "买单 #" + order.getId()
                    + " 手续费配置无效：" + fullQuote.getError());
        }

        BigDecimal remainingPrincipal = order.getPrice()
                .multiply(BigDecimal.valueOf(remainingQuantity));
        BigDecimal remainingFeeReserve = fullQuote.getFee()
                .subtract(valueOrZero(order.getFeePaid()))
                .max(BigDecimal.ZERO);
        return new BuyEscrowRequirement(
                remainingPrincipal.add(remainingFeeReserve), null);
    }

    private BigDecimal calculateBuyerFeeForFill(Order buyOrder, BigDecimal totalAmount) {
        BigDecimal previousGross = valueOrZero(buyOrder.getGrossTraded());
        BigDecimal previousFee = valueOrZero(buyOrder.getFeePaid());
        BigDecimal newGross = previousGross.add(totalAmount);
        BigDecimal cumulativeFee = FeeAllocator.cumulativeFee(
                newGross, BigDecimal.valueOf(plugin.getBuyFeePercent()),
                BigDecimal.valueOf(plugin.getBuyFeeFixed()));
        BigDecimal fee = cumulativeFee.subtract(previousFee).max(BigDecimal.ZERO);
        buyOrder.setGrossTraded(newGross);
        buyOrder.setFeePaid(cumulativeFee);
        return fee;
    }

    private BigDecimal calculateSellerFee(BigDecimal totalAmount) {
        ExchangeRules.FeeResult result = ExchangeRules.calculateSellFee(
                totalAmount,
                BigDecimal.valueOf(plugin.getSellFeePercent()),
                BigDecimal.valueOf(plugin.getSellFeeFixed()));
        return result.isValid() ? result.getFee() : BigDecimal.ZERO;
    }

    private BigDecimal calculateSellerFeeForFill(Order sellOrder, BigDecimal totalAmount) {
        BigDecimal previousGross = valueOrZero(sellOrder.getGrossTraded());
        BigDecimal previousFee = valueOrZero(sellOrder.getFeePaid());
        BigDecimal newGross = previousGross.add(totalAmount);
        BigDecimal cumulativeFee = FeeAllocator.cumulativeFee(
                newGross, BigDecimal.valueOf(plugin.getSellFeePercent()),
                BigDecimal.valueOf(plugin.getSellFeeFixed()));
        BigDecimal fee = cumulativeFee.subtract(previousFee).max(BigDecimal.ZERO);
        sellOrder.setGrossTraded(newGross);
        sellOrder.setFeePaid(cumulativeFee);
        return fee;
    }

    private static BigDecimal valueOrZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private void creditSystemFees(BigDecimal totalFee) {
        if (totalFee == null || totalFee.compareTo(BigDecimal.ZERO) <= 0) return;
        totalFee = totalFee.setScale(2, BigDecimal.ROUND_HALF_UP);
        String systemAccountStr = plugin.getSystemAccount();
        if (systemAccountStr != null && !systemAccountStr.isEmpty()) {
            try {
                UUID systemAccount = UUID.fromString(systemAccountStr);
                String operationId = plugin.getExternalOperationJournal()
                        .beginSystemFee(systemAccount, totalFee);
                if (operationId == null) {
                    plugin.getLogger().severe("Failed to persist system fee payout amount="
                            + totalFee + " account=" + systemAccount);
                    return;
                }
                if (!EconomyUtil.deposit(systemAccount, totalFee)) {
                    plugin.getLogger().severe("Failed to deposit exchange fees to "
                            + systemAccount + " amount=" + totalFee);
                    return;
                }
                plugin.getExternalOperationJournal().completeCompensated(operationId);
            } catch (IllegalArgumentException ignored) {}
        }
    }

    static void applyTradeToItemStatus(ItemStatus status, LocalDate tradingDate,
                                       BigDecimal price, int quantity) {
        if (status == null) {
            throw new IllegalArgumentException("Item status is required.");
        }
        if (tradingDate == null) {
            throw new IllegalArgumentException("Trading date is required.");
        }
        if (!tradingDate.equals(status.getTradingDate())) {
            status.setLastOpen(BigDecimal.ZERO);
            status.setHighToday(BigDecimal.ZERO);
            status.setLowToday(BigDecimal.ZERO);
            status.setVolumeToday(0);
            status.setTradingDate(tradingDate);
        }
        if (status.getLastClose() == null
                || status.getLastClose().compareTo(BigDecimal.ZERO) == 0) {
            status.setLastClose(price);
        }
        if (status.getLastOpen() == null
                || status.getLastOpen().compareTo(BigDecimal.ZERO) == 0) {
            status.setLastOpen(price);
        }
        if (status.getHighToday() == null
                || status.getHighToday().compareTo(price) < 0) {
            status.setHighToday(price);
        }
        if (status.getLowToday() == null
                || status.getLowToday().compareTo(BigDecimal.ZERO) == 0
                || status.getLowToday().compareTo(price) > 0) {
            status.setLowToday(price);
        }
        status.setVolumeToday(status.getVolumeToday() + quantity);
    }

    private boolean updateItemStatusAfterTrade(int itemId, BigDecimal price, int quantity) {
        ItemStatus status = plugin.getItemManager().getItemStatus(itemId);
        if (status == null) {
            status = new ItemStatus();
            status.setItemId(itemId);
            status.setSuspended(false);
        }
        applyTradeToItemStatus(status, LocalDate.now(), price, quantity);
        return plugin.getItemManager().updateItemStatus(status);
    }

    static EscrowReturnValidation validateEscrowForReturn(Order order, EscrowEntry escrow,
                                                           BigDecimal minimumMoneyAmount) {
        if (order == null) {
            return new EscrowReturnValidation("订单不存在。");
        }
        if (!order.isActive()) {
            return new EscrowReturnValidation("订单 #" + order.getId()
                    + " 已结束，拒绝重复退回托管资产。");
        }
        if (order.getOrderType() == null) {
            return new EscrowReturnValidation("订单 #" + order.getId() + " 类型无效。");
        }

        EscrowEntry.AssetType expectedType = order.getOrderType() == Order.OrderType.BUY
                ? EscrowEntry.AssetType.MONEY : EscrowEntry.AssetType.ITEM;
        if (escrow == null) {
            return new EscrowReturnValidation("订单 #" + order.getId()
                    + " 缺少 " + expectedType + " 托管记录。");
        }
        if (escrow.getAssetType() != expectedType) {
            return new EscrowReturnValidation("订单 #" + order.getId()
                    + " 托管类型错误，期望 " + expectedType
                    + "，实际 " + escrow.getAssetType() + "。");
        }
        if (order.getPlayerUuid() == null
                || !order.getPlayerUuid().equals(escrow.getPlayerUuid())) {
            return new EscrowReturnValidation("订单 #" + order.getId()
                    + " 托管玩家 UUID 不一致。");
        }

        if (order.getOrderType() == Order.OrderType.BUY) {
            if (minimumMoneyAmount == null) {
                return new EscrowReturnValidation("订单 #" + order.getId()
                        + " 的托管下限无法计算。");
            }
            if (escrow.getAmount() == null
                    || escrow.getAmount().compareTo(minimumMoneyAmount) < 0) {
                return new EscrowReturnValidation("订单 #" + order.getId()
                        + " 托管金额不足：至少 " + formatAmount(minimumMoneyAmount)
                        + "（含未结手续费预留），实际 "
                        + (escrow.getAmount() == null
                        ? "null" : formatAmount(escrow.getAmount())) + "。");
            }
            return new EscrowReturnValidation(null);
        }

        int requiredQuantity = order.getRemainingQty();
        if (requiredQuantity <= 0) {
            return new EscrowReturnValidation("订单 #" + order.getId() + " 剩余数量无效。");
        }
        if (escrow.getQuantity() < requiredQuantity) {
            return new EscrowReturnValidation("订单 #" + order.getId()
                    + " 托管数量不足：至少 " + requiredQuantity
                    + "，实际 " + escrow.getQuantity() + "。");
        }
        if (escrow.getItemBase64() == null || escrow.getItemBase64().isEmpty()) {
            return new EscrowReturnValidation("订单 #" + order.getId()
                    + " 托管物品快照为空。");
        }
        return new EscrowReturnValidation(null);
    }

    private EscrowReturnResult returnEscrow(Order order) {
        if (order == null || order.getOrderType() == null) {
            return new EscrowReturnResult("订单或订单类型无效。");
        }

        EscrowEntry.AssetType type = order.getOrderType() == Order.OrderType.BUY
                ? EscrowEntry.AssetType.MONEY : EscrowEntry.AssetType.ITEM;
        EscrowEntry escrow = plugin.getStorageManager().getEscrow(order.getId(), type);
        BigDecimal minimumMoneyAmount = null;
        if (order.getOrderType() == Order.OrderType.BUY) {
            // Cancellation validates the principal actually represented by
            // this order. Recomputing today's fee configuration here would
            // make an order created under older fees impossible to cancel
            // after /se reload.
            minimumMoneyAmount = order.getPrice()
                    .multiply(BigDecimal.valueOf(order.getRemainingQty()));
        }

        EscrowReturnValidation validation =
                validateEscrowForReturn(order, escrow, minimumMoneyAmount);
        if (!validation.isValid()) {
            return new EscrowReturnResult(validation.getError());
        }

        if (type == EscrowEntry.AssetType.MONEY) {
            if (!plugin.getStorageManager().addToMoneyWarehouse(
                    order.getPlayerUuid(), escrow.getAmount())) {
                return new EscrowReturnResult("订单 #" + order.getId()
                        + " 资金托管退回仓库失败。");
            }
        } else if (!plugin.getStorageManager().addToWarehouse(
                order.getPlayerUuid(), escrow.getItemBase64(), escrow.getQuantity())) {
            return new EscrowReturnResult("订单 #" + order.getId()
                    + " 物品托管退回仓库失败。");
        }

        if (!plugin.getStorageManager().deleteEscrow(order.getId(), type)) {
            return new EscrowReturnResult("订单 #" + order.getId()
                    + " 托管记录删除失败，资产退回事务未完成。");
        }
        return new EscrowReturnResult(null);
    }

    private ExchangeRules.ValidationResult validatePrice(BigDecimal price) {
        return ExchangeRules.validatePrice(
                price,
                BigDecimal.valueOf(plugin.getMinPrice()),
                BigDecimal.valueOf(plugin.getMaxPrice()),
                BigDecimal.valueOf(plugin.getPriceTick()));
    }

    private String validateOrderLimits(Player player) {
        int activeOrders = getPlayerOrders(player.getUniqueId().toString()).size();
        if (activeOrders >= plugin.getMaxActiveOrdersPerPlayer()) {
            return "§c活动订单已达上限 " + plugin.getMaxActiveOrdersPerPlayer()
                    + "，请先撤单。";
        }
        long lastOrder = lastOrderTimes.getOrDefault(player.getUniqueId(), 0L);
        long remaining = plugin.getOrderCooldownMillis()
                - (System.currentTimeMillis() - lastOrder);
        if (remaining > 0) {
            return "§c操作过快，请等待 " + remaining + " 毫秒后重试。";
        }
        return null;
    }

    private void markOrderPlaced(Player player) {
        lastOrderTimes.put(player.getUniqueId(), System.currentTimeMillis());
    }

    private boolean refundMoney(UUID playerUuid, BigDecimal amount, String reason) {
        if (!EconomyUtil.deposit(playerUuid, amount)) {
            plugin.getLogger().severe("CRITICAL: failed to refund " + amount
                    + " to " + playerUuid + " after " + reason);
            return false;
        }
        return true;
    }

    public synchronized int expireOrders() {
        int expireDays = plugin.getOrderExpireDays();
        if (expireDays <= 0) return 0;
        long cutoff = System.currentTimeMillis() - expireDays * 24L * 60L * 60L * 1000L;
        int expired = 0;
        for (Order order : plugin.getStorageManager().getAllActiveOrders()) {
            if (order.getCreatedAt() == null || order.getCreatedAt().getTime() >= cutoff) continue;
            if (!beginTransaction()) break;
            try {
                EscrowReturnResult escrowResult = returnEscrow(order);
                if (!escrowResult.isSuccess()) {
                    rollbackTransaction();
                    plugin.getLogger().severe("Expiry skipped for order "
                            + order.getId() + " (fail-closed): "
                            + escrowResult.getError());
                    continue;
                }
                order.setStatus(Order.OrderStatus.CANCELLED);
                if (!plugin.getStorageManager().updateOrder(order)) {
                    rollbackTransaction();
                    continue;
                }
                CommitOutcome outcome = commitTransaction();
                if (outcome == CommitOutcome.COMMITTED || outcome == CommitOutcome.UNCERTAIN) {
                    expired++;
                } else {
                    rollbackTransaction();
                }
            } catch (RuntimeException exception) {
                rollbackTransaction();
                plugin.getLogger().severe("Expiry rollback for order "
                        + order.getId() + ": " + exception.getMessage());
            }
        }
        if (expired > 0) {
            plugin.getLogger().info("Expired " + expired + " stale exchange order(s).");
        }
        return expired;
    }

    private boolean restoreItems(Player player, String itemBase64, int quantity) {
        if (quantity <= 0) return true;
        if (itemBase64 == null) return false;
        if (plugin.getStorageManager().addToWarehouse(
                player.getUniqueId().toString(), itemBase64, quantity)) {
            player.sendMessage("§e物品已退回交易所仓库，使用 /se withdraw 提取。");
            return true;
        }
        plugin.getLogger().severe("CRITICAL: failed to restore " + quantity
                + " escrowed item(s) to warehouse for " + player.getUniqueId());
        return false;
    }

    public List<Order> getPlayerOrders(String playerUuid) {
        List<Order> orders = plugin.getStorageManager().getOrdersByPlayer(playerUuid);
        List<Order> activeOrders = new ArrayList<>();
        for (Order order : orders) {
            if (order != null && order.isActive()) {
                activeOrders.add(order);
            }
        }
        return activeOrders;
    }

    public Order getOrder(int id) {
        return plugin.getStorageManager().getOrder(id);
    }

    public List<Order> getActiveOrders(int itemId, Order.OrderType type) {
        return plugin.getStorageManager().getActiveOrdersByItem(itemId, type);
    }

    public List<PriceLevel> getAggregatedPriceLevels(int itemId, Order.OrderType type) {
        List<Order> orders = getActiveOrders(itemId, type);
        if (orders.isEmpty()) {
            return new ArrayList<>();
        }

        List<PriceLevel> levels = new ArrayList<>();
        BigDecimal currentPrice = null;
        int sumQty = 0;

        for (Order order : orders) {
            if (currentPrice == null || order.getPrice().compareTo(currentPrice) != 0) {
                if (currentPrice != null) {
                    levels.add(new PriceLevel(currentPrice, sumQty));
                }
                currentPrice = order.getPrice();
                sumQty = order.getRemainingQty();
            } else {
                sumQty += order.getRemainingQty();
            }
        }

        if (currentPrice != null) {
            levels.add(new PriceLevel(currentPrice, sumQty));
        }
        return levels;
    }
}
