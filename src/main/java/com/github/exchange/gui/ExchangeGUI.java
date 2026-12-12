package com.github.exchange.gui;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.manager.OrderManager;
import com.github.exchange.model.ExchangeItem;
import com.github.exchange.model.ItemStatus;
import com.github.exchange.model.Order;
import com.github.exchange.model.Trade;
import com.github.exchange.util.ItemSerializer;
import com.github.exchange.util.MaterialResolver;
import com.github.exchange.util.PriceFormatter;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.meta.ItemMeta;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

public class ExchangeGUI implements Listener {

    private static final DateTimeFormatter SERVER_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                    .withZone(ZoneId.systemDefault());

    private static String formatPrice(BigDecimal price) {
        return PriceFormatter.format(price);
    }

    private static String formatServerTime(Timestamp timestamp) {
        if (timestamp == null) return "--";
        return SERVER_TIME_FORMAT.format(timestamp.toInstant());
    }

    private static String formatSigned(BigDecimal value) {
        if (value == null) return "0.00";
        BigDecimal v = value.setScale(2, RoundingMode.HALF_UP);
        int cmp = v.compareTo(BigDecimal.ZERO);
        if (cmp > 0) return "+" + formatPrice(v);
        return formatPrice(v);
    }

    private static String colorByCompare(BigDecimal value, BigDecimal base) {
        if (value == null || base == null
                || base.compareTo(BigDecimal.ZERO) <= 0) return "§f";
        int cmp = value.compareTo(base);
        if (cmp > 0) return "§c";
        if (cmp < 0) return "§a";
        return "§f";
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
    private static final String CONFIRM_ACTION = "confirm_action";
    private static final String RECENT_TRADES = "recent_trades";

    private static final String PAGE_PREV = "§e上一页";
    private static final String PAGE_NEXT = "§e下一页";

    private static final class MenuHolder implements InventoryHolder {
        private final String state;
        private final UUID owner;
        private final Integer itemId;
        private final int page;
        private final Map<Integer, String> actions = new HashMap<>();
        private final Map<Integer, String> warehouseKeys = new HashMap<>();
        private Inventory inventory;
        private String returnState;
        private String pendingAction;
        private int pendingOrderId;

        private MenuHolder(String state, UUID owner, Integer itemId, int page) {
            this.state = state;
            this.owner = owner;
            this.itemId = itemId;
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public static void openMainMenu(StockExchangePlugin plugin, Player player) {
        MenuHolder holder = new MenuHolder(MAIN_MENU, player.getUniqueId(), null, 1);
        Inventory inv = Bukkit.createInventory(holder, 27, "§6StockExchange 主菜单");
        holder.inventory = inv;
        for (int slot = 0; slot < 27; slot++) {
            boolean border = slot < 9 || slot >= 18 || slot == 9 || slot == 17;
            inv.setItem(slot, createItem(
                    MaterialResolver.coloredPane(border ? "BLACK" : "GRAY"),
                    border ? "§8交易所" : "§7 ",
                    (String) null));
        }

        ItemStack listItem = createItem(Material.BOOKSHELF, "§6上市品种列表", "§7查看所有可交易的品种");
        inv.setItem(13, listItem);

        ItemStack ordersItem = createItem(Material.BOOK, "§e我的订单", "§7查看和管理你的订单");
        inv.setItem(11, ordersItem);

        ItemStack tradesItem = createItem(Material.PAPER, "§a我的成交记录", "§7查看你的历史成交");
        inv.setItem(15, tradesItem);

        ItemStack warehouseItem = createItem(Material.CHEST, "§b仓库", "§7提取仓库中的物品和金币");
        inv.setItem(16, warehouseItem);

        ItemStack announceItem = createItem(MaterialResolver.sign(),
                "§6公告栏", "§7查看全部交易所公告");
        inv.setItem(10, announceItem);

        ItemStack infoItem = createItem(Material.COMPASS, "§d提示", "§7点击品种查看详情", "§7点击订单可取消");
        inv.setItem(22, infoItem);

        holder.actions.put(10, "open_announcements");
        holder.actions.put(11, "open_orders");
        holder.actions.put(13, "open_items");
        holder.actions.put(15, "open_trades");
        holder.actions.put(16, "open_warehouse");
        holder.actions.put(22, "hint");

        guiState.put(player.getUniqueId(), MAIN_MENU);
        guiItemId.remove(player.getUniqueId());
        guiPage.remove(player.getUniqueId());
        player.openInventory(inv);
    }

    public static void openItemList(StockExchangePlugin plugin, Player player) {
        openItemList(plugin, player, 1);
    }

    private static void openItemList(StockExchangePlugin plugin, Player player, int page) {
        openItemList(plugin, player, page, false);
    }

    private static void openItemList(StockExchangePlugin plugin, Player player,
                                     int page, boolean refresh) {
        List<ExchangeItem> items = plugin.getItemManager().getAllItems();
        int size = 54;
        MenuHolder holder;
        Inventory inv;
        if (refresh) {
            InventoryHolder current = player.getOpenInventory().getTopInventory().getHolder();
            if (!(current instanceof MenuHolder)
                    || !ITEM_LIST.equals(((MenuHolder) current).state)) return;
            holder = (MenuHolder) current;
            inv = holder.inventory;
            holder.actions.clear();
            inv.clear();
        } else {
            holder = new MenuHolder(ITEM_LIST, player.getUniqueId(), null, page);
            inv = Bukkit.createInventory(holder, size, "§6上市品种列表");
            holder.inventory = inv;
        }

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
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);

            // Bug 6: Display format matching reference
            // Display name: item name + current price + change%
            com.github.exchange.view.MarketSnapshot snap =
                    plugin.getMarketViewService().getSnapshot(item.getId());
            BigDecimal currentPrice = snap.getCurrentPrice();
            String priceColor = colorByCompare(currentPrice, snap.getYesterdayClose());
            String changeAmountStr = "";
            String changePercentStr = "0.00%";
            if (snap.getYesterdayClose().compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal change = currentPrice.subtract(snap.getYesterdayClose());
                changeAmountStr = "(" + formatSigned(change) + ")";
                BigDecimal percent = currentPrice
                        .divide(snap.getYesterdayClose(), 6, RoundingMode.HALF_UP)
                        .subtract(BigDecimal.ONE)
                        .multiply(BigDecimal.valueOf(100))
                        .setScale(2, RoundingMode.HALF_UP);
                changePercentStr = formatSigned(percent) + "%";
            }
            meta.setDisplayName("§f" + item.getDisplayName() + " " + priceColor + formatPrice(currentPrice) + "§f" + changeAmountStr);

            List<String> lore = new ArrayList<>();
            lore.add("§7ID: §f" + item.getId() + "    §7名称: §f" + item.getDisplayName() + "    §7状态: " + (status != null && status.isSuspended() ? "§c停牌" : "§a正常"));

            if (status != null) {
                lore.add("§7昨收: §f" + formatPrice(snap.getYesterdayClose()) + "  §7今开: " + colorByCompare(snap.getTodayOpen(), snap.getYesterdayClose()) + formatPrice(snap.getTodayOpen()) + "  §7成交量: §f" + status.getVolumeToday());
                lore.add("§7当前价: " + priceColor + formatPrice(currentPrice) + "§7" + (changeAmountStr.isEmpty() ? "" : changeAmountStr));
                lore.add("§7涨跌幅: " + priceColor + changePercentStr);
                lore.add("§7最高: " + colorByCompare(snap.getHigh(), snap.getYesterdayClose()) + formatPrice(snap.getHigh()) + "  §7最低: " + colorByCompare(snap.getLow(), snap.getYesterdayClose()) + formatPrice(snap.getLow()));
            } else {
                lore.add("§7当前价: " + priceColor + formatPrice(currentPrice) + "§7" + (changeAmountStr.isEmpty() ? "" : changeAmountStr));
                lore.add("§7涨跌幅: " + priceColor + changePercentStr);
            }

            List<Order> buyOrders = plugin.getOrderManager().getActiveOrders(item.getId(), Order.OrderType.BUY);
            List<Order> sellOrders = plugin.getOrderManager().getActiveOrders(item.getId(), Order.OrderType.SELL);
            String bestBid = buyOrders.isEmpty() ? "§7暂无"
                    : "§c" + formatPrice(buyOrders.get(0).getPrice());
            String bestAsk = sellOrders.isEmpty() ? "§7暂无"
                    : "§a" + formatPrice(sellOrders.get(0).getPrice());
            lore.add("§8买一 " + bestBid + "  §8卖一 " + bestAsk);
            lore.add("§e左键查看详情  §e右键最近成交");
            meta.setLore(limitLore(lore, 7));
            displayItem.setItemMeta(meta);

            int targetSlot = slot++;
            holder.actions.put(targetSlot, "open_item:" + item.getId());
            inv.setItem(targetSlot, displayItem);
        }

        int navBase = size - 9;
        if (currentPage > 1) {
            inv.setItem(navBase, createItem(Material.ARROW, PAGE_PREV, "§7第 " + currentPage + "/" + totalPages + " 页"));
            holder.actions.put(navBase, "page_prev");
        }
        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回主菜单");
        inv.setItem(navBase + 4, backItem);
        holder.actions.put(navBase + 4, "back_main");
        if (currentPage < totalPages) {
            inv.setItem(navBase + 8, createItem(Material.ARROW, PAGE_NEXT, "§7第 " + currentPage + "/" + totalPages + " 页"));
            holder.actions.put(navBase + 8, "page_next");
        }

        guiState.put(player.getUniqueId(), ITEM_LIST);
        guiItemId.remove(player.getUniqueId());
        guiPage.put(player.getUniqueId(), currentPage);
        if (refresh) {
            player.updateInventory();
        } else {
            player.openInventory(inv);
        }
    }

    public static void openItemDetail(StockExchangePlugin plugin, Player player, ExchangeItem item) {
        openItemDetail(plugin, player, item, 1);
    }

    private static void openItemDetail(StockExchangePlugin plugin, Player player,
                                       ExchangeItem item, int returnPage) {
        openItemDetail(plugin, player, item, returnPage, false);
    }

    private static void openItemDetail(StockExchangePlugin plugin, Player player,
                                       ExchangeItem item, int returnPage,
                                       boolean refresh) {
        MenuHolder holder;
        Inventory inv;
        if (refresh) {
            InventoryHolder current = player.getOpenInventory().getTopInventory().getHolder();
            if (!(current instanceof MenuHolder)
                    || !ITEM_DETAIL.equals(((MenuHolder) current).state)
                    || ((MenuHolder) current).itemId == null
                    || item.getId() != ((MenuHolder) current).itemId) return;
            holder = (MenuHolder) current;
            inv = holder.inventory;
            holder.actions.clear();
            inv.clear();
        } else {
            holder = new MenuHolder(
                    ITEM_DETAIL, player.getUniqueId(), item.getId(), returnPage);
            inv = Bukkit.createInventory(holder, 36,
                    "§6品种详情: " + item.getDisplayName());
            holder.inventory = inv;
        }

        com.github.exchange.view.MarketSnapshot detailSnapshot =
                plugin.getMarketViewService().getSnapshot(item.getId());
        ItemStatus status = plugin.getItemManager().getItemStatus(item.getId());
        Trade lastTrade = plugin.getTradeManager().getLastTrade(item.getId());

        // Keep the registered item's original lore untouched. Market details live
        // on separate cards so custom item lore can never hide the five-level book.
        ItemStack displayItem = ItemSerializer.itemFromBase64(item.getItemBase64());
        if (displayItem != null) {
            displayItem.setAmount(1);
            ItemMeta meta = displayItem.getItemMeta();
            if (meta != null) {
                meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
                displayItem.setItemMeta(meta);
            }
            inv.setItem(4, displayItem);
        }

        String detailColor = colorByCompare(
                detailSnapshot.getCurrentPrice(), detailSnapshot.getYesterdayClose());
        boolean hasBaseline = detailSnapshot.getYesterdayClose().compareTo(BigDecimal.ZERO) > 0;
        ItemStack priceCard = createItem(Material.GOLD_INGOT,
                "§6现价 " + detailColor + formatPrice(detailSnapshot.getCurrentPrice()),
                "§7涨跌额: " + (hasBaseline
                        ? detailColor + formatSigned(detailSnapshot.getCurrentPrice()
                        .subtract(detailSnapshot.getYesterdayClose()))
                        : "§8--"),
                "§7涨跌幅: " + (hasBaseline
                        ? detailColor + formatSigned(detailSnapshot.getChangePercent()) + "%"
                        : "§8--"),
                "§7昨日收盘: §f" + formatPrice(detailSnapshot.getYesterdayClose()));
        inv.setItem(11, priceCard);

        ItemStack statsCard = createItem(Material.PAPER, "§e行情统计",
                "§7今开: §f" + formatPrice(detailSnapshot.getTodayOpen()),
                "§7最高: §f" + formatPrice(detailSnapshot.getHigh()),
                "§7最低: §f" + formatPrice(detailSnapshot.getLow()),
                "§7状态: " + (status == null ? "§8未知"
                        : status.isSuspended() ? "§c停牌" : "§a正常"),
                "§7成交量: §f" + (status == null ? 0 : status.getVolumeToday()),
                lastTrade == null ? "§7最新成交: §8--"
                        : "§7最新成交: §f" + formatPrice(lastTrade.getPrice())
                        + " §7x §f" + lastTrade.getQuantity());
        inv.setItem(15, statsCard);

        List<OrderManager.PriceLevel> buyLevels =
                plugin.getOrderManager().getAggregatedPriceLevels(
                        item.getId(), Order.OrderType.BUY);
        List<OrderManager.PriceLevel> sellLevels =
                plugin.getOrderManager().getAggregatedPriceLevels(
                        item.getId(), Order.OrderType.SELL);
        inv.setItem(12, createItem(Material.REDSTONE, "§c买盘 §7(买一至买五)",
                buildBookLore(buyLevels, true).toArray(new String[0])));
        inv.setItem(14, createItem(Material.EMERALD, "§a卖盘 §7(卖五至卖一)",
                buildBookLore(sellLevels, false).toArray(new String[0])));

        // Bug 2: buy=red, sell=green
        ItemStack buyItem = createItem(Material.REDSTONE_BLOCK, "§c买入", "§7点击开始买入操作");
        inv.setItem(20, buyItem);

        ItemStack sellItem = createItem(Material.EMERALD_BLOCK, "§a卖出", "§7点击开始卖出操作");
        inv.setItem(24, sellItem);

        ItemStack orderBookItem = createItem(Material.BOOK, "§e查看盘口", "§7查看当前买卖挂单");
        inv.setItem(22, orderBookItem);

        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回品种列表");
        inv.setItem(31, backItem);
        holder.actions.put(20, "detail_buy");
        holder.actions.put(24, "detail_sell");
        holder.actions.put(22, "detail_book");
        holder.actions.put(31, "detail_back");

        guiState.put(player.getUniqueId(), ITEM_DETAIL);
        guiItemId.put(player.getUniqueId(), item.getId());
        guiPage.put(player.getUniqueId(), returnPage);
        if (refresh) {
            player.updateInventory();
        } else {
            player.openInventory(inv);
        }
    }

    public static void openOrderBook(StockExchangePlugin plugin, Player player, ExchangeItem item) {
        openOrderBook(plugin, player, item,
                guiPage.getOrDefault(player.getUniqueId(), 1));
    }

    private static void openOrderBook(StockExchangePlugin plugin, Player player,
                                      ExchangeItem item, int returnPage) {
        openOrderBook(plugin, player, item, returnPage, false);
    }

    private static void openOrderBook(StockExchangePlugin plugin, Player player,
                                      ExchangeItem item, int returnPage,
                                      boolean refresh) {
        MenuHolder holder;
        Inventory inv;
        if (refresh) {
            InventoryHolder current = player.getOpenInventory().getTopInventory().getHolder();
            if (!(current instanceof MenuHolder)
                    || !ORDER_BOOK.equals(((MenuHolder) current).state)
                    || ((MenuHolder) current).itemId == null
                    || item.getId() != ((MenuHolder) current).itemId) return;
            holder = (MenuHolder) current;
            inv = holder.inventory;
            holder.actions.clear();
            inv.clear();
        } else {
            holder = new MenuHolder(
                    ORDER_BOOK, player.getUniqueId(), item.getId(), returnPage);
            inv = Bukkit.createInventory(holder, 54,
                    "§6盘口: " + item.getDisplayName());
            holder.inventory = inv;
        }

        List<OrderManager.PriceLevel> buyLevels =
                plugin.getOrderManager().getAggregatedPriceLevels(
                        item.getId(), Order.OrderType.BUY);
        List<OrderManager.PriceLevel> sellLevels =
                plugin.getOrderManager().getAggregatedPriceLevels(
                        item.getId(), Order.OrderType.SELL);

        for (int row = 0; row < 5; row++) {
            int buySlot = row * 9;
            int priceSlot = buySlot + 4;
            int sellSlot = buySlot + 8;
            int sellLevelNumber = 5 - row;
            OrderManager.PriceLevel buy = row < buyLevels.size()
                    ? buyLevels.get(row) : null;
            OrderManager.PriceLevel sell = sellLevelNumber <= sellLevels.size()
                    ? sellLevels.get(sellLevelNumber - 1) : null;

            inv.setItem(buySlot, buy == null
                    ? createItem(MaterialResolver.coloredPane("GRAY"),
                            "§8买" + (row + 1), "§7暂无挂单")
                    : createItem(MaterialResolver.dye("RED"),
                            "§c买" + (row + 1),
                            "§7价格: §f" + formatPrice(buy.getPrice()),
                            "§7数量: §f" + buy.getTotalQuantity()));
            inv.setItem(sellSlot, sell == null
                    ? createItem(MaterialResolver.coloredPane("GRAY"),
                            "§8卖" + sellLevelNumber, "§7暂无挂单")
                    : createItem(MaterialResolver.dye("LIME"),
                            "§a卖" + sellLevelNumber,
                            "§7价格: §f" + formatPrice(sell.getPrice()),
                            "§7数量: §f" + sell.getTotalQuantity()));
            inv.setItem(priceSlot, createItem(Material.PAPER,
                    "§e买" + (row + 1) + " §7/ §e卖" + sellLevelNumber,
                    "§c买价: §f" + (buy == null ? "暂无" : formatPrice(buy.getPrice())),
                    "§a卖价: §f" + (sell == null ? "暂无" : formatPrice(sell.getPrice())),
                    "§c买量: §f" + (buy == null ? 0 : buy.getTotalQuantity()),
                    "§a卖量: §f" + (sell == null ? 0 : sell.getTotalQuantity())));
        }

        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回品种详情");
        inv.setItem(49, backItem);
        holder.actions.put(49, "book_back");

        guiState.put(player.getUniqueId(), ORDER_BOOK);
        guiItemId.put(player.getUniqueId(), item.getId());
        guiPage.put(player.getUniqueId(), returnPage);
        if (refresh) {
            player.updateInventory();
        } else {
            player.openInventory(inv);
        }
    }

    public static void openMyOrders(StockExchangePlugin plugin, Player player) {
        openMyOrders(plugin, player, 1);
    }

    private static void openMyOrders(StockExchangePlugin plugin, Player player, int page) {
        List<Order> orders = plugin.getOrderManager().getPlayerOrders(player.getUniqueId().toString());
        int size = 54;
        MenuHolder holder = new MenuHolder(MY_ORDERS, player.getUniqueId(), null, page);
        Inventory inv = Bukkit.createInventory(holder, size, "§6我的订单");
        holder.inventory = inv;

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
                "§7创建时间: " + formatServerTime(order.getCreatedAt()),
                "",
                order.isActive() ? "§e点击取消订单" : "§7该订单已结束，无法取消");

            int targetSlot = slot++;
            if (order.isActive()) {
                holder.actions.put(targetSlot, "cancel_order:" + order.getId());
            }
            inv.setItem(targetSlot, orderItem);
        }

        int navBase = size - 9;
        if (currentPage > 1) {
            inv.setItem(navBase, createItem(Material.ARROW, PAGE_PREV, "§7第 " + currentPage + "/" + totalPages + " 页"));
            holder.actions.put(navBase, "page_prev");
        }
        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回主菜单");
        inv.setItem(navBase + 4, backItem);
        holder.actions.put(navBase + 4, "back_main");
        if (currentPage < totalPages) {
            inv.setItem(navBase + 8, createItem(Material.ARROW, PAGE_NEXT, "§7第 " + currentPage + "/" + totalPages + " 页"));
            holder.actions.put(navBase + 8, "page_next");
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
        int pageSize = 45;
        List<Trade> trades = plugin.getTradeManager().getPlayerTrades(
                player.getUniqueId().toString(), page, pageSize);
        int size = 54;
        MenuHolder holder = new MenuHolder(MY_TRADES, player.getUniqueId(), null, page);
        Inventory inv = Bukkit.createInventory(holder, size, "§6我的成交记录");
        holder.inventory = inv;

        boolean hasNext = trades.size() > pageSize;
        int currentPage = Math.max(1, page);
        int end = Math.min(pageSize, trades.size());

        int slot = 0;
        for (int idx = 0; idx < end; idx++) {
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
                "§7成交时间: " + formatServerTime(trade.getTradedAt()));

            inv.setItem(slot++, tradeItem);
        }

        int navBase = size - 9;
        if (currentPage > 1) {
            inv.setItem(navBase, createItem(Material.ARROW, PAGE_PREV, "§7第 " + currentPage + " 页"));
            holder.actions.put(navBase, "page_prev");
        }
        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回主菜单");
        inv.setItem(navBase + 4, backItem);
        holder.actions.put(navBase + 4, "back_main");
        if (hasNext) {
            inv.setItem(navBase + 8, createItem(Material.ARROW, PAGE_NEXT, "§7第 " + currentPage + " 页"));
            holder.actions.put(navBase + 8, "page_next");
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

    private static void openRecentTrades(StockExchangePlugin plugin, Player player,
                                         ExchangeItem item, int returnPage) {
        MenuHolder holder = new MenuHolder(
                RECENT_TRADES, player.getUniqueId(), item.getId(), returnPage);
        Inventory inv = Bukkit.createInventory(holder, 54,
                "§6最近成交: " + item.getDisplayName());
        holder.inventory = inv;
        List<Trade> trades = plugin.getTradeManager().getItemTrades(item.getId(), 45);
        int slot = 0;
        for (Trade trade : trades) {
            if (slot >= 45) break;
            inv.setItem(slot++, createItem(Material.PAPER,
                    "§e成交 #" + trade.getId(),
                    "§7单价: §f" + formatPrice(trade.getPrice()),
                    "§7数量: §f" + trade.getQuantity(),
                    "§7总额: §f" + formatPrice(trade.getTotalAmount()),
                    "§7时间: " + formatServerTime(trade.getTradedAt())));
        }
        if (trades.isEmpty()) {
            inv.setItem(22, createItem(Material.PAPER, "§7暂无成交记录", (String) null));
        }
        inv.setItem(49, createItem(Material.ARROW, "§7返回列表", "§7返回来源页码"));
        holder.actions.put(49, "recent_back");
        guiState.put(player.getUniqueId(), RECENT_TRADES);
        guiItemId.put(player.getUniqueId(), item.getId());
        guiPage.put(player.getUniqueId(), returnPage);
        player.openInventory(inv);
    }

    public static void refreshOpenGuis(StockExchangePlugin plugin) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID uuid = player.getUniqueId();
            String state = guiState.get(uuid);
            if (state == null || !canOpenState(player, state)) continue;
            boolean refreshable = ITEM_LIST.equals(state)
                    || ITEM_DETAIL.equals(state)
                    || ORDER_BOOK.equals(state);
            if (!refreshable) continue;
            int page = guiPage.getOrDefault(uuid, 1);
            if (ITEM_LIST.equals(state)) {
                openItemList(plugin, player, page, true);
            } else if (ITEM_DETAIL.equals(state) || ORDER_BOOK.equals(state)) {
                Integer itemId = guiItemId.get(uuid);
                if (itemId == null) continue;
                ExchangeItem item = plugin.getItemManager().getItem(itemId);
                if (item == null) continue;
                if (ITEM_DETAIL.equals(state)) {
                    openItemDetail(plugin, player, item, page, true);
                } else {
                    openOrderBook(plugin, player, item, page, true);
                }
            }
        }
    }

    private static void openAnnouncements(StockExchangePlugin plugin, Player player, int page) {
        MenuHolder holder = new MenuHolder(
                ANNOUNCEMENTS, player.getUniqueId(), null, page);
        Inventory inv = Bukkit.createInventory(holder, 54, "§6交易所公告栏");
        holder.inventory = inv;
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
            ItemStack sign = createItem(MaterialResolver.sign(),
                    "§e公告 #" + (i + 1),
                    signLore.toArray(new String[0]));
            inv.setItem(slot++, sign);
        }

        if (announcements.isEmpty()) {
            inv.setItem(22, createItem(Material.PAPER, "§7暂无公告", "§7管理员可使用 /se announce add 新增"));
        }

        if (currentPage > 1) {
            inv.setItem(45, createItem(Material.ARROW, PAGE_PREV, "§7第 " + currentPage + "/" + totalPages + " 页"));
            holder.actions.put(45, "page_prev");
        }
        inv.setItem(49, createItem(Material.BARRIER, "§c返回", "§7返回主菜单"));
        holder.actions.put(49, "back_main");
        if (currentPage < totalPages) {
            inv.setItem(53, createItem(Material.ARROW, PAGE_NEXT, "§7第 " + currentPage + "/" + totalPages + " 页"));
            holder.actions.put(53, "page_next");
        }

        guiState.put(player.getUniqueId(), ANNOUNCEMENTS);
        guiItemId.remove(player.getUniqueId());
        guiPage.put(player.getUniqueId(), currentPage);
        player.openInventory(inv);
    }

    private static void openWarehouse(StockExchangePlugin plugin, Player player, int page) {
        MenuHolder holder = new MenuHolder(WAREHOUSE, player.getUniqueId(), null, page);
        Inventory inv = Bukkit.createInventory(holder, 54, "§6仓库");
        holder.inventory = inv;

        BigDecimal money = plugin.getStorageManager().getMoneyWarehouseBalance(player.getUniqueId().toString());
        ItemStack moneyItem = createItem(Material.GOLD_INGOT,
                "§e仓库金币",
                "§7当前可提取: §f" + PriceFormatter.format(money));
        inv.setItem(4, moneyItem);
        holder.actions.put(4, "withdraw_money");

        Map<String, Integer> snapshot = plugin.getStorageManager().getWarehouseSnapshot(
                player.getUniqueId().toString());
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
            int targetSlot = slot++;
            holder.warehouseKeys.put(targetSlot, entry.getKey());
            holder.actions.put(targetSlot, "withdraw_item");
            inv.setItem(targetSlot, item);
        }

        if (currentPage > 1) {
            inv.setItem(45, createItem(Material.ARROW, PAGE_PREV, "§7第 " + currentPage + "/" + totalPages + " 页"));
            holder.actions.put(45, "page_prev");
        }

        ItemStack withdrawItem = createItem(Material.CHEST, "§a一键提取", "§7提取仓库中的物品和金币");
        inv.setItem(49, withdrawItem);
        holder.actions.put(49, "withdraw_all");

        ItemStack backItem = createItem(Material.BARRIER, "§c返回", "§7返回主菜单");
        inv.setItem(50, backItem);
        holder.actions.put(50, "back_main");

        if (currentPage < totalPages) {
            inv.setItem(53, createItem(Material.ARROW, PAGE_NEXT, "§7第 " + currentPage + "/" + totalPages + " 页"));
            holder.actions.put(53, "page_next");
        }

        guiState.put(player.getUniqueId(), WAREHOUSE);
        guiItemId.remove(player.getUniqueId());
        guiPage.put(player.getUniqueId(), currentPage);
        player.openInventory(inv);
    }

    private static void openConfirmation(StockExchangePlugin plugin, Player player,
                                         String pendingAction, int pendingOrderId,
                                         String returnState, int returnPage,
                                         String title, String... details) {
        MenuHolder holder = new MenuHolder(
                CONFIRM_ACTION, player.getUniqueId(), null, returnPage);
        Inventory inv = Bukkit.createInventory(holder, 27, title);
        holder.inventory = inv;
        holder.returnState = returnState;
        holder.pendingAction = pendingAction;
        holder.pendingOrderId = pendingOrderId;
        for (int slot = 0; slot < 27; slot++) {
            inv.setItem(slot, createItem(
                    MaterialResolver.coloredPane("BLACK"), "§8", (String) null));
        }
        inv.setItem(13, createItem(Material.PAPER, "§e操作确认", details));
        inv.setItem(11, createItem(Material.REDSTONE_BLOCK,
                "§c确认执行", "§7该操作会立即生效"));
        inv.setItem(15, createItem(MaterialResolver.coloredPane("GREEN"),
                "§a取消返回", "§7返回上一页"));
        holder.actions.put(11, "confirm_yes");
        holder.actions.put(15, "confirm_no");
        guiState.put(player.getUniqueId(), CONFIRM_ACTION);
        guiPage.put(player.getUniqueId(), returnPage);
        player.openInventory(inv);
    }

    /**
     * Holder-based click routing prevents navigation from depending on item
     * display names or stale player state.
     */
    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player)) return;
        InventoryHolder inventoryHolder = event.getView().getTopInventory().getHolder();
        if (!(inventoryHolder instanceof MenuHolder)) return;

        Player clicker = (Player) event.getWhoClicked();
        MenuHolder menu = (MenuHolder) inventoryHolder;
        if (!menu.owner.equals(clicker.getUniqueId())) return;

        event.setCancelled(true);
        String action = menu.actions.get(event.getRawSlot());
        if (action == null) return;

        StockExchangePlugin plugin = StockExchangePlugin.getInstance();
        UUID uuid = clicker.getUniqueId();
        int page = guiPage.getOrDefault(uuid, menu.page);

        if ("hint".equals(action)) {
            clicker.sendMessage("§e左键品种进入详情，右键查看最近成交；订单点击后撤销。");
            return;
        }
        if ("confirm_no".equals(action)) {
            navigate(plugin, clicker, menu.returnState, menu.page, menu.itemId);
            return;
        }
        if ("confirm_yes".equals(action)) {
            if ("cancel_order".equals(menu.pendingAction)) {
                if (!hasAnyPermission(clicker, "exchange.cancel", "exchange.admin")) return;
                clicker.sendMessage(plugin.getOrderManager().cancelOrder(
                        clicker, menu.pendingOrderId));
                navigate(plugin, clicker, MY_ORDERS, menu.page, null);
            } else if ("withdraw_all".equals(menu.pendingAction)) {
                if (!hasPermission(clicker, "exchange.gui")) return;
                plugin.getStorageManager().withdrawWarehouse(clicker);
                navigate(plugin, clicker, WAREHOUSE, menu.page, null);
            } else if ("withdraw_money".equals(menu.pendingAction)) {
                if (!hasPermission(clicker, "exchange.gui")) return;
                plugin.getStorageManager().withdrawWarehouseMoney(clicker);
                navigate(plugin, clicker, WAREHOUSE, menu.page, null);
            }
            return;
        }
        if ("open_items".equals(action)) {
            navigate(plugin, clicker, ITEM_LIST, 1, null);
            return;
        }
        if ("open_orders".equals(action)) {
            navigate(plugin, clicker, MY_ORDERS, 1, null);
            return;
        }
        if ("open_trades".equals(action)) {
            navigate(plugin, clicker, MY_TRADES, 1, null);
            return;
        }
        if ("open_warehouse".equals(action)) {
            navigate(plugin, clicker, WAREHOUSE, 1, null);
            return;
        }
        if ("open_announcements".equals(action)) {
            navigate(plugin, clicker, ANNOUNCEMENTS, 1, null);
            return;
        }
        if ("back_main".equals(action)) {
            navigate(plugin, clicker, MAIN_MENU, 1, null);
            return;
        }
        if ("page_prev".equals(action)) {
            navigate(plugin, clicker, menu.state, Math.max(1, page - 1), menu.itemId);
            return;
        }
        if ("page_next".equals(action)) {
            navigate(plugin, clicker, menu.state, page + 1, menu.itemId);
            return;
        }
        if (action.startsWith("open_item:")) {
            int itemId = Integer.parseInt(action.substring("open_item:".length()));
            ExchangeItem item = plugin.getItemManager().getItem(itemId);
            if (item == null) return;
            if (event.isRightClick()) {
                guiNavigating.put(uuid, true);
                openRecentTrades(plugin, clicker, item, page);
            } else {
                navigate(plugin, clicker, ITEM_DETAIL, page, itemId);
            }
            return;
        }
        if ("recent_back".equals(action)) {
            navigate(plugin, clicker, ITEM_LIST, menu.page, null);
            return;
        }
        if ("detail_back".equals(action)) {
            navigate(plugin, clicker, ITEM_LIST, menu.page, null);
            return;
        }
        if ("detail_book".equals(action)) {
            navigate(plugin, clicker, ORDER_BOOK, menu.page, menu.itemId);
            return;
        }
        if ("book_back".equals(action)) {
            navigate(plugin, clicker, ITEM_DETAIL, menu.page, menu.itemId);
            return;
        }
        if ("detail_buy".equals(action)) {
            if (!hasPermission(clicker, "exchange.buy")) return;
            ExchangeItem item = plugin.getItemManager().getItem(menu.itemId);
            if (item != null) plugin.getChatInputHandler().startInput(clicker, item, "buy");
            return;
        }
        if ("detail_sell".equals(action)) {
            if (!hasPermission(clicker, "exchange.sell")) return;
            ExchangeItem item = plugin.getItemManager().getItem(menu.itemId);
            if (item != null) plugin.getChatInputHandler().startInput(clicker, item, "sell");
            return;
        }
        if (action.startsWith("cancel_order:")) {
            if (!hasAnyPermission(clicker, "exchange.cancel", "exchange.admin")) return;
            int orderId = Integer.parseInt(action.substring("cancel_order:".length()));
            openConfirmation(plugin, clicker, "cancel_order", orderId,
                    MY_ORDERS, page, "§c确认撤销订单",
                    "§7订单: §f#" + orderId,
                    "§7确认后托管资产将退回个人仓库");
            return;
        }
        if ("withdraw_all".equals(action)) {
            if (!hasPermission(clicker, "exchange.gui")) return;
            openConfirmation(plugin, clicker, "withdraw_all", 0,
                    WAREHOUSE, page, "§e确认一键提取",
                    "§7将提取仓库内全部物品和金币");
            return;
        }
        if ("withdraw_money".equals(action)) {
            if (!hasPermission(clicker, "exchange.gui")) return;
            openConfirmation(plugin, clicker, "withdraw_money", 0,
                    WAREHOUSE, page, "§e确认提取金币",
                    "§7将提取仓库内全部金币");
            return;
        }
        if ("withdraw_item".equals(action)) {
            if (!hasPermission(clicker, "exchange.gui")) return;
            String base64 = menu.warehouseKeys.get(event.getRawSlot());
            if (base64 != null) {
                plugin.getStorageManager().withdrawWarehouseItem(clicker, base64);
                navigate(plugin, clicker, WAREHOUSE, page, null);
            }
        }
    }

    private static void navigate(StockExchangePlugin plugin, Player player, String state,
                                 int page, Integer itemId) {
        if (!canOpenState(player, state)) {
            player.sendMessage("§c你没有权限打开该页面。");
            return;
        }
        guiNavigating.put(player.getUniqueId(), true);
        if (ITEM_LIST.equals(state)) {
            openItemList(plugin, player, page);
        } else if (ITEM_DETAIL.equals(state)) {
            ExchangeItem item = plugin.getItemManager().getItem(itemId);
            if (item != null) openItemDetail(plugin, player, item, page);
        } else if (ORDER_BOOK.equals(state)) {
            ExchangeItem item = plugin.getItemManager().getItem(itemId);
            if (item != null) openOrderBook(plugin, player, item, page);
        } else if (MY_ORDERS.equals(state)) {
            openMyOrders(plugin, player, page);
        } else if (MY_TRADES.equals(state)) {
            openMyTrades(plugin, player, page);
        } else if (WAREHOUSE.equals(state)) {
            openWarehouse(plugin, player, page);
        } else if (ANNOUNCEMENTS.equals(state)) {
            openAnnouncements(plugin, player, page);
        } else {
            openMainMenu(plugin, player);
        }
    }

    private static boolean canOpenState(Player player, String state) {
        if (MAIN_MENU.equals(state) || WAREHOUSE.equals(state)) {
            return player.hasPermission("exchange.gui");
        }
        if (CONFIRM_ACTION.equals(state)) return player.hasPermission("exchange.gui");
        if (MY_ORDERS.equals(state) || MY_TRADES.equals(state)) {
            return player.hasPermission("exchange.history");
        }
        if (ITEM_LIST.equals(state) || ITEM_DETAIL.equals(state)
                || ORDER_BOOK.equals(state) || ANNOUNCEMENTS.equals(state)
                || RECENT_TRADES.equals(state)) {
            return player.hasPermission("exchange.info");
        }
        return true;
    }

    // Bug 3: Prevent drag events in GUI
    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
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

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        guiState.remove(uuid);
        guiItemId.remove(uuid);
        guiPage.remove(uuid);
        guiNavigating.remove(uuid);
    }

    private static boolean hasPermission(Player player, String permission) {
        if (player.hasPermission(permission)) return true;
        player.sendMessage("§c你没有权限执行此操作。");
        return false;
    }

    private static boolean hasAnyPermission(Player player, String... permissions) {
        for (String permission : permissions) {
            if (player.hasPermission(permission)) return true;
        }
        player.sendMessage("§c你没有权限执行此操作。");
        return false;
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

    private static List<String> buildBookLore(List<OrderManager.PriceLevel> levels,
                                              boolean buy) {
        List<String> lore = new ArrayList<>();
        if (buy) {
            for (int level = 1; level <= 5; level++) {
                lore.add(formatBookLevel(levels, level, true));
            }
        } else {
            for (int level = 5; level >= 1; level--) {
                lore.add(formatBookLevel(levels, level, false));
            }
        }
        return lore;
    }

    private static String formatBookLevel(List<OrderManager.PriceLevel> levels,
                                          int level, boolean buy) {
        String color = buy ? "§c" : "§a";
        String side = buy ? "买" : "卖";
        if (levels == null || level <= 0 || level > levels.size()) {
            return "§8" + side + level + " 暂无";
        }
        OrderManager.PriceLevel priceLevel = levels.get(level - 1);
        return color + side + level + " §f" + formatPrice(priceLevel.getPrice())
                + " §7x §f" + priceLevel.getTotalQuantity();
    }

    private static List<String> limitLore(List<String> lore, int maximum) {
        if (lore.size() <= maximum) return lore;
        return new ArrayList<>(lore.subList(0, maximum));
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
