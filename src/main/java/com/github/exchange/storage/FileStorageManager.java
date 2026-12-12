package com.github.exchange.storage;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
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
    private static final String LEGACY_OWNER = "__legacy__";
    private final Map<String, Map<String, Integer>> warehouseCache = new ConcurrentHashMap<>();
    private final Map<String, Integer> legacyWarehouseCache = new ConcurrentHashMap<>();
    private final Map<String, BigDecimal> moneyWarehouseCache = new ConcurrentHashMap<>(); // Bug 8: key: playerUuid -> amount

    // ID counters
    private final AtomicInteger nextItemId = new AtomicInteger(1);
    private final AtomicInteger nextOrderId = new AtomicInteger(1);
    private final AtomicInteger nextTradeId = new AtomicInteger(1);
    private final ThreadLocal<FileSnapshot> activeTransaction = new ThreadLocal<>();
    private FileChannel lockChannel;
    private FileLock processLock;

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
        acquireSingleWriterLock();
        recoverTransactionJournal();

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
        if (isOperational()) saveIdCounters();
        // All data is saved on write, so no need to save everything here
        releaseSingleWriterLock();
    }

    @Override
    public boolean isOperational() {
        return processLock != null && processLock.isValid();
    }

    private void acquireSingleWriterLock() {
        try {
            File lockFile = new File(dataFolder, ".stockexchange.lock");
            lockChannel = FileChannel.open(lockFile.toPath(),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            processLock = lockChannel.tryLock();
            if (processLock == null) {
                throw new IllegalStateException(
                        "Another server process is using this StockExchange data directory.");
            }
        } catch (OverlappingFileLockException exception) {
            throw new IllegalStateException(
                    "StockExchange data directory is already locked by this process.", exception);
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Could not lock StockExchange data directory.", exception);
        }
    }

    private void releaseSingleWriterLock() {
        try {
            if (processLock != null && processLock.isValid()) processLock.release();
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not release storage lock: "
                    + exception.getMessage());
        }
        try {
            if (lockChannel != null && lockChannel.isOpen()) lockChannel.close();
        } catch (IOException ignored) {
        }
        processLock = null;
        lockChannel = null;
    }

    @Override
    public boolean beginTransaction() {
        if (activeTransaction.get() != null) return false;
        activeTransaction.set(captureSnapshot());
        return true;
    }

    @Override
    public boolean commitTransaction() {
        FileSnapshot snapshot = activeTransaction.get();
        if (snapshot == null) return false;
        if (!writeTransactionJournal(snapshot)) return false;
        try {
            if (!saveAllData()) {
                plugin.getLogger().severe(
                        "Flat storage update failed; durable journal retained for recovery.");
                return false;
            }
            if (!deleteTransactionJournal()) return false;
            activeTransaction.remove();
            return true;
        } catch (RuntimeException exception) {
            plugin.getLogger().severe(
                    "Flat storage update crashed; durable journal retained: "
                            + exception.getMessage());
            return false;
        }
    }

    @Override
    public void rollbackTransaction() {
        FileSnapshot snapshot = activeTransaction.get();
        if (snapshot == null) return;
        restoreSnapshot(snapshot);
        activeTransaction.remove();
        try {
            if (saveAllData()) {
                deleteTransactionJournal();
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().severe("Could not persist rolled-back FILE state: "
                    + exception.getMessage());
        }
    }

    private boolean inTransaction() {
        return activeTransaction.get() != null;
    }

    // ==================== ID Counters ====================

    private void loadIdCounters() {
        File file = new File(dataFolder, "ids.yml");
        if (file.exists()) {
            FileConfiguration config = loadYamlSafely(file, "ID counters");
            if (config != null) {
                nextItemId.set(config.getInt("next_item_id", 1));
                nextOrderId.set(config.getInt("next_order_id", 1));
                nextTradeId.set(config.getInt("next_trade_id", 1));
            }
        }
    }

    private boolean saveIdCounters() {
        File file = new File(dataFolder, "ids.yml");
        FileConfiguration config = new YamlConfiguration();
        config.set("next_item_id", nextItemId.get());
        config.set("next_order_id", nextOrderId.get());
        config.set("next_trade_id", nextTradeId.get());
        return saveYamlAtomic(file, config, "ID counters");
    }

    // ==================== ExchangeItem ====================

    private void loadAllItems() {
        File[] files = itemsFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) return;

        int maxId = 0;
        for (File file : files) {
            FileConfiguration config = loadYamlSafely(file, "item");
            if (config == null) continue;
            try {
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
            } catch (RuntimeException exception) {
                plugin.getLogger().severe("Skipped invalid item file " + file + ": "
                        + exception.getMessage());
            }
        }
        if (maxId >= nextItemId.get()) {
            nextItemId.set(maxId + 1);
        }
    }

    public int insertExchangeItem(ExchangeItem item) {
        int id = nextItemId.getAndIncrement();
        item.setId(id);
        itemCache.put(id, item);
        if (!inTransaction()) {
            if (!saveExchangeItem(item) || !saveIdCounters()) {
                itemCache.remove(id);
                return -1;
            }
        }
        return id;
    }

    private boolean saveExchangeItem(ExchangeItem item) {
        File file = new File(itemsFolder, item.getId() + ".yml");
        FileConfiguration config = new YamlConfiguration();
        config.set("id", item.getId());
        config.set("material", item.getMaterial());
        config.set("nbt_hash", item.getNbtHash());
        config.set("item_base64", item.getItemBase64());
        config.set("display_name", item.getDisplayName());
        config.set("item_name", item.getItemName() != null ? item.getItemName() : item.getDisplayName());
        config.set("item_lore", item.getItemLore() != null ? item.getItemLore() : "");
        return saveYamlAtomic(file, config, "item " + item.getId());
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
            FileConfiguration config = loadYamlSafely(file, "orders");
            if (config == null) continue;
            for (String key : config.getKeys(false)) {
                ConfigurationSection sec = config.getConfigurationSection(key);
                if (sec == null) continue;
                try {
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
                    order.setGrossTraded(stringToDecimal(
                            sec.getString("gross_traded"), BigDecimal.ZERO));
                    order.setFeePaid(stringToDecimal(
                            sec.getString("fee_paid"), BigDecimal.ZERO));
                    orderCache.put(order.getId(), order);
                    if (order.getId() > maxId) maxId = order.getId();
                } catch (RuntimeException exception) {
                    plugin.getLogger().severe("Skipped invalid order " + key
                            + " in " + file + ": " + exception.getMessage());
                }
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
        if (!inTransaction()) {
            if (!saveOrdersForItem(order.getItemId()) || !saveIdCounters()) {
                orderCache.remove(id);
                return -1;
            }
        }
        return id;
    }

    public boolean updateOrder(Order order) {
        Order previous = orderCache.containsKey(order.getId())
                ? copyOrder(orderCache.get(order.getId())) : null;
        order.setUpdatedAt(new Timestamp(System.currentTimeMillis()));
        orderCache.put(order.getId(), order);
        if (inTransaction()) return true;
        if (saveOrdersForItem(order.getItemId())) return true;
        if (previous == null) {
            orderCache.remove(order.getId());
        } else {
            orderCache.put(previous.getId(), previous);
        }
        return false;
    }

    // Bug 4: Save orders per item
    private boolean saveOrdersForItem(int itemId) {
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
            config.set(key + ".gross_traded",
                    valueOrZero(order.getGrossTraded()).toString());
            config.set(key + ".fee_paid",
                    valueOrZero(order.getFeePaid()).toString());
            count++;
        }
        if (count > 0) {
            return saveYamlAtomic(file, config, "orders for item " + itemId);
        }
        return !file.exists() || file.delete();
    }

    public Order getOrder(int id) {
        return orderCache.get(id);
    }

    @Override
    public List<Order> getAllActiveOrders() {
        List<Order> result = new ArrayList<>();
        for (Order order : orderCache.values()) {
            if (order.isActive()) result.add(order);
        }
        result.sort(Comparator.comparingLong(order -> order.getCreatedAt().getTime()));
        return result;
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
            FileConfiguration config = loadYamlSafely(file, "trades");
            if (config == null) continue;
            for (String key : config.getKeys(false)) {
                ConfigurationSection sec = config.getConfigurationSection(key);
                if (sec == null) continue;
                try {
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
                } catch (RuntimeException exception) {
                    plugin.getLogger().severe("Skipped invalid trade " + key
                            + " in " + file + ": " + exception.getMessage());
                }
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
        if (!inTransaction()) {
            if (!saveTradesForItem(trade.getItemId()) || !saveIdCounters()) {
                tradeCache.remove(id);
                return -1;
            }
        }
        return id;
    }

    // Bug 4: Save trades per item
    private boolean saveTradesForItem(int itemId) {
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
        if (count > 0) {
            return saveYamlAtomic(file, config, "trades for item " + itemId);
        }
        return !file.exists() || file.delete();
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

        FileConfiguration config = loadYamlSafely(file, "escrow");
        if (config == null) return;
        for (String key : config.getKeys(false)) {
            ConfigurationSection sec = config.getConfigurationSection(key);
            if (sec == null) continue;
            try {
                EscrowEntry entry = new EscrowEntry(
                    sec.getInt("order_id"),
                    sec.getString("player_uuid"),
                    EscrowEntry.AssetType.valueOf(sec.getString("asset_type")),
                    sec.contains("amount")
                            ? new BigDecimal(sec.getString("amount")) : BigDecimal.ZERO,
                    sec.getString("item_base64"),
                    sec.getInt("quantity")
                );
                escrowCache.put(escrowKey(entry.getOrderId(), entry.getAssetType()), entry);
            } catch (RuntimeException exception) {
                plugin.getLogger().severe("Skipped invalid escrow " + key + ": "
                        + exception.getMessage());
            }
        }
    }

    private String escrowKey(int orderId, EscrowEntry.AssetType type) {
        return orderId + "_" + type.name();
    }

    public boolean insertEscrow(EscrowEntry entry) {
        String key = escrowKey(entry.getOrderId(), entry.getAssetType());
        EscrowEntry previous = escrowCache.put(key, entry);
        if (inTransaction()) return true;
        if (saveAllEscrow()) return true;
        if (previous == null) {
            escrowCache.remove(key);
        } else {
            escrowCache.put(key, previous);
        }
        return false;
    }

    public EscrowEntry getEscrow(int orderId, EscrowEntry.AssetType assetType) {
        return escrowCache.get(escrowKey(orderId, assetType));
    }

    @Override
    public List<EscrowEntry> getAllEscrowEntries() {
        List<EscrowEntry> result = new ArrayList<>();
        for (EscrowEntry entry : escrowCache.values()) {
            result.add(copyEscrow(entry));
        }
        return result;
    }

    public boolean deleteEscrow(int orderId, EscrowEntry.AssetType assetType) {
        String key = escrowKey(orderId, assetType);
        EscrowEntry previous = escrowCache.remove(key);
        if (inTransaction()) return true;
        if (previous == null || saveAllEscrow()) return true;
        escrowCache.put(key, previous);
        return false;
    }

    private boolean saveAllEscrow() {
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
        return saveYamlAtomic(file, config, "escrow");
    }

    // ==================== ItemStatus ====================

    private void loadAllStatuses() {
        File file = new File(dataFolder, "status.yml");
        if (!file.exists()) return;

        FileConfiguration config = loadYamlSafely(file, "item statuses");
        if (config == null) return;
        for (String key : config.getKeys(false)) {
            ConfigurationSection sec = config.getConfigurationSection(key);
            if (sec == null) continue;
            try {
                ItemStatus status = new ItemStatus(
                    sec.getInt("item_id"),
                    sec.getBoolean("is_suspended"),
                    new BigDecimal(sec.getString("last_close")),
                    new BigDecimal(sec.getString("last_open")),
                    new BigDecimal(sec.getString("high_today")),
                    new BigDecimal(sec.getString("low_today")),
                    sec.getInt("volume_today")
                );
                String tradingDate = sec.getString("trading_date");
                if (tradingDate != null && !tradingDate.isEmpty()) {
                    try {
                        status.setTradingDate(LocalDate.parse(tradingDate));
                    } catch (Exception ignored) {
                    }
                }
                statusCache.put(status.getItemId(), status);
            } catch (RuntimeException exception) {
                plugin.getLogger().severe("Skipped invalid item status " + key + ": "
                        + exception.getMessage());
            }
        }
    }

    public boolean upsertItemStatus(ItemStatus status) {
        ItemStatus previous = statusCache.containsKey(status.getItemId())
                ? copyStatus(statusCache.get(status.getItemId())) : null;
        statusCache.put(status.getItemId(), status);
        if (inTransaction()) return true;
        if (saveAllStatuses()) return true;
        if (previous == null) {
            statusCache.remove(status.getItemId());
        } else {
            statusCache.put(previous.getItemId(), previous);
        }
        return false;
    }

    public ItemStatus getItemStatus(int itemId) {
        return statusCache.get(itemId);
    }

    private boolean saveAllStatuses() {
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
            config.set(key + ".trading_date",
                    status.getTradingDate() != null ? status.getTradingDate().toString() : null);
        }
        return saveYamlAtomic(file, config, "statuses");
    }

    // ==================== Per-player Warehouse (Items) ====================

    private void loadAllWarehouse() {
        File file = new File(dataFolder, "warehouse.yml");
        if (file.exists()) {
            FileConfiguration config = loadYamlSafely(file, "warehouse");
            if (config == null) return;
            ConfigurationSection players = config.getConfigurationSection("players");
            if (players != null) {
                for (String playerUuid : players.getKeys(false)) {
                    ConfigurationSection playerSection = players.getConfigurationSection(playerUuid);
                    ConfigurationSection entries = playerSection == null
                            ? null : playerSection.getConfigurationSection("entries");
                    if (entries == null) continue;
                    for (String entryKey : entries.getKeys(false)) {
                        ConfigurationSection entry = entries.getConfigurationSection(entryKey);
                        if (entry == null) continue;
                        String itemBase64 = entry.getString("item_base64");
                        int quantity = entry.getInt("quantity", 0);
                        if (itemBase64 != null && quantity > 0) {
                            addWarehouseQuantity(playerUuid, itemBase64, quantity);
                        }
                    }
                }
            }
        }

        // Old builds used one global warehouse. Freeze those rows under a
        // non-player owner so normal players cannot withdraw them.
        File[] legacyFiles = warehouseFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (legacyFiles == null) return;
        for (File legacyFile : legacyFiles) {
            FileConfiguration config = loadYamlSafely(legacyFile, "legacy warehouse");
            if (config == null) continue;
            String itemBase64 = config.getString("item_base64");
            int quantity = config.getInt("quantity", 0);
            if (itemBase64 != null && quantity > 0) {
                legacyWarehouseCache.merge(itemBase64, quantity, Integer::sum);
            }
        }
    }

    @Override
    public synchronized boolean addToWarehouse(String playerUuid, String itemBase64, int quantity) {
        if (playerUuid == null || playerUuid.isEmpty()
                || itemBase64 == null || itemBase64.isEmpty() || quantity <= 0) {
            return false;
        }
        addWarehouseQuantity(playerUuid, itemBase64, quantity);
        if (inTransaction()) return true;
        if (saveWarehouse()) return true;
        removeWarehouseQuantity(playerUuid, itemBase64, quantity);
        return false;
    }

    @Override
    public synchronized int getWarehouseQuantity(String playerUuid, String itemBase64) {
        if (playerUuid == null || itemBase64 == null) return 0;
        Map<String, Integer> items = warehouseCache.get(playerUuid);
        return items == null ? 0 : items.getOrDefault(itemBase64, 0);
    }

    @Override
    public synchronized boolean takeFromWarehouse(String playerUuid, String itemBase64, int quantity) {
        if (playerUuid == null || itemBase64 == null || quantity <= 0) return false;
        if (getWarehouseQuantity(playerUuid, itemBase64) < quantity) return false;
        removeWarehouseQuantity(playerUuid, itemBase64, quantity);
        if (inTransaction()) return true;
        if (saveWarehouse()) return true;
        addWarehouseQuantity(playerUuid, itemBase64, quantity);
        return false;
    }

    @Override
    public synchronized Map<String, Integer> getWarehouseSnapshot(String playerUuid) {
        Map<String, Integer> items = warehouseCache.get(playerUuid);
        return items == null ? new HashMap<>() : new HashMap<>(items);
    }

    @Override
    public synchronized int getLegacyWarehouseQuantity(String itemBase64) {
        return legacyWarehouseCache.getOrDefault(itemBase64, 0);
    }

    @Override
    public synchronized Map<String, Integer> getLegacyWarehouseSnapshot() {
        return new HashMap<>(legacyWarehouseCache);
    }

    @Override
    public synchronized boolean takeFromLegacyWarehouse(String itemBase64, int quantity) {
        if (itemBase64 == null || quantity <= 0) return false;
        int current = legacyWarehouseCache.getOrDefault(itemBase64, 0);
        if (current < quantity) return false;
        if (current == quantity) {
            legacyWarehouseCache.remove(itemBase64);
        } else {
            legacyWarehouseCache.put(itemBase64, current - quantity);
        }
        return true;
    }

    private void addWarehouseQuantity(String playerUuid, String itemBase64, int quantity) {
        Map<String, Integer> items = warehouseCache.computeIfAbsent(
                playerUuid, ignored -> new ConcurrentHashMap<>());
        items.merge(itemBase64, quantity, Integer::sum);
    }

    private void removeWarehouseQuantity(String playerUuid, String itemBase64, int quantity) {
        Map<String, Integer> items = warehouseCache.get(playerUuid);
        if (items == null) return;
        int remaining = items.getOrDefault(itemBase64, 0) - quantity;
        if (remaining <= 0) {
            items.remove(itemBase64);
        } else {
            items.put(itemBase64, remaining);
        }
        if (items.isEmpty()) warehouseCache.remove(playerUuid);
    }

    private boolean saveWarehouse() {
        File file = new File(dataFolder, "warehouse.yml");
        YamlConfiguration config = new YamlConfiguration();
        ConfigurationSection players = config.createSection("players");
        for (Map.Entry<String, Map<String, Integer>> playerEntry : warehouseCache.entrySet()) {
            ConfigurationSection player = players.createSection(playerEntry.getKey());
            ConfigurationSection entries = player.createSection("entries");
            int index = 0;
            for (Map.Entry<String, Integer> itemEntry : playerEntry.getValue().entrySet()) {
                if (itemEntry.getValue() == null || itemEntry.getValue() <= 0) continue;
                ConfigurationSection entry = entries.createSection(String.valueOf(index++));
                entry.set("item_base64", itemEntry.getKey());
                entry.set("quantity", itemEntry.getValue());
            }
        }
        return saveYamlAtomic(file, config, "warehouse");
    }

    // ==================== Money Warehouse ====================

    private void loadAllMoneyWarehouse() {
        File file = new File(dataFolder, "moneywarehouse.yml");
        if (!file.exists()) return;

        FileConfiguration config = loadYamlSafely(file, "money warehouse");
        if (config == null) return;
        for (String key : config.getKeys(false)) {
            ConfigurationSection sec = config.getConfigurationSection(key);
            if (sec == null) continue;
            try {
                String playerUuid = sec.getString("player_uuid");
                BigDecimal amount = new BigDecimal(sec.getString("amount", "0"));
                if (playerUuid != null && amount.compareTo(BigDecimal.ZERO) > 0) {
                    moneyWarehouseCache.put(playerUuid,
                            moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO)
                                    .add(amount));
                }
            } catch (RuntimeException exception) {
                plugin.getLogger().severe("Skipped invalid money warehouse entry "
                        + key + ": " + exception.getMessage());
            }
        }
    }

    @Override
    public synchronized boolean addToMoneyWarehouse(String playerUuid, BigDecimal amount) {
        if (playerUuid == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return false;
        BigDecimal previous = moneyWarehouseCache.get(playerUuid);
        moneyWarehouseCache.put(playerUuid,
                moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO).add(amount));
        if (inTransaction()) return true;
        if (saveMoneyWarehouse()) return true;
        if (previous == null) {
            moneyWarehouseCache.remove(playerUuid);
        } else {
            moneyWarehouseCache.put(playerUuid, previous);
        }
        return false;
    }

    @Override
    public BigDecimal getMoneyWarehouseBalance(String playerUuid) {
        return moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO);
    }

    @Override
    public synchronized boolean takeFromMoneyWarehouse(String playerUuid, BigDecimal amount) {
        if (playerUuid == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return false;
        BigDecimal previous = moneyWarehouseCache.get(playerUuid);
        if (previous == null || previous.compareTo(amount) < 0) return false;
        BigDecimal newBalance = previous.subtract(amount);
        if (newBalance.compareTo(BigDecimal.ZERO) <= 0) {
            moneyWarehouseCache.remove(playerUuid);
        } else {
            moneyWarehouseCache.put(playerUuid, newBalance);
        }
        if (inTransaction()) return true;
        if (saveMoneyWarehouse()) return true;
        moneyWarehouseCache.put(playerUuid, previous);
        return false;
    }

    private boolean saveMoneyWarehouse() {
        File file = new File(dataFolder, "moneywarehouse.yml");
        YamlConfiguration config = new YamlConfiguration();
        int index = 0;
        for (Map.Entry<String, BigDecimal> entry : moneyWarehouseCache.entrySet()) {
            if (entry.getValue() == null || entry.getValue().compareTo(BigDecimal.ZERO) <= 0) continue;
            String key = "entry_" + index++;
            config.set(key + ".player_uuid", entry.getKey());
            config.set(key + ".amount", entry.getValue().toString());
        }
        return saveYamlAtomic(file, config, "money warehouse");
    }

    @Override
    public void withdrawWarehouse(Player player) {
        String playerUuid = player.getUniqueId().toString();
        BigDecimal moneyBalance = moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO);
        if (moneyBalance.compareTo(BigDecimal.ZERO) > 0) {
            if (!takeFromMoneyWarehouse(playerUuid, moneyBalance)) {
                player.sendMessage("§c仓库金币保存失败，请稍后重试。");
            } else if (com.github.exchange.util.EconomyUtil.deposit(
                    player.getUniqueId(), moneyBalance)) {
                player.sendMessage("§a已提取 §f" + moneyBalance + " §a金币。");
            } else {
                if (!addToMoneyWarehouse(playerUuid, moneyBalance)) {
                    plugin.getLogger().severe("CRITICAL: failed to restore money warehouse for "
                            + playerUuid + " amount=" + moneyBalance);
                }
                player.sendMessage("§c金币入账失败，仓库余额已保留。");
            }
        }

        int totalItems = 0;
        Map<String, Integer> snapshot = getWarehouseSnapshot(playerUuid);
        for (Map.Entry<String, Integer> entry : snapshot.entrySet()) {
            ItemStack template = com.github.exchange.util.ItemSerializer.itemFromBase64(entry.getKey());
            if (template == null) continue;
            if (!takeFromWarehouse(playerUuid, entry.getKey(), entry.getValue())) {
                player.sendMessage("§c仓库物品保存失败，请稍后重试。");
                break;
            }
            int added = addItemQuantity(player, template, entry.getValue());
            totalItems += added;
            int notAdded = entry.getValue() - added;
            if (notAdded > 0 && !addToWarehouse(playerUuid, entry.getKey(), notAdded)) {
                plugin.getLogger().severe("CRITICAL: failed to restore " + notAdded
                        + " warehouse items for " + playerUuid);
            }
            if (notAdded > 0) {
                player.sendMessage("§c背包空间不足，部分物品无法提取。");
                break;
            }
        }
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
        if (!takeFromMoneyWarehouse(playerUuid, moneyBalance)) {
            player.sendMessage("§c仓库金币保存失败，请稍后重试。");
            return;
        }
        if (!com.github.exchange.util.EconomyUtil.deposit(player.getUniqueId(), moneyBalance)) {
            if (!addToMoneyWarehouse(playerUuid, moneyBalance)) {
                plugin.getLogger().severe("CRITICAL: failed to restore money warehouse for "
                        + playerUuid + " amount=" + moneyBalance);
            }
            player.sendMessage("§c金币入账失败，仓库余额已保留。");
            return;
        }
        player.sendMessage("§a已提取 §f" + moneyBalance + " §a金币。");
    }

    @Override
    public void withdrawWarehouseItem(Player player, String itemBase64) {
        String playerUuid = player.getUniqueId().toString();
        int quantity = getWarehouseQuantity(playerUuid, itemBase64);
        if (quantity <= 0) {
            player.sendMessage("§7该物品已被提取或不存在。");
            return;
        }
        ItemStack itemStack = com.github.exchange.util.ItemSerializer.itemFromBase64(itemBase64);
        if (itemStack == null) {
            player.sendMessage("§c物品数据损坏，无法提取。");
            return;
        }

        if (!takeFromWarehouse(playerUuid, itemBase64, quantity)) {
            player.sendMessage("§c仓库物品保存失败，请稍后重试。");
            return;
        }
        int added = addItemQuantity(player, itemStack, quantity);
        if (added <= 0) {
            addToWarehouse(playerUuid, itemBase64, quantity);
            player.sendMessage("§c背包空间不足，无法提取该物品。");
            return;
        }
        int remaining = quantity - added;
        if (remaining > 0) {
            if (!addToWarehouse(playerUuid, itemBase64, remaining)) {
                plugin.getLogger().severe("CRITICAL: failed to restore " + remaining
                        + " warehouse items for " + playerUuid);
            }
            player.sendMessage("§c背包空间不足，部分物品未提取。");
        }
        player.sendMessage("§a已提取 §f" + added + " §a个物品。");
    }

    private int addItemQuantity(Player player, ItemStack template, int quantity) {
        int totalAdded = 0;
        int remaining = quantity;
        while (remaining > 0) {
            int batch = Math.min(template.getMaxStackSize(), remaining);
            ItemStack stack = template.clone();
            stack.setAmount(batch);
            HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
            int notAdded = 0;
            for (ItemStack left : leftover.values()) {
                if (left != null) notAdded += left.getAmount();
            }
            int added = batch - notAdded;
            totalAdded += added;
            remaining -= added;
            if (added < batch) break;
        }
        return totalAdded;
    }

    private boolean saveAllData() {
        boolean ok = true;
        for (ExchangeItem item : itemCache.values()) {
            ok &= saveExchangeItem(item);
        }
        Set<Integer> orderItemIds = new HashSet<>();
        for (Order order : orderCache.values()) orderItemIds.add(order.getItemId());
        for (Integer itemId : orderItemIds) ok &= saveOrdersForItem(itemId);
        ok &= deleteOrphanItemFiles(ordersFolder, "item_", orderItemIds);

        Set<Integer> tradeItemIds = new HashSet<>();
        for (Trade trade : tradeCache.values()) tradeItemIds.add(trade.getItemId());
        for (Integer itemId : tradeItemIds) ok &= saveTradesForItem(itemId);
        ok &= deleteOrphanItemFiles(tradesFolder, "item_", tradeItemIds);

        ok &= saveAllEscrow();
        ok &= saveAllStatuses();
        ok &= saveWarehouse();
        ok &= saveMoneyWarehouse();
        ok &= saveIdCounters();
        return ok;
    }

    private boolean deleteOrphanItemFiles(File folder, String prefix,
                                          Set<Integer> retainedItemIds) {
        File[] files = folder.listFiles((dir, name) ->
                name.startsWith(prefix) && name.endsWith(".yml"));
        if (files == null) return true;
        for (File file : files) {
            String name = file.getName();
            String rawId = name.substring(prefix.length(), name.length() - 4);
            try {
                if (retainedItemIds.contains(Integer.parseInt(rawId))) continue;
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (file.exists() && !file.delete()) {
                plugin.getLogger().severe("Could not delete orphan stock exchange file "
                        + file.getAbsolutePath());
                return false;
            }
        }
        return true;
    }

    private FileSnapshot captureSnapshot() {
        FileSnapshot snapshot = new FileSnapshot();
        for (Map.Entry<Integer, ExchangeItem> entry : itemCache.entrySet()) {
            snapshot.items.put(entry.getKey(), copyExchangeItem(entry.getValue()));
        }
        for (Map.Entry<Integer, Order> entry : orderCache.entrySet()) {
            snapshot.orders.put(entry.getKey(), copyOrder(entry.getValue()));
        }
        for (Map.Entry<Integer, Trade> entry : tradeCache.entrySet()) {
            snapshot.trades.put(entry.getKey(), copyTrade(entry.getValue()));
        }
        for (Map.Entry<String, EscrowEntry> entry : escrowCache.entrySet()) {
            snapshot.escrow.put(entry.getKey(), copyEscrow(entry.getValue()));
        }
        for (Map.Entry<Integer, ItemStatus> entry : statusCache.entrySet()) {
            snapshot.statuses.put(entry.getKey(), copyStatus(entry.getValue()));
        }
        for (Map.Entry<String, Map<String, Integer>> entry : warehouseCache.entrySet()) {
            snapshot.warehouse.put(entry.getKey(), new HashMap<>(entry.getValue()));
        }
        snapshot.legacyWarehouse.putAll(legacyWarehouseCache);
        snapshot.moneyWarehouse.putAll(moneyWarehouseCache);
        snapshot.nextItemId = nextItemId.get();
        snapshot.nextOrderId = nextOrderId.get();
        snapshot.nextTradeId = nextTradeId.get();
        return snapshot;
    }

    private void restoreSnapshot(FileSnapshot snapshot) {
        itemCache.clear();
        orderCache.clear();
        tradeCache.clear();
        escrowCache.clear();
        statusCache.clear();
        warehouseCache.clear();
        legacyWarehouseCache.clear();
        moneyWarehouseCache.clear();
        itemCache.putAll(snapshot.items);
        orderCache.putAll(snapshot.orders);
        tradeCache.putAll(snapshot.trades);
        escrowCache.putAll(snapshot.escrow);
        statusCache.putAll(snapshot.statuses);
        warehouseCache.putAll(snapshot.warehouse);
        legacyWarehouseCache.putAll(snapshot.legacyWarehouse);
        moneyWarehouseCache.putAll(snapshot.moneyWarehouse);
        nextItemId.set(snapshot.nextItemId);
        nextOrderId.set(snapshot.nextOrderId);
        nextTradeId.set(snapshot.nextTradeId);
    }

    private ExchangeItem copyExchangeItem(ExchangeItem item) {
        ExchangeItem copy = new ExchangeItem(item.getId(), item.getMaterial(),
                item.getNbtHash(), item.getItemBase64(), item.getDisplayName(),
                item.getCreatedAt());
        copy.setItemName(item.getItemName());
        copy.setItemLore(item.getItemLore());
        return copy;
    }

    private Order copyOrder(Order order) {
        Order copy = new Order(order.getId(), order.getOrderType(), order.getItemId(),
                order.getPlayerUuid(), order.getPrice(), order.getQuantity(),
                order.getFilledQty(), order.getStatus(), order.getCreatedAt(),
                order.getUpdatedAt());
        copy.setPlayerName(order.getPlayerName());
        copy.setGrossTraded(valueOrZero(order.getGrossTraded()));
        copy.setFeePaid(valueOrZero(order.getFeePaid()));
        return copy;
    }

    private Trade copyTrade(Trade trade) {
        return new Trade(trade.getId(), trade.getItemId(), trade.getBuyerUuid(),
                trade.getSellerUuid(), trade.getPrice(), trade.getQuantity(),
                trade.getTotalAmount(), trade.getBuyerFee(), trade.getSellerFee(),
                trade.getBuyOrderId(), trade.getSellOrderId(), trade.getTradedAt());
    }

    private EscrowEntry copyEscrow(EscrowEntry entry) {
        return new EscrowEntry(entry.getOrderId(), entry.getPlayerUuid(),
                entry.getAssetType(), entry.getAmount(), entry.getItemBase64(),
                entry.getQuantity());
    }

    private ItemStatus copyStatus(ItemStatus status) {
        ItemStatus copy = new ItemStatus(status.getItemId(), status.isSuspended(),
                status.getLastClose(), status.getLastOpen(), status.getHighToday(),
                status.getLowToday(), status.getVolumeToday());
        copy.setTradingDate(status.getTradingDate());
        return copy;
    }

    private boolean writeTransactionJournal(FileSnapshot snapshot) {
        File temporary = null;
        File journal = new File(dataFolder, "transaction-journal.bin");
        try {
            temporary = File.createTempFile("transaction-journal", ".tmp", dataFolder);
            try (ObjectOutputStream output = new ObjectOutputStream(
                    new FileOutputStream(temporary))) {
                output.writeObject(snapshot);
                output.flush();
            }
            try {
                Files.move(temporary.toPath(), journal.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary.toPath(), journal.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException exception) {
            plugin.getLogger().severe("Could not write transaction journal: "
                    + exception.getMessage());
            return false;
        } finally {
            if (temporary != null && temporary.exists()) temporary.delete();
        }
    }

    private void recoverTransactionJournal() {
        File journal = new File(dataFolder, "transaction-journal.bin");
        if (!journal.exists()) return;
        FileSnapshot recovered = null;
        try (ObjectInputStream input = new ObjectInputStream(
                new FileInputStream(journal))) {
            Object payload = input.readObject();
            if (!(payload instanceof FileSnapshot)) {
                throw new IOException("Unexpected journal payload");
            }
            recovered = (FileSnapshot) payload;
        } catch (Exception exception) {
            plugin.getLogger().severe("Could not recover transaction journal: "
                    + exception.getMessage());
            quarantineCorruptFile(journal);
            return;
        }

        restoreSnapshot(recovered);
        if (saveAllData()) {
            deleteTransactionJournal();
            plugin.getLogger().warning("Recovered StockExchange data from transaction journal.");
        } else {
            plugin.getLogger().severe(
                    "Recovered journal state is in memory, but flat storage rewrite failed.");
        }
    }

    private boolean deleteTransactionJournal() {
        try {
            Files.deleteIfExists(new File(dataFolder, "transaction-journal.bin").toPath());
            return true;
        } catch (IOException exception) {
            plugin.getLogger().severe("Could not delete transaction journal: "
                    + exception.getMessage());
            return false;
        }
    }

    private static final class FileSnapshot implements Serializable {
        private static final long serialVersionUID = 1L;
        final Map<Integer, ExchangeItem> items = new HashMap<>();
        final Map<Integer, Order> orders = new HashMap<>();
        final Map<Integer, Trade> trades = new HashMap<>();
        final Map<String, EscrowEntry> escrow = new HashMap<>();
        final Map<Integer, ItemStatus> statuses = new HashMap<>();
        final Map<String, Map<String, Integer>> warehouse = new HashMap<>();
        final Map<String, Integer> legacyWarehouse = new HashMap<>();
        final Map<String, BigDecimal> moneyWarehouse = new HashMap<>();
        int nextItemId;
        int nextOrderId;
        int nextTradeId;
    }

    private YamlConfiguration loadYamlSafely(File file, String label) {
        try {
            return YamlConfiguration.loadConfiguration(file);
        } catch (RuntimeException exception) {
            plugin.getLogger().severe("Corrupt " + label + " file " + file
                    + ": " + exception.getMessage());
            quarantineCorruptFile(file);
            return null;
        }
    }

    private void quarantineCorruptFile(File file) {
        try {
            File target = new File(file.getParentFile(),
                    file.getName() + ".corrupt-" + System.currentTimeMillis());
            Files.move(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            plugin.getLogger().warning("Moved corrupt data file to " + target);
        } catch (IOException exception) {
            plugin.getLogger().severe("Could not quarantine corrupt file " + file
                    + ": " + exception.getMessage());
        }
    }

    private BigDecimal stringToDecimal(String value, BigDecimal fallback) {
        if (value == null || value.isEmpty()) return fallback;
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private BigDecimal valueOrZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private boolean saveYamlAtomic(File file, FileConfiguration config, String label) {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            plugin.getLogger().severe("Failed to create directory for " + label + ": " + parent);
            return false;
        }
        File temporary = null;
        try {
            temporary = File.createTempFile(file.getName(), ".tmp", parent);
            Files.write(temporary.toPath(),
                    config.saveToString().getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temporary.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException exception) {
            plugin.getLogger().severe("Failed to save " + label + ": " + exception.getMessage());
            return false;
        } finally {
            if (temporary != null && temporary.exists() && !temporary.delete()) {
                plugin.getLogger().warning("Could not delete temporary file " + temporary);
            }
        }
    }
}
