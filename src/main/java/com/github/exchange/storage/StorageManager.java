package com.github.exchange.storage;

import com.github.exchange.model.*;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.List;

/**
 * Storage interface for StockExchange data.
 * Supports both file-based (YAML) and MySQL storage.
 */
public interface StorageManager {

    void init();
    void shutdown();

    // ExchangeItem
    int insertExchangeItem(ExchangeItem item);
    ExchangeItem getExchangeItem(int id);
    ExchangeItem getExchangeItemByHash(String material, String nbtHash);
    List<ExchangeItem> getAllExchangeItems();

    // Order
    int insertOrder(Order order);
    void updateOrder(Order order);
    Order getOrder(int id);
    List<Order> getActiveOrdersByItem(int itemId, Order.OrderType orderType);
    List<Order> getOrdersByPlayer(String playerUuid);

    // Trade
    int insertTrade(Trade trade);
    List<Trade> getTradesByPlayer(String playerUuid, int limit, int offset);
    List<Trade> getTradesByItem(int itemId, int limit);
    Trade getLastTrade(int itemId);
    Trade getFirstTradeOfDate(int itemId, LocalDate date);
    Trade getLastTradeOfDate(int itemId, LocalDate date);

    // Escrow
    void insertEscrow(EscrowEntry entry);
    EscrowEntry getEscrow(int orderId, EscrowEntry.AssetType assetType);
    void deleteEscrow(int orderId, EscrowEntry.AssetType assetType);

    // ItemStatus
    void upsertItemStatus(ItemStatus status);
    ItemStatus getItemStatus(int itemId);

    // Warehouse (Items)
    void addToWarehouse(String itemBase64, int quantity);
    int getWarehouseQuantity(String itemBase64);
    boolean takeFromWarehouse(String itemBase64, int quantity);
    Map<String, Integer> getWarehouseSnapshot();

    // Money Warehouse (Bug 8)
    void addToMoneyWarehouse(String playerUuid, BigDecimal amount);
    BigDecimal getMoneyWarehouseBalance(String playerUuid);
    boolean takeFromMoneyWarehouse(String playerUuid, BigDecimal amount);

    // Withdraw all warehouse items and money for a player
    void withdrawWarehouse(Player player);

    // Withdraw single warehouse entry
    void withdrawWarehouseMoney(Player player);
    void withdrawWarehouseItem(Player player, String itemBase64);
}