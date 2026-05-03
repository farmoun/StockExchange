package com.github.exchange.util;

import com.github.exchange.StockExchangePlugin;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class ItemSerializer {

    private static StockExchangePlugin plugin;

    private static StockExchangePlugin getPlugin() {
        if (plugin == null) {
            plugin = StockExchangePlugin.getInstance();
        }
        return plugin;
    }

    public static String itemToBase64(ItemStack item) {
        StockExchangePlugin p = getPlugin();
        if (p == null || p.getVersionAdapter() == null) return null;
        return p.getVersionAdapter().itemToBase64(item);
    }

    public static ItemStack itemFromBase64(String base64) {
        StockExchangePlugin p = getPlugin();
        if (p == null || p.getVersionAdapter() == null) return null;
        return p.getVersionAdapter().itemFromBase64(base64);
    }

    /**
     * Calculate a hash based on item name, lore, and enchantments only.
     * Items with the same name + lore + enchantments are considered the same "品种".
     */
    public static String calculateNbtHash(ItemStack item) {
        StringBuilder sb = new StringBuilder();
        ItemMeta meta = item.getItemMeta();

        // 1. Display name (custom name)
        if (meta != null && meta.hasDisplayName()) {
            sb.append("name:").append(meta.getDisplayName()).append("|");
        }

        // 2. Lore
        if (meta != null && meta.hasLore()) {
            List<String> lore = meta.getLore();
            String loreStr = lore.stream().collect(Collectors.joining("\n"));
            sb.append("lore:").append(loreStr).append("|");
        }

        // 3. Enchantments
        if (meta != null && meta.hasEnchants()) {
            Map<Enchantment, Integer> enchants = meta.getEnchants();
            String enchantStr = enchants.entrySet().stream()
                .sorted((a, b) -> a.getKey().getName().compareTo(b.getKey().getName()))
                .map(e -> e.getKey().getName() + ":" + e.getValue())
                .collect(Collectors.joining(","));
            sb.append("enchants:").append(enchantStr).append("|");
        }

        String input = sb.toString();
        if (input.isEmpty()) return "";

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes());
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (NoSuchAlgorithmException e) {
            e.printStackTrace();
            return String.valueOf(input.hashCode());
        }
    }

    public static String getItemDisplayName(ItemStack item) {
        StockExchangePlugin p = getPlugin();
        if (p == null || p.getVersionAdapter() == null) return item.getType().name();
        return p.getVersionAdapter().getItemName(item);
    }
}
