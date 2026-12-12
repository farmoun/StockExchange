package com.github.exchange.adapter;

import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Version-neutral adapter. Bukkit YAML item serialization is available across
 * the supported Spigot versions and keeps the core free of NMS references.
 */
public class SimpleVersionAdapter implements VersionAdapter {

    @Override
    public String itemToBase64(ItemStack item) {
        if (item == null) {
            throw new ItemSerializationException("Cannot serialize a null ItemStack");
        }
        if (item.getType() == Material.AIR) {
            throw new ItemSerializationException("Cannot serialize AIR");
        }
        try {
            YamlConfiguration config = new YamlConfiguration();
            config.set("item", item);
            String yaml = config.saveToString();
            if (yaml == null || yaml.isEmpty()) {
                throw new ItemSerializationException(
                        "Bukkit YAML serialization returned no item data");
            }
            return Base64.getEncoder().encodeToString(yaml.getBytes(StandardCharsets.UTF_8));
        } catch (ItemSerializationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ItemSerializationException(
                    "Bukkit YAML item serialization failed", exception);
        }
    }

    @Override
    public ItemStack itemFromBase64(String base64) {
        if (base64 == null) return null;
        if (base64.isEmpty()) {
            throw new ItemSerializationException("Cannot deserialize empty item data");
        }
        try {
            byte[] data = Base64.getDecoder().decode(base64);
            YamlConfiguration config = new YamlConfiguration();
            config.loadFromString(new String(data, StandardCharsets.UTF_8));
            ItemStack item = config.getItemStack("item");
            if (item == null || item.getType() == Material.AIR) {
                throw new ItemSerializationException(
                        "Stored item data did not contain a usable item");
            }
            return item;
        } catch (ItemSerializationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ItemSerializationException(
                    "Stored item data is corrupt or unsupported", exception);
        }
    }

    /**
     * Explicit self-check entry for custom and modded items. A failure carries
     * the cause instead of degrading into an empty string or silent null.
     */
    public RoundTripResult checkRoundTrip(ItemStack item) {
        if (item == null) {
            return RoundTripResult.failure("Cannot check a null ItemStack");
        }
        if (item.getType() == Material.AIR) {
            return RoundTripResult.failure("Cannot check AIR");
        }
        try {
            ItemStack normalized = item.clone();
            normalized.setAmount(1);
            String first = itemToBase64(normalized);

            ItemStack restored = itemFromBase64(first);
            if (restored.getType() != normalized.getType()) {
                return RoundTripResult.failure(
                        "Material changed during serialization round-trip");
            }

            ItemStack normalizedRestored = restored.clone();
            normalizedRestored.setAmount(1);
            String second = itemToBase64(normalizedRestored);
            if (!first.equals(second)) {
                return RoundTripResult.failure(
                        "Item serialization is not stable across a round-trip");
            }
            return RoundTripResult.success(first, restored.getType().name());
        } catch (ItemSerializationException exception) {
            return RoundTripResult.failure(exception.getMessage());
        } catch (RuntimeException exception) {
            return RoundTripResult.failure(
                    "Unexpected item serialization round-trip failure: "
                            + exception.getMessage());
        }
    }

    @Override
    public String getItemName(ItemStack item) {
        if (item == null) return "AIR";
        if (item.hasItemMeta() && item.getItemMeta() != null
                && item.getItemMeta().hasDisplayName()) {
            return item.getItemMeta().getDisplayName();
        }
        String[] parts = item.getType().name().toLowerCase().split("_");
        StringBuilder name = new StringBuilder();
        for (String part : parts) {
            if (name.length() > 0) name.append(' ');
            if (!part.isEmpty()) {
                name.append(Character.toUpperCase(part.charAt(0)));
                if (part.length() > 1) name.append(part.substring(1));
            }
        }
        return name.toString();
    }

    public static final class RoundTripResult {
        private final boolean successful;
        private final String base64;
        private final String material;
        private final String error;

        private RoundTripResult(boolean successful, String base64, String material,
                                String error) {
            this.successful = successful;
            this.base64 = base64;
            this.material = material;
            this.error = error;
        }

        static RoundTripResult success(String base64, String material) {
            return new RoundTripResult(true, base64, material, null);
        }

        static RoundTripResult failure(String error) {
            return new RoundTripResult(false, null, null, error);
        }

        public boolean isSuccessful() {
            return successful;
        }

        public String getBase64() {
            return base64;
        }

        public String getMaterial() {
            return material;
        }

        public String getError() {
            return error;
        }
    }

    public static final class ItemSerializationException extends RuntimeException {
        public ItemSerializationException(String message) {
            super(message);
        }

        public ItemSerializationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
