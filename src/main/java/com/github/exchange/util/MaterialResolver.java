package com.github.exchange.util;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Resolves legacy and modern Material names without linking against constants
 * that may not exist on every supported server version.
 */
public final class MaterialResolver {

    private MaterialResolver() {
    }

    public static Material resolve(String modernName, String legacyName) {
        Material material = Material.matchMaterial(modernName);
        if (material != null) return material;
        material = Material.matchMaterial(legacyName);
        if (material != null) return material;
        return Material.STONE;
    }

    public static ItemStack coloredPane(String color) {
        String normalized = color == null ? "GRAY" : color.toUpperCase();
        Material modern = Material.matchMaterial(normalized + "_STAINED_GLASS_PANE");
        if (modern != null) return new ItemStack(modern);

        Material legacy = Material.matchMaterial("STAINED_GLASS_PANE");
        if (legacy == null) return new ItemStack(Material.STONE);
        return new ItemStack(legacy, 1, (short) dataValue(normalized));
    }

    public static ItemStack dye(String color) {
        String normalized = color == null ? "GRAY" : color.toUpperCase();
        Material modern = Material.matchMaterial(normalized + "_DYE");
        if (modern != null) return new ItemStack(modern);

        Material legacy = Material.matchMaterial("INK_SACK");
        if (legacy == null) return new ItemStack(Material.STONE);
        return new ItemStack(legacy, 1, (short) dyeDataValue(normalized));
    }

    public static Material bookshelf() {
        return resolve("BOOKSHELF", "BOOKSHELF");
    }

    public static Material book() {
        return resolve("BOOK", "BOOK");
    }

    public static Material paper() {
        return resolve("PAPER", "PAPER");
    }

    public static Material chest() {
        return resolve("CHEST", "CHEST");
    }

    public static Material sign() {
        return resolve("OAK_SIGN", "SIGN");
    }

    public static Material compass() {
        return resolve("COMPASS", "COMPASS");
    }

    public static Material barrier() {
        return resolve("BARRIER", "BARRIER");
    }

    public static Material arrow() {
        return resolve("ARROW", "ARROW");
    }

    private static int dataValue(String color) {
        if ("WHITE".equals(color)) return 0;
        if ("ORANGE".equals(color)) return 1;
        if ("MAGENTA".equals(color)) return 2;
        if ("LIGHT_BLUE".equals(color)) return 3;
        if ("YELLOW".equals(color)) return 4;
        if ("LIME".equals(color)) return 5;
        if ("PINK".equals(color)) return 6;
        if ("GRAY".equals(color)) return 7;
        if ("SILVER".equals(color) || "LIGHT_GRAY".equals(color)) return 8;
        if ("CYAN".equals(color)) return 9;
        if ("PURPLE".equals(color)) return 10;
        if ("BLUE".equals(color)) return 11;
        if ("BROWN".equals(color)) return 12;
        if ("GREEN".equals(color)) return 13;
        if ("RED".equals(color)) return 14;
        if ("BLACK".equals(color)) return 15;
        return 7;
    }

    private static int dyeDataValue(String color) {
        if ("BLACK".equals(color)) return 0;
        if ("RED".equals(color)) return 1;
        if ("GREEN".equals(color)) return 2;
        if ("BROWN".equals(color)) return 3;
        if ("BLUE".equals(color)) return 4;
        if ("PURPLE".equals(color)) return 5;
        if ("CYAN".equals(color)) return 6;
        if ("SILVER".equals(color) || "LIGHT_GRAY".equals(color)) return 7;
        if ("GRAY".equals(color)) return 8;
        if ("PINK".equals(color)) return 9;
        if ("LIME".equals(color)) return 10;
        if ("YELLOW".equals(color)) return 11;
        if ("LIGHT_BLUE".equals(color)) return 12;
        if ("MAGENTA".equals(color)) return 13;
        if ("ORANGE".equals(color)) return 14;
        if ("WHITE".equals(color)) return 15;
        return 8;
    }
}
