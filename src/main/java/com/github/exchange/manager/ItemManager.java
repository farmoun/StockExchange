package com.github.exchange.manager;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.ExchangeItem;
import com.github.exchange.model.ItemStatus;
import com.github.exchange.model.Trade;
import com.github.exchange.util.ItemSerializer;
import com.github.exchange.util.ItemSerializer.ItemIdentityPolicy;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public class ItemManager {

    private final StockExchangePlugin plugin;
    private volatile String lastIdentityFailure = "";

    public ItemManager(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Register an item as a tradable exchange item.
     * Returns the ExchangeItem (existing or newly created).
     */
    public ExchangeItem registerItem(ItemStack item) {
        ValidatedIdentity identity = validateIdentity(item, "registration");
        if (identity == null) return null;

        String material = identity.material;
        String nbtHash = identity.nbtHash;
        String base64 = identity.base64;
        String displayName = identity.displayName;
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

        ExchangeItem existing = findMatchingItem(identity);
        if (existing != null) {
            ensureStatus(existing);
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
            status.setTradingDate(LocalDate.now());
            if (plugin.getStorageManager().upsertItemStatus(status)) {
                return exchangeItem;
            }
            plugin.getLogger().severe("Failed to save status for new item " + id);
            return null;
        }

        return findMatchingItem(identity);
    }

    public ExchangeItem findMatchingItem(ItemStack item) {
        ValidatedIdentity identity = validateIdentity(item, "item matching");
        if (identity == null) return null;
        return findMatchingItem(identity);
    }

    public String getLastIdentityFailure() {
        return lastIdentityFailure;
    }

    private ExchangeItem findMatchingItem(ValidatedIdentity identity) {
        ExchangeItem legacyMatch = null;
        for (ExchangeItem candidate : getAllItems()) {
            if (candidate == null || !identity.material.equals(candidate.getMaterial())) {
                continue;
            }
            String storedIdentity = validateStoredIdentity(candidate);
            if (storedIdentity == null) continue;
            if (identity.nbtHash.equals(candidate.getNbtHash())
                    && identity.base64.equals(storedIdentity)) {
                return candidate;
            }
            if (legacyMatch == null
                    && sameTradableSnapshot(identity.base64, storedIdentity)) {
                legacyMatch = candidate;
            }
        }
        // Legacy rows may carry an older hash format. The common-block above
        // accepts them only when the complete normalized serialized item is
        // identical. A current v2 exact match still wins.
        return legacyMatch;
    }

    private boolean sameTradableSnapshot(String currentBase64, String storedBase64) {
        ItemStack current = ItemSerializer.itemFromBase64(currentBase64);
        ItemStack stored = ItemSerializer.itemFromBase64(storedBase64);
        return current != null && stored != null && current.isSimilar(stored);
    }

    private ValidatedIdentity validateIdentity(ItemStack item, String operation) {
        String material = null;
        String serialized = null;
        String nbtHash = null;
        String restoredMaterial = null;
        String roundTripSerialized = null;

        if (item == null) {
            return rejectIdentity(operation, null,
                    ItemIdentityPolicy.evaluate(null, null, null, null, null));
        }
        if (item.getType() != null) {
            material = item.getType().name();
        }

        ItemStack normalized = ItemSerializer.normalizeForIdentity(item);
        if (normalized != null) {
            serialized = ItemSerializer.itemToBase64(normalized);
            nbtHash = ItemSerializer.calculateNbtHashFromSerialized(serialized);
        }

        if (serialized != null && !serialized.isEmpty()) {
            ItemStack restored = ItemSerializer.itemFromBase64(serialized);
            if (restored != null && restored.getType() != null) {
                restoredMaterial = restored.getType().name();
                ItemStack normalizedRestored =
                        ItemSerializer.normalizeForIdentity(restored);
                if (normalizedRestored != null) {
                    roundTripSerialized =
                            ItemSerializer.itemToBase64(normalizedRestored);
                }
            }
        }

        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                material, serialized, nbtHash, restoredMaterial, roundTripSerialized);
        if (!decision.isValid()) {
            return rejectIdentity(operation, material, decision);
        }

        lastIdentityFailure = "";
        return new ValidatedIdentity(
                material, serialized, nbtHash, ItemSerializer.getItemDisplayName(item));
    }

    private String validateStoredIdentity(ExchangeItem candidate) {
        String material = candidate.getMaterial();
        String serialized = candidate.getItemBase64();
        String restoredMaterial = null;
        String roundTripSerialized = null;

        if (candidate.getNbtHash() == null
                || candidate.getNbtHash().trim().isEmpty()) {
            plugin.getLogger().warning("[item-identity] Stored exchange item #"
                    + candidate.getId()
                    + " has an empty identity hash and will not be matched");
            return null;
        }

        ItemStack restored = ItemSerializer.itemFromBase64(serialized);
        if (restored != null && restored.getType() != null) {
            restoredMaterial = restored.getType().name();
            ItemStack normalized = ItemSerializer.normalizeForIdentity(restored);
            if (normalized != null) {
                roundTripSerialized = ItemSerializer.itemToBase64(normalized);
            }
        }

        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluateStored(
                material, serialized, restoredMaterial, roundTripSerialized);
        if (!decision.isValid()) {
            plugin.getLogger().warning("[item-identity] Stored exchange item #"
                    + candidate.getId() + " is unusable and will not be matched: "
                    + decision.getMessage());
            return null;
        }
        return roundTripSerialized;
    }

    private ValidatedIdentity rejectIdentity(
            String operation, String material, ItemIdentityPolicy.Decision decision) {
        lastIdentityFailure = decision.getMessage();
        plugin.getLogger().warning("[item-identity] Rejected " + operation
                + " for item " + (material == null ? "<unknown>" : material)
                + ": " + decision.getMessage());
        return null;
    }

    private static final class ValidatedIdentity {
        private final String material;
        private final String base64;
        private final String nbtHash;
        private final String displayName;

        private ValidatedIdentity(String material, String base64, String nbtHash,
                                  String displayName) {
            this.material = material;
            this.base64 = base64;
            this.nbtHash = nbtHash;
            this.displayName = displayName;
        }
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

    public boolean updateItemStatus(ItemStatus status) {
        return plugin.getStorageManager().upsertItemStatus(status);
    }

    public BigDecimal getLimitUpPrice(ItemStatus status) {
        if (status == null || status.getLastClose() == null
                || !plugin.isPriceLimitEnabled()
                || status.getLastClose().compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.valueOf(plugin.getMaxPrice());
        }
        BigDecimal limit = status.getLastClose().multiply(BigDecimal.ONE.add(
                BigDecimal.valueOf(plugin.getLimitUpPercent() / 100.0)));
        return limit.setScale(2, BigDecimal.ROUND_HALF_UP);
    }

    public BigDecimal getLimitDownPrice(ItemStatus status) {
        if (status == null || status.getLastClose() == null
                || !plugin.isPriceLimitEnabled()
                || status.getLastClose().compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.valueOf(plugin.getMinPrice());
        }
        BigDecimal limit = status.getLastClose().multiply(BigDecimal.ONE.subtract(
                BigDecimal.valueOf(plugin.getLimitDownPercent() / 100.0)));
        return limit.setScale(2, BigDecimal.ROUND_HALF_UP);
    }

    public boolean isPriceWithinLimit(ItemStatus status, BigDecimal price) {
        if (status == null || status.getLastClose() == null
                || !plugin.isPriceLimitEnabled()
                || status.getLastClose().compareTo(BigDecimal.ZERO) <= 0) {
            return true;
        }
        BigDecimal limitUp = getLimitUpPrice(status);
        BigDecimal limitDown = getLimitDownPrice(status);
        return price.compareTo(limitDown) >= 0 && price.compareTo(limitUp) <= 0;
    }

    public int rolloverDailyData() {
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);
        int changed = 0;
        for (ExchangeItem item : getAllItems()) {
            ItemStatus status = getItemStatus(item.getId());
            if (status == null || today.equals(status.getTradingDate())) continue;
            Trade previousClose = plugin.getStorageManager().getLastTradeOfDate(
                    item.getId(), yesterday);
            if (previousClose != null && previousClose.getPrice() != null) {
                status.setLastClose(previousClose.getPrice());
            }
            status.setLastOpen(BigDecimal.ZERO);
            status.setHighToday(BigDecimal.ZERO);
            status.setLowToday(BigDecimal.ZERO);
            status.setVolumeToday(0);
            status.setTradingDate(today);
            updateItemStatus(status);
            changed++;
        }
        return changed;
    }

    private void ensureStatus(ExchangeItem item) {
        if (getItemStatus(item.getId()) != null) return;
        ItemStatus status = new ItemStatus();
        status.setItemId(item.getId());
        status.setSuspended(false);
        status.setLastClose(BigDecimal.ZERO);
        status.setLastOpen(BigDecimal.ZERO);
        status.setHighToday(BigDecimal.ZERO);
        status.setLowToday(BigDecimal.ZERO);
        status.setVolumeToday(0);
        status.setTradingDate(LocalDate.now());
        plugin.getStorageManager().upsertItemStatus(status);
    }
}
