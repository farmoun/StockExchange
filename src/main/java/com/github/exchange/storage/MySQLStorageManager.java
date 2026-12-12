package com.github.exchange.storage;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
    private final boolean manageSchema;

    private Driver mysqlDriver;
    private Connection connection;
    private String activeDriverClass = "unknown";
    private final Object dbLock = new Object();
    private final ThreadLocal<Boolean> activeTransaction = new ThreadLocal<>();
    private final ThreadLocal<Boolean> lastCommitUncertain =
            ThreadLocal.withInitial(() -> Boolean.FALSE);
    private volatile Thread transactionOwner;
    private volatile boolean cacheLoadFailed;
    private boolean advisoryLockHeld;

    // In-memory caches for fast access
    private final Map<Integer, ExchangeItem> itemCache = new ConcurrentHashMap<>();
    private final Map<Integer, Order> orderCache = new ConcurrentHashMap<>();
    private final Map<Integer, Trade> tradeCache = new ConcurrentHashMap<>();
    private final Map<String, EscrowEntry> escrowCache = new ConcurrentHashMap<>();
    private final Map<Integer, ItemStatus> statusCache = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Integer>> warehouseCache = new ConcurrentHashMap<>();
    private final Map<String, Integer> legacyWarehouseCache = new ConcurrentHashMap<>();
    private final Map<String, BigDecimal> moneyWarehouseCache = new ConcurrentHashMap<>();

    public MySQLStorageManager(StockExchangePlugin plugin) {
        this.plugin = plugin;
        this.host = plugin.getConfig().getString("database.mysql.host", "localhost");
        this.port = plugin.getConfig().getInt("database.mysql.port", 3306);
        this.database = plugin.getConfig().getString("database.mysql.database", "exchange");
        this.username = plugin.getConfig().getString("database.mysql.username", "root");
        this.password = plugin.getConfig().getString("database.mysql.password", "");
        this.manageSchema = plugin.getConfig().getBoolean(
                "database.mysql.manage_schema", true);
    }

    @Override
    public void init() {
        synchronized (dbLock) {
            if (!database.matches("[A-Za-z0-9_]+")) {
                throw new IllegalStateException(
                        "database.mysql.database must contain only letters, digits, and underscores");
            }
            try {
                mysqlDriver = loadCompatibleDriver();
                connect();
                acquireSingleWriterLock();
                if (manageSchema) createTables(); else verifySchema();
                if (!refreshAllCachesFromDatabase()) {
                    throw new SQLException("Could not load all MySQL caches.");
                }
            } catch (SQLException e) {
                logConnectionFailure("initial connection", e);
                closeConnectionQuietly();
                throw new IllegalStateException("Failed to initialize MySQL storage.", e);
            }

            plugin.getLogger().info("MySQL storage initialized. Items: " + itemCache.size() +
                    ", Orders: " + orderCache.size() + ", Trades: " + tradeCache.size());
        }
    }

    @Override
    public boolean beginTransaction() {
        synchronized (dbLock) {
            if (Boolean.TRUE.equals(activeTransaction.get())) return false;
            if (transactionOwner != null && transactionOwner != Thread.currentThread()) {
                return false;
            }
            if (!ensureConnectionAvailable()) return false;
            try {
                connection.setAutoCommit(false);
                activeTransaction.set(Boolean.TRUE);
                transactionOwner = Thread.currentThread();
                lastCommitUncertain.set(Boolean.FALSE);
                return true;
            } catch (SQLException exception) {
                plugin.getLogger().severe("Could not begin MySQL transaction: "
                        + exception.getMessage());
                return false;
            }
        }
    }

    @Override
    public boolean commitTransaction() {
        synchronized (dbLock) {
            if (!Boolean.TRUE.equals(activeTransaction.get())) return false;
            lastCommitUncertain.set(Boolean.FALSE);
            try {
                connection.commit();
                activeTransaction.remove();
                transactionOwner = null;
                try {
                    connection.setAutoCommit(true);
                } catch (SQLException autoCommitFailure) {
                    plugin.getLogger().warning(
                            "Transaction committed, but auto-commit restore failed: "
                                    + autoCommitFailure.getMessage());
                    closeConnectionQuietly();
                }
                return true;
            } catch (SQLException exception) {
                plugin.getLogger().severe("Could not commit MySQL transaction: "
                        + exception.getMessage());
                lastCommitUncertain.set(Boolean.TRUE);
                activeTransaction.remove();
                transactionOwner = null;
                closeConnectionQuietly();
                plugin.getLogger().severe(
                        "MySQL commit outcome is uncertain; automatic compensation is disabled.");
                return false;
            }
        }
    }

    @Override
    public boolean isLastCommitUncertain() {
        boolean uncertain = Boolean.TRUE.equals(lastCommitUncertain.get());
        lastCommitUncertain.remove();
        return uncertain;
    }

    @Override
    public void rollbackTransaction() {
        synchronized (dbLock) {
            if (!Boolean.TRUE.equals(activeTransaction.get())) return;
            try {
                connection.rollback();
                connection.setAutoCommit(true);
            } catch (SQLException exception) {
                plugin.getLogger().severe("Could not roll back MySQL transaction: "
                        + exception.getMessage());
            } finally {
                activeTransaction.remove();
                transactionOwner = null;
                if (!refreshAllCachesFromDatabase()) {
                    plugin.getLogger().severe(
                            "Rollback completed, but MySQL cache refresh failed.");
                    closeConnectionQuietly();
                }
            }
        }
    }

    private Driver loadCompatibleDriver() {
        String[] candidates = new String[] {
                "com.mysql.cj.jdbc.Driver",   // Connector/J 8.x/9.x
                "com.mysql.jdbc.Driver"       // Connector/J 5.x
        };

        Throwable lastFailure = null;
        for (String driverClass : candidates) {
            try {
                Class<?> driverType = Class.forName(
                        driverClass, true, MySQLStorageManager.class.getClassLoader());
                Object instance = driverType.getDeclaredConstructor().newInstance();
                if (!(instance instanceof Driver)) {
                    throw new IllegalStateException(driverClass + " does not implement java.sql.Driver");
                }
                Driver driver = (Driver) instance;
                activeDriverClass = driverClass;
                plugin.getLogger().info("MySQL driver loaded with plugin classloader: " + driverClass);
                return driver;
            } catch (Exception | LinkageError e) {
                lastFailure = e;
                plugin.getLogger().warning("MySQL driver unavailable: " + driverClass +
                        " (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")");
            }
        }

        throw new IllegalStateException(
                "MySQL JDBC driver not found in the plugin classloader. Check plugin jar dependency packaging.",
                lastFailure);
    }

    private void connect() throws SQLException {
        if (mysqlDriver == null) {
            throw new SQLException("MySQL JDBC driver has not been loaded.");
        }

        closeConnectionQuietly();
        String baseHostUrl = "jdbc:mysql://" + host + ":" + port + "/";
        String dbHostUrl = "jdbc:mysql://" + host + ":" + port + "/" + database;
        List<Properties> propertyProfiles = buildConnectionPropertyProfiles();

        // Most production users already have a database and may not have
        // CREATE DATABASE privileges. Try the target database first.
        for (Properties profile : propertyProfiles) {
            Connection direct = null;
            try {
                direct = openConnection(dbHostUrl, mergeCredentials(profile));
                connection = direct;
                plugin.getLogger().info("Connected to existing MySQL database: " + database);
                return;
            } catch (SQLException ignored) {
                closeQuietly(direct);
            }
        }

        SQLException bootstrapException = null;
        boolean databaseReady = false;
        for (Properties profile : propertyProfiles) {
            Connection bootstrapConnection = null;
            try {
                bootstrapConnection = openConnection(baseHostUrl, mergeCredentials(profile));
                try (Statement bootstrapStatement = bootstrapConnection.createStatement()) {
                    bootstrapStatement.executeUpdate("CREATE DATABASE IF NOT EXISTS `" + database + "` DEFAULT CHARACTER SET utf8mb4");
                }
                plugin.getLogger().info("Database ensured (exists or created): " + database);
                databaseReady = true;
                break;
            } catch (SQLException ex) {
                bootstrapException = ex;
            } finally {
                closeQuietly(bootstrapConnection);
            }
        }

        if (!databaseReady) {
            throw bootstrapException != null
                    ? bootstrapException
                    : new SQLException("Unable to open MySQL bootstrap connection.");
        }

        SQLException lastConnectionException = null;
        for (Properties profile : propertyProfiles) {
            Connection candidate = null;
            try {
                candidate = openConnection(dbHostUrl, mergeCredentials(profile));
                connection = candidate;
                lastConnectionException = null;
                break;
            } catch (SQLException ex) {
                lastConnectionException = ex;
                closeQuietly(candidate);
            }
        }

        if (connection == null) {
            throw lastConnectionException != null
                    ? lastConnectionException
                    : new SQLException("Unable to open MySQL database connection.");
        }

        plugin.getLogger().info("Connected to MySQL database: " + database);
        plugin.getLogger().info("MySQL endpoint: " + host + ":" + port + ", user=" + username + ", db=" + database);
        plugin.getLogger().info("MySQL compatibility mode: driver=" + activeDriverClass + " (direct Driver.connect)");
    }

    private Connection openConnection(String url, Properties properties) throws SQLException {
        Connection opened = mysqlDriver.connect(url, properties);
        if (opened == null) {
            throw new SQLException("Loaded JDBC driver " + activeDriverClass +
                    " does not accept URL: " + url);
        }
        return opened;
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
            if (transactionOwner != null && transactionOwner != Thread.currentThread()) {
                return false;
            }
            if (isConnectionUsable()) {
                return true;
            }
            if (Boolean.TRUE.equals(activeTransaction.get())) {
                plugin.getLogger().severe("MySQL connection was lost inside a transaction.");
                return false;
            }

            closeConnectionQuietly();
            try {
                connect();
                acquireSingleWriterLock();
                if (manageSchema) createTables(); else verifySchema();
                if (!refreshAllCachesFromDatabase()) {
                    throw new SQLException("Could not refresh MySQL caches after reconnect.");
                }
                plugin.getLogger().info("MySQL connection restored; all caches refreshed from database.");
                return true;
            } catch (SQLException e) {
                logConnectionFailure("reconnect", e);
                closeConnectionQuietly();
                return false;
            }
        }
    }

    private boolean isConnectionUsable() {
        try {
            return connection != null && !connection.isClosed() && connection.isValid(2);
        } catch (SQLException e) {
            return false;
        }
    }

    private void acquireSingleWriterLock() throws SQLException {
        if (advisoryLockHeld) return;
        String lockName = "stockexchange:" + database;
        try (PreparedStatement ps = connection.prepareStatement("SELECT GET_LOCK(?, 0)")) {
            ps.setString(1, lockName);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getInt(1) != 1) {
                    throw new SQLException(
                            "Another server process holds the StockExchange database lock.");
                }
                advisoryLockHeld = true;
            }
        }
    }

    private void releaseSingleWriterLock() {
        if (!advisoryLockHeld || connection == null) return;
        String lockName = "stockexchange:" + database;
        try (PreparedStatement ps = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            ps.setString(1, lockName);
            ps.executeQuery().close();
        } catch (SQLException exception) {
            plugin.getLogger().warning("Could not release MySQL storage lock: "
                    + exception.getMessage());
        } finally {
            advisoryLockHeld = false;
        }
    }

    private boolean refreshAllCachesFromDatabase() {
        synchronized (dbLock) {
            itemCache.clear();
            orderCache.clear();
            tradeCache.clear();
            escrowCache.clear();
            statusCache.clear();
            warehouseCache.clear();
            legacyWarehouseCache.clear();
            moneyWarehouseCache.clear();
            cacheLoadFailed = false;
            loadAllData();
            return !cacheLoadFailed;
        }
    }

    private void createTables() throws SQLException {
        try (Statement stmt = connection.createStatement()) {
            // Exchange items
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS exchange_items (" +
                "  id INT PRIMARY KEY AUTO_INCREMENT," +
                "  material VARCHAR(64) NOT NULL," +
                "  nbt_hash VARCHAR(96) NOT NULL," +
                "  item_base64 TEXT NOT NULL," +
                "  display_name VARCHAR(256) NOT NULL," +
                "  item_name VARCHAR(256) DEFAULT ''," +
                "  item_lore TEXT," +
                "  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP," +
                "  UNIQUE KEY uk_material_nbt (material, nbt_hash)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );

            // Backward-compatible schema migration
            ensureColumn(stmt, "exchange_items", "item_name",
                    "ALTER TABLE exchange_items ADD COLUMN item_name VARCHAR(256) DEFAULT ''");
            ensureColumn(stmt, "exchange_items", "item_lore",
                    "ALTER TABLE exchange_items ADD COLUMN item_lore TEXT");
            stmt.executeUpdate(
                    "ALTER TABLE exchange_items MODIFY nbt_hash VARCHAR(96) NOT NULL");

            // Orders
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS orders (" +
                "  id INT PRIMARY KEY AUTO_INCREMENT," +
                "  order_type VARCHAR(10) NOT NULL," +
                "  item_id INT NOT NULL," +
                "  player_uuid VARCHAR(36) NOT NULL," +
                "  player_name VARCHAR(32) DEFAULT ''," +
                "  price DECIMAL(24,8) NOT NULL," +
                "  quantity INT NOT NULL," +
                "  filled_qty INT DEFAULT 0," +
                "  status VARCHAR(20) NOT NULL," +
                "  created_at BIGINT NOT NULL," +
                "  updated_at BIGINT NOT NULL," +
                "  gross_traded DECIMAL(24,8) DEFAULT 0," +
                "  fee_paid DECIMAL(24,8) DEFAULT 0," +
                "  KEY idx_item_status (item_id, status)," +
                "  KEY idx_player (player_uuid)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );
            ensureColumn(stmt, "orders", "gross_traded",
                    "ALTER TABLE orders ADD COLUMN gross_traded DECIMAL(24,8) DEFAULT 0");
            ensureColumn(stmt, "orders", "fee_paid",
                    "ALTER TABLE orders ADD COLUMN fee_paid DECIMAL(24,8) DEFAULT 0");

            // Trades
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS trades (" +
                "  id INT PRIMARY KEY AUTO_INCREMENT," +
                "  item_id INT NOT NULL," +
                "  buyer_uuid VARCHAR(36) NOT NULL," +
                "  seller_uuid VARCHAR(36) NOT NULL," +
                "  price DECIMAL(24,8) NOT NULL," +
                "  quantity INT NOT NULL," +
                "  total_amount DECIMAL(24,8) NOT NULL," +
                "  buyer_fee DECIMAL(24,8) DEFAULT 0," +
                "  seller_fee DECIMAL(24,8) DEFAULT 0," +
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
                "  amount DECIMAL(24,8) DEFAULT 0," +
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
                "  last_close DECIMAL(24,8) DEFAULT 0," +
                "  last_open DECIMAL(24,8) DEFAULT 0," +
                "  high_today DECIMAL(24,8) DEFAULT 0," +
                "  low_today DECIMAL(24,8) DEFAULT 0," +
                "  volume_today INT DEFAULT 0," +
                "  trading_date DATE" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );
            ensureColumn(stmt, "item_status", "trading_date",
                    "ALTER TABLE item_status ADD COLUMN trading_date DATE");

            // The pre-player warehouse was global. Preserve every row by renaming it first.
            migrateLegacyWarehouseTable(stmt);

            // Per-player warehouse items
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS warehouse (" +
                "  player_uuid VARCHAR(36) NOT NULL," +
                "  item_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL," +
                "  item_base64 LONGTEXT NOT NULL," +
                "  quantity INT NOT NULL," +
                "  PRIMARY KEY (player_uuid, item_key)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );

            // Money warehouse
            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS money_warehouse (" +
                "  player_uuid VARCHAR(36) PRIMARY KEY," +
                "  amount DECIMAL(24,8) DEFAULT 0" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
            );

            stmt.executeUpdate("ALTER TABLE orders MODIFY price DECIMAL(24,8) NOT NULL");
            stmt.executeUpdate("ALTER TABLE trades MODIFY price DECIMAL(24,8) NOT NULL");
            stmt.executeUpdate("ALTER TABLE trades MODIFY total_amount DECIMAL(24,8) NOT NULL");
            stmt.executeUpdate("ALTER TABLE trades MODIFY buyer_fee DECIMAL(24,8) DEFAULT 0");
            stmt.executeUpdate("ALTER TABLE trades MODIFY seller_fee DECIMAL(24,8) DEFAULT 0");
            stmt.executeUpdate("ALTER TABLE escrow MODIFY amount DECIMAL(24,8) DEFAULT 0");
            stmt.executeUpdate("ALTER TABLE item_status MODIFY last_close DECIMAL(24,8) DEFAULT 0");
            stmt.executeUpdate("ALTER TABLE item_status MODIFY last_open DECIMAL(24,8) DEFAULT 0");
            stmt.executeUpdate("ALTER TABLE item_status MODIFY high_today DECIMAL(24,8) DEFAULT 0");
            stmt.executeUpdate("ALTER TABLE item_status MODIFY low_today DECIMAL(24,8) DEFAULT 0");
            stmt.executeUpdate("ALTER TABLE money_warehouse MODIFY amount DECIMAL(24,8) DEFAULT 0");

            plugin.getLogger().info("Database tables created/verified.");
        }
    }

    private void verifySchema() throws SQLException {
        String[] tables = {
                "exchange_items", "orders", "trades", "escrow",
                "item_status", "warehouse", "money_warehouse"
        };
        for (String table : tables) {
            if (!tableExists(table)) {
                throw new SQLException("Required table is missing: " + table
                        + ". Set database.mysql.manage_schema=true for first install.");
            }
        }
        String[][] requiredColumns = {
                {"exchange_items", "id"}, {"exchange_items", "material"},
                {"exchange_items", "nbt_hash"}, {"exchange_items", "item_base64"},
                {"orders", "id"}, {"orders", "order_type"}, {"orders", "item_id"},
                {"orders", "player_uuid"}, {"orders", "price"}, {"orders", "quantity"},
                {"orders", "filled_qty"}, {"orders", "status"},
                {"orders", "gross_traded"}, {"orders", "fee_paid"},
                {"trades", "buyer_uuid"}, {"trades", "seller_uuid"},
                {"trades", "price"}, {"trades", "quantity"},
                {"trades", "total_amount"}, {"trades", "buyer_fee"},
                {"trades", "seller_fee"}, {"trades", "buy_order_id"},
                {"trades", "sell_order_id"}, {"trades", "traded_at"},
                {"escrow", "order_id"}, {"escrow", "asset_type"},
                {"escrow", "amount"}, {"escrow", "quantity"},
                {"item_status", "item_id"}, {"item_status", "trading_date"},
                {"warehouse", "player_uuid"}, {"warehouse", "item_key"},
                {"warehouse", "quantity"}, {"money_warehouse", "amount"}
        };
        for (String[] required : requiredColumns) {
            if (!columnExists(required[0], required[1])) {
                throw new SQLException("Required column is missing: "
                        + required[0] + "." + required[1]
                        + ". Set database.mysql.manage_schema=true once.");
            }
        }
    }

    private void ensureColumn(Statement stmt, String tableName, String columnName, String alterSql)
            throws SQLException {
        if (!columnExists(tableName, columnName)) {
            stmt.executeUpdate(alterSql);
        }
    }

    private boolean tableExists(String tableName) throws SQLException {
        String sql = "SELECT 1 FROM information_schema.tables " +
                "WHERE table_schema = DATABASE() AND table_name = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private boolean columnExists(String tableName, String columnName) throws SQLException {
        String sql = "SELECT 1 FROM information_schema.columns " +
                "WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, tableName);
            ps.setString(2, columnName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void migrateLegacyWarehouseTable(Statement stmt) throws SQLException {
        if (!tableExists("warehouse") || columnExists("warehouse", "player_uuid")) {
            return;
        }
        if (tableExists("warehouse_legacy")) {
            throw new SQLException("Warehouse migration blocked: both legacy-shaped warehouse " +
                    "and warehouse_legacy exist. Rename or merge them manually to avoid data loss.");
        }

        stmt.executeUpdate("RENAME TABLE warehouse TO warehouse_legacy");
        plugin.getLogger().info("Migrated global warehouse table to warehouse_legacy without deleting rows.");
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
            cacheLoadFailed = true;
            plugin.getLogger().severe("Failed to load items: " + e.getMessage());
        }
    }

    @Override
    public int insertExchangeItem(ExchangeItem item) {
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return -1;
            String sql = "INSERT INTO exchange_items (material, nbt_hash, item_base64, display_name, item_name, item_lore) VALUES (?, ?, ?, ?, ?, ?)";
            try (PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, item.getMaterial());
                ps.setString(2, item.getNbtHash());
                ps.setString(3, item.getItemBase64());
                ps.setString(4, item.getDisplayName());
                ps.setString(5, item.getItemName() != null ? item.getItemName() : item.getDisplayName());
                ps.setString(6, item.getItemLore() != null ? item.getItemLore() : "");
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) {
                        int id = rs.getInt(1);
                        item.setId(id);
                        itemCache.put(id, item);
                        return id;
                    }
                }
                plugin.getLogger().severe("Inserted exchange item but MySQL returned no generated key.");
            } catch (SQLException e) {
                plugin.getLogger().severe("Failed to insert item: " + sqlError(e));
            }
            return -1;
        }
    }

    @Override
    public ExchangeItem getExchangeItem(int id) {
        if (!ensureConnectionAvailable()) return null;
        return itemCache.get(id);
    }

    @Override
    public ExchangeItem getExchangeItemByHash(String material, String nbtHash) {
        if (!ensureConnectionAvailable()) return null;
        for (ExchangeItem item : itemCache.values()) {
            if (item.getMaterial().equals(material) && item.getNbtHash().equals(nbtHash)) {
                return item;
            }
        }
        return null;
    }

    @Override
    public List<ExchangeItem> getAllExchangeItems() {
        if (!ensureConnectionAvailable()) return new ArrayList<>();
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
                order.setGrossTraded(rs.getBigDecimal("gross_traded"));
                order.setFeePaid(rs.getBigDecimal("fee_paid"));
                orderCache.put(order.getId(), order);
            }
        } catch (SQLException e) {
            cacheLoadFailed = true;
            plugin.getLogger().severe("Failed to load orders: " + e.getMessage());
        }
    }

    @Override
    public int insertOrder(Order order) {
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return -1;
        String sql = "INSERT INTO orders (order_type, item_id, player_uuid, player_name, price, quantity, filled_qty, status, created_at, updated_at, gross_traded, fee_paid) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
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
            ps.setBigDecimal(11, order.getGrossTraded() != null
                    ? order.getGrossTraded() : BigDecimal.ZERO);
            ps.setBigDecimal(12, order.getFeePaid() != null
                    ? order.getFeePaid() : BigDecimal.ZERO);
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) {
                        int id = rs.getInt(1);
                        order.setId(id);
                        if (order.getCreatedAt() == null) order.setCreatedAt(new Timestamp(now));
                        order.setUpdatedAt(new Timestamp(now));
                        orderCache.put(id, order);
                        return id;
                    }
                }
                plugin.getLogger().severe("Inserted order but MySQL returned no generated key.");
            } catch (SQLException e) {
                plugin.getLogger().severe("Failed to insert order: " + sqlError(e));
            }
            return -1;
        }
    }

    @Override
    public boolean updateOrder(Order order) {
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return false;
            String sql = "UPDATE orders SET filled_qty=?, status=?, updated_at=?, gross_traded=?, fee_paid=? WHERE id=?";
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                long now = System.currentTimeMillis();
                ps.setInt(1, order.getFilledQty());
                ps.setString(2, order.getStatus().name());
                ps.setLong(3, now);
                ps.setBigDecimal(4, order.getGrossTraded() != null
                        ? order.getGrossTraded() : BigDecimal.ZERO);
                ps.setBigDecimal(5, order.getFeePaid() != null
                        ? order.getFeePaid() : BigDecimal.ZERO);
                ps.setInt(6, order.getId());
                int affected = ps.executeUpdate();
                if (affected > 0) {
                    order.setUpdatedAt(new Timestamp(now));
                    orderCache.put(order.getId(), order);
                    return true;
                } else {
                    plugin.getLogger().warning("Order update affected no rows: id=" + order.getId());
                    return false;
                }
            } catch (SQLException e) {
                plugin.getLogger().severe("Failed to update order " + order.getId() + ": " + sqlError(e));
                return false;
            }
        }
    }

    @Override
    public Order getOrder(int id) {
        if (!ensureConnectionAvailable()) return null;
        return orderCache.get(id);
    }

    @Override
    public List<Order> getAllActiveOrders() {
        if (!ensureConnectionAvailable()) return new ArrayList<>();
        List<Order> result = new ArrayList<>();
        for (Order order : orderCache.values()) {
            if (order.isActive()) {
                result.add(order);
            }
        }
        result.sort(Comparator.comparingLong(order -> order.getCreatedAt().getTime()));
        return result;
    }

    @Override
    public List<Order> getActiveOrdersByItem(int itemId, Order.OrderType orderType) {
        if (!ensureConnectionAvailable()) return new ArrayList<>();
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
        if (!ensureConnectionAvailable()) return new ArrayList<>();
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
            cacheLoadFailed = true;
            plugin.getLogger().severe("Failed to load trades: " + e.getMessage());
        }
    }

    @Override
    public int insertTrade(Trade trade) {
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return -1;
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
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) {
                        int id = rs.getInt(1);
                        trade.setId(id);
                        if (trade.getTradedAt() == null) trade.setTradedAt(new Timestamp(now));
                        tradeCache.put(id, trade);
                        return id;
                    }
                }
                plugin.getLogger().severe("Inserted trade but MySQL returned no generated key.");
            } catch (SQLException e) {
                plugin.getLogger().severe("Failed to insert trade: " + sqlError(e));
            }
            return -1;
        }
    }

    @Override
    public List<Trade> getTradesByPlayer(String playerUuid, int limit, int offset) {
        if (!ensureConnectionAvailable()) return new ArrayList<>();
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
        if (!ensureConnectionAvailable()) return new ArrayList<>();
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
        if (!ensureConnectionAvailable()) return null;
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
        if (!ensureConnectionAvailable()) return null;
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
        if (!ensureConnectionAvailable()) return null;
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
            cacheLoadFailed = true;
            plugin.getLogger().severe("Failed to load escrow: " + e.getMessage());
        }
    }

    private String escrowKey(int orderId, EscrowEntry.AssetType type) {
        return orderId + "_" + type.name();
    }

    @Override
    public boolean insertEscrow(EscrowEntry entry) {
        if (entry == null || entry.getPlayerUuid() == null || entry.getAssetType() == null) {
            return false;
        }
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return false;
            String sql = "INSERT INTO escrow (order_id, player_uuid, asset_type, amount, item_base64, quantity) " +
                    "VALUES (?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE " +
                    "player_uuid=?, amount=?, item_base64=?, quantity=?";
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                BigDecimal amount = entry.getAmount() != null ? entry.getAmount() : BigDecimal.ZERO;
                String itemBase64 = entry.getItemBase64() != null ? entry.getItemBase64() : "";
                ps.setInt(1, entry.getOrderId());
                ps.setString(2, entry.getPlayerUuid());
                ps.setString(3, entry.getAssetType().name());
                ps.setBigDecimal(4, amount);
                ps.setString(5, itemBase64);
                ps.setInt(6, entry.getQuantity());
                ps.setString(7, entry.getPlayerUuid());
                ps.setBigDecimal(8, amount);
                ps.setString(9, itemBase64);
                ps.setInt(10, entry.getQuantity());
                ps.executeUpdate();
                escrowCache.put(escrowKey(entry.getOrderId(), entry.getAssetType()), entry);
                return true;
            } catch (SQLException e) {
                plugin.getLogger().severe("Failed to upsert escrow for order " +
                        entry.getOrderId() + ": " + sqlError(e));
                return false;
            }
        }
    }

    @Override
    public EscrowEntry getEscrow(int orderId, EscrowEntry.AssetType assetType) {
        if (!ensureConnectionAvailable()) return null;
        return escrowCache.get(escrowKey(orderId, assetType));
    }

    @Override
    public List<EscrowEntry> getAllEscrowEntries() {
        if (!ensureConnectionAvailable()) return new ArrayList<>();
        List<EscrowEntry> result = new ArrayList<>();
        for (EscrowEntry entry : escrowCache.values()) {
            result.add(new EscrowEntry(entry.getOrderId(), entry.getPlayerUuid(),
                    entry.getAssetType(), entry.getAmount(), entry.getItemBase64(),
                    entry.getQuantity()));
        }
        return result;
    }

    @Override
    public boolean deleteEscrow(int orderId, EscrowEntry.AssetType assetType) {
        if (assetType == null) {
            return false;
        }
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return false;
            String sql = "DELETE FROM escrow WHERE order_id=? AND asset_type=?";
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setInt(1, orderId);
                ps.setString(2, assetType.name());
                ps.executeUpdate();
                escrowCache.remove(escrowKey(orderId, assetType));
                return true;
            } catch (SQLException e) {
                plugin.getLogger().severe("Failed to delete escrow for order " + orderId +
                        ": " + sqlError(e));
                return false;
            }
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
                java.sql.Date tradingDate = rs.getDate("trading_date");
                status.setTradingDate(tradingDate != null ? tradingDate.toLocalDate() : null);
                statusCache.put(status.getItemId(), status);
            }
        } catch (SQLException e) {
            cacheLoadFailed = true;
            plugin.getLogger().severe("Failed to load statuses: " + e.getMessage());
        }
    }

    @Override
    public boolean upsertItemStatus(ItemStatus status) {
        if (status == null) return false;
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return false;
            String sql = "REPLACE INTO item_status (item_id, is_suspended, last_close, last_open, high_today, low_today, volume_today, trading_date) " +
                         "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setInt(1, status.getItemId());
                ps.setBoolean(2, status.isSuspended());
                ps.setBigDecimal(3, status.getLastClose() != null ? status.getLastClose() : BigDecimal.ZERO);
                ps.setBigDecimal(4, status.getLastOpen() != null ? status.getLastOpen() : BigDecimal.ZERO);
                ps.setBigDecimal(5, status.getHighToday() != null ? status.getHighToday() : BigDecimal.ZERO);
                ps.setBigDecimal(6, status.getLowToday() != null ? status.getLowToday() : BigDecimal.ZERO);
                ps.setInt(7, status.getVolumeToday());
                if (status.getTradingDate() != null) {
                    ps.setDate(8, java.sql.Date.valueOf(status.getTradingDate()));
                } else {
                    ps.setNull(8, Types.DATE);
                }
                if (ps.executeUpdate() > 0) {
                    statusCache.put(status.getItemId(), status);
                    return true;
                }
                return false;
            } catch (SQLException e) {
                plugin.getLogger().severe("Failed to upsert status: " + sqlError(e));
                return false;
            }
        }
    }

    @Override
    public ItemStatus getItemStatus(int itemId) {
        if (!ensureConnectionAvailable()) return null;
        return statusCache.get(itemId);
    }

    // ==================== Warehouse (Items) ====================

    private void loadAllWarehouse() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT player_uuid, item_base64, quantity FROM warehouse")) {
            while (rs.next()) {
                String playerUuid = rs.getString("player_uuid");
                String itemBase64 = rs.getString("item_base64");
                int quantity = rs.getInt("quantity");
                if (playerUuid != null && itemBase64 != null && quantity > 0) {
                    setCachedWarehouseQuantity(playerUuid, itemBase64, quantity);
                }
            }
        } catch (SQLException e) {
            cacheLoadFailed = true;
            plugin.getLogger().severe("Failed to load warehouse: " + sqlError(e));
        }

        try {
            if (!tableExists("warehouse_legacy")) {
                return;
            }
            try (Statement stmt = connection.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT item_base64, quantity FROM warehouse_legacy WHERE quantity > 0")) {
                while (rs.next()) {
                    String itemBase64 = rs.getString("item_base64");
                    int quantity = rs.getInt("quantity");
                    if (itemBase64 != null && quantity > 0) {
                        legacyWarehouseCache.merge(itemBase64, quantity, Integer::sum);
                    }
                }
            }
        } catch (SQLException e) {
            cacheLoadFailed = true;
            plugin.getLogger().severe("Failed to load legacy warehouse: " + sqlError(e));
        }
    }

    @Override
    public boolean addToWarehouse(String playerUuid, String itemBase64, int quantity) {
        if (playerUuid == null || playerUuid.isEmpty()
                || itemBase64 == null || itemBase64.isEmpty() || quantity <= 0) {
            return false;
        }
        String itemKey = warehouseItemKey(itemBase64);
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return false;
            boolean managedTransaction = Boolean.TRUE.equals(activeTransaction.get());
            boolean originalAutoCommit = true;
            try {
                if (!managedTransaction) {
                    originalAutoCommit = connection.getAutoCommit();
                    connection.setAutoCommit(false);
                }
                String sql = "INSERT INTO warehouse (player_uuid, item_key, item_base64, quantity) " +
                        "VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE " +
                        "item_base64=?, quantity=quantity+?";
                try (PreparedStatement ps = connection.prepareStatement(sql)) {
                    ps.setString(1, playerUuid);
                    ps.setString(2, itemKey);
                    ps.setString(3, itemBase64);
                    ps.setInt(4, quantity);
                    ps.setString(5, itemBase64);
                    ps.setInt(6, quantity);
                    ps.executeUpdate();
                }
                int newQuantity = selectWarehouseQuantityForUpdate(playerUuid, itemKey);
                if (!managedTransaction) connection.commit();
                setCachedWarehouseQuantity(playerUuid, itemBase64, newQuantity);
                return true;
            } catch (SQLException e) {
                if (!managedTransaction) rollbackQuietly(connection);
                plugin.getLogger().severe("Failed to add warehouse quantity for player " +
                        playerUuid + ": " + sqlError(e));
                return false;
            } finally {
                if (!managedTransaction) {
                    restoreAutoCommitQuietly(connection, originalAutoCommit);
                }
            }
        }
    }

    @Override
    public int getWarehouseQuantity(String playerUuid, String itemBase64) {
        if (!ensureConnectionAvailable()) return 0;
        if (playerUuid == null || itemBase64 == null) return 0;
        Map<String, Integer> items = warehouseCache.get(playerUuid);
        return items == null ? 0 : items.getOrDefault(itemBase64, 0);
    }

    @Override
    public boolean takeFromWarehouse(String playerUuid, String itemBase64, int quantity) {
        if (playerUuid == null || itemBase64 == null || itemBase64.isEmpty() || quantity <= 0) {
            return false;
        }
        String itemKey = warehouseItemKey(itemBase64);
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return false;
            boolean managedTransaction = Boolean.TRUE.equals(activeTransaction.get());
            boolean originalAutoCommit = true;
            try {
                if (!managedTransaction) {
                    originalAutoCommit = connection.getAutoCommit();
                    connection.setAutoCommit(false);
                }
                int current = selectWarehouseQuantityForUpdate(playerUuid, itemKey);
                if (current < quantity) {
                    if (!managedTransaction) connection.rollback();
                    return false;
                }

                int remaining = current - quantity;
                if (remaining == 0) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "DELETE FROM warehouse WHERE player_uuid=? AND item_key=?")) {
                        ps.setString(1, playerUuid);
                        ps.setString(2, itemKey);
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "UPDATE warehouse SET quantity=? WHERE player_uuid=? AND item_key=?")) {
                        ps.setInt(1, remaining);
                        ps.setString(2, playerUuid);
                        ps.setString(3, itemKey);
                        ps.executeUpdate();
                    }
                }
                if (!managedTransaction) connection.commit();
                setCachedWarehouseQuantity(playerUuid, itemBase64, remaining);
                return true;
            } catch (SQLException e) {
                if (!managedTransaction) rollbackQuietly(connection);
                plugin.getLogger().severe("Failed to take warehouse quantity for player " +
                        playerUuid + ": " + sqlError(e));
                return false;
            } finally {
                if (!managedTransaction) {
                    restoreAutoCommitQuietly(connection, originalAutoCommit);
                }
            }
        }
    }

    @Override
    public Map<String, Integer> getWarehouseSnapshot(String playerUuid) {
        if (!ensureConnectionAvailable()) return new HashMap<>();
        if (playerUuid == null) return new HashMap<>();
        Map<String, Integer> items = warehouseCache.get(playerUuid);
        return items == null ? new HashMap<>() : new HashMap<>(items);
    }

    @Override
    public int getLegacyWarehouseQuantity(String itemBase64) {
        if (!ensureConnectionAvailable() || itemBase64 == null) return 0;
        return legacyWarehouseCache.getOrDefault(itemBase64, 0);
    }

    @Override
    public Map<String, Integer> getLegacyWarehouseSnapshot() {
        if (!ensureConnectionAvailable()) return new HashMap<>();
        return new HashMap<>(legacyWarehouseCache);
    }

    @Override
    public boolean takeFromLegacyWarehouse(String itemBase64, int quantity) {
        if (itemBase64 == null || itemBase64.isEmpty() || quantity <= 0) {
            return false;
        }
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return false;
            boolean managedTransaction = Boolean.TRUE.equals(activeTransaction.get());
            boolean originalAutoCommit = true;
            try {
                if (!tableExists("warehouse_legacy")) {
                    plugin.getLogger().severe("Cannot take legacy warehouse item: warehouse_legacy does not exist.");
                    return false;
                }

                if (!managedTransaction) {
                    originalAutoCommit = connection.getAutoCommit();
                    connection.setAutoCommit(false);
                }
                List<int[]> rows = new ArrayList<>();
                int available = 0;
                String selectSql = "SELECT id, quantity FROM warehouse_legacy " +
                        "WHERE item_base64=? AND quantity>0 ORDER BY id FOR UPDATE";
                try (PreparedStatement ps = connection.prepareStatement(selectSql)) {
                    ps.setString(1, itemBase64);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            int rowQuantity = rs.getInt("quantity");
                            rows.add(new int[] { rs.getInt("id"), rowQuantity });
                            available += rowQuantity;
                        }
                    }
                }

                if (available < quantity) {
                    if (!managedTransaction) connection.rollback();
                    return false;
                }

                int toTake = quantity;
                for (int[] row : rows) {
                    if (toTake <= 0) break;
                    int rowId = row[0];
                    int rowQuantity = row[1];
                    int takenFromRow = Math.min(toTake, rowQuantity);
                    if (takenFromRow == rowQuantity) {
                        try (PreparedStatement ps = connection.prepareStatement(
                                "DELETE FROM warehouse_legacy WHERE id=?")) {
                            ps.setInt(1, rowId);
                            ps.executeUpdate();
                        }
                    } else {
                        try (PreparedStatement ps = connection.prepareStatement(
                                "UPDATE warehouse_legacy SET quantity=quantity-? WHERE id=?")) {
                            ps.setInt(1, takenFromRow);
                            ps.setInt(2, rowId);
                            ps.executeUpdate();
                        }
                    }
                    toTake -= takenFromRow;
                }

                if (!managedTransaction) connection.commit();
                int remaining = available - quantity;
                setCachedLegacyWarehouseQuantity(itemBase64, remaining);
                return true;
            } catch (SQLException e) {
                if (!managedTransaction) rollbackQuietly(connection);
                plugin.getLogger().severe("Failed to take legacy warehouse quantity: " + sqlError(e));
                return false;
            } finally {
                if (!managedTransaction) {
                    restoreAutoCommitQuietly(connection, originalAutoCommit);
                }
            }
        }
    }

    private int selectWarehouseQuantityForUpdate(String playerUuid, String itemKey)
            throws SQLException {
        String sql = "SELECT quantity FROM warehouse " +
                "WHERE player_uuid=? AND item_key=? FOR UPDATE";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid);
            ps.setString(2, itemKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("Warehouse row disappeared during transaction.");
                }
                return rs.getInt("quantity");
            }
        }
    }

    private void setCachedWarehouseQuantity(String playerUuid, String itemBase64, int quantity) {
        if (playerUuid == null || itemBase64 == null) return;
        if (quantity <= 0) {
            Map<String, Integer> items = warehouseCache.get(playerUuid);
            if (items == null) return;
            items.remove(itemBase64);
            if (items.isEmpty()) {
                warehouseCache.remove(playerUuid, items);
            }
            return;
        }

        Map<String, Integer> items = warehouseCache.computeIfAbsent(
                playerUuid, ignored -> new ConcurrentHashMap<>());
        items.put(itemBase64, quantity);
    }

    private void setCachedLegacyWarehouseQuantity(String itemBase64, int quantity) {
        if (quantity <= 0) {
            legacyWarehouseCache.remove(itemBase64);
        } else {
            legacyWarehouseCache.put(itemBase64, quantity);
        }
    }

    private String warehouseItemKey(String itemBase64) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(itemBase64.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(String.format("%02x", value & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable in this JVM.", e);
        }
    }

    // ==================== Money Warehouse ====================

    private void loadAllMoneyWarehouse() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM money_warehouse")) {
            while (rs.next()) {
                String playerUuid = rs.getString("player_uuid");
                BigDecimal amount = rs.getBigDecimal("amount");
                if (playerUuid != null && amount != null && amount.compareTo(BigDecimal.ZERO) > 0) {
                    moneyWarehouseCache.put(playerUuid, amount);
                }
            }
        } catch (SQLException e) {
            cacheLoadFailed = true;
            plugin.getLogger().severe("Failed to load money warehouse: " + sqlError(e));
        }
    }

    @Override
    public boolean addToMoneyWarehouse(String playerUuid, BigDecimal amount) {
        if (playerUuid == null || playerUuid.isEmpty()
                || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return false;
        }
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return false;
            boolean managedTransaction = Boolean.TRUE.equals(activeTransaction.get());
            boolean originalAutoCommit = true;
            try {
                if (!managedTransaction) {
                    originalAutoCommit = connection.getAutoCommit();
                    connection.setAutoCommit(false);
                }
                String sql = "INSERT INTO money_warehouse (player_uuid, amount) VALUES (?, ?) " +
                        "ON DUPLICATE KEY UPDATE amount=amount+?";
                try (PreparedStatement ps = connection.prepareStatement(sql)) {
                    ps.setString(1, playerUuid);
                    ps.setBigDecimal(2, amount);
                    ps.setBigDecimal(3, amount);
                    ps.executeUpdate();
                }
                BigDecimal newBalance = selectMoneyWarehouseForUpdate(playerUuid);
                if (!managedTransaction) connection.commit();
                setCachedMoneyWarehouse(playerUuid, newBalance);
                return true;
            } catch (SQLException e) {
                if (!managedTransaction) rollbackQuietly(connection);
                plugin.getLogger().severe("Failed to add money warehouse balance for player " +
                        playerUuid + ": " + sqlError(e));
                return false;
            } finally {
                if (!managedTransaction) {
                    restoreAutoCommitQuietly(connection, originalAutoCommit);
                }
            }
        }
    }

    @Override
    public BigDecimal getMoneyWarehouseBalance(String playerUuid) {
        if (!ensureConnectionAvailable() || playerUuid == null) return BigDecimal.ZERO;
        return moneyWarehouseCache.getOrDefault(playerUuid, BigDecimal.ZERO);
    }

    @Override
    public boolean takeFromMoneyWarehouse(String playerUuid, BigDecimal amount) {
        if (playerUuid == null || playerUuid.isEmpty()
                || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return false;
        }
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) return false;
            boolean managedTransaction = Boolean.TRUE.equals(activeTransaction.get());
            boolean originalAutoCommit = true;
            try {
                if (!managedTransaction) {
                    originalAutoCommit = connection.getAutoCommit();
                    connection.setAutoCommit(false);
                }
                BigDecimal current = selectMoneyWarehouseForUpdate(playerUuid);
                if (current == null || current.compareTo(amount) < 0) {
                    if (!managedTransaction) connection.rollback();
                    return false;
                }

                BigDecimal remaining = current.subtract(amount);
                if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "DELETE FROM money_warehouse WHERE player_uuid=?")) {
                        ps.setString(1, playerUuid);
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "UPDATE money_warehouse SET amount=? WHERE player_uuid=?")) {
                        ps.setBigDecimal(1, remaining);
                        ps.setString(2, playerUuid);
                        ps.executeUpdate();
                    }
                }
                if (!managedTransaction) connection.commit();
                setCachedMoneyWarehouse(playerUuid, remaining);
                return true;
            } catch (SQLException e) {
                if (!managedTransaction) rollbackQuietly(connection);
                plugin.getLogger().severe("Failed to take money warehouse balance for player " +
                        playerUuid + ": " + sqlError(e));
                return false;
            } finally {
                if (!managedTransaction) {
                    restoreAutoCommitQuietly(connection, originalAutoCommit);
                }
            }
        }
    }

    private BigDecimal selectMoneyWarehouseForUpdate(String playerUuid) throws SQLException {
        String sql = "SELECT amount FROM money_warehouse WHERE player_uuid=? FOR UPDATE";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal("amount") : null;
            }
        }
    }

    private void setCachedMoneyWarehouse(String playerUuid, BigDecimal amount) {
        if (playerUuid == null) return;
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            moneyWarehouseCache.remove(playerUuid);
        } else {
            moneyWarehouseCache.put(playerUuid, amount);
        }
    }

    // ==================== Withdraw ====================

    @Override
    public void withdrawWarehouse(Player player) {
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) {
                player.sendMessage("§c数据库暂不可用，请稍后重试。");
                return;
            }
            String playerUuid = player.getUniqueId().toString();
            boolean hadBalance = false;

            BigDecimal moneyBalance = getMoneyWarehouseBalance(playerUuid);
            if (moneyBalance.compareTo(BigDecimal.ZERO) > 0) {
                hadBalance = true;
                if (!takeFromMoneyWarehouse(playerUuid, moneyBalance)) {
                    player.sendMessage("§c仓库金币保存失败，请联系管理员。");
                } else if (com.github.exchange.util.EconomyUtil.deposit(
                        player.getUniqueId(), moneyBalance)) {
                    player.sendMessage("§a已提取 §f" + moneyBalance + " §a金币。");
                } else if (addToMoneyWarehouse(playerUuid, moneyBalance)) {
                    player.sendMessage("§c金币入账失败，仓库余额已保留。");
                } else {
                    plugin.getLogger().severe("Failed to restore money warehouse balance after " +
                            "economy deposit failed for player " + playerUuid);
                }
            }

            int totalItems = 0;
            Map<String, Integer> snapshot = getWarehouseSnapshot(playerUuid);
            for (Map.Entry<String, Integer> entry : snapshot.entrySet()) {
                String itemBase64 = entry.getKey();
                int quantity = entry.getValue();
                ItemStack template = com.github.exchange.util.ItemSerializer.itemFromBase64(itemBase64);
                if (template == null || quantity <= 0) continue;
                if (!takeFromWarehouse(playerUuid, itemBase64, quantity)) {
                    player.sendMessage("§c仓库物品保存失败，请联系管理员。");
                    break;
                }

                int added = addItemQuantity(player, template, quantity);
                totalItems += added;
                int notAdded = quantity - added;
                if (notAdded > 0 && !addToWarehouse(playerUuid, itemBase64, notAdded)) {
                    plugin.getLogger().severe("Failed to restore " + notAdded +
                            " warehouse items for player " + playerUuid);
                }
                if (notAdded > 0) {
                    player.sendMessage("§c背包空间不足，部分物品无法提取。");
                    break;
                }
            }

            if (totalItems > 0) {
                player.sendMessage("§a已提取 §f" + totalItems + " §a个物品。");
            }
            if (!hadBalance && totalItems <= 0) {
                player.sendMessage("§7仓库中没有可提取的物品或金币。");
            }
        }
    }

    @Override
    public void withdrawWarehouseMoney(Player player) {
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) {
                player.sendMessage("§c数据库暂不可用，请稍后重试。");
                return;
            }
            String playerUuid = player.getUniqueId().toString();
            BigDecimal moneyBalance = getMoneyWarehouseBalance(playerUuid);
            if (moneyBalance.compareTo(BigDecimal.ZERO) <= 0) {
                player.sendMessage("§7仓库中没有可提取的金币。");
                return;
            }
            if (!takeFromMoneyWarehouse(playerUuid, moneyBalance)) {
                player.sendMessage("§c仓库金币保存失败，请联系管理员。");
                return;
            }
            if (com.github.exchange.util.EconomyUtil.deposit(player.getUniqueId(), moneyBalance)) {
                player.sendMessage("§a已提取 §f" + moneyBalance + " §a金币。");
            } else if (addToMoneyWarehouse(playerUuid, moneyBalance)) {
                player.sendMessage("§c金币入账失败，仓库余额已保留。");
            } else {
                plugin.getLogger().severe("Failed to restore money warehouse balance for player " +
                        playerUuid + " after economy deposit failed.");
            }
        }
    }

    @Override
    public void withdrawWarehouseItem(Player player, String itemBase64) {
        synchronized (dbLock) {
            if (!ensureConnectionAvailable()) {
                player.sendMessage("§c数据库暂不可用，请稍后重试。");
                return;
            }
            if (itemBase64 == null || itemBase64.isEmpty()) {
                player.sendMessage("§c无效的仓库物品。");
                return;
            }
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
                player.sendMessage("§c仓库物品保存失败，请联系管理员。");
                return;
            }
            int added = addItemQuantity(player, itemStack, quantity);
            int remaining = quantity - added;
            if (remaining > 0 && !addToWarehouse(playerUuid, itemBase64, remaining)) {
                plugin.getLogger().severe("Failed to restore " + remaining +
                        " warehouse items for player " + playerUuid);
            }
            if (added <= 0) {
                player.sendMessage("§c背包空间不足，无法提取该物品。");
                return;
            }
            if (remaining > 0) {
                player.sendMessage("§c背包空间不足，部分物品未提取。");
            }
            player.sendMessage("§a已提取 §f" + added + " §a个物品。");
        }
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
                if (left != null) {
                    notAdded += left.getAmount();
                }
            }
            int added = batch - notAdded;
            totalAdded += added;
            remaining -= added;
            if (added < batch) {
                break;
            }
        }
        return totalAdded;
    }

    @Override
    public void shutdown() {
        synchronized (dbLock) {
            releaseSingleWriterLock();
            closeConnectionQuietly();
            plugin.getLogger().info("MySQL connection closed.");
        }
    }

    @Override
    public boolean isOperational() {
        return advisoryLockHeld && isConnectionUsable();
    }

    private void closeConnectionQuietly() {
        Connection current = connection;
        connection = null;
        advisoryLockHeld = false;
        closeQuietly(current);
    }

    private void closeQuietly(Connection target) {
        if (target == null) return;
        try {
            target.close();
        } catch (SQLException e) {
            plugin.getLogger().warning("Failed to close MySQL connection: " + sqlError(e));
        }
    }

    private void rollbackQuietly(Connection target) {
        if (target == null) return;
        try {
            target.rollback();
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to roll back MySQL transaction: " + sqlError(e));
        }
    }

    private void restoreAutoCommitQuietly(Connection target, boolean autoCommit) {
        if (target == null) return;
        try {
            if (target.getAutoCommit() != autoCommit) {
                target.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to restore MySQL auto-commit: " + sqlError(e));
            if (target == connection) {
                closeConnectionQuietly();
            }
        }
    }

    private void logConnectionFailure(String operation, SQLException e) {
        plugin.getLogger().severe("MySQL " + operation + " failed: " + sqlError(e));
        plugin.getLogger().severe("MySQL details => host=" + host + ", port=" + port +
                ", db=" + database + ", user=" + username);
        plugin.getLogger().severe("Likely causes: MySQL service unavailable, wrong credentials, " +
                "database privileges, or network policy.");
    }

    private String sqlError(SQLException e) {
        return e.getMessage() + " [SQLState=" + e.getSQLState() +
                ", vendorCode=" + e.getErrorCode() + "]";
    }
}
