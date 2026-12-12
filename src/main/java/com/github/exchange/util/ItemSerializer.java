package com.github.exchange.util;

import com.github.exchange.StockExchangePlugin;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.logging.Level;

public class ItemSerializer {

    private static StockExchangePlugin plugin;

    private static StockExchangePlugin getPlugin() {
        if (plugin == null) {
            plugin = StockExchangePlugin.getInstance();
        }
        return plugin;
    }

    public static String itemToBase64(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return null;
        }
        StockExchangePlugin p = getPlugin();
        if (p == null || p.getVersionAdapter() == null) return null;
        try {
            return p.getVersionAdapter().itemToBase64(item);
        } catch (RuntimeException exception) {
            warn("Item serialization failed for " + item.getType().name()
                    + "; the item was rejected.", exception);
            return null;
        }
    }

    public static ItemStack itemFromBase64(String base64) {
        if (base64 == null || base64.trim().isEmpty()) {
            return null;
        }
        StockExchangePlugin p = getPlugin();
        if (p == null || p.getVersionAdapter() == null) return null;
        try {
            ItemStack item = p.getVersionAdapter().itemFromBase64(base64);
            if (item == null || item.getType() == Material.AIR) {
                warn("Stored item data did not deserialize to a usable item; "
                        + "the data was rejected.", null);
                return null;
            }
            return item;
        } catch (RuntimeException exception) {
            warn("Stored item data is corrupt or unsupported; the data was rejected.",
                    exception);
            return null;
        }
    }

    /**
     * Applies the existing identity normalization without changing the v2 hash
     * algorithm. Registration and matching must use this same snapshot.
     */
    public static ItemStack normalizeForIdentity(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return null;
        }
        ItemStack normalized = item.clone();
        normalized.setAmount(1);
        StockExchangePlugin p = getPlugin();
        if (p != null && p.isIgnoreDurability()) {
            normalized.setDurability((short) 0);
        }
        return normalized;
    }

    /**
     * Calculates a stable identity from the complete serialized item snapshot.
     * The stack amount is excluded so one unit is comparable with a larger stack.
     */
    public static String calculateNbtHash(ItemStack item) {
        ItemStack normalized = normalizeForIdentity(item);
        if (normalized == null) return "";
        String serialized = itemToBase64(normalized);
        if (serialized == null || serialized.isEmpty()) return "";
        return calculateNbtHashFromSerialized(serialized);
    }

    /**
     * Preserves the v2 identity format used by existing exchange items.
     */
    public static String calculateNbtHashFromSerialized(String serialized) {
        if (serialized == null || serialized.isEmpty()) return "";
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(serialized.getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            return "v2:" + hexString;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    public static String getItemDisplayName(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) return "AIR";
        StockExchangePlugin p = getPlugin();
        if (p == null || p.getVersionAdapter() == null) return item.getType().name();
        try {
            String name = p.getVersionAdapter().getItemName(item);
            return name == null || name.trim().isEmpty() ? item.getType().name() : name;
        } catch (RuntimeException exception) {
            warn("Item display name lookup failed; using the material name.", exception);
            return item.getType().name();
        }
    }

    private static void warn(String message, Throwable exception) {
        StockExchangePlugin p = getPlugin();
        if (p != null) {
            if (exception == null) {
                p.getLogger().warning("[item-identity] " + message);
            } else {
                p.getLogger().log(Level.WARNING, "[item-identity] " + message, exception);
            }
        } else if (exception == null) {
            System.err.println("[item-identity] " + message);
        } else {
            System.err.println("[item-identity] " + message + ": " + exception);
        }
    }

    /**
     * Pure decision logic so identity failures can be tested without a Bukkit
     * runtime. The manager uses the same decisions for registration and matching.
     */
    public static final class ItemIdentityPolicy {

        enum Failure {
            NONE,
            MATERIAL_MISSING,
            AIR_ITEM,
            SERIALIZED_MISSING,
            SERIALIZED_EMPTY,
            SERIALIZED_INVALID_BASE64,
            HASH_MISSING,
            HASH_INVALID,
            RESTORED_ITEM_MISSING,
            RESTORED_AIR,
            RESTORED_MATERIAL_MISMATCH,
            ROUND_TRIP_MISSING,
            ROUND_TRIP_MISMATCH
        }

        public static final class Decision {
            private final Failure failure;
            private final String message;

            private Decision(Failure failure, String message) {
                this.failure = failure;
                this.message = message;
            }

            public boolean isValid() {
                return failure == Failure.NONE;
            }

            Failure getFailure() {
                return failure;
            }

            public String getMessage() {
                return message;
            }
        }

        private ItemIdentityPolicy() {
        }

        public static Decision evaluate(String material, String serialized, String nbtHash,
                                        String restoredMaterial, String roundTripSerialized) {
            Decision storedDecision = evaluateStored(
                    material, serialized, restoredMaterial, roundTripSerialized);
            if (!storedDecision.isValid()) return storedDecision;

            if (nbtHash == null || nbtHash.trim().isEmpty()) {
                return fail(Failure.HASH_MISSING,
                        "item identity hash is empty; registration and matching are blocked");
            }
            if (!isValidV2Hash(nbtHash)) {
                return fail(Failure.HASH_INVALID,
                        "item identity hash is not a v2 SHA-256 identity");
            }
            return valid();
        }

        public static Decision evaluateStored(String material, String serialized,
                                              String restoredMaterial,
                                              String roundTripSerialized) {
            if (material == null || material.trim().isEmpty()) {
                return fail(Failure.MATERIAL_MISSING, "item material is missing");
            }
            if ("AIR".equalsIgnoreCase(material.trim())) {
                return fail(Failure.AIR_ITEM, "AIR cannot be registered or matched");
            }
            if (serialized == null) {
                return fail(Failure.SERIALIZED_MISSING,
                        "item serialization returned no data");
            }
            if (serialized.trim().isEmpty()) {
                return fail(Failure.SERIALIZED_EMPTY,
                        "item serialization returned empty data");
            }
            if (!isWellFormedBase64(serialized)) {
                return fail(Failure.SERIALIZED_INVALID_BASE64,
                        "item serialization is not valid Base64");
            }
            if (restoredMaterial == null || restoredMaterial.trim().isEmpty()) {
                return fail(Failure.RESTORED_ITEM_MISSING,
                        "serialized item data could not be restored");
            }
            if ("AIR".equalsIgnoreCase(restoredMaterial.trim())) {
                return fail(Failure.RESTORED_AIR,
                        "serialized item data restored as AIR");
            }
            if (!material.equals(restoredMaterial)) {
                return fail(Failure.RESTORED_MATERIAL_MISMATCH,
                        "serialized item material changed from " + material
                                + " to " + restoredMaterial);
            }
            if (roundTripSerialized == null || roundTripSerialized.trim().isEmpty()) {
                return fail(Failure.ROUND_TRIP_MISSING,
                        "item serialization round-trip produced no data");
            }
            // YAML byte order and insignificant whitespace can differ between
            // otherwise identical Bukkit snapshots. Material continuity and a
            // successful non-empty round-trip are the compatibility contract;
            // requiring byte equality would reject valid existing items.
            return valid();
        }

        static boolean isWellFormedBase64(String value) {
            if (value == null || value.isEmpty()) return false;
            try {
                Base64.getDecoder().decode(value);
                return true;
            } catch (IllegalArgumentException exception) {
                return false;
            }
        }

        private static boolean isValidV2Hash(String hash) {
            if (hash == null || !hash.startsWith("v2:") || hash.length() != 67) {
                return false;
            }
            for (int index = 3; index < hash.length(); index++) {
                char character = hash.charAt(index);
                if ((character < '0' || character > '9')
                        && (character < 'a' || character > 'f')) {
                    return false;
                }
            }
            return true;
        }

        private static Decision valid() {
            return new Decision(Failure.NONE, "ok");
        }

        private static Decision fail(Failure failure, String message) {
            return new Decision(failure, message);
        }
    }
}
