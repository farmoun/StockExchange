package com.github.exchange.manager;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.*;
import com.github.exchange.util.EconomyUtil;
import com.github.exchange.util.ItemSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class OrderManager {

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

    public OrderManager(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Place a sell order. Items are taken from player's inventory and held in escrow.
     */
    public synchronized String placeSellOrder(Player player, ExchangeItem exchangeItem, BigDecimal price, int quantity) {
        // Validate quantity
        if (quantity <= 0 || quantity > plugin.getMaxOrderQuantity()) {
            return "§c数量必须在 1 到 " + plugin.getMaxOrderQuantity() + " 之间。";
        }

        // Validate price tick
        if (!isValidPriceTick(price)) {
            return "§c价格必须是 " + plugin.getPriceTick() + " 的整数倍。";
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

        // Remove items from player inventory
        removeSimilarItems(player, itemStack, quantity);

        // Create order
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
            // Rollback: return items
            ItemStack rollback = itemStack.clone();
            rollback.setAmount(quantity);
            player.getInventory().addItem(rollback);
            return "§c创建订单失败，请重试。";
        }
        order.setId(orderId);

        // Store items in escrow
        EscrowEntry escrow = new EscrowEntry();
        escrow.setOrderId(orderId);
        escrow.setPlayerUuid(player.getUniqueId().toString());
        escrow.setAssetType(EscrowEntry.AssetType.ITEM);
        escrow.setAmount(BigDecimal.ZERO);
        escrow.setItemBase64(exchangeItem.getItemBase64());
        escrow.setQuantity(quantity);
        plugin.getStorageManager().insertEscrow(escrow);

        // Try to match immediately
        matchOrder(order);

        return "§a卖单 #" + orderId + " 已创建！单价: " + price + ", 数量: " + quantity;
    }

    /**
     * Place a buy order. Money is taken from player's account and held in escrow.
     */
    public synchronized String placeBuyOrder(Player player, ExchangeItem exchangeItem, BigDecimal price, int quantity) {
        // Validate quantity
        if (quantity <= 0 || quantity > plugin.getMaxOrderQuantity()) {
            return "§c数量必须在 1 到 " + plugin.getMaxOrderQuantity() + " 之间。";
        }

        // Validate price tick
        if (!isValidPriceTick(price)) {
            return "§c价格必须是 " + plugin.getPriceTick() + " 的整数倍。";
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

        // Calculate total cost + reserve buyer fee in escrow
        BigDecimal totalCost = price.multiply(BigDecimal.valueOf(quantity));
        BigDecimal reservedBuyerFee = calculateBuyerFee(totalCost);
        BigDecimal escrowTotal = totalCost.add(reservedBuyerFee);

        // Check if player has enough money
        UUID playerUuid = player.getUniqueId();
        if (!EconomyUtil.hasBalance(playerUuid, escrowTotal)) {
            return "§c余额不足！需要: " + escrowTotal + "(含手续费预留), 当前: " + EconomyUtil.getBalance(playerUuid);
        }

        // Withdraw money to escrow
        if (!EconomyUtil.withdraw(playerUuid, escrowTotal)) {
            return "§c扣款失败，请重试。";
        }

        // Create order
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
            // Rollback: return money
            EconomyUtil.deposit(playerUuid, escrowTotal);
            return "§c创建订单失败，请重试。";
        }
        order.setId(orderId);

        // Store money in escrow
        EscrowEntry escrow = new EscrowEntry();
        escrow.setOrderId(orderId);
        escrow.setPlayerUuid(player.getUniqueId().toString());
        escrow.setAssetType(EscrowEntry.AssetType.MONEY);
        escrow.setAmount(escrowTotal);
        escrow.setItemBase64(null);
        escrow.setQuantity(0);
        plugin.getStorageManager().insertEscrow(escrow);

        // Try to match immediately
        matchOrder(order);

        return "§a买单 #" + orderId + " 已创建！单价: " + price + ", 数量: " + quantity
                + "，已预留手续费: " + reservedBuyerFee;
    }

    /**
     * Execute a market buy order at the best available sell prices.
     */
    public synchronized String marketBuy(Player player, ExchangeItem exchangeItem, int quantity) {
        if (quantity <= 0) {
            return "§c数量必须大于0。";
        }

        ItemStatus status = plugin.getItemManager().getItemStatus(exchangeItem.getId());
        if (status != null && status.isSuspended()) {
            return "§c该品种已停牌，无法市价交易。";
        }

        BigDecimal marketPrice = status != null ? status.getLastClose() : BigDecimal.ZERO;
        if (marketPrice == null || marketPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return "§c当前无最新成交价，无法按市价下单。";
        }

        String result = placeBuyOrder(player, exchangeItem, marketPrice, quantity);
        return "§a已按市价(" + marketPrice + ")提交买单。" + result;
    }

    /**
     * Execute a market sell order at the best available buy prices.
     */
    public synchronized String marketSell(Player player, ExchangeItem exchangeItem, int quantity) {
        if (quantity <= 0) {
            return "§c数量必须大于0。";
        }

        ItemStatus status = plugin.getItemManager().getItemStatus(exchangeItem.getId());
        if (status != null && status.isSuspended()) {
            return "§c该品种已停牌，无法市价交易。";
        }

        BigDecimal marketPrice = status != null ? status.getLastClose() : BigDecimal.ZERO;
        if (marketPrice == null || marketPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return "§c当前无最新成交价，无法按市价下单。";
        }

        String result = placeSellOrder(player, exchangeItem, marketPrice, quantity);
        return "§a已按市价(" + marketPrice + ")提交卖单。" + result;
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

    private boolean isSameTradableItem(ItemStack stack, ItemStack target, String targetHash, boolean strictHash) {
        if (stack == null || target == null) return false;
        if (stack.getType() != target.getType()) return false;
        if (!strictHash) return true;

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

        // Close the order
        order.setStatus(Order.OrderStatus.CANCELLED);
        plugin.getStorageManager().updateOrder(order);

        // Return escrowed assets
        returnEscrow(order);

        return "§a订单 #" + orderId + " 已取消，资产已退回。";
    }

    /**
     * Core matching engine: match a new order against existing orders.
     * Trade price is always the passive order's price (the one already in the book).
     */
    private void matchOrder(Order newOrder) {
        if (newOrder.getOrderType() == Order.OrderType.BUY) {
            // Match buy order against sell orders (price ascending)
            // Trade price = sell order's price (passive)
            List<Order> sellOrders = plugin.getStorageManager().getActiveOrdersByItem(
                    newOrder.getItemId(), Order.OrderType.SELL);

            for (Order sellOrder : sellOrders) {
                if (!newOrder.isActive()) break;
                // Buy order can match if its price >= sell order's price
                if (sellOrder.getPrice().compareTo(newOrder.getPrice()) > 0) break;

                int matchQty = Math.min(newOrder.getRemainingQty(), sellOrder.getRemainingQty());
                if (matchQty <= 0) continue;

                // Execute trade at sell order's price (passive order's price)
                executeMatch(newOrder, sellOrder, matchQty);
            }
        } else {
            // Match sell order against buy orders (price descending)
            // Trade price = buy order's price (passive)
            List<Order> buyOrders = plugin.getStorageManager().getActiveOrdersByItem(
                    newOrder.getItemId(), Order.OrderType.BUY);

            for (Order buyOrder : buyOrders) {
                if (!newOrder.isActive()) break;
                // Sell order can match if its price <= buy order's price
                if (buyOrder.getPrice().compareTo(newOrder.getPrice()) < 0) break;

                int matchQty = Math.min(newOrder.getRemainingQty(), buyOrder.getRemainingQty());
                if (matchQty <= 0) continue;

                // Execute trade at buy order's price (passive order's price)
                executeMatch(buyOrder, newOrder, matchQty);
            }
        }
    }

    /**
     * Execute a match between two orders.
     * Trade price = passive order's price (the one already in the book).
     * Bug 8: All items and money go to warehouse first.
     * Bug 9: Buyer fee is taken from escrow, not from buyer's account separately.
     */
    private void executeMatch(Order buyOrder, Order sellOrder, int quantity) {
        // Trade price = passive order's price
        BigDecimal tradePrice;
        if (buyOrder.getCreatedAt().before(sellOrder.getCreatedAt())) {
            // Buy order is older (passive), sell order is newer (active)
            tradePrice = buyOrder.getPrice();
        } else {
            // Sell order is older (passive), buy order is newer (active)
            tradePrice = sellOrder.getPrice();
        }

        BigDecimal totalAmount = tradePrice.multiply(BigDecimal.valueOf(quantity));
        BigDecimal buyerFee = calculateBuyerFee(totalAmount);
        BigDecimal sellerFee = calculateSellerFee(totalAmount);

        UUID buyerUuid = UUID.fromString(buyOrder.getPlayerUuid());
        UUID sellerUuid = UUID.fromString(sellOrder.getPlayerUuid());

        // === Money Transfer ===
        // Determine whether this sell order is the active taker side.
        // If yes, seller fee should be charged only once when money enters warehouse,
        // and must not be additionally taken from seller's account.
        boolean activeSellOrder = sellOrder.getCreatedAt().after(buyOrder.getCreatedAt());
        // Take matched money from buyer's escrow
        EscrowEntry buyerEscrow = plugin.getStorageManager().getEscrow(
                buyOrder.getId(), EscrowEntry.AssetType.MONEY);
        if (buyerEscrow != null) {
            BigDecimal matchedMoney = tradePrice.multiply(BigDecimal.valueOf(quantity));
            buyerEscrow.setAmount(buyerEscrow.getAmount().subtract(matchedMoney));
            if (buyerEscrow.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
                plugin.getStorageManager().deleteEscrow(buyOrder.getId(), EscrowEntry.AssetType.MONEY);
            } else {
                plugin.getStorageManager().insertEscrow(buyerEscrow);
            }
        }

        // Seller proceeds into warehouse after seller fee.
        BigDecimal sellerReceives = totalAmount.subtract(sellerFee);
        plugin.getStorageManager().addToMoneyWarehouse(sellOrder.getPlayerUuid(), sellerReceives);

        // Buyer fee should be taken from escrow reserve.
        if (buyerFee.compareTo(BigDecimal.ZERO) > 0) {
            EscrowEntry feeEscrow = plugin.getStorageManager().getEscrow(
                    buyOrder.getId(), EscrowEntry.AssetType.MONEY);
            if (feeEscrow != null && feeEscrow.getAmount().compareTo(buyerFee) >= 0) {
                feeEscrow.setAmount(feeEscrow.getAmount().subtract(buyerFee));
                if (feeEscrow.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
                    plugin.getStorageManager().deleteEscrow(buyOrder.getId(), EscrowEntry.AssetType.MONEY);
                } else {
                    plugin.getStorageManager().insertEscrow(feeEscrow);
                }
            } else {
                // Safety fallback (should rarely happen if reserve is correct)
                EconomyUtil.withdraw(buyerUuid, buyerFee);
            }
        }

        // === Item Transfer ===
        // Take items from seller's escrow
        EscrowEntry sellerEscrow = plugin.getStorageManager().getEscrow(
                sellOrder.getId(), EscrowEntry.AssetType.ITEM);
        if (sellerEscrow != null) {
            sellerEscrow.setQuantity(sellerEscrow.getQuantity() - quantity);
            if (sellerEscrow.getQuantity() <= 0) {
                plugin.getStorageManager().deleteEscrow(sellOrder.getId(), EscrowEntry.AssetType.ITEM);
            } else {
                plugin.getStorageManager().insertEscrow(sellerEscrow);
            }
        }

        // Bug 8: Always store items in warehouse for buyer
        plugin.getStorageManager().addToWarehouse(
                plugin.getItemManager().getItem(buyOrder.getItemId()).getItemBase64(), quantity);

        // === Update Orders ===
        buyOrder.setFilledQty(buyOrder.getFilledQty() + quantity);
        sellOrder.setFilledQty(sellOrder.getFilledQty() + quantity);

        // Update buy order status
        if (buyOrder.getFilledQty() >= buyOrder.getQuantity()) {
            buyOrder.setStatus(Order.OrderStatus.CLOSED);
            // Bug 8: Return remaining escrow money to buyer's warehouse
            EscrowEntry remainingEscrow = plugin.getStorageManager().getEscrow(
                    buyOrder.getId(), EscrowEntry.AssetType.MONEY);
            if (remainingEscrow != null && remainingEscrow.getAmount().compareTo(BigDecimal.ZERO) > 0) {
                plugin.getStorageManager().addToMoneyWarehouse(buyOrder.getPlayerUuid(), remainingEscrow.getAmount());
                plugin.getStorageManager().deleteEscrow(buyOrder.getId(), EscrowEntry.AssetType.MONEY);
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

        plugin.getStorageManager().updateOrder(buyOrder);
        plugin.getStorageManager().updateOrder(sellOrder);

        // === Record Trade ===
        recordTrade(buyOrder.getItemId(), buyOrder.getPlayerUuid(), sellOrder.getPlayerUuid(),
                tradePrice, quantity, totalAmount, buyerFee, sellerFee,
                buyOrder.getId(), sellOrder.getId());

        // Collect fees to system account
        handleSystemFees(buyerFee, sellerFee);

        // === Update Item Status ===
        updateItemStatusAfterTrade(buyOrder.getItemId(), tradePrice, quantity);
    }

    /**
     * Give items to a player, or store in warehouse if offline.
     * Bug 8: Always store in warehouse first.
     */
    private void giveItemsToPlayer(Player player, ExchangeItem exchangeItem, int quantity) {
        if (exchangeItem == null) return;
        // Bug 8: Always store in warehouse, player must withdraw manually
        plugin.getStorageManager().addToWarehouse(exchangeItem.getItemBase64(), quantity);
        if (player != null && player.isOnline()) {
            player.sendMessage("§a你获得了 " + exchangeItem.getDisplayName() + " x" + quantity + " (已存入仓库，使用 /se withdraw 提取)");
        }
    }

    private void recordTrade(int itemId, String buyerUuid, String sellerUuid,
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
        plugin.getStorageManager().insertTrade(trade);
    }

    private BigDecimal calculateBuyerFee(BigDecimal totalAmount) {
        if (plugin.getBuyFeePercent() > 0) {
            return totalAmount.multiply(BigDecimal.valueOf(plugin.getBuyFeePercent()))
                    .setScale(2, BigDecimal.ROUND_HALF_UP);
        }
        return BigDecimal.valueOf(plugin.getBuyFeeFixed()).setScale(2, BigDecimal.ROUND_HALF_UP);
    }

    private BigDecimal calculateSellerFee(BigDecimal totalAmount) {
        if (plugin.getSellFeePercent() > 0) {
            return totalAmount.multiply(BigDecimal.valueOf(plugin.getSellFeePercent()))
                    .setScale(2, BigDecimal.ROUND_HALF_UP);
        }
        return BigDecimal.valueOf(plugin.getSellFeeFixed()).setScale(2, BigDecimal.ROUND_HALF_UP);
    }

    private void handleSystemFees(BigDecimal buyerFee, BigDecimal sellerFee) {
        String systemAccountStr = plugin.getSystemAccount();
        if (systemAccountStr != null && !systemAccountStr.isEmpty()) {
            try {
                UUID systemAccount = UUID.fromString(systemAccountStr);
                BigDecimal totalFee = buyerFee.add(sellerFee);
                if (totalFee.compareTo(BigDecimal.ZERO) > 0) {
                    EconomyUtil.deposit(systemAccount, totalFee);
                }
            } catch (IllegalArgumentException ignored) {}
        }
    }

    private void updateItemStatusAfterTrade(int itemId, BigDecimal price, int quantity) {
        ItemStatus status = plugin.getItemManager().getItemStatus(itemId);
        if (status == null) {
            status = new ItemStatus();
            status.setItemId(itemId);
            status.setSuspended(false);
            // 首笔成交即作为最新收盘价基准，供后续涨跌停校验使用
            status.setLastClose(price);
            status.setLastOpen(price);
            status.setHighToday(price);
            status.setLowToday(price);
            status.setVolumeToday(quantity);
        } else {
            if (status.getLastOpen().compareTo(BigDecimal.ZERO) == 0) {
                status.setLastOpen(price);
            }
            if (status.getHighToday().compareTo(price) < 0) {
                status.setHighToday(price);
            }
            if (status.getLowToday().compareTo(BigDecimal.ZERO) == 0 || status.getLowToday().compareTo(price) > 0) {
                status.setLowToday(price);
            }
            status.setVolumeToday(status.getVolumeToday() + quantity);
            // 每次成交后更新最新收盘价，确保涨跌停机制持续生效
            status.setLastClose(price);
        }
        plugin.getItemManager().updateItemStatus(status);
    }

    private void returnEscrow(Order order) {
        if (order.getOrderType() == Order.OrderType.BUY) {
            EscrowEntry escrow = plugin.getStorageManager().getEscrow(order.getId(), EscrowEntry.AssetType.MONEY);
            if (escrow != null && escrow.getAmount().compareTo(BigDecimal.ZERO) > 0) {
                // Bug 8: Return to warehouse
                plugin.getStorageManager().addToMoneyWarehouse(order.getPlayerUuid(), escrow.getAmount());
                plugin.getStorageManager().deleteEscrow(order.getId(), EscrowEntry.AssetType.MONEY);
            }
        } else {
            EscrowEntry escrow = plugin.getStorageManager().getEscrow(order.getId(), EscrowEntry.AssetType.ITEM);
            if (escrow != null && escrow.getQuantity() > 0) {
                // Bug 8: Return to warehouse
                plugin.getStorageManager().addToWarehouse(escrow.getItemBase64(), escrow.getQuantity());
                plugin.getStorageManager().deleteEscrow(order.getId(), EscrowEntry.AssetType.ITEM);
            }
        }
    }

    private boolean isValidPriceTick(BigDecimal price) {
        double tick = plugin.getPriceTick();
        if (tick <= 0) return true;
        BigDecimal remainder = price.remainder(BigDecimal.valueOf(tick));
        return remainder.compareTo(BigDecimal.ZERO) == 0;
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