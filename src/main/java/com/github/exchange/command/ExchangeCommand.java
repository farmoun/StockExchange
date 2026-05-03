package com.github.exchange.command;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.gui.ExchangeGUI;
import com.github.exchange.manager.OrderManager;
import com.github.exchange.model.ExchangeItem;
import com.github.exchange.model.ItemStatus;
import com.github.exchange.model.Order;
import com.github.exchange.model.Trade;
import com.github.exchange.util.ItemSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

public class ExchangeCommand implements CommandExecutor, TabCompleter {

    private final StockExchangePlugin plugin;

    private String formatPrice(BigDecimal price) {
        return String.format("%.2f", price);
    }

    private static class MarketSnapshot {
        BigDecimal yesterdayClose = BigDecimal.ZERO;
        BigDecimal todayOpen = BigDecimal.ZERO;
        BigDecimal currentPrice = BigDecimal.ZERO;
        BigDecimal high = BigDecimal.ZERO;
        BigDecimal low = BigDecimal.ZERO;
        BigDecimal changePercent = BigDecimal.ZERO;
    }

    private MarketSnapshot buildSnapshot(int itemId) {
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

    private String colorByCompare(BigDecimal value, BigDecimal base) {
        if (value == null || base == null) return "§f";
        int cmp = value.compareTo(base);
        if (cmp > 0) return "§c";
        if (cmp < 0) return "§a";
        return "§f";
    }

    private String buildChangeAmountText(BigDecimal current, BigDecimal base) {
        if (current == null || base == null || base.compareTo(BigDecimal.ZERO) <= 0) return "";
        BigDecimal change = current.subtract(base).setScale(2, RoundingMode.HALF_UP);
        String color = colorByCompare(current, base);
        String sign = change.compareTo(BigDecimal.ZERO) > 0 ? "+" : "";
        return " §7(" + color + sign + formatPrice(change) + "§7)";
    }

    private String formatSigned(BigDecimal value) {
        if (value == null) return "0.00";
        BigDecimal v = value.setScale(2, RoundingMode.HALF_UP);
        if (v.compareTo(BigDecimal.ZERO) > 0) {
            return "+" + formatPrice(v);
        }
        return formatPrice(v);
    }

    private static final List<String> SUB_COMMANDS = Arrays.asList(
        "gui", "buy", "sell", "marketbuy", "marketsell",
        "cancel", "orders", "trades", "info", "list",
        "register", "suspend", "unsuspend", "reload", "reconnectdb", "sellhand", "announce", "announcements",
        "withdraw", "warehouse"
    );

    public ExchangeCommand(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!plugin.isStorageAvailable()
                && !(args.length > 0 && ("reload".equalsIgnoreCase(args[0]) || "reconnectdb".equalsIgnoreCase(args[0])))) {
            sender.sendMessage("§4[§6§lStockExchange§4]§7:§c数据库连接失败，功能暂无法使用，请联系管理员处理！");
            return true;
        }

        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }

        String subCmd = args[0].toLowerCase();

        switch (subCmd) {
            case "gui":
                return handleGui(sender);
            case "buy":
                return handleBuy(sender, args);
            case "sell":
                return handleSell(sender, args);
            case "marketbuy":
                return handleMarketBuy(sender, args);
            case "marketsell":
                return handleMarketSell(sender, args);
            case "cancel":
                return handleCancel(sender, args);
            case "orders":
                return handleOrders(sender);
            case "trades":
                return handleTrades(sender, args);
            case "info":
                return handleInfo(sender, args);
            case "list":
                return handleList(sender);
            case "register":
                return handleRegister(sender);
            case "suspend":
                return handleSuspend(sender, args);
            case "unsuspend":
                return handleUnsuspend(sender, args);
            case "reload":
                return handleReload(sender);
            case "reconnectdb":
                return handleReconnectDb(sender);
            case "sellhand":
                return handleSellHand(sender, args);
            case "announce":
                return handleAnnounce(sender, args);
            case "announcements":
                return handleAnnouncements(sender);
            case "withdraw":
            case "warehouse":
                return handleWarehouse(sender);
            default:
                sendHelp(sender);
                return true;
        }
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage("§6===== StockExchange 帮助 =====");
        sender.sendMessage("§e/se gui §7- 打开交易GUI");
        sender.sendMessage("§e/se buy <id> <价格> <数量> §7- 买入指定品种");
        sender.sendMessage("§e/se sell <id> <价格> <数量> §7- 卖出指定品种");
        sender.sendMessage("§e/se marketbuy <id> <数量> §7- 市价买入");
        sender.sendMessage("§e/se marketsell <id> <数量> §7- 市价卖出");
        sender.sendMessage("§e/se cancel <订单ID> §7- 取消订单");
        sender.sendMessage("§e/se orders §7- 查看我的订单");
        sender.sendMessage("§e/se trades [页数] §7- 查看我的成交记录");
        sender.sendMessage("§e/se info <id> §7- 查看品种信息");
        sender.sendMessage("§e/se list §7- 列出所有上市品种");
        sender.sendMessage("§e/se sellhand §7- 出售手中物品");
        sender.sendMessage("§e/se withdraw §7- 提取仓库中的物品");
        if (sender.hasPermission("exchange.admin")) {
            sender.sendMessage("§e/se register §7- 注册手中物品为上市品种");
            sender.sendMessage("§e/se suspend <id> §7- 停牌");
            sender.sendMessage("§e/se unsuspend <id> §7- 复牌");
            sender.sendMessage("§e/se reload §7- 重载配置");
            sender.sendMessage("§e/se reconnectdb §7- 重新连接数据库");
            sender.sendMessage("§e/se announce add <内容> §7- 新增公告");
            sender.sendMessage("§e/se announce addline <ID> <内容> §7- 公告末尾追加一行");
            sender.sendMessage("§e/se announce edit <ID> <内容> §7- 编辑公告");
            sender.sendMessage("§e/se announce del <ID> §7- 删除公告");
            sender.sendMessage("§e/se announce delline <ID> §7- 删除公告最下方一行");
            sender.sendMessage("§e/se announcements §7- 查看公告列表");
        }
    }

    private boolean handleGui(CommandSender sender) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以打开GUI。");
            return true;
        }
        Player player = (Player) sender;
        ExchangeGUI.openMainMenu(plugin, player);
        return true;
    }

    private boolean handleBuy(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以执行此操作。");
            return true;
        }
        if (args.length < 4) {
            sender.sendMessage("§c用法: /se buy <品种ID> <价格> <数量>");
            return true;
        }
        Player player = (Player) sender;
        try {
            int itemId = Integer.parseInt(args[1]);
            BigDecimal price = new BigDecimal(args[2]);
            int quantity = Integer.parseInt(args[3]);
            ExchangeItem item = plugin.getItemManager().getItem(itemId);
            if (item == null) {
                sender.sendMessage("§c品种不存在。");
                return true;
            }
            String result = plugin.getOrderManager().placeBuyOrder(player, item, price, quantity);
            sender.sendMessage(result);
        } catch (NumberFormatException e) {
            sender.sendMessage("§c无效的参数。请确保品种ID为数字，价格为数字，数量为整数。");
        }
        return true;
    }

    private boolean handleSell(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以执行此操作。");
            return true;
        }
        if (args.length < 4) {
            sender.sendMessage("§c用法: /se sell <品种ID> <价格> <数量>");
            return true;
        }
        Player player = (Player) sender;
        try {
            int itemId = Integer.parseInt(args[1]);
            BigDecimal price = new BigDecimal(args[2]);
            int quantity = Integer.parseInt(args[3]);
            ExchangeItem item = plugin.getItemManager().getItem(itemId);
            if (item == null) {
                sender.sendMessage("§c品种不存在。");
                return true;
            }
            String result = plugin.getOrderManager().placeSellOrder(player, item, price, quantity);
            sender.sendMessage(result);
        } catch (NumberFormatException e) {
            sender.sendMessage("§c无效的参数。请确保品种ID为数字，价格为数字，数量为整数。");
        }
        return true;
    }

    private boolean handleMarketBuy(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以执行此操作。");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("§c用法: /se marketbuy <品种ID> <数量>");
            return true;
        }
        Player player = (Player) sender;
        try {
            int itemId = Integer.parseInt(args[1]);
            int quantity = Integer.parseInt(args[2]);
            ExchangeItem item = plugin.getItemManager().getItem(itemId);
            if (item == null) {
                sender.sendMessage("§c品种不存在。");
                return true;
            }
            String result = plugin.getOrderManager().marketBuy(player, item, quantity);
            sender.sendMessage(result);
        } catch (NumberFormatException e) {
            sender.sendMessage("§c无效的参数。");
        }
        return true;
    }

    private boolean handleMarketSell(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以执行此操作。");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("§c用法: /se marketsell <品种ID> <数量>");
            return true;
        }
        Player player = (Player) sender;
        try {
            int itemId = Integer.parseInt(args[1]);
            int quantity = Integer.parseInt(args[2]);
            ExchangeItem item = plugin.getItemManager().getItem(itemId);
            if (item == null) {
                sender.sendMessage("§c品种不存在。");
                return true;
            }
            String result = plugin.getOrderManager().marketSell(player, item, quantity);
            sender.sendMessage(result);
        } catch (NumberFormatException e) {
            sender.sendMessage("§c无效的参数。");
        }
        return true;
    }

    private boolean handleCancel(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以执行此操作。");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("§c用法: /se cancel <订单ID>");
            return true;
        }
        Player player = (Player) sender;
        try {
            int orderId = Integer.parseInt(args[1]);
            String result = plugin.getOrderManager().cancelOrder(player, orderId);
            sender.sendMessage(result);
        } catch (NumberFormatException e) {
            sender.sendMessage("§c无效的订单ID。");
        }
        return true;
    }

    private boolean handleOrders(CommandSender sender) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以执行此操作。");
            return true;
        }
        Player player = (Player) sender;
        List<Order> orders = plugin.getOrderManager().getPlayerOrders(player.getUniqueId().toString());

        if (orders.isEmpty()) {
            sender.sendMessage("§7你没有订单。");
            return true;
        }

        sender.sendMessage("§6===== 我的订单 =====");
        for (Order order : orders) {
            ExchangeItem item = plugin.getItemManager().getItem(order.getItemId());
            String itemName = item != null ? item.getDisplayName() : "ID:" + order.getItemId();
            String typeColor = order.getOrderType() == Order.OrderType.BUY ? "§c" : "§a";
            String statusColor = getStatusColor(order.getStatus());
            sender.sendMessage(String.format(
                "§7#%d %s%s §7| %s §7| %s | 单价: %.2f | %d/%d | 剩余: %d",
                order.getId(), typeColor, order.getOrderType().name(),
                itemName, statusColor + order.getStatus().name(),
                order.getPrice(), order.getFilledQty(), order.getQuantity(),
                order.getRemainingQty()
            ));
        }
        return true;
    }

    private boolean handleTrades(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以执行此操作。");
            return true;
        }
        Player player = (Player) sender;
        int page = 1;
        if (args.length >= 2) {
            try {
                page = Integer.parseInt(args[1]);
            } catch (NumberFormatException ignored) {}
        }

        List<Trade> trades = plugin.getTradeManager().getPlayerTrades(player.getUniqueId().toString(), page);

        if (trades.isEmpty()) {
            sender.sendMessage("§7没有成交记录。");
            return true;
        }

        sender.sendMessage("§6===== 成交记录 (第" + page + "页) =====");
        for (Trade trade : trades) {
            ExchangeItem item = plugin.getItemManager().getItem(trade.getItemId());
            String itemName = item != null ? item.getDisplayName() : "ID:" + trade.getItemId();
            String role = trade.getBuyerUuid().equals(player.getUniqueId().toString()) ? "§c买入" : "§a卖出";
            sender.sendMessage(String.format(
                "§7#%d %s §7| %s | 单价: %.2f | 数量: %d | 总额: %.2f | 手续费: %.2f",
                trade.getId(), role, itemName,
                trade.getPrice(), trade.getQuantity(), trade.getTotalAmount(),
                trade.getBuyerUuid().equals(player.getUniqueId().toString()) ? trade.getBuyerFee() : trade.getSellerFee()
            ));
        }
        return true;
    }

    // Bug 7: /exchange info display without player ID, formatted like #5 (buy5/sell5)
    private boolean handleInfo(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("§c用法: /se info <品种ID>");
            return true;
        }
        try {
            int itemId = Integer.parseInt(args[1]);
            ExchangeItem item = plugin.getItemManager().getItem(itemId);
            if (item == null) {
                sender.sendMessage("§c品种不存在。");
                return true;
            }

            ItemStatus status = plugin.getItemManager().getItemStatus(itemId);
            Trade lastTrade = plugin.getTradeManager().getLastTrade(itemId);
            MarketSnapshot snap = buildSnapshot(itemId);

            sender.sendMessage("§6===== 品种信息 #" + itemId + " =====");
            sender.sendMessage("§7名称: §f" + item.getDisplayName());
            sender.sendMessage("§7材质: §f" + item.getMaterial());
            if (status != null) {
                String suspendStatus = status.isSuspended() ? "§c停牌" : "§a正常";
                sender.sendMessage("§7状态: " + suspendStatus);
                BigDecimal reference = snap.yesterdayClose;
                String currentColor = colorByCompare(snap.currentPrice, reference);
                BigDecimal change = snap.currentPrice.subtract(reference).setScale(2, RoundingMode.HALF_UP);
                sender.sendMessage("§7现价: " + currentColor + formatPrice(snap.currentPrice) + "§7(" + currentColor + formatSigned(change) + "§7)");
                sender.sendMessage("§7昨收: §f" + formatPrice(snap.yesterdayClose));
                sender.sendMessage("§7今开: " + colorByCompare(snap.todayOpen, reference) + formatPrice(snap.todayOpen));
                sender.sendMessage("§7最高: " + colorByCompare(snap.high, reference) + formatPrice(snap.high));
                sender.sendMessage("§7最低: " + colorByCompare(snap.low, reference) + formatPrice(snap.low));
                sender.sendMessage("§7成交量: §f" + status.getVolumeToday());
            } else {
                BigDecimal reference = snap.yesterdayClose;
                String currentColor = colorByCompare(snap.currentPrice, reference);
                BigDecimal change = snap.currentPrice.subtract(reference).setScale(2, RoundingMode.HALF_UP);
                sender.sendMessage("§7现价: " + currentColor + formatPrice(snap.currentPrice) + "§7(" + currentColor + formatSigned(change) + "§7)");
                sender.sendMessage("§7昨收: §f" + formatPrice(snap.yesterdayClose));
                sender.sendMessage("§7今开: " + colorByCompare(snap.todayOpen, reference) + formatPrice(snap.todayOpen));
                sender.sendMessage("§7最高: " + colorByCompare(snap.high, reference) + formatPrice(snap.high));
                sender.sendMessage("§7最低: " + colorByCompare(snap.low, reference) + formatPrice(snap.low));
            }

            if (snap.yesterdayClose.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal percent = snap.currentPrice
                        .divide(snap.yesterdayClose, 6, RoundingMode.HALF_UP)
                        .subtract(BigDecimal.ONE)
                        .multiply(BigDecimal.valueOf(100))
                        .setScale(2, RoundingMode.HALF_UP);
                String color = colorByCompare(snap.currentPrice, snap.yesterdayClose);
                sender.sendMessage("§7涨跌幅: " + color + formatSigned(percent) + "%");
            } else {
                sender.sendMessage("§7涨跌幅: §f0.00%");
            }
            if (lastTrade != null) {
                String priceColor = colorByCompare(lastTrade.getPrice(), snap.yesterdayClose);
                sender.sendMessage("§7最新成交: " + priceColor + "单价 " + formatPrice(lastTrade.getPrice()) + " x " + lastTrade.getQuantity());
            }

            // Bug 7: Show buy/sell 10档 without player ID, formatted like #5
            List<OrderManager.PriceLevel> buyLevels = plugin.getOrderManager().getAggregatedPriceLevels(itemId, Order.OrderType.BUY);
            List<OrderManager.PriceLevel> sellLevels = plugin.getOrderManager().getAggregatedPriceLevels(itemId, Order.OrderType.SELL);

            sender.sendMessage("");
            sender.sendMessage("§6买卖十档：");
            // Sell orders: sell10 (highest) to sell1 (lowest)
            if (!sellLevels.isEmpty()) {
                int sellCount = Math.min(sellLevels.size(), 10);
                for (int i = sellCount - 1; i >= 0; i--) {
                    OrderManager.PriceLevel o = sellLevels.get(i);
                    int level = i + 1;
                    sender.sendMessage("§c卖" + level + " " + formatPrice(o.getPrice()) + "元 " + o.getTotalQuantity() + "个");
                }
            }
            sender.sendMessage("§7------------------");
            // Buy orders: buy1 (highest) to buy10 (lowest)
            if (!buyLevels.isEmpty()) {
                int buyCount = Math.min(buyLevels.size(), 10);
                for (int i = 0; i < buyCount; i++) {
                    OrderManager.PriceLevel o = buyLevels.get(i);
                    int level = i + 1;
                    sender.sendMessage("§a买" + level + " " + formatPrice(o.getPrice()) + "元 " + o.getTotalQuantity() + "个");
                }
            }
        } catch (NumberFormatException e) {
            sender.sendMessage("§c无效的品种ID。");
        }
        return true;
    }

    private boolean handleList(CommandSender sender) {
        List<ExchangeItem> items = plugin.getItemManager().getAllItems();
        if (items.isEmpty()) {
            sender.sendMessage("§7没有已上市的品种。");
            return true;
        }

        sender.sendMessage("§6===== 上市品种列表 =====");
        for (ExchangeItem item : items) {
            ItemStatus status = plugin.getItemManager().getItemStatus(item.getId());
            String suspendMark = (status != null && status.isSuspended()) ? " §c[停牌]" : "";
            Trade lastTrade = plugin.getTradeManager().getLastTrade(item.getId());
            String priceStr = lastTrade != null ? "§c" + formatPrice(lastTrade.getPrice()) : "§7暂无";
            sender.sendMessage(String.format(
                "§7#%d §f%s §7- %s%s §7| 最新: %s",
                item.getId(), item.getDisplayName(), item.getMaterial(),
                suspendMark, priceStr
            ));
        }
        return true;
    }

    private boolean handleRegister(CommandSender sender) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以执行此操作。");
            return true;
        }
        if (!sender.hasPermission("exchange.admin")) {
            sender.sendMessage("§c你没有权限执行此操作。");
            return true;
        }
        Player player = (Player) sender;
        ItemStack item = player.getInventory().getItemInMainHand();
        if (item == null || item.getType() == org.bukkit.Material.AIR) {
            sender.sendMessage("§c请手持要注册的物品。");
            return true;
        }

        ExchangeItem exchangeItem = plugin.getItemManager().registerItem(item);
        if (exchangeItem != null) {
            sender.sendMessage("§a品种注册成功！ID: " + exchangeItem.getId() + ", 名称: " + exchangeItem.getDisplayName());
        } else {
            sender.sendMessage("§c注册失败。");
        }
        return true;
    }

    private boolean handleSuspend(CommandSender sender, String[] args) {
        if (!sender.hasPermission("exchange.admin")) {
            sender.sendMessage("§c你没有权限执行此操作。");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("§c用法: /se suspend <品种ID>");
            return true;
        }
        try {
            int itemId = Integer.parseInt(args[1]);
            ItemStatus status = plugin.getItemManager().getItemStatus(itemId);
            if (status == null) {
                sender.sendMessage("§c品种不存在。");
                return true;
            }
            status.setSuspended(true);
            plugin.getItemManager().updateItemStatus(status);
            sender.sendMessage("§a品种 #" + itemId + " 已停牌。");
        } catch (NumberFormatException e) {
            sender.sendMessage("§c无效的品种ID。");
        }
        return true;
    }

    private boolean handleUnsuspend(CommandSender sender, String[] args) {
        if (!sender.hasPermission("exchange.admin")) {
            sender.sendMessage("§c你没有权限执行此操作。");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("§c用法: /se unsuspend <品种ID>");
            return true;
        }
        try {
            int itemId = Integer.parseInt(args[1]);
            ItemStatus status = plugin.getItemManager().getItemStatus(itemId);
            if (status == null) {
                sender.sendMessage("§c品种不存在。");
                return true;
            }
            status.setSuspended(false);
            plugin.getItemManager().updateItemStatus(status);
            sender.sendMessage("§a品种 #" + itemId + " 已复牌。");
        } catch (NumberFormatException e) {
            sender.sendMessage("§c无效的品种ID。");
        }
        return true;
    }

    private boolean handleReload(CommandSender sender) {
        if (!sender.hasPermission("exchange.admin")) {
            sender.sendMessage("§c你没有权限执行此操作。");
            return true;
        }
        plugin.loadConfigValues();
        boolean ok = plugin.reconnectStorage();
        if (ok) {
            sender.sendMessage("§a配置已重载，数据库连接已恢复。");
        } else {
            sender.sendMessage("§e配置已重载，但数据库重连失败，请检查控制台日志。");
        }
        return true;
    }

    private boolean handleReconnectDb(CommandSender sender) {
        if (!sender.hasPermission("exchange.admin")) {
            sender.sendMessage("§c你没有权限执行此操作。");
            return true;
        }
        boolean ok = plugin.reconnectStorage();
        if (ok) {
            sender.sendMessage("§a数据库重连成功，功能已恢复。");
        } else {
            sender.sendMessage("§c数据库重连失败，请检查配置与控制台日志。");
        }
        return true;
    }

    // /se sellhand <价格> <数量> : use hand item as品种, one-shot like /se sell
    private boolean handleSellHand(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以执行此操作。");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("§c用法: /se sellhand <价格> <数量>");
            return true;
        }
        Player player = (Player) sender;
        ItemStack handItem = player.getInventory().getItemInMainHand();
        if (handItem == null || handItem.getType() == org.bukkit.Material.AIR) {
            sender.sendMessage("§c请手持要出售的物品。");
            return true;
        }

        // Find matching exchange item
        String material = handItem.getType().name();
        String nbtHash = ItemSerializer.calculateNbtHash(handItem);
        ExchangeItem exchangeItem = plugin.getStorageManager().getExchangeItemByHash(material, nbtHash);

        if (exchangeItem == null) {
            sender.sendMessage("§c该物品不是上市品种。");
            return true;
        }

        try {
            BigDecimal price = new BigDecimal(args[1]);
            int quantity = Integer.parseInt(args[2]);
            String result = plugin.getOrderManager().placeSellOrder(player, exchangeItem, price, quantity);
            sender.sendMessage(result);
        } catch (NumberFormatException e) {
            sender.sendMessage("§c无效的参数。请确保价格为数字，数量为整数。");
        }
        return true;
    }

    private boolean handleAnnounce(CommandSender sender, String[] args) {
        if (!sender.hasPermission("exchange.admin")) {
            sender.sendMessage("§c你没有权限执行此操作。");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("§c用法: /se announce <add|edit|del> ...");
            return true;
        }

        String action = args[1].toLowerCase();
        switch (action) {
            case "add": {
                String content = String.join(" ", Arrays.copyOfRange(args, 2, args.length)).trim();
                if (content.isEmpty()) {
                    sender.sendMessage("§c用法: /se announce add <内容>");
                    return true;
                }
                int id = plugin.addAnnouncement(content);
                sender.sendMessage("§a公告已创建，ID: " + id);
                break;
            }
            case "addline": {
                if (args.length < 4) {
                    sender.sendMessage("§c用法: /se announce addline <ID> <内容>");
                    return true;
                }
                try {
                    int id = Integer.parseInt(args[2]);
                    String content = String.join(" ", Arrays.copyOfRange(args, 3, args.length)).trim();
                    if (content.isEmpty()) {
                        sender.sendMessage("§c内容不能为空。");
                        return true;
                    }
                    List<String> anns = plugin.getAnnouncements();
                    if (id <= 0 || id > anns.size()) {
                        sender.sendMessage("§c公告ID不存在: " + id);
                        return true;
                    }
                    String updated = anns.get(id - 1) + "\n" + content;
                    plugin.editAnnouncement(id, updated);
                    sender.sendMessage("§a公告 #" + id + " 已追加一行。");
                } catch (NumberFormatException e) {
                    sender.sendMessage("§c公告ID必须是数字。");
                }
                break;
            }
            case "delline":
            case "popline": {
                if (args.length < 3) {
                    sender.sendMessage("§c用法: /se announce delline <ID>");
                    return true;
                }
                try {
                    int id = Integer.parseInt(args[2]);
                    List<String> anns = plugin.getAnnouncements();
                    if (id <= 0 || id > anns.size()) {
                        sender.sendMessage("§c公告ID不存在: " + id);
                        return true;
                    }
                    String old = anns.get(id - 1);
                    String[] lines = old.split("\\n");
                    if (lines.length <= 1) {
                        sender.sendMessage("§c该公告只有一行，无法再删除最下方一行。");
                        return true;
                    }
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < lines.length - 1; i++) {
                        if (i > 0) sb.append("\n");
                        sb.append(lines[i]);
                    }
                    plugin.editAnnouncement(id, sb.toString());
                    sender.sendMessage("§a公告 #" + id + " 已删除最下方一行。");
                } catch (NumberFormatException e) {
                    sender.sendMessage("§c公告ID必须是数字。");
                }
                break;
            }
            case "edit": {
                if (args.length < 4) {
                    sender.sendMessage("§c用法: /se announce edit <ID> <内容>");
                    return true;
                }
                try {
                    int id = Integer.parseInt(args[2]);
                    String content = String.join(" ", Arrays.copyOfRange(args, 3, args.length)).trim();
                    if (content.isEmpty()) {
                        sender.sendMessage("§c内容不能为空。");
                        return true;
                    }
                    if (plugin.editAnnouncement(id, content)) {
                        sender.sendMessage("§a公告 #" + id + " 已更新。");
                    } else {
                        sender.sendMessage("§c公告ID不存在: " + id);
                    }
                } catch (NumberFormatException e) {
                    sender.sendMessage("§c公告ID必须是数字。");
                }
                break;
            }
            case "del":
            case "delete":
            case "remove": {
                try {
                    int id = Integer.parseInt(args[2]);
                    if (plugin.deleteAnnouncement(id)) {
                        sender.sendMessage("§a公告 #" + id + " 已删除。");
                    } else {
                        sender.sendMessage("§c公告ID不存在: " + id);
                    }
                } catch (NumberFormatException e) {
                    sender.sendMessage("§c公告ID必须是数字。");
                }
                break;
            }
            default:
                sender.sendMessage("§c用法: /se announce <add|addline|edit|del|delline> ...");
                break;
        }
        return true;
    }

    private boolean handleAnnouncements(CommandSender sender) {
        List<String> announcements = plugin.getAnnouncements();
        if (announcements.isEmpty()) {
            sender.sendMessage("§7当前没有公告。");
            return true;
        }
        sender.sendMessage("§6===== 公告列表 =====");
        for (int i = 0; i < announcements.size(); i++) {
            sender.sendMessage("§e#" + (i + 1) + " §f" + announcements.get(i));
        }
        return true;
    }

    // Bug 8: Warehouse withdraw command
    private boolean handleWarehouse(CommandSender sender) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("§c只有玩家可以执行此操作。");
            return true;
        }
        Player player = (Player) sender;
        ExchangeGUI.openWarehouse(plugin, player);
        return true;
    }

    private String getStatusColor(Order.OrderStatus status) {
        switch (status) {
            case OPEN: return "§a";
            case PARTIAL: return "§e";
            case CLOSED: return "§7";
            case CANCELLED: return "§c";
            default: return "§f";
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String partial = args[0].toLowerCase();
            return SUB_COMMANDS.stream()
                    .filter(cmd -> cmd.startsWith(partial))
                    .collect(Collectors.toList());
        }
        return new ArrayList<>();
    }
}