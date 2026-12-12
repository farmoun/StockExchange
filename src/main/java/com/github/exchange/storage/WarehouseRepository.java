package com.github.exchange.storage;

import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.util.Map;

public interface WarehouseRepository {
    boolean addToWarehouse(String playerUuid, String itemBase64, int quantity);
    int getWarehouseQuantity(String playerUuid, String itemBase64);
    boolean takeFromWarehouse(String playerUuid, String itemBase64, int quantity);
    Map<String, Integer> getWarehouseSnapshot(String playerUuid);

    int getLegacyWarehouseQuantity(String itemBase64);
    Map<String, Integer> getLegacyWarehouseSnapshot();
    boolean takeFromLegacyWarehouse(String itemBase64, int quantity);

    boolean addToMoneyWarehouse(String playerUuid, BigDecimal amount);
    BigDecimal getMoneyWarehouseBalance(String playerUuid);
    boolean takeFromMoneyWarehouse(String playerUuid, BigDecimal amount);

    void withdrawWarehouse(Player player);
    void withdrawWarehouseMoney(Player player);
    void withdrawWarehouseItem(Player player, String itemBase64);
}
