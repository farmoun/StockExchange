package com.github.exchange.gui;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.ExchangeItem;
import com.github.exchange.model.ItemStatus;
import com.github.exchange.model.Order;
import com.github.exchange.model.Trade;
import com.github.exchange.util.ItemSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

public class ExchangeGUI implements Listener {

    private static String formatPrice(BigDecimal price) {
        return String.format("%.2f", price);
    }

    private static String formatSigned(BigDecimal value) {
        if (value == null) return "0.00";
        BigDecimal v = value.setScale(2, RoundingMode.HALF_UP);
        int cmp = v.compareTo(BigDecimal.ZERO);
        if (cmp > 0) return "+" + formatPrice(v);
        return formatPrice(v);
    }

    private static class MarketSnapshot {
        BigDecimal yesterdayClose = BigDecimal.ZERO;
        BigDecimal todayOpen = BigDecimal.ZERO;
        BigDecimal currentPrice = BigDecimal.ZERO;
        BigDecimal high = BigDecimal.ZERO;
        BigDecimal low = BigDecimal.ZERO;
        BigDecimal changePercent = BigDecimal.ZERO;
    }

    private static MarketSnapshot buildSnapshot(StockExchangePlugin plugin, int itemId) {
        MarketSnapshot s = new MarketSnapshot();
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);

        Trade yLast = plugin.getStorageManager().getLastTradeOfDate(itemId, yesterday);
        Trade tFirst = plugin.getStorageManager().getFirstTradeOfDate(itemId, today);
        Trade last = plugin.getTradeManager().getLastTrade(itemId);
        ItemStatus status = plugin.getItemManager().getItemStatus(itemId);

        if (yLast != null && yLast.getPrice() != null) s.yesterdayClose = yLast.getPrice();
        if (tFirst != null && tFirst.getPrice() != null) s.todayOpen = tFirst.getPrice();
        if (last != null && last.getPrice() != null) s.currentPrice = last.getPrice();
        else if (s.todayOpen.compareTo(BigDecimal.ZERO) > 0) s.currentPrice = s.todayOpen;
        else s.currentPrice = s.yesterdayClose;

        if (status != null) {
            s.high = status.getHighToday() != null ? status.getHighToday() : BigDecimal.ZERO;
            s.low = status.getLowToday() != null ? status.getLowToday() : BigDecimal.ZERO;
        }

        if (s.yesterdayClose.compareTo(BigDecimal.ZERO) > 0) {
            s.changePercent = s.currentPrice
                    .divide(s.yesterdayClose, 6, RoundingMode.HALF_UP)
                    .subtract(BigDecimal.ONE)
                    .multiply(BigDecimal.valueOf(100))
                    .setScale(2, RoundingMode.HALF_UP);
        }
        return s;
    }

    private static String colorByCompare(BigDecimal value, BigDecimal base) {
        if (value == null || base == null) return "§f";
        int cmp = value.compareTo(base);
        if (cmp > 0) return "§c";
        if (cmp < 0) return "§a";
        return "§f";
    }

    private static String findWarehouseBase64ByItem(StockExchangePlugin plugin, ItemStack clickedItem) {
        if (clickedItem == null) return null;
        String clickedHash = ItemSerializer.calculateNbtHash(clickedItem);
        Material clickedType = clickedItem.getType();

        for (Map.Entry<String, Integer> entry : plugin.getStorageManager().getWarehouseSnapshot().entrySet()) {
            if (entry.getValue() == null || entry.getValue() <= 0) continue;
            ItemStack base = ItemSerializer.itemFromBase64(entry.getKey());
            if (base == null) continue;
            if (base.getType() != clickedType) continue;
            String baseHash = ItemSerializer.calculateNbtHash(base);
            if (clickedHash.equals(baseHash)) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static final Map<UUID, String> guiState = new HashMap<>();
    private static final Map<UUID, Integer> guiItemId = new HashMap<>();
    private static final Map<UUID, Integer> guiPage = new HashMap<>();
    private static final Map<UUID, Boolean> guiNavigating = new HashMap<>();

    private static final String MAIN_MENU = "main";
    private static final String ITEM_LIST = "item_list";
    private static final String ITEM_DETAIL = "item_detail";
    private static final String ORDER_BOOK = "order_book";
    private static final String MY_ORDERS = "my_orders";
    private static final String MY_TRADES = "my_trades";
    private static final String WAREHOUSE = "warehouse";
    private static final String ANNOUNCEMENTS = "announcements";

    private static final String PAGE_PREV = "§e上一页";
    private static final String PAGE_NEXT = "§e下一页";

    public static void openMainMenu(StockExchangePlugin plugin, Player player) {
        Inventory inv = Bukkit.createInventory(null, 27, "§6StockExchange 主菜单");

        // Bug 2: buy=red(§c), sell=green(§a)
        ItemStack listItem = createItem(Material.BOOKSHELF, "§c上市品种列表", "§7查看所有可交易的品种");
        inv.setItem(11, listItem);

        ItemStack ordersItem = createItem(Material.BOOK, "§e我的订单", "§7查看和管理你的订单");
        inv.setItem(13, ordersItem);

        ItemStack tradesItem = createItem(Material.PAPER, "§a我的成交记录", "§7查看你的历史成交");
        inv.setItem(15, tradesItem);

        ItemStack warehouseItem = createItem(Material.CHEST, "§b仓库", "§7提取仓库中的物品和金币");
        inv.setItem(16, warehouseItem);

        ItemStack announceItem = createItem(Material.SIGN, "§6公告栏", "§7查看全部交易所公告");
        inv.setItem(10, announceItem);

        ItemStack infoItem = createItem(Material.COMPASS, "§d提示", "§7点击品种查看详情", "§7点击订单可取消");
        inv.setItem(22, infoItem);

        guiState.put(player.getUniqueId(), MAIN_MENU);
        guiItemId.remove(player.getUniqueId());
        guiPage.remove(player.getUniqueId());
        player.openInventory(inv);
    }

    public static void openItemList(StockExchangePlugin plugin, Player player) {
        openItemList(plugin, player, 1);
    }

    private static void openItemList(StockExchangePlugin plugin, Player player, int page) {
        List<ExchangeItem> items = plugin.getItemManager().getAllItems();
        int size = 54;
        Inventory inv = Bukkit.createInventory(null, size, "§6上市品种列表");

        int pageSize = size - 9;
        int totalPages = Math.max(1, (items.size() + pageSize - 1) / pageSize);
        int currentPage = Math.max(1, Math.min(page, totalPages));
        int start = (currentPage - 1) * pageSize;
        int end = Math.min(start + pageSize, items.size());

        int slot = 0;
        for (int idx = start; idx < end; idx++) {
            ExchangeItem item = items.get(idx);

            ItemStatus status = plugin.getItemManager().getItemStatus(item.getId());
            Trade lastTrade = plugin.getTradeManager().getLastTrade(item.getId());

            ItemStack displayItem = ItemSerializer.itemFromBase64(item.getItemBase64());
            if (displayItem == null) continue;

            // Bug 11: Show only 1 item in GUI regardless of actual stack size
            displayItem.setAmount(1);

            ItemMeta meta = displayItem.getItemMeta();

            // Bug 6: Display format matching reference
            // Display name: item name + current price + change%
            MarketSnapshot snap = buildSnapshot(plugin, item.getId());
            BigDecimal currentPrice = snap.currentPrice;
            String priceColor = colorByCompare(currentPrice, snap.yesterdayClose);
            String changeAmountStr = "";
            String changePercentStr = "0.00%";
            if (snap.yesterdayClose.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal change = currentPrice.subtract(snap.yesterdayClose);
                changeAmountStr = "(" + formatSigned(change) + ")";
                BigDecimal percent = currentPrice
                        .divide(snap.yesterdayClose, 6, RoundingMode.HALF_UP)
                        .subtract(BigDecimal.ONE)
                        .multiply(BigDecimal.valueOf(100))
                        .setScale(2, RoundingMode.HALF_UP);
                changePercentStr = formatSigned(percent) + "%";
            }
            meta.setDisplayName("§f" + item.getDisplayName() + " " + priceColor + formatPrice(currentPrice) + "§f" + changeAmountStr);

            List<String> lore = new ArrayList<>();
            lore.add("§7ID: §f" + item.getId() + "    §7名称: §f" + item.getDisplayName() + "    §7状态: " + (status != null && status.isSuspended() ? "§c停牌" : "§a正常"));

            if (status != null) {
                lore.add("§7昨收: §f" + formatPrice(snap.yesterdayClose) + "  §7今开: " + colorByCompare(snap.todayOpen, snap.yesterdayClose) + formatPrice(snap.todayOpen) + "  §7成交量: §f" + status.getVolumeToday());
                lore.add("§7当前价: " + priceColor + formatPrice(currentPrice) + "§7" + (changeAmountStr.isEmpty() ? "" : changeAmountStr));
                lore.add("§7涨跌幅: " + priceColor + changePercentStr);
                lore.add("§7最高: " + colorByCompare(snap.high, snap.yesterdayClose) + formatPrice(snap.high) + "  §7最低: " + colorByCompare(snap.low, snap.yesterdayClose) + formatPrice(snap.low));
            } else {
                lore.add("§7当前价: " + priceColor + formatPrice(currentPrice) + "§7" + (changeAmountStr.isEmpty() ? "" : changeAmountStr));
                lore.add("§7涨跌幅: " + priceColor + changePercentStr);
            }

            // Bug 5: Buy5/sell5 formatted display with separator
            List<Order> buyOrders = plugin.getOrderManager().getActiveOrders(item.getId(), Order.OrderType.BUY);
            List<Order> sellOrders = plugin.getOrderManager().getActiveOrders(item.getId(), Order.OrderType.SELL);

            lore.add("§7买卖五档：");
            // Sell orders: sell5 (highest price) to sell1 (lowest price)
            if (!sellOrders.isEmpty()) {
                int sellCount = Math.min(sellOrders.size(), 5);
                // sellOrders are sorted ascending by price, so sell1 is at index 0
                // We need sell5 (highest) first, so iterate from the end
                for (int i = sellCount - 1; i >= 0; i--) {
                    Order o = sellOrders.get(i);
                    int level = i + 1; // 5, 4, 3, 2, 1
                    lore.add("§c卖" + level + " " + formatPrice(o.getPrice()) + "元 " + o.getRemainingQty() + "个");
                }
            }
            lore.add("§7------------------");
            // Buy orders: buy1 (highest price) to buy5 (lowest price)
            if (!buyOrders.isEmpty()) {
                int buyCount = Math.min(buyOrders.size(), 5);
                // buyOrders are sorted descending by price, so buy1 is at index 0
                for (int i = 0; i < buyCount; i++) {
                    Order o = buyOrders.get(i);
                    int level = i + 1; // 1, 2, 3, 4, 5
                    lore.add("§a买" + level + " " + formatPrice(o.getPrice()) + "元 " + o.getRemainingQty() + "个");
                }
            }

            lore.add("");
            lore.add("§e左键: 查看物品名称与全部Lore");
            lore.add("§e右键: 查看最近20条买卖记录");
            meta.setLore(lore);
            displayItem.setItemMeta(meta);

            inv.setItem(slot++, displayItem);
        }

        int navBase = size - 9;
        if (currentPage > 1) {
            inv.setItem(navBase, createItem(Material.ARROW, PAGE_PREV, "§7第 " + currentPage + "/" + totalPages + " 页"));
        }
        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回主菜单");
        inv.setItem(navBase + 4, backItem);
        if (currentPage < totalPages) {
            inv.setItem(navBase + 8, createItem(Material.ARROW, PAGE_NEXT, "§7第 " + currentPage + "/" + totalPages + " 页"));
        }

        guiState.put(player.getUniqueId(), ITEM_LIST);
        guiItemId.remove(player.getUniqueId());
        guiPage.put(player.getUniqueId(), currentPage);
        player.openInventory(inv);
    }

    public static void openItemDetail(StockExchangePlugin plugin, Player player, ExchangeItem item) {
        Inventory inv = Bukkit.createInventory(null, 36, "§6品种详情: " + item.getDisplayName());

        ItemStack displayItem = ItemSerializer.itemFromBase64(item.getItemBase64());
        if (displayItem != null) {
            displayItem.setAmount(1); // Bug 11
            ItemMeta meta = displayItem.getItemMeta();
            List<String> lore = new ArrayList<>();
            ItemStatus status = plugin.getItemManager().getItemStatus(item.getId());
            Trade lastTrade = plugin.getTradeManager().getLastTrade(item.getId());

            MarketSnapshot snap = buildSnapshot(plugin, item.getId());
            if (status != null) {
                lore.add("§7状态: " + (status.isSuspended() ? "§c停牌" : "§a正常"));
                lore.add("§7昨收: §f" + formatPrice(snap.yesterdayClose));
                lore.add("§7今开: " + colorByCompare(snap.todayOpen, snap.yesterdayClose) + formatPrice(snap.todayOpen));
                lore.add("§7最高: " + colorByCompare(snap.high, snap.yesterdayClose) + formatPrice(snap.high));
                lore.add("§7最低: " + colorByCompare(snap.low, snap.yesterdayClose) + formatPrice(snap.low));
                lore.add("§7成交量: §f" + status.getVolumeToday());

                if (snap.yesterdayClose.compareTo(BigDecimal.ZERO) > 0) {
                    BigDecimal change = snap.currentPrice.subtract(snap.yesterdayClose);
                    String color = colorByCompare(snap.currentPrice, snap.yesterdayClose);
                    lore.add("§7涨跌额: " + color + formatSigned(change));
                    lore.add("§7涨跌幅: " + color + formatSigned(snap.changePercent) + "%");
                }
            }
            if (lastTrade != null) {
                String priceColor = colorByCompare(lastTrade.getPrice(), snap.yesterdayClose);
                lore.add("§7最新成交: " + priceColor + formatPrice(lastTrade.getPrice()) + " §7x §f" + lastTrade.getQuantity());
            }

            // Bug 5: Buy5/sell5 formatted display with separator
            List<Order> buyOrders = plugin.getOrderManager().getActiveOrders(item.getId(), Order.OrderType.BUY);
            List<Order> sellOrders = plugin.getOrderManager().getActiveOrders(item.getId(), Order.OrderType.SELL);

            lore.add("§7买卖五档：");
            if (!sellOrders.isEmpty()) {
                int sellCount = Math.min(sellOrders.size(), 5);
                for (int i = sellCount - 1; i >= 0; i--) {
                    Order o = sellOrders.get(i);
                    int level = i + 1;
                    lore.add("§c卖" + level + " " + formatPrice(o.getPrice()) + "元 " + o.getRemainingQty() + "个");
                }
            }
            lore.add("§7------------------");
            if (!buyOrders.isEmpty()) {
                int buyCount = Math.min(buyOrders.size(), 5);
                for (int i = 0; i < buyCount; i++) {
                    Order o = buyOrders.get(i);
                    int level = i + 1;
                    lore.add("§a买" + level + " " + formatPrice(o.getPrice()) + "元 " + o.getRemainingQty() + "个");
                }
            }

            meta.setLore(lore);
            displayItem.setItemMeta(meta);
            inv.setItem(4, displayItem);
        }

        // Bug 2: buy=red, sell=green
        ItemStack buyItem = createItem(Material.REDSTONE_BLOCK, "§c买入", "§7点击开始买入操作");
        inv.setItem(20, buyItem);

        ItemStack sellItem = createItem(Material.EMERALD_BLOCK, "§a卖出", "§7点击开始卖出操作");
        inv.setItem(24, sellItem);

        ItemStack orderBookItem = createItem(Material.BOOK, "§e查看盘口", "§7查看当前买卖挂单");
        inv.setItem(22, orderBookItem);

        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回品种列表");
        inv.setItem(31, backItem);

        guiState.put(player.getUniqueId(), ITEM_DETAIL);
        guiItemId.put(player.getUniqueId(), item.getId());
        player.openInventory(inv);
    }

    public static void openOrderBook(StockExchangePlugin plugin, Player player, ExchangeItem item) {
        Inventory inv = Bukkit.createInventory(null, 54, "§6盘口: " + item.getDisplayName());

        List<Order> buyOrders = plugin.getOrderManager().getActiveOrders(item.getId(), Order.OrderType.BUY);
        List<Order> sellOrders = plugin.getOrderManager().getActiveOrders(item.getId(), Order.OrderType.SELL);

        // Bug 2: buy=red, sell=green
        ItemStack buyTitle = createItem(new ItemStack(Material.STAINED_GLASS_PANE, 1, (short) 14), "§c=== 买单 ===", (String) null);
        inv.setItem(0, buyTitle);

        int slot = 1;
        for (int i = 0; i < Math.min(buyOrders.size(), 21); i++) {
            Order order = buyOrders.get(i);
            ItemStack orderItem = createItem(Material.INK_SACK,
                "§c买单 #" + order.getId(),
                "§7玩家: " + order.getPlayerName() + " (" + order.getPlayerUuid().substring(0, 8) + "...)",
                "§7价格: §f" + formatPrice(order.getPrice()),
                "§7数量: §f" + order.getRemainingQty() + "/" + order.getQuantity(),
                "§7已成交: §f" + order.getFilledQty(),
                "§7状态: " + getStatusString(order.getStatus()));
            inv.setItem(slot++, orderItem);
        }

        ItemStack separator = createItem(new ItemStack(Material.STAINED_GLASS_PANE, 1, (short) 7), "§7--- 盘口 ---", (String) null);
        inv.setItem(22, separator);

        ItemStack sellTitle = createItem(new ItemStack(Material.STAINED_GLASS_PANE, 1, (short) 13), "§a=== 卖单 ===", (String) null);
        inv.setItem(23, sellTitle);

        slot = 24;
        for (int i = 0; i < Math.min(sellOrders.size(), 21); i++) {
            Order order = sellOrders.get(i);
            ItemStack orderItem = createItem(Material.INK_SACK,
                "§a卖单 #" + order.getId(),
                "§7玩家: " + order.getPlayerName() + " (" + order.getPlayerUuid().substring(0, 8) + "...)",
                "§7价格: §f" + formatPrice(order.getPrice()),
                "§7数量: §f" + order.getRemainingQty() + "/" + order.getQuantity(),
                "§7已成交: §f" + order.getFilledQty(),
                "§7状态: " + getStatusString(order.getStatus()));
            inv.setItem(slot++, orderItem);
        }

        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回品种详情");
        inv.setItem(49, backItem);

        guiState.put(player.getUniqueId(), ORDER_BOOK);
        guiItemId.put(player.getUniqueId(), item.getId());
        player.openInventory(inv);
    }

    public static void openMyOrders(StockExchangePlugin plugin, Player player) {
        openMyOrders(plugin, player, 1);
    }

    private static void openMyOrders(StockExchangePlugin plugin, Player player, int page) {
        List<Order> orders = plugin.getOrderManager().getPlayerOrders(player.getUniqueId().toString());
        int size = 54;
        Inventory inv = Bukkit.createInventory(null, size, "§6我的订单");

        int pageSize = size - 9;
        int totalPages = Math.max(1, (orders.size() + pageSize - 1) / pageSize);
        int currentPage = Math.max(1, Math.min(page, totalPages));
        int start = (currentPage - 1) * pageSize;
        int end = Math.min(start + pageSize, orders.size());

        int slot = 0;
        for (int idx = start; idx < end; idx++) {
            Order order = orders.get(idx);

            ExchangeItem item = plugin.getItemManager().getItem(order.getItemId());
            String itemName = item != null ? item.getDisplayName() : "ID:" + order.getItemId();

            // Bug 2: buy=red, sell=green
            Material mat = order.getOrderType() == Order.OrderType.BUY ? Material.REDSTONE : Material.EMERALD;
            String typeStr = order.getOrderType() == Order.OrderType.BUY ? "§c买入" : "§a卖出";
            String statusStr = getStatusString(order.getStatus());

            ItemStack orderItem = createItem(mat,
                typeStr + " #" + order.getId() + " " + itemName,
                "§7价格: §f" + formatPrice(order.getPrice()),
                "§7数量: §f" + order.getFilledQty() + "/" + order.getQuantity(),
                "§7剩余: §f" + order.getRemainingQty(),
                "§7状态: " + statusStr,
                "§7创建时间: " + order.getCreatedAt().toString(),
                "",
                order.isActive() ? "§e点击取消订单" : "§7该订单已结束，无法取消");

            inv.setItem(slot++, orderItem);
        }

        int navBase = size - 9;
        if (currentPage > 1) {
            inv.setItem(navBase, createItem(Material.ARROW, PAGE_PREV, "§7第 " + currentPage + "/" + totalPages + " 页"));
        }
        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回主菜单");
        inv.setItem(navBase + 4, backItem);
        if (currentPage < totalPages) {
            inv.setItem(navBase + 8, createItem(Material.ARROW, PAGE_NEXT, "§7第 " + currentPage + "/" + totalPages + " 页"));
        }

        guiState.put(player.getUniqueId(), MY_ORDERS);
        guiItemId.remove(player.getUniqueId());
        guiPage.put(player.getUniqueId(), currentPage);
        player.openInventory(inv);
    }

    public static void openMyTrades(StockExchangePlugin plugin, Player player) {
        openMyTrades(plugin, player, 1);
    }

    private static void openMyTrades(StockExchangePlugin plugin, Player player, int page) {
        List<Trade> trades = plugin.getTradeManager().getPlayerTrades(player.getUniqueId().toString(), 1);
        int size = 54;
        Inventory inv = Bukkit.createInventory(null, size, "§6我的成交记录");

        int pageSize = size - 9;
        int totalPages = Math.max(1, (trades.size() + pageSize - 1) / pageSize);
        int currentPage = Math.max(1, Math.min(page, totalPages));
        int start = (currentPage - 1) * pageSize;
        int end = Math.min(start + pageSize, trades.size());

        int slot = 0;
        for (int idx = start; idx < end; idx++) {
            Trade trade = trades.get(idx);

            ExchangeItem item = plugin.getItemManager().getItem(trade.getItemId());
            String itemName = item != null ? item.getDisplayName() : "ID:" + trade.getItemId();
            // Bug 2: buy=red, sell=green
            String role = trade.getBuyerUuid().equals(player.getUniqueId().toString()) ? "§c买入" : "§a卖出";

            ItemStack tradeItem = createItem(Material.PAPER,
                role + " #" + trade.getId(),
                "§7品种: §f" + itemName,
                "§7单价: §f" + formatPrice(trade.getPrice()),
                "§7数量: §f" + trade.getQuantity(),
                "§7总额: §f" + formatPrice(trade.getTotalAmount()),
                "§7买方手续费: §f" + formatPrice(trade.getBuyerFee()),
                "§7卖方手续费: §f" + formatPrice(trade.getSellerFee()),
                "§7成交时间: " + trade.getTradedAt().toString());

            inv.setItem(slot++, tradeItem);
        }

        int navBase = size - 9;
        if (currentPage > 1) {
            inv.setItem(navBase, createItem(Material.ARROW, PAGE_PREV, "§7第 " + currentPage + "/" + totalPages + " 页"));
        }
        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回主菜单");
        inv.setItem(navBase + 4, backItem);
        if (currentPage < totalPages) {
            inv.setItem(navBase + 8, createItem(Material.ARROW, PAGE_NEXT, "§7第 " + currentPage + "/" + totalPages + " 页"));
        }

        guiState.put(player.getUniqueId(), MY_TRADES);
        guiItemId.remove(player.getUniqueId());
        guiPage.put(player.getUniqueId(), currentPage);
        player.openInventory(inv);
    }

    public static void openWarehouse(StockExchangePlugin plugin, Player player) {
        openWarehouse(plugin, player, 1);
    }

    public static void openAnnouncements(StockExchangePlugin plugin, Player player) {
        openAnnouncements(plugin, player, 1);
    }

    private static void openAnnouncements(StockExchangePlugin plugin, Player player, int page) {
        Inventory inv = Bukkit.createInventory(null, 54, "§6交易所公告栏");
        List<String> announcements = plugin.getAnnouncements();

        int pageSize = 45;
        int totalPages = Math.max(1, (announcements.size() + pageSize - 1) / pageSize);
        int currentPage = Math.max(1, Math.min(page, totalPages));
        int start = (currentPage - 1) * pageSize;
        int end = Math.min(start + pageSize, announcements.size());

        int slot = 0;
        for (int i = start; i < end; i++) {
            String content = announcements.get(i);
            List<String> signLore = new ArrayList<>();
            for (String line : content.split("\\n")) {
                signLore.add("§f" + line);
            }
            signLore.add("§7------------------");
            signLore.add("§7由管理员创建/编辑");
            ItemStack sign = createItem(Material.SIGN,
                    "§e公告 #" + (i + 1),
                    signLore.toArray(new String[0]));
            inv.setItem(slot++, sign);
        }

        if (announcements.isEmpty()) {
            inv.setItem(22, createItem(Material.PAPER, "§7暂无公告", "§7管理员可使用 /se announce add 新增"));
        }

        if (currentPage > 1) {
            inv.setItem(45, createItem(Material.ARROW, PAGE_PREV, "§7第 " + currentPage + "/" + totalPages + " 页"));
        }
        inv.setItem(49, createItem(Material.BARRIER, "§c返回", "§7返回主菜单"));
        if (currentPage < totalPages) {
            inv.setItem(53, createItem(Material.ARROW, PAGE_NEXT, "§7第 " + currentPage + "/" + totalPages + " 页"));
        }

        guiState.put(player.getUniqueId(), ANNOUNCEMENTS);
        guiItemId.remove(player.getUniqueId());
        guiPage.put(player.getUniqueId(), currentPage);
        player.openInventory(inv);
    }

    private static void openWarehouse(StockExchangePlugin plugin, Player player, int page) {
        Inventory inv = Bukkit.createInventory(null, 54, "§6仓库");

        BigDecimal money = plugin.getStorageManager().getMoneyWarehouseBalance(player.getUniqueId().toString());
        ItemStack moneyItem = createItem(Material.GOLD_INGOT,
                "§e仓库金币",
                "§7当前可提取: §f" + String.format("%.2f", money));
        inv.setItem(4, moneyItem);

        Map<String, Integer> snapshot = plugin.getStorageManager().getWarehouseSnapshot();
        List<Map.Entry<String, Integer>> entries = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : snapshot.entrySet()) {
            if (entry.getValue() <= 0) continue;
            entries.add(entry);
        }

        int pageSize = 36;
        int totalPages = Math.max(1, (entries.size() + pageSize - 1) / pageSize);
        int currentPage = Math.max(1, Math.min(page, totalPages));
        int start = (currentPage - 1) * pageSize;
        int end = Math.min(start + pageSize, entries.size());

        int slot = 9;
        for (int idx = start; idx < end; idx++) {
            Map.Entry<String, Integer> entry = entries.get(idx);

            ItemStack item = ItemSerializer.itemFromBase64(entry.getKey());
            if (item == null) continue;
            item.setAmount(Math.max(1, Math.min(64, entry.getValue())));
            ItemMeta meta = item.getItemMeta();
            if (meta != null) {
                List<String> lore = meta.hasLore() && meta.getLore() != null
                        ? new ArrayList<>(meta.getLore())
                        : new ArrayList<String>();
                lore.add("§7仓库数量: §f" + entry.getValue());
                meta.setLore(lore);
                item.setItemMeta(meta);
            }
            inv.setItem(slot++, item);
        }

        if (currentPage > 1) {
            inv.setItem(45, createItem(Material.ARROW, PAGE_PREV, "§7第 " + currentPage + "/" + totalPages + " 页"));
        }

        ItemStack withdrawItem = createItem(Material.CHEST, "§a一键提取", "§7提取仓库中的物品和金币");
        inv.setItem(49, withdrawItem);

        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回主菜单");
        inv.setItem(50, backItem);

        if (currentPage < totalPages) {
            inv.setItem(53, createItem(Material.ARROW, PAGE_NEXT, "§7第 " + currentPage + "/" + totalPages + " 页"));
        }

        guiState.put(player.getUniqueId(), WAREHOUSE);
        guiItemId.remove(player.getUniqueId());
        guiPage.put(player.getUniqueId(), currentPage);
        player.openInventory(inv);
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player)) return;
        Player clicker = (Player) event.getWhoClicked();
        UUID uuid = clicker.getUniqueId();

        String state = guiState.get(uuid);
        if (state == null) return;

        // Bug 3: Cancel all clicks in our GUI to prevent item taking
        event.setCancelled(true);

        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || !clicked.hasItemMeta()) return;

        ItemMeta meta = clicked.getItemMeta();
        if (meta == null) return; // Bug 1: Fix NPE

        String displayName = meta.getDisplayName();
        if (displayName == null) return; // Bug 1: Fix NPE

        StockExchangePlugin plugin = StockExchangePlugin.getInstance();

        switch (state) {
            case MAIN_MENU:
                if (displayName.contains("上市品种列表")) {
                    guiNavigating.put(uuid, true);
                    openItemList(plugin, clicker);
                } else if (displayName.contains("我的订单")) {
                    guiNavigating.put(uuid, true);
                    openMyOrders(plugin, clicker);
                } else if (displayName.contains("我的成交记录")) {
                    guiNavigating.put(uuid, true);
                    openMyTrades(plugin, clicker);
                } else if (displayName.contains("仓库")) {
                    guiNavigating.put(uuid, true);
                    openWarehouse(plugin, clicker);
                } else if (displayName.contains("公告栏")) {
                    guiNavigating.put(uuid, true);
                    openAnnouncements(plugin, clicker);
                } else if (displayName.contains("提示")) {
                    clicker.sendMessage("§e提示：在品种列表中左键查看物品信息，右键查看最近20条买卖记录；在我的订单中点击订单可取消。");
                }
                break;

            case ITEM_LIST:
                if (displayName.contains(PAGE_PREV)) {
                    guiNavigating.put(uuid, true);
                    openItemList(plugin, clicker, guiPage.getOrDefault(uuid, 1) - 1);
                } else if (displayName.contains(PAGE_NEXT)) {
                    guiNavigating.put(uuid, true);
                    openItemList(plugin, clicker, guiPage.getOrDefault(uuid, 1) + 1);
                } else if (displayName.contains("返回")) {
                    guiNavigating.put(uuid, true);
                    openMainMenu(plugin, clicker);
                } else {
                    if (meta != null && meta.getLore() != null) {
                        for (String line : meta.getLore()) {
                            if (line.startsWith("§7ID: §f")) {
                                String idStr = line.replaceFirst("^.*?§f(\\d+).*$", "$1");
                                try {
                                    int itemId = Integer.parseInt(idStr);
                                    ExchangeItem item = plugin.getItemManager().getItem(itemId);
                                    if (item != null) {
                                        if (event.isLeftClick()) {
                                            clicker.sendMessage("§6===== 物品信息 =====");
                                            ItemStack base = ItemSerializer.itemFromBase64(item.getItemBase64());
                                            if (base != null && base.hasItemMeta()) {
                                                ItemMeta baseMeta = base.getItemMeta();
                                                if (baseMeta != null) {
                                                    String rawName = baseMeta.hasDisplayName() ? baseMeta.getDisplayName() : base.getType().name();
                                                    clicker.sendMessage("§7名称: §f" + rawName);
                                                    clicker.sendMessage("§7Lore:");
                                                    if (baseMeta.hasLore() && baseMeta.getLore() != null && !baseMeta.getLore().isEmpty()) {
                                                        for (String loreLine : baseMeta.getLore()) {
                                                            clicker.sendMessage("§f- " + loreLine);
                                                        }
                                                    } else {
                                                        clicker.sendMessage("§7(无)");
                                                    }
                                                }
                                            } else {
                                                clicker.sendMessage("§7名称: §f" + item.getDisplayName());
                                                clicker.sendMessage("§7Lore: §7(无)");
                                            }
                                        } else if (event.isRightClick()) {
                                            List<Trade> trades = plugin.getTradeManager().getItemTrades(item.getId(), 20);
                                            clicker.sendMessage("§6===== 最近20条买卖记录（该品种）=====");
                                            int shown = 0;
                                            for (Trade trade : trades) {
                                                if (shown >= 20) break;
                                                clicker.sendMessage("§7#" + trade.getId() + " §f单价 " + trade.getPrice() + " §7数量 " + trade.getQuantity() + " §7总额 " + trade.getTotalAmount());
                                                shown++;
                                            }
                                            if (shown == 0) {
                                                clicker.sendMessage("§7暂无记录。");
                                            }
                                        }
                                    }
                                } catch (NumberFormatException ignored) {}
                                break;
                            }
                        }
                    }
                }
                break;

            case ITEM_DETAIL:
                if (displayName.contains("返回")) {
                    guiNavigating.put(uuid, true);
                    openItemList(plugin, clicker);
                } else if (displayName.contains("买入")) {
                    Integer id = guiItemId.get(uuid);
                    if (id != null) {
                        ExchangeItem item = plugin.getItemManager().getItem(id);
                        if (item != null) plugin.getChatInputHandler().startInput(clicker, item, "buy");
                    }
                } else if (displayName.contains("卖出")) {
                    Integer id = guiItemId.get(uuid);
                    if (id != null) {
                        ExchangeItem item = plugin.getItemManager().getItem(id);
                        if (item != null) plugin.getChatInputHandler().startInput(clicker, item, "sell");
                    }
                } else if (displayName.contains("盘口")) {
                    Integer id = guiItemId.get(uuid);
                    if (id != null) {
                        ExchangeItem item = plugin.getItemManager().getItem(id);
                        if (item != null) openOrderBook(plugin, clicker, item);
                    }
                }
                break;

            case ORDER_BOOK:
                if (displayName.contains("返回")) {
                    guiNavigating.put(uuid, true);
                    Integer id = guiItemId.get(uuid);
                    if (id != null) {
                        ExchangeItem item = plugin.getItemManager().getItem(id);
                        if (item != null) openItemDetail(plugin, clicker, item);
                    }
                }
                break;

            case MY_ORDERS:
                if (displayName.contains(PAGE_PREV)) {
                    guiNavigating.put(uuid, true);
                    openMyOrders(plugin, clicker, guiPage.getOrDefault(uuid, 1) - 1);
                } else if (displayName.contains(PAGE_NEXT)) {
                    guiNavigating.put(uuid, true);
                    openMyOrders(plugin, clicker, guiPage.getOrDefault(uuid, 1) + 1);
                } else if (displayName.contains("返回")) {
                    guiNavigating.put(uuid, true);
                    openMainMenu(plugin, clicker);
                } else {
                    String[] parts = displayName.split(" ");
                    for (String part : parts) {
                        if (part.startsWith("#")) {
                            try {
                                int orderId = Integer.parseInt(part.substring(1));
                                String result = plugin.getOrderManager().cancelOrder(clicker, orderId);
                                clicker.sendMessage(result);
                                guiNavigating.put(uuid, true);
                                openMyOrders(plugin, clicker, guiPage.getOrDefault(uuid, 1));
                            } catch (NumberFormatException ignored) {}
                            break;
                        }
                    }
                }
                break;

            case MY_TRADES:
                if (displayName.contains(PAGE_PREV)) {
                    guiNavigating.put(uuid, true);
                    openMyTrades(plugin, clicker, guiPage.getOrDefault(uuid, 1) - 1);
                } else if (displayName.contains(PAGE_NEXT)) {
                    guiNavigating.put(uuid, true);
                    openMyTrades(plugin, clicker, guiPage.getOrDefault(uuid, 1) + 1);
                } else if (displayName.contains("返回")) {
                    guiNavigating.put(uuid, true);
                    openMainMenu(plugin, clicker);
                }
                break;

            case WAREHOUSE:
                if (displayName.contains(PAGE_PREV)) {
                    guiNavigating.put(uuid, true);
                    openWarehouse(plugin, clicker, guiPage.getOrDefault(uuid, 1) - 1);
                } else if (displayName.contains(PAGE_NEXT)) {
                    guiNavigating.put(uuid, true);
                    openWarehouse(plugin, clicker, guiPage.getOrDefault(uuid, 1) + 1);
                } else if (displayName.contains("返回")) {
                    guiNavigating.put(uuid, true);
                    openMainMenu(plugin, clicker);
                } else if (displayName.contains("一键提取")) {
                    plugin.getStorageManager().withdrawWarehouse(clicker);
                    guiNavigating.put(uuid, true);
                    openWarehouse(plugin, clicker, guiPage.getOrDefault(uuid, 1));
                } else if (displayName.contains("仓库金币")) {
                    plugin.getStorageManager().withdrawWarehouseMoney(clicker);
                    guiNavigating.put(uuid, true);
                    openWarehouse(plugin, clicker, guiPage.getOrDefault(uuid, 1));
                } else {
                    int rawSlot = event.getRawSlot();
                    if (rawSlot >= 9 && rawSlot <= 44) {
                        ItemStack clickedItem = event.getCurrentItem();
                        if (clickedItem != null) {
                            String itemBase64 = findWarehouseBase64ByItem(plugin, clickedItem);
                            if (itemBase64 != null && !itemBase64.isEmpty()) {
                                plugin.getStorageManager().withdrawWarehouseItem(clicker, itemBase64);
                                guiNavigating.put(uuid, true);
                                openWarehouse(plugin, clicker, guiPage.getOrDefault(uuid, 1));
                            }
                        }
                    }
                }
                break;

            case ANNOUNCEMENTS:
                if (displayName.contains(PAGE_PREV)) {
                    guiNavigating.put(uuid, true);
                    openAnnouncements(plugin, clicker, guiPage.getOrDefault(uuid, 1) - 1);
                } else if (displayName.contains(PAGE_NEXT)) {
                    guiNavigating.put(uuid, true);
                    openAnnouncements(plugin, clicker, guiPage.getOrDefault(uuid, 1) + 1);
                } else if (displayName.contains("返回")) {
                    guiNavigating.put(uuid, true);
                    openMainMenu(plugin, clicker);
                }
                break;
        }
    }

    // Bug 3: Prevent drag events in GUI
    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player) {
            Player player = (Player) event.getWhoClicked();
            if (guiState.containsKey(player.getUniqueId())) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        // Don't clear state if navigating to another GUI page
        if (guiNavigating.remove(uuid) != null) {
            return;
        }
        guiState.remove(uuid);
        guiItemId.remove(uuid);
        guiPage.remove(uuid);
    }

    private static ItemStack createItem(Material material, String name, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        if (lore != null && lore.length > 0 && lore[0] != null) {
            meta.setLore(Arrays.asList(lore));
        }
        item.setItemMeta(meta);
        return item;
    }

    private static ItemStack createItem(ItemStack base, String name, String... lore) {
        ItemMeta meta = base.getItemMeta();
        meta.setDisplayName(name);
        if (lore != null && lore.length > 0 && lore[0] != null) {
            meta.setLore(Arrays.asList(lore));
        }
        base.setItemMeta(meta);
        return base;
    }

    private static String getStatusString(Order.OrderStatus status) {
        switch (status) {
            case OPEN: return "§a挂单中";
            case PARTIAL: return "§e部分成交";
            case CLOSED: return "§7已成交";
            case CANCELLED: return "§c已取消";
            default: return "§f未知";
        }
    }
}