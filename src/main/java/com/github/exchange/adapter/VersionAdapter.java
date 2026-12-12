package com.github.exchange.adapter;

import org.bukkit.inventory.ItemStack;

public interface VersionAdapter {

    String itemToBase64(ItemStack item);

    ItemStack itemFromBase64(String base64);

    String getItemName(ItemStack item);
}
