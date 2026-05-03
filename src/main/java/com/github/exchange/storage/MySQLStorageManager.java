package com.github.exchange.storage;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.sql.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MySQL-based storage implementation.
 * Bug 10: MySQL database support for better performance and reliability.
 */
public class MySQLStorageManager implements StorageManager {

    private final StockExchangePlugin plugin;
    private final String host;
    private final int port;
    private final String database;
    private final String username;
    private final String password;

    private Connection connection;
    private String activeDriverClass = "unknown";
    private final Object dbLock = new Object();

    // In-memory caches for fast access
    private final Map<Integer, ExchangeItem> itemCache = new ConcurrentHashMap<>();
    private final Map<Integer, Order> orderCache = new ConcurrentHashMap<>();
    private final Map<Integer, Trade> tradeCache = new ConcurrentHashMap<>();
    private final Map<String, EscrowEntry> escrowCache = new ConcurrentHashMap<>();
    private final Map<Integer, ItemStatus> statusCache = new ConcurrentHashMap<>();
    private final Map<String, Integer> warehouseCache = new ConcurrentHashMap<>();
    private final Map<String, BigDecimal> moneyWarehouseCache = new ConcurrentHashMap<>();

    public MySQLStorageManager(StockExchangePlugin plugin) {
        this.plugin = plugin;
        this.host = plugin.getConfig().getString("database.mysql.host", "localhost");
        this.port = plugin.getConfig().getInt("database.mysql.port", 3306);
        this.database = plugin.getConfig().getString("database.mysql.database", "exchange");
        this.username = plugin.getConfig().getString("database.mysql.username", "root");
        this.password = plugin.getConfig().getString("database.mysql.password", "");
    }

    @Override
    public void init() {
        if (!loadCompatibleDriver()) {
            plugin.getLogger().severe("MySQL JDBC driver not found! Please check plugin jar dependency packaging.");
            return;
        }

        connect();
        if (connection == null) {
            throw new IllegalStateException("MySQL connection is null after connect(). Check previous MySQL error logs for SQLState/vendorCode and URL settings.");
        }
        createTables();
        loadAllData();

        plugin.getLogger().info("MySQL storage initialized. Items: " + itemCache.size() +
                ", Orders: " + orderCache.size() + ", Trades: " + tradeCache.size());
    }

    private boolean loadCompatibleDriver() {
        String[] candidates = new String[] {
                "com.mysql.cj.jdbc.Driver",   // Connector/J 8.x/9.x
                "com.mysql.jdbc.Driver"       // Connector/J 5.x
        };

        for (String driverClass : candidates) {
            try {
                Class.forName(driverClass);
                activeDriverClass = driverClass;
                plugin.getLogger().info("MySQL driver loaded: " + driverClass);
                return true;
            } catch (ClassNotFoundException ignored) {
            }
        }
        return false;
    }

    private void connect() {
        String baseHostUrl = "jdbc:mysql://" + host + ":" + port + "/";
        String dbHostUrl = "jdbc:mysql://" + host + ":" + port + "/" + database;
        List<Properties> propertyProfiles = buildConnectionPropertyProfiles();

        try {
            SQLException bootstrapException = null;
            for (Properties profile : propertyProfiles) {
                try (Connection bootstrapConnection = DriverManager.getConnection(baseHostUrl, mergeCredentials(profile));
                     Statement bootstrapStatement = bootstrapConnection.createStatement()) {
                    bootstrapStatement.executeUpdate("CREATE DATABASE IF NOT EXISTS `" + database + "` DEFAULT CHARACTER SET utf8mb4");
                    plugin.getLogger().info("Database ensured (exists or created): " + database);
                    bootstrapException = null;
                    break;
                } catch (SQLException ex) {
                    bootstrapException = ex;
                }
            }

            if (bootstrapException != null) {
                throw bootstrapException;
            }

            connection = null;
            SQLException lastConnectionException = null;
            for (Properties profile : propertyProfiles) {
                try {
                    connection = DriverManager.getConnection(dbHostUrl, mergeCredentials(profile));
                    lastConnectionException = null;
                    break;
                } catch (SQLException ex) {
                    lastConnectionException = ex;
                }
            }

            if (connection == null && lastConnectionException != null) {
                throw lastConnectionException;
            }

            plugin.getLogger().info("Connected to MySQL database: " + database);
            plugin.getLogger().info("MySQL endpoint: " + host + ":" + port + ", user=" + username + ", db=" + database);
            plugin.getLogger().info("MySQL compatibility mode: driver=" + activeDriverClass + " (supports MySQL 5.x/8.x/9.x)");
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to connect to MySQL: " + e.getMessage());
            plugin.getLogger().severe("MySQL details => host=" + host + ", port=" + port + ", db=" + database + ", user=" + username);
            plugin.getLogger().severe("SQLState=" + e.getSQLState() + ", vendorCode=" + e.getErrorCode());
            plugin.getLogger().severe("Likely causes: MySQL service not running, wrong host/port, wrong user/password, user has no privileges, or server blocks this client.");
            e.printStackTrace();
        }
    }

    private List<Properties> buildConnectionPropertyProfiles() {
        List<Properties> profiles = new ArrayList<>();

        Properties modern = new Properties();
        modern.setProperty("useUnicode", "true");
        modern.setProperty("characterEncoding", "utf8");
        modern.setProperty("useSSL", "false");
        modern.setProperty("allowPublicKeyRetrieval", "true");
        modern.setProperty("serverTimezone", "Asia/Shanghai");
        modern.setProperty("connectionTimeZone", "LOCAL");
        profiles.add(modern);

        Properties legacy = new Properties();
        legacy.setProperty("useUnicode", "true");
        legacy.setProperty("characterEncoding", "utf8");
        legacy.setProperty("useSSL", "false");
        legacy.setProperty("serverTimezone", "Asia/Shanghai");
        profiles.add(legacy);

        return profiles;
    }

    private Properties mergeCredentials(Properties baseProperties) {
        Properties merged = new Properties();
        merged.putAll(baseProperties);
        merged.setProperty("user", username);
        merged.setProperty("password", password);
        return merged;
    }

    private boolean ensureConnectionAvailable() {
        synchronized (dbLock) {
            try {
                if (connection != null && !connection.isClosed() && connection.isValid(2)) {
                    return true;
                }
            } catch (SQLException ignored) {
            }

            connect();
            if (connection == null) {
                plugin.getLogger().severe("MySQL connection unavailable after reconnect attempt.");
                return false;
            }

            createTables();
            return true;
        }
    }

    private void refreshAllCachesFromDatabase() {
        synchronized (dbLock) {
            itemCache.clear();
            orderCache.clear();
            tradeCache.clear();
            escrowCache.clear();
            statusCache.clear();
            warehouseCache.clear();
            moneyWarehouseCache.clear();
            loadAllData();
        }
    }

    private boolean prepareForOperation(boolean refreshBeforeRead) {
        if (!ensureConnectionAvailable()) {
            return false;
        }
        if (refreshBeforeRead) {
            refreshAllCachesFromDatabase();
        }
        return true;
    }

    private void createTables() {
        try (Statement stmt = connection.createStatement()) {
            // Exchange items
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS exchange_items (" +
                "  id INT PRIMARY KEY AUTO_INCREMENT," +
                "  material VARCHAR(64) NOT NULL," +
                "  nbt_hash VARCHAR(64) NOT NULL," +
                "  item_base64 TEXT NOT NULL," +
                "  display_name VARCHAR(256) NOT NULL," +
                "  item_name VARCHAR(256) DEFAULT ''," +
                "  item_lore TEXT," +
                "  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP," +
                "  UNIQUE KEY uk_material_nbt (material, nbt_hash)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );

            // Backward-compatible schema migration
            try {
                stmt.executeUpdate("ALTER TABLE exchange_items ADD COLUMN item_name VARCHAR(256) DEFAULT ''");
            } catch (SQLException ignored) {}
            try {
                stmt.executeUpdate("ALTER TABLE exchange_items ADD COLUMN item_lore TEXT");
            } catch (SQLException ignored) {}

            // Orders
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS orders (" +
                "  id INT PRIMARY KEY AUTO_INCREMENT," +
                "  order_type VARCHAR(10) NOT NULL," +
                "  item_id INT NOT NULL," +
                "  player_uuid VARCHAR(36) NOT NULL," +
                "  player_name VARCHAR(32) DEFAULT ''," +
                "  price DECIMAL(16,2) NOT NULL," +
                "  quantity INT NOT NULL," +
                "  filled_qty INT DEFAULT 0," +
                "  status VARCHAR(20) NOT NULL," +
                "  created_at BIGINT NOT NULL," +
                "  updated_at BIGINT NOT NULL," +
                "  KEY idx_item_status (item_id, status)," +
                "  KEY idx_player (player_uuid)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );

            // Trades
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS trades (" +
                "  id INT PRIMARY KEY AUTO_INCREMENT," +
                "  item_id INT NOT NULL," +
                "  buyer_uuid VARCHAR(36) NOT NULL," +
                "  seller_uuid VARCHAR(36) NOT NULL," +
                "  price DECIMAL(16,2) NOT NULL," +
                "  quantity INT NOT NULL," +
                "  total_amount DECIMAL(16,2) NOT NULL," +
                "  buyer_fee DECIMAL(16,2) DEFAULT 0," +
                "  seller_fee DECIMAL(16,2) DEFAULT 0," +
                "  buy_order_id INT DEFAULT 0," +
                "  sell_order_id INT DEFAULT 0," +
                "  traded_at BIGINT NOT NULL," +
                "  KEY idx_item (item_id)," +
                "  KEY idx_buyer (buyer_uuid)," +
                "  KEY idx_seller (seller_uuid)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );

            // Escrow
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS escrow (" +
                "  order_id INT NOT NULL," +
                "  player_uuid VARCHAR(36) NOT NULL," +
                "  asset_type VARCHAR(10) NOT NULL," +
                "  amount DECIMAL(16,2) DEFAULT 0," +
                "  item_base64 TEXT," +
                "  quantity INT DEFAULT 0," +
                "  PRIMARY KEY (order_id, asset_type)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );

            // Item status
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS item_status (" +
                "  item_id INT PRIMARY KEY," +
                "  is_suspended BOOLEAN DEFAULT FALSE," +
                "  last_close DECIMAL(16,2) DEFAULT 0," +
                "  last_open DECIMAL(16,2) DEFAULT 0," +
                "  high_today DECIMAL(16,2) DEFAULT 0," +
                "  low_today DECIMAL(16,2) DEFAULT 0," +
                "  volume_today INT DEFAULT 0" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );

            // Warehouse items
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS warehouse (" +
                "  id INT PRIMARY KEY AUTO_INCREMENT," +
                "  item_base64 TEXT NOT NULL," +
                "  quantity INT NOT NULL" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );

            // Money warehouse
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS money_warehouse (" +
                "  player_uuid VARCHAR(36) PRIMARY KEY," +
                "  amount DECIMAL(16,2) DEFAULT 0" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );

            plugin.getLogger().info("Database tables created/verified.");
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to create tables: " + e.getMessage());
        }
    }

    private void loadAllData() {
        loadAllItems();
        loadAllOrders();
        loadAllTrades();
        loadAllEscrow();
        loadAllStatuses();
        loadAllWarehouse();
        loadAllMoneyWarehouse();
    }

    // ==================== ExchangeItem ====================

    private void loadAllItems() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM exchange_items")) {
            while (rs.next()) {
                ExchangeItem item = new ExchangeItem(
                    rs.getInt("id"),
                    rs.getString("material"),
                    rs.getString("nbt_hash"),
                    rs.getString("item_base64"),
                    rs.getString("display_name"),
                    rs.getTimestamp("created_at")
                );
                item.setItemName(rs.getString("item_name"));
                item.setItemLore(rs.getString("item_lore"));
                itemCache.put(item.getId(), item);
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to load items: " + e.getMessage());
        }
    }

    @Override
    public int insertExchangeItem(ExchangeItem item) {
        if (!prepareForOperation(false)) return -1;
        String sql = "INSERT INTO exchange_items (material, nbt_hash, item_base64, display_name, item_name, item_lore) VALUES (?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, item.getMaterial());
            ps.setString(2, item.getNbtHash());
            ps.setString(3, item.getItemBase64());
            ps.setString(4, item.getDisplayName());
            ps.setString(5, item.getItemName() != null ? item.getItemName() : item.getDisplayName());
            ps.setString(6, item.getItemLore() != null ? item.getItemLore() : "");
            ps.executeUpdate();
            ResultSet rs = ps.getGeneratedKeys();
            if (rs.next()) {
                int id = rs.getInt(1);
                item.setId(id);
                itemCache.put(id, item);
                return id;
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to insert item: " + e.getMessage());
        }
        return -1;
    }

    @Override
    public ExchangeItem getExchangeItem(int id) {
        if (!prepareForOperation(true)) return null;
        return itemCache.get(id);
    }

    @Override
    public ExchangeItem getExchangeItemByHash(String material, String nbtHash) {
        if (!prepareForOperation(true)) return null;
        for (ExchangeItem item : itemCache.values()) {
            if (item.getMaterial().equals(material) && item.getNbtHash().equals(nbtHash)) {
                return item;
            }
        }
        return null;
    }

    @Override
    public List<ExchangeItem> getAllExchangeItems() {
        if (!prepareForOperation(true)) return new ArrayList<>();
        List<ExchangeItem> items = new ArrayList<>(itemCache.values());
        items.sort(Comparator.comparingInt(ExchangeItem::getId));
        return items;
    }

    // ==================== Order ====================

    private void loadAllOrders() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM orders")) {
            while (rs.next()) {
                Order order = new Order(
                    rs.getInt("id"),
                    Order.OrderType.valueOf(rs.getString("order_type")),
                    rs.getInt("item_id"),
                    rs.getString("player_uuid"),
                    rs.getBigDecimal("price"),
                    rs.getInt("quantity"),
                    rs.getInt("filled_qty"),
                    Order.OrderStatus.valueOf(rs.getString("status")),
                    new Timestamp(rs.getLong("created_at")),
                    new Timestamp(rs.getLong("updated_at"))
                );
                order.setPlayerName(rs.getString("player_name"));
                orderCache.put(order.getId(), order);
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to load orders: " + e.getMessage());
        }
    }

    @Override
    public int insertOrder(Order order) {
        if (!prepareForOperation(false)) return -1;
        String sql = "INSERT INTO orders (order_type, item_id, player_uuid, player_name, price, quantity, filled_qty, status, created_at, updated_at) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, order.getOrderType().name());
            ps.setInt(2, order.getItemId());
            ps.setString(3, order.getPlayerUuid());
            ps.setString(4, order.getPlayerName() != null ? order.getPlayerName() : "");
            ps.setBigDecimal(5, order.getPrice());
            ps.setInt(6, order.getQuantity());
            ps.setInt(7, order.getFilledQty());
            ps.setString(8, order.getStatus().name());
            long now = System.currentTimeMillis();
            ps.setLong(9, order.getCreatedAt() != null ? order.getCreatedAt().getTime() : now);
            ps.setLong(10, now);
            ps.executeUpdate();
            ResultSet rs = ps.getGeneratedKeys();
            if (rs.next()) {
                int id = rs.getInt(1);
                order.setId(id);
                if (order.getCreatedAt() == null) order.setCreatedAt(new Timestamp(now));
                order.setUpdatedAt(new Timestamp(now));
                orderCache.put(id, order);
                return id;
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to insert order: " + e.getMessage());
        }
        return -1;
    }

    @Override
    public void updateOrder(Order order) {
        if (!prepareForOperation(false)) return;
        String sql = "UPDATE orders SET filled_qty=?, status=?, updated_at=? WHERE id=?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, order.getFilledQty());
            ps.setString(2, order.getStatus().name());
            ps.setLong(3, System.currentTimeMillis());
            ps.setInt(4, order.getId());
            ps.executeUpdate();
            order.setUpdatedAt(new Timestamp(System.currentTimeMillis()));
            orderCache.put(order.getId(), order);
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to update order " + order.getId() + ": " + e.getMessage());
        }
    }

    @Override
    public Order getOrder(int id) {
        if (!prepareForOperation(true)) return null;
        return orderCache.get(id);
    }

    @Override
    public List<Order> getActiveOrdersByItem(int itemId, Order.OrderType orderType) {
        if (!prepareForOperation(true)) return new ArrayList<>();
        List<Order> result = new ArrayList<>();
        for (Order order : orderCache.values()) {
            if (order.getItemId() == itemId && order.getOrderType() == orderType && order.isActive()) {
                result.add(order);
            }
        }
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

    @Override
    public List<Order> getOrdersByPlayer(String playerUuid) {
        if (!prepareForOperation(true)) return new ArrayList<>();
        List<Order> result = new ArrayList<>();
        for (Order order : orderCache.values()) {
            if (order.getPlayerUuid().equals(playerUuid)) {
                result.add(order);
            }
        }
        result.sort((a, b) -> Long.compare(b.getCreatedAt().getTime(), a.getCreatedAt().getTime()));
        return result;
    }

    // ==================== Trade ====================

    private void loadAllTrades() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM trades")) {
            while (rs.next()) {
                Trade trade = new Trade(
                    rs.getInt("id"),
                    rs.getInt("item_id"),
                    rs.getString("buyer_uuid"),
                    rs.getString("seller_uuid"),
                    rs.getBigDecimal("price"),
                    rs.getInt("quantity"),
                    rs.getBigDecimal("total_amount"),
                    rs.getBigDecimal("buyer_fee"),
                    rs.getBigDecimal("seller_fee"),
                    rs.getInt("buy_order_id"),
                    rs.getInt("sell_order_id"),
                    new Timestamp(rs.getLong("traded_at"))
                );
                tradeCache.put(trade.getId(), trade);
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to load trades: " + e.getMessage());
        }
    }

    @Override
    public int insertTrade(Trade trade) {
        if (!prepareForOperation(false)) return -1;
        String sql = "INSERT INTO trades (item_id, buyer_uuid, seller_uuid, price, quantity, total_amount, buyer_fee, seller_fee, buy_order_id, sell_order_id, traded_at) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, trade.getItemId());
            ps.setString(2, trade.getBuyerUuid());
            ps.setString(3, trade.getSellerUuid());
            ps.setBigDecimal(4, trade.getPrice());
            ps.setInt(5, trade.getQuantity());
            ps.setBigDecimal(6, trade.getTotalAmount());
            ps.setBigDecimal(7, trade.getBuyerFee());
            ps.setBigDecimal(8, trade.getSellerFee());
            ps.setInt(9, trade.getBuyOrderId());
            ps.setInt(10, trade.getSellOrderId());
            long now = System.currentTimeMillis();
            ps.setLong(11, trade.getTradedAt() != null ? trade.getTradedAt().getTime() : now);
            ps.executeUpdate();
            ResultSet rs = ps.getGeneratedKeys();
            if (rs.next()) {
                int id = rs.getInt(1);
                trade.setId(id);
                if (trade.getTradedAt() == null) trade.setTradedAt(new Timestamp(now));
                tradeCache.put(id, trade);
                return id;
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to insert trade: " + e.getMessage());
        }
        return -1;
    }

    @Override
    public List<Trade> getTradesByPlayer(String playerUuid, int limit, int offset) {
        if (!prepareForOperation(true)) return new ArrayList<>();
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

    @Override
    public List<Trade> getTradesByItem(int itemId, int limit) {
        if (!prepareForOperation(true)) return new ArrayList<>();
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

    @Override
    public Trade getLastTrade(int itemId) {
        if (!prepareForOperation(true)) return null;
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
        if (!prepareForOperation(true)) return null;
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
        if (!prepareForOperation(true)) return null;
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
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM escrow")) {
            while (rs.next()) {
                EscrowEntry entry = new EscrowEntry(
                    rs.getInt("order_id"),
                    rs.getString("player_uuid"),
                    EscrowEntry.AssetType.valueOf(rs.getString("asset_type")),
                    rs.getBigDecimal("amount"),
                    rs.getString("item_base64"),
                    rs.getInt("quantity")
                );
                escrowCache.put(escrowKey(entry.getOrderId(), entry.getAssetType()), entry);
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to load escrow: " + e.getMessage());
        }
    }

    private String escrowKey(int orderId, EscrowEntry.AssetType type) {
        return orderId + "_" + type.name();
    }

    @Override
    public void insertEscrow(EscrowEntry entry) {
        if (!prepareForOperation(false)) return;
        String sql = "REPLACE INTO escrow (order_id, player_uuid, asset_type, amount, item_base64, quantity) VALUES (?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, entry.getOrderId());
            ps.setString(2, entry.getPlayerUuid());
            ps.setString(3, entry.getAssetType().name());
            ps.setBigDecimal(4, entry.getAmount() != null ? entry.getAmount() : BigDecimal.ZERO);
            // Do not bind SQL NULL here (some shaded/duplicated MySQL driver classloader
            // combinations may throw NullValueEncoder class-cast errors).
            // Persist empty string for non-item escrow rows instead.
            ps.setString(5, entry.getItemBase64() != null ? entry.getItemBase64() : "");
            ps.setInt(6, entry.getQuantity());
            ps.executeUpdate();
            escrowCache.put(escrowKey(entry.getOrderId(), entry.getAssetType()), entry);
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to insert escrow: " + e.getMessage());
        }
    }

    @Override
    public EscrowEntry getEscrow(int orderId, EscrowEntry.AssetType assetType) {
        if (!prepareForOperation(true)) return null;
        return escrowCache.get(escrowKey(orderId, assetType));
    }

    @Override
    public void deleteEscrow(int orderId, EscrowEntry.AssetType assetType) {
        if (!prepareForOperation(false)) return;
        String sql = "DELETE FROM escrow WHERE order_id=? AND asset_type=?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, orderId);
            ps.setString(2, assetType.name());
            ps.executeUpdate();
            escrowCache.remove(escrowKey(orderId, assetType));
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to delete escrow: " + e.getMessage());
        }
    }

    // ==================== ItemStatus ====================

    private void loadAllStatuses() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM item_status")) {
            while (rs.next()) {
                ItemStatus status = new ItemStatus(
                    rs.getInt("item_id"),
                    rs.getBoolean("is_suspended"),
                    rs.getBigDecimal("last_close"),
                    rs.getBigDecimal("last_open"),
                    rs.getBigDecimal("high_today"),
                    rs.getBigDecimal("low_today"),
                    rs.getInt("volume_today")
                );
                statusCache.put(status.getItemId(), status);
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to load statuses: " + e.getMessage());
        }
    }

    @Override
    public void upsertItemStatus(ItemStatus status) {
        if (!prepareForOperation(false)) return;
        String sql = "REPLACE INTO item_status (item_id, is_suspended, last_close, last_open, high_today, low_today, volume_today) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, status.getItemId());
            ps.setBoolean(2, status.isSuspended());
            ps.setBigDecimal(3, status.getLastClose() != null ? status.getLastClose() : BigDecimal.ZERO);
            ps.setBigDecimal(4, status.getLastOpen() != null ? status.getLastOpen() : BigDecimal.ZERO);
            ps.setBigDecimal(5, status.getHighToday() != null ? status.getHighToday() : BigDecimal.ZERO);
            ps.setBigDecimal(6, status.getLowToday() != null ? status.getLowToday() : BigDecimal.ZERO);
            ps.setInt(7, status.getVolumeToday());
            ps.executeUpdate();
            statusCache.put(status.getItemId(), status);
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to upsert status: " + e.getMessage());
        }
    }

    @Override
    public ItemStatus getItemStatus(int itemId) {
        if (!prepareForOperation(true)) return null;
        return statusCache.get(itemId);
    }

    // ==================== Warehouse (Items) ====================

    private void loadAllWarehouse() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM warehouse")) {
            while (rs.next()) {
                String itemBase64 = rs.getString("item_base64");
                int quantity = rs.getInt("quantity");
                if (itemBase64 != null && quantity > 0) {
                    warehouseCache.put(itemBase64, warehouseCache.getOrDefault(itemBase64, 0) + quantity);
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to load warehouse: " + e.getMessage());
        }
    }

    @Override
    public void addToWarehouse(String itemBase64, int quantity) {
        if (!prepareForOperation(true)) return;
        if (itemBase64 == null || quantity <= 0) return;
        warehouseCache.put(itemBase64, warehouseCache.getOrDefault(itemBase64, 0) + quantity);
        saveWarehouse();
    }

    @Override
    public int getWarehouseQuantity(String itemBase64) {
        if (!prepareForOperation(true)) return 0;
        return warehouseCache.getOrDefault(itemBase64, 0);
    }

    @Override
    public boolean takeFromWarehouse(String itemBase64, int quantity) {
        if (!prepareForOperation(true)) return false;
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
        if (!prepareForOperation(true)) return new HashMap<>();
        return new HashMap<>(warehouseCache);
    }

    private void saveWarehouse() {
        try {
            connection.createStatement().executeUpdate("DELETE FROM warehouse");
            String sql = "INSERT INTO warehouse (item_base64, quantity) VALUES (?, ?)";
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                for (Map.Entry<String, Integer> entry : warehouseCache.entrySet()) {
                    if (entry.getValue() <= 0) continue;
                    ps.setString(1, entry.getKey());
                    ps.setInt(2, entry.getValue());
                    ps.executeUpdate();
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to save warehouse: " + e.getMessage());
        }
    }

    // ==================== Money Warehouse ====================

    private void loadAllMoneyWarehouse() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM money_warehouse")) {
            while (rs.next()) {
                String playerUuid = rs.getString("player_uuid");
                BigDecimal amount = rs.getBigDecimal("amount");
                if (playerUuid != null && amount.compareTo(BigDecimal.ZERO) > 0) {
                    moneyWarehouseCache.put(playerUuid, moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO).add(amount));
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to load money warehouse: " + e.getMessage());
        }
    }

    @Override
    public void addToMoneyWarehouse(String playerUuid, BigDecimal amount) {
        if (!prepareForOperation(true)) return;
        if (playerUuid == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return;
        moneyWarehouseCache.put(playerUuid, moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO).add(amount));
        saveMoneyWarehouse();
    }

    @Override
    public BigDecimal getMoneyWarehouseBalance(String playerUuid) {
        if (!prepareForOperation(true)) return BigDecimal.ZERO;
        return moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO);
    }

    @Override
    public boolean takeFromMoneyWarehouse(String playerUuid, BigDecimal amount) {
        if (!prepareForOperation(true)) return false;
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
        try {
            connection.createStatement().executeUpdate("DELETE FROM money_warehouse");
            String sql = "INSERT INTO money_warehouse (player_uuid, amount) VALUES (?, ?)";
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                for (Map.Entry<String, BigDecimal> entry : moneyWarehouseCache.entrySet()) {
                    if (entry.getValue().compareTo(BigDecimal.ZERO) <= 0) continue;
                    ps.setString(1, entry.getKey());
                    ps.setBigDecimal(2, entry.getValue());
                    ps.executeUpdate();
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to save money warehouse: " + e.getMessage());
        }
    }

    // ==================== Withdraw ====================

    @Override
    public void withdrawWarehouse(Player player) {
        if (!prepareForOperation(true)) {
            player.sendMessage("§c数据库暂不可用，请稍后重试。");
            return;
        }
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
        Map<String, Integer> toRemove = new HashMap<>();
        for (Map.Entry<String, Integer> entry : warehouseCache.entrySet()) {
            if (entry.getValue() <= 0) continue;
            ItemStack itemStack = com.github.exchange.util.ItemSerializer.itemFromBase64(entry.getKey());
            if (itemStack == null) continue;

            int quantity = entry.getValue();
            itemStack.setAmount(quantity);

            HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(itemStack);
            if (leftover.isEmpty()) {
                toRemove.put(entry.getKey(), quantity);
                totalItems += quantity;
            } else {
                int added = quantity - leftover.get(0).getAmount();
                if (added > 0) {
                    toRemove.put(entry.getKey(), added);
                    totalItems += added;
                }
                player.sendMessage("§c背包空间不足，部分物品无法提取。");
                break;
            }
        }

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
        if (!prepareForOperation(true)) {
            player.sendMessage("§c数据库暂不可用，请稍后重试。");
            return;
        }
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
        if (!prepareForOperation(true)) {
            player.sendMessage("§c数据库暂不可用，请稍后重试。");
            return;
        }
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

    @Override
    public void shutdown() {
        try {
            if (connection != null && !connection.isClosed()) {
                connection.close();
                plugin.getLogger().info("MySQL connection closed.");
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Error closing MySQL connection: " + e.getMessage());
        }
    }
}