package com.github.exchange.storage;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * File-based storage using YAML files.
 * Bug 4: Orders and trades are stored per-item (one file per item).
 * Bug 8: Warehouse supports both items and money.
 * Structure:
 *   plugins/StockExchange/items/     - one YAML per item (1.yml, 2.yml, ...)
 *   plugins/StockExchange/orders/    - one YAML per item (item_1.yml, item_2.yml, ...)
 *   plugins/StockExchange/trades/    - one YAML per item (item_1.yml, item_2.yml, ...)
 *   plugins/StockExchange/escrow.yml - all escrow entries
 *   plugins/StockExchange/status.yml - all item statuses
 *   plugins/StockExchange/ids.yml    - ID counters
 *   plugins/StockExchange/warehouse/ - warehouse items for offline players
 *   plugins/StockExchange/moneywarehouse.yml - warehouse money for offline players
 */
public class FileStorageManager implements StorageManager {

    private final StockExchangePlugin plugin;
    private final File dataFolder;
    private final File itemsFolder;
    private final File tradesFolder;
    private final File ordersFolder;
    private final File warehouseFolder;

    // In-memory caches for fast access
    private final Map<Integer, ExchangeItem> itemCache = new ConcurrentHashMap<>();
    private final Map<Integer, Order> orderCache = new ConcurrentHashMap<>();
    private final Map<Integer, Trade> tradeCache = new ConcurrentHashMap<>();
    private final Map<String, EscrowEntry> escrowCache = new ConcurrentHashMap<>(); // key: "orderId_assetType"
    private final Map<Integer, ItemStatus> statusCache = new ConcurrentHashMap<>();
    private final Map<String, Integer> warehouseCache = new ConcurrentHashMap<>(); // key: itemBase64 -> quantity
    private final Map<String, BigDecimal> moneyWarehouseCache = new ConcurrentHashMap<>(); // Bug 8: key: playerUuid -> amount

    // ID counters
    private final AtomicInteger nextItemId = new AtomicInteger(1);
    private final AtomicInteger nextOrderId = new AtomicInteger(1);
    private final AtomicInteger nextTradeId = new AtomicInteger(1);

    public FileStorageManager(StockExchangePlugin plugin) {
        this.plugin = plugin;
        this.dataFolder = plugin.getDataFolder();
        this.itemsFolder = new File(dataFolder, "items");
        this.tradesFolder = new File(dataFolder, "trades");
        this.ordersFolder = new File(dataFolder, "orders");
        this.warehouseFolder = new File(dataFolder, "warehouse");
    }

    public void init() {
        if (!dataFolder.exists()) dataFolder.mkdirs();
        if (!itemsFolder.exists()) itemsFolder.mkdirs();
        if (!tradesFolder.exists()) tradesFolder.mkdirs();
        if (!ordersFolder.exists()) ordersFolder.mkdirs();
        if (!warehouseFolder.exists()) warehouseFolder.mkdirs();

        // Load ID counters
        loadIdCounters();

        // Load all data into memory
        loadAllItems();
        loadAllOrders();
        loadAllTrades();
        loadAllEscrow();
        loadAllStatuses();
        loadAllWarehouse();
        loadAllMoneyWarehouse(); // Bug 8

        plugin.getLogger().info("File storage initialized. Items: " + itemCache.size() +
                ", Orders: " + orderCache.size() + ", Trades: " + tradeCache.size());
    }

    public void shutdown() {
        // Save ID counters
        saveIdCounters();
        // All data is saved on write, so no need to save everything here
    }

    // ==================== ID Counters ====================

    private void loadIdCounters() {
        File file = new File(dataFolder, "ids.yml");
        if (file.exists()) {
            FileConfiguration config = YamlConfiguration.loadConfiguration(file);
            nextItemId.set(config.getInt("next_item_id", 1));
            nextOrderId.set(config.getInt("next_order_id", 1));
            nextTradeId.set(config.getInt("next_trade_id", 1));
        }
    }

    private void saveIdCounters() {
        File file = new File(dataFolder, "ids.yml");
        FileConfiguration config = new YamlConfiguration();
        config.set("next_item_id", nextItemId.get());
        config.set("next_order_id", nextOrderId.get());
        config.set("next_trade_id", nextTradeId.get());
        try {
            config.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Failed to save ID counters: " + e.getMessage());
        }
    }

    // ==================== ExchangeItem ====================

    private void loadAllItems() {
        File[] files = itemsFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) return;

        int maxId = 0;
        for (File file : files) {
            FileConfiguration config = YamlConfiguration.loadConfiguration(file);
            ExchangeItem item = new ExchangeItem(
                config.getInt("id"),
                config.getString("material"),
                config.getString("nbt_hash"),
                config.getString("item_base64"),
                config.getString("display_name"),
                null // createdAt not needed for runtime
            );
            item.setItemName(config.getString("item_name", item.getDisplayName()));
            item.setItemLore(config.getString("item_lore", ""));
            itemCache.put(item.getId(), item);
            if (item.getId() > maxId) maxId = item.getId();
        }
        if (maxId >= nextItemId.get()) {
            nextItemId.set(maxId + 1);
        }
    }

    public int insertExchangeItem(ExchangeItem item) {
        int id = nextItemId.getAndIncrement();
        item.setId(id);
        itemCache.put(id, item);
        saveExchangeItem(item);
        saveIdCounters();
        return id;
    }

    private void saveExchangeItem(ExchangeItem item) {
        File file = new File(itemsFolder, item.getId() + ".yml");
        FileConfiguration config = new YamlConfiguration();
        config.set("id", item.getId());
        config.set("material", item.getMaterial());
        config.set("nbt_hash", item.getNbtHash());
        config.set("item_base64", item.getItemBase64());
        config.set("display_name", item.getDisplayName());
        config.set("item_name", item.getItemName() != null ? item.getItemName() : item.getDisplayName());
        config.set("item_lore", item.getItemLore() != null ? item.getItemLore() : "");
        try {
            config.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Failed to save item " + item.getId() + ": " + e.getMessage());
        }
    }

    public ExchangeItem getExchangeItem(int id) {
        return itemCache.get(id);
    }

    public ExchangeItem getExchangeItemByHash(String material, String nbtHash) {
        for (ExchangeItem item : itemCache.values()) {
            if (item.getMaterial().equals(material) && item.getNbtHash().equals(nbtHash)) {
                return item;
            }
        }
        return null;
    }

    public List<ExchangeItem> getAllExchangeItems() {
        List<ExchangeItem> items = new ArrayList<>(itemCache.values());
        items.sort(Comparator.comparingInt(ExchangeItem::getId));
        return items;
    }

    // ==================== Order (Bug 4: per-item files) ====================

    private void loadAllOrders() {
        File[] files = ordersFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) return;

        int maxId = 0;
        for (File file : files) {
            FileConfiguration config = YamlConfiguration.loadConfiguration(file);
            for (String key : config.getKeys(false)) {
                ConfigurationSection sec = config.getConfigurationSection(key);
                if (sec == null) continue;
                Order order = new Order(
                    sec.getInt("id"),
                    Order.OrderType.valueOf(sec.getString("order_type")),
                    sec.getInt("item_id"),
                    sec.getString("player_uuid"),
                    new BigDecimal(sec.getString("price")),
                    sec.getInt("quantity"),
                    sec.getInt("filled_qty"),
                    Order.OrderStatus.valueOf(sec.getString("status")),
                    new Timestamp(sec.getLong("created_at")),
                    new Timestamp(sec.getLong("updated_at"))
                );
                order.setPlayerName(sec.getString("player_name", ""));
                orderCache.put(order.getId(), order);
                if (order.getId() > maxId) maxId = order.getId();
            }
        }
        if (maxId >= nextOrderId.get()) {
            nextOrderId.set(maxId + 1);
        }
    }

    public int insertOrder(Order order) {
        int id = nextOrderId.getAndIncrement();
        order.setId(id);
        if (order.getCreatedAt() == null) order.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        if (order.getUpdatedAt() == null) order.setUpdatedAt(new Timestamp(System.currentTimeMillis()));
        orderCache.put(id, order);
        saveOrdersForItem(order.getItemId());
        saveIdCounters();
        return id;
    }

    public void updateOrder(Order order) {
        order.setUpdatedAt(new Timestamp(System.currentTimeMillis()));
        orderCache.put(order.getId(), order);
        saveOrdersForItem(order.getItemId());
    }

    // Bug 4: Save orders per item
    private void saveOrdersForItem(int itemId) {
        File file = new File(ordersFolder, "item_" + itemId + ".yml");
        FileConfiguration config = new YamlConfiguration();
        int count = 0;
        for (Order order : orderCache.values()) {
            if (order.getItemId() != itemId) continue;
            String key = String.valueOf(order.getId());
            config.set(key + ".id", order.getId());
            config.set(key + ".order_type", order.getOrderType().name());
            config.set(key + ".item_id", order.getItemId());
            config.set(key + ".player_uuid", order.getPlayerUuid());
            config.set(key + ".player_name", order.getPlayerName() != null ? order.getPlayerName() : "");
            config.set(key + ".price", order.getPrice().toString());
            config.set(key + ".quantity", order.getQuantity());
            config.set(key + ".filled_qty", order.getFilledQty());
            config.set(key + ".status", order.getStatus().name());
            config.set(key + ".created_at", order.getCreatedAt().getTime());
            config.set(key + ".updated_at", order.getUpdatedAt().getTime());
            count++;
        }
        try {
            if (count > 0) {
                config.save(file);
            } else if (file.exists()) {
                file.delete();
            }
        } catch (IOException e) {
            plugin.getLogger().severe("Failed to save orders for item " + itemId + ": " + e.getMessage());
        }
    }

    public Order getOrder(int id) {
        return orderCache.get(id);
    }

    public List<Order> getActiveOrdersByItem(int itemId, Order.OrderType orderType) {
        List<Order> result = new ArrayList<>();
        for (Order order : orderCache.values()) {
            if (order.getItemId() == itemId && order.getOrderType() == orderType && order.isActive()) {
                result.add(order);
            }
        }
        // Price priority, then time priority (earlier first)
        if (orderType == Order.OrderType.BUY) {
            result.sort((a, b) -> {
                int cmp = b.getPrice().compareTo(a.getPrice());
                if (cmp != 0) return cmp;
                cmp = Long.compare(a.getCreatedAt().getTime(), b.getCreatedAt().getTime());
                if (cmp != 0) return cmp;
                return Integer.compare(a.getId(), b.getId());
            });
        } else {
            result.sort((a, b) -> {
                int cmp = a.getPrice().compareTo(b.getPrice());
                if (cmp != 0) return cmp;
                cmp = Long.compare(a.getCreatedAt().getTime(), b.getCreatedAt().getTime());
                if (cmp != 0) return cmp;
                return Integer.compare(a.getId(), b.getId());
            });
        }
        return result;
    }

    public List<Order> getOrdersByPlayer(String playerUuid) {
        List<Order> result = new ArrayList<>();
        for (Order order : orderCache.values()) {
            if (order.getPlayerUuid().equals(playerUuid)) {
                result.add(order);
            }
        }
        result.sort((a, b) -> Long.compare(b.getCreatedAt().getTime(), a.getCreatedAt().getTime()));
        return result;
    }

    // ==================== Trade (Bug 4: per-item files) ====================

    private void loadAllTrades() {
        File[] files = tradesFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) return;

        int maxId = 0;
        for (File file : files) {
            FileConfiguration config = YamlConfiguration.loadConfiguration(file);
            for (String key : config.getKeys(false)) {
                ConfigurationSection sec = config.getConfigurationSection(key);
                if (sec == null) continue;
                Trade trade = new Trade(
                    sec.getInt("id"),
                    sec.getInt("item_id"),
                    sec.getString("buyer_uuid"),
                    sec.getString("seller_uuid"),
                    new BigDecimal(sec.getString("price")),
                    sec.getInt("quantity"),
                    new BigDecimal(sec.getString("total_amount")),
                    new BigDecimal(sec.getString("buyer_fee")),
                    new BigDecimal(sec.getString("seller_fee")),
                    sec.getInt("buy_order_id"),
                    sec.getInt("sell_order_id"),
                    new Timestamp(sec.getLong("traded_at"))
                );
                tradeCache.put(trade.getId(), trade);
                if (trade.getId() > maxId) maxId = trade.getId();
            }
        }
        if (maxId >= nextTradeId.get()) {
            nextTradeId.set(maxId + 1);
        }
    }

    public int insertTrade(Trade trade) {
        int id = nextTradeId.getAndIncrement();
        trade.setId(id);
        if (trade.getTradedAt() == null) trade.setTradedAt(new Timestamp(System.currentTimeMillis()));
        tradeCache.put(id, trade);
        saveTradesForItem(trade.getItemId());
        saveIdCounters();
        return id;
    }

    // Bug 4: Save trades per item
    private void saveTradesForItem(int itemId) {
        File file = new File(tradesFolder, "item_" + itemId + ".yml");
        FileConfiguration config = new YamlConfiguration();
        int count = 0;
        for (Trade trade : tradeCache.values()) {
            if (trade.getItemId() != itemId) continue;
            String key = String.valueOf(trade.getId());
            config.set(key + ".id", trade.getId());
            config.set(key + ".item_id", trade.getItemId());
            config.set(key + ".buyer_uuid", trade.getBuyerUuid());
            config.set(key + ".seller_uuid", trade.getSellerUuid());
            config.set(key + ".price", trade.getPrice().toString());
            config.set(key + ".quantity", trade.getQuantity());
            config.set(key + ".total_amount", trade.getTotalAmount().toString());
            config.set(key + ".buyer_fee", trade.getBuyerFee().toString());
            config.set(key + ".seller_fee", trade.getSellerFee().toString());
            config.set(key + ".buy_order_id", trade.getBuyOrderId());
            config.set(key + ".sell_order_id", trade.getSellOrderId());
            config.set(key + ".traded_at", trade.getTradedAt().getTime());
            count++;
        }
        try {
            if (count > 0) {
                config.save(file);
            } else if (file.exists()) {
                file.delete();
            }
        } catch (IOException e) {
            plugin.getLogger().severe("Failed to save trades for item " + itemId + ": " + e.getMessage());
        }
    }

    public List<Trade> getTradesByPlayer(String playerUuid, int limit, int offset) {
        List<Trade> result = new ArrayList<>();
        for (Trade trade : tradeCache.values()) {
            if (trade.getBuyerUuid().equals(playerUuid) || trade.getSellerUuid().equals(playerUuid)) {
                result.add(trade);
            }
        }
        result.sort((a, b) -> Long.compare(b.getTradedAt().getTime(), a.getTradedAt().getTime()));
        
        int fromIndex = Math.min(offset, result.size());
        int toIndex = Math.min(offset + limit, result.size());
        if (fromIndex >= toIndex) return new ArrayList<>();
        return result.subList(fromIndex, toIndex);
    }

    public List<Trade> getTradesByItem(int itemId, int limit) {
        List<Trade> result = new ArrayList<>();
        for (Trade trade : tradeCache.values()) {
            if (trade.getItemId() == itemId) {
                result.add(trade);
            }
        }
        result.sort((a, b) -> Long.compare(b.getTradedAt().getTime(), a.getTradedAt().getTime()));
        if (result.size() > limit) {
            return result.subList(0, limit);
        }
        return result;
    }

    public Trade getLastTrade(int itemId) {
        Trade last = null;
        for (Trade trade : tradeCache.values()) {
            if (trade.getItemId() == itemId) {
                if (last == null || trade.getTradedAt().after(last.getTradedAt())) {
                    last = trade;
                }
            }
        }
        return last;
    }

    @Override
    public Trade getFirstTradeOfDate(int itemId, LocalDate date) {
        if (date == null) return null;
        Trade first = null;
        ZoneId zone = ZoneId.systemDefault();
        for (Trade trade : tradeCache.values()) {
            if (trade.getItemId() != itemId || trade.getTradedAt() == null) continue;
            LocalDate tradeDate = Instant.ofEpochMilli(trade.getTradedAt().getTime()).atZone(zone).toLocalDate();
            if (!date.equals(tradeDate)) continue;
            if (first == null || trade.getTradedAt().before(first.getTradedAt())) {
                first = trade;
            }
        }
        return first;
    }

    @Override
    public Trade getLastTradeOfDate(int itemId, LocalDate date) {
        if (date == null) return null;
        Trade last = null;
        ZoneId zone = ZoneId.systemDefault();
        for (Trade trade : tradeCache.values()) {
            if (trade.getItemId() != itemId || trade.getTradedAt() == null) continue;
            LocalDate tradeDate = Instant.ofEpochMilli(trade.getTradedAt().getTime()).atZone(zone).toLocalDate();
            if (!date.equals(tradeDate)) continue;
            if (last == null || trade.getTradedAt().after(last.getTradedAt())) {
                last = trade;
            }
        }
        return last;
    }

    // ==================== Escrow ====================

    private void loadAllEscrow() {
        File file = new File(dataFolder, "escrow.yml");
        if (!file.exists()) return;

        FileConfiguration config = YamlConfiguration.loadConfiguration(file);
        for (String key : config.getKeys(false)) {
            ConfigurationSection sec = config.getConfigurationSection(key);
            if (sec == null) continue;
            EscrowEntry entry = new EscrowEntry(
                sec.getInt("order_id"),
                sec.getString("player_uuid"),
                EscrowEntry.AssetType.valueOf(sec.getString("asset_type")),
                sec.contains("amount") ? new BigDecimal(sec.getString("amount")) : BigDecimal.ZERO,
                sec.getString("item_base64"),
                sec.getInt("quantity")
            );
            escrowCache.put(escrowKey(entry.getOrderId(), entry.getAssetType()), entry);
        }
    }

    private String escrowKey(int orderId, EscrowEntry.AssetType type) {
        return orderId + "_" + type.name();
    }

    public void insertEscrow(EscrowEntry entry) {
        escrowCache.put(escrowKey(entry.getOrderId(), entry.getAssetType()), entry);
        saveAllEscrow();
    }

    public EscrowEntry getEscrow(int orderId, EscrowEntry.AssetType assetType) {
        return escrowCache.get(escrowKey(orderId, assetType));
    }

    public void deleteEscrow(int orderId, EscrowEntry.AssetType assetType) {
        escrowCache.remove(escrowKey(orderId, assetType));
        saveAllEscrow();
    }

    private void saveAllEscrow() {
        File file = new File(dataFolder, "escrow.yml");
        FileConfiguration config = new YamlConfiguration();
        for (EscrowEntry entry : escrowCache.values()) {
            String key = escrowKey(entry.getOrderId(), entry.getAssetType());
            config.set(key + ".order_id", entry.getOrderId());
            config.set(key + ".player_uuid", entry.getPlayerUuid());
            config.set(key + ".asset_type", entry.getAssetType().name());
            config.set(key + ".amount", entry.getAmount() != null ? entry.getAmount().toString() : "0");
            config.set(key + ".item_base64", entry.getItemBase64());
            config.set(key + ".quantity", entry.getQuantity());
        }
        try {
            config.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Failed to save escrow: " + e.getMessage());
        }
    }

    // ==================== ItemStatus ====================

    private void loadAllStatuses() {
        File file = new File(dataFolder, "status.yml");
        if (!file.exists()) return;

        FileConfiguration config = YamlConfiguration.loadConfiguration(file);
        for (String key : config.getKeys(false)) {
            ConfigurationSection sec = config.getConfigurationSection(key);
            if (sec == null) continue;
            ItemStatus status = new ItemStatus(
                sec.getInt("item_id"),
                sec.getBoolean("is_suspended"),
                new BigDecimal(sec.getString("last_close")),
                new BigDecimal(sec.getString("last_open")),
                new BigDecimal(sec.getString("high_today")),
                new BigDecimal(sec.getString("low_today")),
                sec.getInt("volume_today")
            );
            statusCache.put(status.getItemId(), status);
        }
    }

    public void upsertItemStatus(ItemStatus status) {
        statusCache.put(status.getItemId(), status);
        saveAllStatuses();
    }

    public ItemStatus getItemStatus(int itemId) {
        return statusCache.get(itemId);
    }

    private void saveAllStatuses() {
        File file = new File(dataFolder, "status.yml");
        FileConfiguration config = new YamlConfiguration();
        for (ItemStatus status : statusCache.values()) {
            String key = String.valueOf(status.getItemId());
            config.set(key + ".item_id", status.getItemId());
            config.set(key + ".is_suspended", status.isSuspended());
            config.set(key + ".last_close", status.getLastClose() != null ? status.getLastClose().toString() : "0");
            config.set(key + ".last_open", status.getLastOpen() != null ? status.getLastOpen().toString() : "0");
            config.set(key + ".high_today", status.getHighToday() != null ? status.getHighToday().toString() : "0");
            config.set(key + ".low_today", status.getLowToday() != null ? status.getLowToday().toString() : "0");
            config.set(key + ".volume_today", status.getVolumeToday());
        }
        try {
            config.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Failed to save statuses: " + e.getMessage());
        }
    }

    // ==================== Warehouse (Items) ====================

    private void loadAllWarehouse() {
        File[] files = warehouseFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) return;

        for (File file : files) {
            FileConfiguration config = YamlConfiguration.loadConfiguration(file);
            String itemBase64 = config.getString("item_base64");
            int quantity = config.getInt("quantity", 0);
            if (itemBase64 != null && quantity > 0) {
                warehouseCache.put(itemBase64, warehouseCache.getOrDefault(itemBase64, 0) + quantity);
            }
        }
    }

    public void addToWarehouse(String itemBase64, int quantity) {
        if (itemBase64 == null || quantity <= 0) return;
        warehouseCache.put(itemBase64, warehouseCache.getOrDefault(itemBase64, 0) + quantity);
        saveWarehouse();
    }

    public int getWarehouseQuantity(String itemBase64) {
        return warehouseCache.getOrDefault(itemBase64, 0);
    }

    public boolean takeFromWarehouse(String itemBase64, int quantity) {
        if (itemBase64 == null || quantity <= 0) return false;
        int current = warehouseCache.getOrDefault(itemBase64, 0);
        if (current < quantity) return false;
        if (current == quantity) {
            warehouseCache.remove(itemBase64);
        } else {
            warehouseCache.put(itemBase64, current - quantity);
        }
        saveWarehouse();
        return true;
    }

    @Override
    public Map<String, Integer> getWarehouseSnapshot() {
        return new HashMap<>(warehouseCache);
    }

    private void saveWarehouse() {
        // Save each warehouse entry as a separate file
        // First, clear old files
        File[] oldFiles = warehouseFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (oldFiles != null) {
            for (File f : oldFiles) f.delete();
        }

        int index = 0;
        for (Map.Entry<String, Integer> entry : warehouseCache.entrySet()) {
            if (entry.getValue() <= 0) continue;
            File file = new File(warehouseFolder, index + ".yml");
            FileConfiguration config = new YamlConfiguration();
            config.set("item_base64", entry.getKey());
            config.set("quantity", entry.getValue());
            try {
                config.save(file);
            } catch (IOException e) {
                plugin.getLogger().severe("Failed to save warehouse entry: " + e.getMessage());
            }
            index++;
        }
    }

    // ==================== Money Warehouse (Bug 8) ====================

    private void loadAllMoneyWarehouse() {
        File file = new File(dataFolder, "moneywarehouse.yml");
        if (!file.exists()) return;

        FileConfiguration config = YamlConfiguration.loadConfiguration(file);
        for (String key : config.getKeys(false)) {
            ConfigurationSection sec = config.getConfigurationSection(key);
            if (sec == null) continue;
            String playerUuid = sec.getString("player_uuid");
            BigDecimal amount = new BigDecimal(sec.getString("amount", "0"));
            if (playerUuid != null && amount.compareTo(BigDecimal.ZERO) > 0) {
                moneyWarehouseCache.put(playerUuid, moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO).add(amount));
            }
        }
    }

    public void addToMoneyWarehouse(String playerUuid, BigDecimal amount) {
        if (playerUuid == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return;
        moneyWarehouseCache.put(playerUuid, moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO).add(amount));
        saveMoneyWarehouse();
    }

    public BigDecimal getMoneyWarehouseBalance(String playerUuid) {
        return moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO);
    }

    public boolean takeFromMoneyWarehouse(String playerUuid, BigDecimal amount) {
        if (playerUuid == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return false;
        BigDecimal current = moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO);
        if (current.compareTo(amount) < 0) return false;
        BigDecimal newBalance = current.subtract(amount);
        if (newBalance.compareTo(BigDecimal.ZERO) <= 0) {
            moneyWarehouseCache.remove(playerUuid);
        } else {
            moneyWarehouseCache.put(playerUuid, newBalance);
        }
        saveMoneyWarehouse();
        return true;
    }

    private void saveMoneyWarehouse() {
        File file = new File(dataFolder, "moneywarehouse.yml");
        FileConfiguration config = new YamlConfiguration();
        int index = 0;
        for (Map.Entry<String, BigDecimal> entry : moneyWarehouseCache.entrySet()) {
            if (entry.getValue().compareTo(BigDecimal.ZERO) <= 0) continue;
            String key = "entry_" + index;
            config.set(key + ".player_uuid", entry.getKey());
            config.set(key + ".amount", entry.getValue().toString());
            index++;
        }
        try {
            config.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Failed to save money warehouse: " + e.getMessage());
        }
    }

    // Bug 8: Withdraw all warehouse items and money for a player
    public void withdrawWarehouse(Player player) {
        String playerUuid = player.getUniqueId().toString();
        
        // Withdraw money first
        BigDecimal moneyBalance = moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO);
        if (moneyBalance.compareTo(BigDecimal.ZERO) > 0) {
            com.github.exchange.util.EconomyUtil.deposit(player.getUniqueId(), moneyBalance);
            moneyWarehouseCache.remove(playerUuid);
            saveMoneyWarehouse();
            player.sendMessage("§a已提取 §f" + moneyBalance + " §a金币。");
        }

        // Withdraw items
        int totalItems = 0;
        // We need to iterate over a copy since we're modifying the map
        Map<String, Integer> toRemove = new HashMap<>();
        for (Map.Entry<String, Integer> entry : warehouseCache.entrySet()) {
            if (entry.getValue() <= 0) continue;
            ItemStack itemStack = com.github.exchange.util.ItemSerializer.itemFromBase64(entry.getKey());
            if (itemStack == null) continue;
            
            int quantity = entry.getValue();
            itemStack.setAmount(quantity);
            
            // Check if player has inventory space
            HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(itemStack);
            if (leftover.isEmpty()) {
                // All items were added
                toRemove.put(entry.getKey(), quantity);
                totalItems += quantity;
            } else {
                // Some items couldn't fit
                int added = quantity - leftover.get(0).getAmount();
                if (added > 0) {
                    toRemove.put(entry.getKey(), added);
                    totalItems += added;
                }
                player.sendMessage("§c背包空间不足，部分物品无法提取。");
                break;
            }
        }

        // Remove withdrawn items from cache
        for (Map.Entry<String, Integer> entry : toRemove.entrySet()) {
            int current = warehouseCache.getOrDefault(entry.getKey(), 0);
            int remaining = current - entry.getValue();
            if (remaining <= 0) {
                warehouseCache.remove(entry.getKey());
            } else {
                warehouseCache.put(entry.getKey(), remaining);
            }
        }
        saveWarehouse();

        if (totalItems > 0) {
            player.sendMessage("§a已提取 §f" + totalItems + " §a个物品。");
        }
        if (moneyBalance.compareTo(BigDecimal.ZERO) <= 0 && totalItems <= 0) {
            player.sendMessage("§7仓库中没有可提取的物品或金币。");
        }
    }

    @Override
    public void withdrawWarehouseMoney(Player player) {
        String playerUuid = player.getUniqueId().toString();
        BigDecimal moneyBalance = moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO);
        if (moneyBalance.compareTo(BigDecimal.ZERO) <= 0) {
            player.sendMessage("§7仓库中没有可提取的金币。");
            return;
        }
        com.github.exchange.util.EconomyUtil.deposit(player.getUniqueId(), moneyBalance);
        moneyWarehouseCache.remove(playerUuid);
        saveMoneyWarehouse();
        player.sendMessage("§a已提取 §f" + moneyBalance + " §a金币。");
    }

    @Override
    public void withdrawWarehouseItem(Player player, String itemBase64) {
        if (itemBase64 == null || itemBase64.isEmpty()) {
            player.sendMessage("§c无效的仓库物品。");
            return;
        }
        int quantity = warehouseCache.getOrDefault(itemBase64, 0);
        if (quantity <= 0) {
            player.sendMessage("§7该物品已被提取或不存在。");
            return;
        }

        ItemStack itemStack = com.github.exchange.util.ItemSerializer.itemFromBase64(itemBase64);
        if (itemStack == null) {
            player.sendMessage("§c物品数据损坏，无法提取。");
            return;
        }

        itemStack.setAmount(quantity);
        HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(itemStack);

        int added = quantity;
        if (!leftover.isEmpty()) {
            ItemStack remain = leftover.values().iterator().next();
            added = quantity - (remain != null ? remain.getAmount() : 0);
        }

        if (added <= 0) {
            player.sendMessage("§c背包空间不足，无法提取该物品。");
            return;
        }

        int remaining = quantity - added;
        if (remaining <= 0) {
            warehouseCache.remove(itemBase64);
        } else {
            warehouseCache.put(itemBase64, remaining);
            player.sendMessage("§c背包空间不足，部分物品未提取。");
        }
        saveWarehouse();
        player.sendMessage("§a已提取 §f" + added + " §a个物品。");
    }
}