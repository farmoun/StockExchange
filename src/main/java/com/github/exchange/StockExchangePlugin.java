package com.github.exchange;

import com.github.exchange.adapter.VersionAdapter;
import com.github.exchange.command.ChatInputHandler;
import com.github.exchange.command.ExchangeCommand;
import com.github.exchange.manager.EscrowManager;
import com.github.exchange.manager.ItemManager;
import com.github.exchange.manager.OrderManager;
import com.github.exchange.manager.TradeManager;
import com.github.exchange.storage.StorageManager;
import com.github.exchange.storage.FileStorageManager;
import com.github.exchange.storage.MySQLStorageManager;
import com.github.exchange.util.EconomyUtil;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.command.PluginCommand;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;

public class StockExchangePlugin extends JavaPlugin {

    private static StockExchangePlugin instance;

    private Economy economy;
    private VersionAdapter versionAdapter;
    private StorageManager storageManager;
    private ItemManager itemManager;
    private OrderManager orderManager;
    private TradeManager tradeManager;
    private EscrowManager escrowManager;
    private ChatInputHandler chatInputHandler;
    private boolean storageAvailable = true;

    // Configuration values
    private double priceTick;
    private double minPrice;
    private double maxPrice;
    private int maxOrderQuantity;
    private int orderExpireDays;
    private boolean ignoreDurability;
    private java.util.List<String> ignoreTags;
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

    @Override
    public void onEnable() {
        instance = this;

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
        if (dbType.equals("MYSQL")) {
            storageManager = new MySQLStorageManager(this);
        } else {
            storageManager = new FileStorageManager(this);
        }
        try {
            storageManager.init();
            storageAvailable = true;
        } catch (Exception e) {
            storageAvailable = false;
            getLogger().severe("Storage initialization failed, plugin will continue in limited mode.");
            getLogger().severe("[stockexchange]数据库连接失败，请联系管理员！");
            e.printStackTrace();
        }

        // Initialize managers
        itemManager = new ItemManager(this);
        orderManager = new OrderManager(this);
        tradeManager = new TradeManager(this);
        escrowManager = new EscrowManager(this);
        chatInputHandler = new ChatInputHandler(this);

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

        getLogger().info("StockExchange v" + getDescription().getVersion() + " enabled!");
    }

    @Override
    public void onDisable() {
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

        if (version.contains("1.11")) {
            versionAdapter = new com.github.exchange.adapter.Adapter_1_11_R1();
        } else if (version.contains("1.12")) {
            versionAdapter = new com.github.exchange.adapter.Adapter_1_12_R1();
        } else if (version.contains("1.16")) {
            versionAdapter = new com.github.exchange.adapter.Adapter_1_16_R3();
        } else if (version.contains("1.18")) {
            versionAdapter = new com.github.exchange.adapter.Adapter_1_18_R2();
        } else if (version.contains("1.20") || version.contains("1.21")) {
            versionAdapter = new com.github.exchange.adapter.Adapter_1_20_R1();
        } else {
            getLogger().warning("Unsupported server version, using 1.20 adapter as fallback.");
            versionAdapter = new com.github.exchange.adapter.Adapter_1_20_R1();
        }
    }

    public void loadConfigValues() {
        reloadConfig();
        priceTick = getConfig().getDouble("trading.price_tick", 0.01);
        minPrice = getConfig().getDouble("trading.min_price", 0.01);
        maxPrice = getConfig().getDouble("trading.max_price", 99999999.99);
        maxOrderQuantity = getConfig().getInt("trading.max_order_quantity", 2304);
        orderExpireDays = getConfig().getInt("trading.order_expire_days", 30);
        ignoreDurability = getConfig().getBoolean("trading.ignore_durability", false);
        ignoreTags = getConfig().getStringList("trading.ignore_tags");
        buyFeePercent = getConfig().getDouble("fees.buy_fee_percent", 0.001);
        sellFeePercent = getConfig().getDouble("fees.sell_fee_percent", 0.001);
        buyFeeFixed = getConfig().getDouble("fees.buy_fee_fixed", 0.0);
        sellFeeFixed = getConfig().getDouble("fees.sell_fee_fixed", 0.0);
        systemAccount = getConfig().getString("fees.system_account", "");
        priceLimitEnabled = getConfig().getBoolean("price_limit.enabled", true);
        limitUpPercent = getConfig().getDouble("price_limit.limit_up_percent", 10.0);
        limitDownPercent = getConfig().getDouble("price_limit.limit_down_percent", 10.0);
        guiUpdateIntervalTicks = getConfig().getInt("gui.update_interval_ticks", 20);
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
        try {
            if (storageManager != null) {
                storageManager.shutdown();
            }

            if (dbType.equals("MYSQL")) {
                storageManager = new MySQLStorageManager(this);
            } else {
                storageManager = new FileStorageManager(this);
            }

            storageManager.init();
            storageAvailable = true;
            return true;
        } catch (Exception e) {
            storageAvailable = false;
            getLogger().severe("Storage reconnect failed, plugin is in limited mode.");
            e.printStackTrace();
            return false;
        }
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

    public EscrowManager getEscrowManager() {
        return escrowManager;
    }

    public ChatInputHandler getChatInputHandler() {
        return chatInputHandler;
    }

    // Config getters
    public double getPriceTick() { return priceTick; }
    public double getMinPrice() { return minPrice; }
    public double getMaxPrice() { return maxPrice; }
    public int getMaxOrderQuantity() { return maxOrderQuantity; }
    public int getOrderExpireDays() { return orderExpireDays; }
    public boolean isIgnoreDurability() { return ignoreDurability; }
    public java.util.List<String> getIgnoreTags() { return ignoreTags; }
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