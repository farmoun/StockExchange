package com.github.exchange.manager;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.ExchangeItem;
import com.github.exchange.model.ItemStatus;
import com.github.exchange.util.ItemSerializer;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

public class ItemManager {

    private final StockExchangePlugin plugin;

    public ItemManager(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Register an item as a tradable exchange item.
     * Returns the ExchangeItem (existing or newly created).
     */
    public ExchangeItem registerItem(ItemStack item) {
        String material = item.getType().name();
        String nbtHash = ItemSerializer.calculateNbtHash(item);
        String base64 = ItemSerializer.itemToBase64(item);
        String displayName = ItemSerializer.getItemDisplayName(item);
        String itemName = displayName;
        String itemLore = "";
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            if (meta.hasDisplayName()) {
                itemName = meta.getDisplayName();
            }
            if (meta.hasLore() && meta.getLore() != null) {
                itemLore = String.join("\n", new ArrayList<>(meta.getLore()));
            }
        }

        // Validate base64 serialization
        if (base64 == null) {
            plugin.getLogger().severe("Failed to serialize item to base64!");
            return null;
        }

        // Check if already exists
        ExchangeItem existing = plugin.getStorageManager().getExchangeItemByHash(material, nbtHash);
        if (existing != null) {
            return existing;
        }

        // Create new
        ExchangeItem exchangeItem = new ExchangeItem();
        exchangeItem.setMaterial(material);
        exchangeItem.setNbtHash(nbtHash);
        exchangeItem.setItemBase64(base64);
        exchangeItem.setDisplayName(displayName);
        exchangeItem.setItemName(itemName);
        exchangeItem.setItemLore(itemLore);

        int id = plugin.getStorageManager().insertExchangeItem(exchangeItem);
        if (id > 0) {
            exchangeItem.setId(id);
            // Create default status
            ItemStatus status = new ItemStatus();
            status.setItemId(id);
            status.setSuspended(false);
            status.setLastClose(BigDecimal.ZERO);
            status.setLastOpen(BigDecimal.ZERO);
            status.setHighToday(BigDecimal.ZERO);
            status.setLowToday(BigDecimal.ZERO);
            status.setVolumeToday(0);
            plugin.getStorageManager().upsertItemStatus(status);
            return exchangeItem;
        }

        return plugin.getStorageManager().getExchangeItemByHash(material, nbtHash);
    }

    public ExchangeItem getItem(int id) {
        return plugin.getStorageManager().getExchangeItem(id);
    }

    public List<ExchangeItem> getAllItems() {
        return plugin.getStorageManager().getAllExchangeItems();
    }

    public ItemStatus getItemStatus(int itemId) {
        return plugin.getStorageManager().getItemStatus(itemId);
    }

    public void updateItemStatus(ItemStatus status) {
        plugin.getStorageManager().upsertItemStatus(status);
    }

    public BigDecimal getLimitUpPrice(ItemStatus status) {
        if (!plugin.isPriceLimitEnabled() || status.getLastClose().compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.valueOf(plugin.getMaxPrice());
        }
        BigDecimal limit = status.getLastClose().multiply(BigDecimal.ONE.add(
                BigDecimal.valueOf(plugin.getLimitUpPercent() / 100.0)));
        return limit.setScale(2, BigDecimal.ROUND_HALF_UP);
    }

    public BigDecimal getLimitDownPrice(ItemStatus status) {
        if (!plugin.isPriceLimitEnabled() || status.getLastClose().compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.valueOf(plugin.getMinPrice());
        }
        BigDecimal limit = status.getLastClose().multiply(BigDecimal.ONE.subtract(
                BigDecimal.valueOf(plugin.getLimitDownPercent() / 100.0)));
        return limit.setScale(2, BigDecimal.ROUND_HALF_UP);
    }

    public boolean isPriceWithinLimit(ItemStatus status, BigDecimal price) {
        if (!plugin.isPriceLimitEnabled() || status.getLastClose().compareTo(BigDecimal.ZERO) <= 0) {
            return true;
        }
        BigDecimal limitUp = getLimitUpPrice(status);
        BigDecimal limitDown = getLimitDownPrice(status);
        return price.compareTo(limitDown) >= 0 && price.compareTo(limitUp) <= 0;
    }
}