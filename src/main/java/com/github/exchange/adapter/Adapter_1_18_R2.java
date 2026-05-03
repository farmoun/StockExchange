package com.github.exchange.adapter;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

public class Adapter_1_18_R2 implements VersionAdapter {

    private final String version;

    public Adapter_1_18_R2() {
        this.version = Bukkit.getServer().getClass().getPackage().getName().split("\\.")[3];
    }

    @Override
    public String itemToBase64(ItemStack item) {
        try {
            YamlConfiguration config = new YamlConfiguration();
            config.set("item", item);
            String yamlStr = config.saveToString();
            return Base64.getEncoder().encodeToString(yamlStr.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    @Override
    public ItemStack itemFromBase64(String base64) {
        try {
            byte[] data = Base64.getDecoder().decode(base64);
            String yamlStr = new String(data, StandardCharsets.UTF_8);
            YamlConfiguration config = new YamlConfiguration();
            config.loadFromString(yamlStr);
            return config.getItemStack("item");
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    @Override
    public void setInventoryTitle(Player player, Inventory inv, String title) {
        try {
            Object openInventory = player.getClass().getMethod("openInventory", Inventory.class).invoke(player, inv);
            if (openInventory != null) {
                Class<?> openInventoryClass = openInventory.getClass();
                Method setTitle = openInventoryClass.getMethod("setTitle", String.class);
                setTitle.invoke(openInventory, title);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public String getItemName(ItemStack item) {
        if (item.hasItemMeta() && item.getItemMeta().hasDisplayName()) {
            return item.getItemMeta().getDisplayName();
        }
        try {
            Class<?> craftItemStackClass = Class.forName("org.bukkit.craftbukkit." + version + ".inventory.CraftItemStack");
            Method asNMSCopy = craftItemStackClass.getMethod("asNMSCopy", ItemStack.class);
            Object nmsItem = asNMSCopy.invoke(null, item);
            if (nmsItem != null) {
                Method getNameMethod = nmsItem.getClass().getMethod("getName");
                Object component = getNameMethod.invoke(nmsItem);
                if (component != null) {
                    Method getString = component.getClass().getMethod("getString");
                    String name = (String) getString.invoke(component);
                    if (name != null && !name.isEmpty() && !name.startsWith("item.") && !name.startsWith("block.") && !name.startsWith("tile.")) {
                        return name;
                    }
                }
            }
        } catch (Exception e) {
            // Fallback
        }
        return item.getType().name();
    }
}
