package com.github.exchange.adapter;

import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public interface VersionAdapter {

    String itemToBase64(ItemStack item);

    ItemStack itemFromBase64(String base64);

    void setInventoryTitle(Player player, Inventory inv, String title);

    String getItemName(ItemStack item);
}