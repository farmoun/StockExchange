package com.github.exchange;

import com.github.exchange.adapter.VersionAdapter;
import com.github.exchange.command.ChatInputHandler;
import com.github.exchange.command.ExchangeCommand;
import com.github.exchange.manager.ItemManager;
import com.github.exchange.manager.OrderManager;
import com.github.exchange.manager.TradeManager;
import com.github.exchange.storage.StorageManager;
import com.github.exchange.storage.FileStorageManager;
import com.github.exchange.storage.MySQLStorageManager;
import com.github.exchange.util.EconomyUtil;
import com.github.exchange.view.MarketViewService;
import com.github.exchange.service.ReconciliationService;
import com.github.exchange.service.BackupService;
import com.github.exchange.service.ExternalOperationJournal;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.command.PluginCommand;
import java.util.Locale;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

public class StockExchangePlugin extends JavaPlugin {

    private static StockExchangePlugin instance;

    private Economy economy;
    private VersionAdapter versionAdapter;
    private StorageManager storageManager;
    private ItemManager itemManager;
    private OrderManager orderManager;
    private TradeManager tradeManager;
    private ChatInputHandler chatInputHandler;
    private MarketViewService marketViewService;
    private ReconciliationService reconciliationService;
    private BackupService backupService;
    private ExternalOperationJournal externalOperationJournal;
    private boolean storageAvailable = true;

    // Configuration values
    private double priceTick;
    private double minPrice;
    private double maxPrice;
    private int maxOrderQuantity;
    private int maxActiveOrdersPerPlayer;
    private long orderCooldownMillis;
    private int orderExpireDays;
    private boolean ignoreDurability;
    private double buyFeePercent;
    private double sellFeePercent;
    private double buyFeeFixed;
    private double sellFeeFixed;
    private String systemAccount;
    private boolean priceLimitEnabled;
    private double limitUpPercent;
    private double limitDownPercent;
    private int guiUpdateIntervalTicks;
    private final List<String> announcements = new ArrayList<>();
    private final Map<String, Supplier<StorageManager>> storageProviders =
            new LinkedHashMap<>();

    @Override
    public void onEnable() {
        instance = this;
        registerDefaultStorageProviders();

        // Save default config
        saveDefaultConfig();
        loadConfigValues();

        // Setup economy
        if (!setupEconomy()) {
            getLogger().severe("Vault economy not found! Disabling plugin.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        // Initialize version adapter
        initVersionAdapter();

        // Initialize storage (file or MySQL based on config)
        String dbType = getConfig().getString("database.type", "FILE").toUpperCase();
        try {
            storageManager = createStorageManager(dbType);
        } catch (IllegalArgumentException exception) {
            getLogger().severe(exception.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            storageManager.init();
            storageAvailable = true;
        } catch (Exception e) {
            getLogger().severe("Storage initialization failed: " + e.getMessage());
            getLogger().severe("[stockexchange]数据库连接失败，请联系管理员！");
            if (storageManager != null) storageManager.shutdown();
            storageAvailable = false;
            e.printStackTrace();
        }

        // Initialize managers
        itemManager = new ItemManager(this);
        externalOperationJournal = new ExternalOperationJournal(this);
        orderManager = new OrderManager(this);
        tradeManager = new TradeManager(this);
        marketViewService = new MarketViewService(this);
        reconciliationService = new ReconciliationService(this);
        backupService = new BackupService(this);
        chatInputHandler = new ChatInputHandler(this);
        if (storageAvailable) {
            externalOperationJournal.recoverPendingOperations();
        }

        // Register commands
        ExchangeCommand exchangeCmd = new ExchangeCommand(this);
        PluginCommand seCommand = getCommand("se");
        if (seCommand != null) {
            seCommand.setExecutor(exchangeCmd);
            seCommand.setTabCompleter(exchangeCmd);
            getLogger().info("[CommandBind] /se executor and tab completer bound to ExchangeCommand");
        } else {
            getLogger().severe("[CommandBind] /se command not found in plugin.yml!");
        }

        PluginCommand exchangeCommand = getCommand("exchange");
        if (exchangeCommand != null) {
            exchangeCommand.setExecutor(exchangeCmd);
            exchangeCommand.setTabCompleter(exchangeCmd);
            getLogger().info("[CommandBind] /exchange executor and tab completer bound to ExchangeCommand");
        } else {
            getLogger().warning("[CommandBind] /exchange command not found in plugin.yml (will rely on alias if present)");
        }

        // Register listeners
        getServer().getPluginManager().registerEvents(chatInputHandler, this);
        getServer().getPluginManager().registerEvents(new com.github.exchange.gui.ExchangeGUI(), this);

        getServer().getScheduler().runTaskTimer(this,
                () -> chatInputHandler.cleanupExpiredSessions(), 20L * 60L, 20L * 60L);
        getServer().getScheduler().runTaskTimer(this,
                () -> {
                    try {
                        orderManager.expireOrders();
                    } catch (Exception exception) {
                        getLogger().severe("Order expiry task failed: " + exception.getMessage());
                    }
                }, 20L * 60L, 20L * 60L * 5L);
        getServer().getScheduler().runTaskTimer(this,
                () -> {
                    try {
                        itemManager.rolloverDailyData();
                    } catch (Exception exception) {
                        getLogger().severe("Market-day rollover failed: "
                                + exception.getMessage());
                    }
                }, 20L * 5L, 20L * 60L * 30L);
        if (guiUpdateIntervalTicks > 0) {
            long guiRefreshInterval = Math.max(20, guiUpdateIntervalTicks);
            getServer().getScheduler().runTaskTimer(this,
                    () -> {
                        try {
                            com.github.exchange.gui.ExchangeGUI.refreshOpenGuis(this);
                        } catch (Exception exception) {
                            getLogger().warning("GUI refresh failed: " + exception.getMessage());
                        }
                    }, guiRefreshInterval, guiRefreshInterval);
        }
        if (getConfig().getBoolean("backup.enabled", false)
                && storageManager instanceof FileStorageManager) {
            long hours = Math.max(1, getConfig().getLong("backup.interval_hours", 6L));
            long backupTicks = hours * 60L * 60L * 20L;
            getServer().getScheduler().runTaskTimer(this,
                    () -> {
                        try {
                            backupService.backupNow();
                        } catch (Exception exception) {
                            getLogger().severe("Automatic backup failed: "
                                    + exception.getMessage());
                        }
                    }, backupTicks, backupTicks);
        }
        if (storageAvailable) {
            Runnable reconciliationTask = () -> {
                com.github.exchange.service.ReconciliationReport report =
                        reconciliationService.reconcile();
                if (!report.isHealthy()) {
                    getLogger().severe("Exchange reconciliation found "
                            + report.getIssues().size() + " issue(s): "
                            + String.join(" | ", report.getIssues()));
                }
            };
            getServer().getScheduler().runTaskLater(this, reconciliationTask, 20L * 30L);
            getServer().getScheduler().runTaskTimer(this, reconciliationTask,
                    20L * 60L * 30L, 20L * 60L * 30L);
        }

        getLogger().info("StockExchange v" + getDescription().getVersion() + " enabled!");
    }

    @Override
    public void onDisable() {
        if (chatInputHandler != null) {
            chatInputHandler.clearAllSessions();
        }
        if (storageManager != null) {
            storageManager.shutdown();
        }
        getLogger().info("StockExchange disabled!");
    }

    private boolean setupEconomy() {
        if (getServer().getPluginManager().getPlugin("Vault") == null) {
            return false;
        }
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        if (rsp == null) {
            return false;
        }
        economy = rsp.getProvider();
        EconomyUtil.init(economy);
        return true;
    }

    private void initVersionAdapter() {
        String version = getServer().getBukkitVersion();
        getLogger().info("Detected server version: " + version);
        versionAdapter = new com.github.exchange.adapter.SimpleVersionAdapter();
    }

    public void loadConfigValues() {
        reloadConfig();
        priceTick = getConfig().getDouble("trading.price_tick", 0.01);
        minPrice = getConfig().getDouble("trading.min_price", 0.01);
        maxPrice = getConfig().getDouble("trading.max_price", 99999999.99);
        maxOrderQuantity = getConfig().getInt("trading.max_order_quantity", 2304);
        maxActiveOrdersPerPlayer = getConfig().getInt(
                "trading.max_active_orders_per_player", 20);
        orderCooldownMillis = getConfig().getLong("trading.order_cooldown_millis", 500L);
        orderExpireDays = getConfig().getInt("trading.order_expire_days", 30);
        boolean configuredIgnoreDurability =
                getConfig().getBoolean("trading.ignore_durability", false);
        ignoreDurability = false;
        if (configuredIgnoreDurability) {
            getLogger().warning(
                    "trading.ignore_durability is no longer supported; "
                            + "full item attributes remain part of market identity.");
        }
        buyFeePercent = getConfig().getDouble("fees.buy_fee_percent", 0.001);
        sellFeePercent = getConfig().getDouble("fees.sell_fee_percent", 0.001);
        buyFeeFixed = getConfig().getDouble("fees.buy_fee_fixed", 0.0);
        sellFeeFixed = getConfig().getDouble("fees.sell_fee_fixed", 0.0);
        systemAccount = getConfig().getString("fees.system_account", "");
        priceLimitEnabled = getConfig().getBoolean("price_limit.enabled", true);
        limitUpPercent = getConfig().getDouble("price_limit.limit_up_percent", 10.0);
        limitDownPercent = getConfig().getDouble("price_limit.limit_down_percent", 10.0);
        guiUpdateIntervalTicks = getConfig().getInt("gui.update_interval_ticks", 20);
        if (priceTick <= 0) {
            getLogger().warning("trading.price_tick must be positive; using 0.01.");
            priceTick = 0.01;
        }
        if (minPrice <= 0) {
            getLogger().warning("trading.min_price must be positive; using 0.01.");
            minPrice = 0.01;
        }
        if (maxPrice < minPrice) {
            getLogger().warning("trading.max_price is below min_price; using min_price.");
            maxPrice = minPrice;
        }
        if (maxOrderQuantity < 1) {
            getLogger().warning("trading.max_order_quantity must be positive; using 2304.");
            maxOrderQuantity = 2304;
        }
        if (maxActiveOrdersPerPlayer < 1) maxActiveOrdersPerPlayer = 1;
        if (orderCooldownMillis < 0) orderCooldownMillis = 0;
        if (orderExpireDays < 0) orderExpireDays = 0;
        if (buyFeePercent < 0 || buyFeePercent > 1) {
            getLogger().warning("fees.buy_fee_percent out of range; using 0.");
            buyFeePercent = 0;
        }
        if (sellFeePercent < 0 || sellFeePercent > 1) {
            getLogger().warning("fees.sell_fee_percent out of range; using 0.");
            sellFeePercent = 0;
        }
        if (buyFeeFixed < 0) buyFeeFixed = 0;
        if (sellFeeFixed < 0) sellFeeFixed = 0;
        if (limitUpPercent < 0 || limitUpPercent >= 100) limitUpPercent = 10.0;
        if (limitDownPercent < 0 || limitDownPercent >= 100) limitDownPercent = 10.0;
        if (systemAccount != null && !systemAccount.isEmpty()) {
            try {
                java.util.UUID.fromString(systemAccount);
            } catch (IllegalArgumentException exception) {
                getLogger().warning("fees.system_account is not a valid UUID; fees will be destroyed.");
                systemAccount = "";
            }
        }
        announcements.clear();
        announcements.addAll(getConfig().getStringList("announcements"));
    }

    public synchronized List<String> getAnnouncements() {
        return new ArrayList<>(announcements);
    }

    public synchronized int addAnnouncement(String content) {
        announcements.add(content);
        saveAnnouncements();
        return announcements.size();
    }

    public synchronized boolean editAnnouncement(int id, String content) {
        int idx = id - 1;
        if (idx < 0 || idx >= announcements.size()) return false;
        announcements.set(idx, content);
        saveAnnouncements();
        return true;
    }

    public synchronized boolean deleteAnnouncement(int id) {
        int idx = id - 1;
        if (idx < 0 || idx >= announcements.size()) return false;
        announcements.remove(idx);
        saveAnnouncements();
        return true;
    }

    private synchronized void saveAnnouncements() {
        getConfig().set("announcements", new ArrayList<>(announcements));
        saveConfig();
    }

    public synchronized boolean reconnectStorage() {
        String dbType = getConfig().getString("database.type", "FILE").toUpperCase(Locale.ROOT);
        if ("FILE".equals(dbType)
                && storageManager instanceof FileStorageManager
                && storageManager.isOperational()) {
            storageAvailable = true;
            return true;
        }

        StorageManager previous = storageManager;
        if (previous != null) previous.shutdown();
        StorageManager candidate = null;
        try {
            candidate = createStorageManager(dbType);
            candidate.init();
            storageManager = candidate;
            storageAvailable = true;
            return true;
        } catch (Exception e) {
            if (candidate != null) candidate.shutdown();
            storageAvailable = false;
            getLogger().severe("Storage reconnect failed, plugin is in limited mode.");
            e.printStackTrace();
            return false;
        }
    }

    private StorageManager createStorageManager(String dbType) {
        String key = dbType == null ? "FILE" : dbType.toUpperCase(Locale.ROOT);
        Supplier<StorageManager> provider = storageProviders.get(key);
        if (provider == null) {
            throw new IllegalArgumentException("Unknown storage type: " + dbType);
        }
        return provider.get();
    }

    private void registerDefaultStorageProviders() {
        storageProviders.putIfAbsent("FILE", () -> new FileStorageManager(this));
        storageProviders.putIfAbsent("MYSQL", () -> new MySQLStorageManager(this));
    }

    public synchronized void registerStorageProvider(
            String name, Supplier<StorageManager> provider) {
        if (name == null || name.trim().isEmpty() || provider == null) {
            throw new IllegalArgumentException("Storage provider name and factory are required.");
        }
        storageProviders.put(name.trim().toUpperCase(Locale.ROOT), provider);
    }

    public static StockExchangePlugin getInstance() {
        return instance;
    }

    public Economy getEconomy() {
        return economy;
    }

    public VersionAdapter getVersionAdapter() {
        return versionAdapter;
    }

    public StorageManager getStorageManager() {
        return storageManager;
    }

    public boolean isStorageAvailable() {
        return storageAvailable;
    }

    public ItemManager getItemManager() {
        return itemManager;
    }

    public OrderManager getOrderManager() {
        return orderManager;
    }

    public TradeManager getTradeManager() {
        return tradeManager;
    }

    public ChatInputHandler getChatInputHandler() {
        return chatInputHandler;
    }

    public MarketViewService getMarketViewService() {
        return marketViewService;
    }

    public ReconciliationService getReconciliationService() {
        return reconciliationService;
    }

    public BackupService getBackupService() {
        return backupService;
    }

    public ExternalOperationJournal getExternalOperationJournal() {
        return externalOperationJournal;
    }

    // Config getters
    public double getPriceTick() { return priceTick; }
    public double getMinPrice() { return minPrice; }
    public double getMaxPrice() { return maxPrice; }
    public int getMaxOrderQuantity() { return maxOrderQuantity; }
    public int getMaxActiveOrdersPerPlayer() { return maxActiveOrdersPerPlayer; }
    public long getOrderCooldownMillis() { return orderCooldownMillis; }
    public int getOrderExpireDays() { return orderExpireDays; }
    public boolean isIgnoreDurability() { return ignoreDurability; }
    public double getBuyFeePercent() { return buyFeePercent; }
    public double getSellFeePercent() { return sellFeePercent; }
    public double getBuyFeeFixed() { return buyFeeFixed; }
    public double getSellFeeFixed() { return sellFeeFixed; }
    public String getSystemAccount() { return systemAccount; }
    public boolean isPriceLimitEnabled() { return priceLimitEnabled; }
    public double getLimitUpPercent() { return limitUpPercent; }
    public double getLimitDownPercent() { return limitDownPercent; }
    public int getGuiUpdateIntervalTicks() { return guiUpdateIntervalTicks; }
}
