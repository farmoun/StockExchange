package com.github.exchange.manager;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.EscrowEntry;

public class EscrowManager {

    private final StockExchangePlugin plugin;

    public EscrowManager(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    public void insertEscrow(EscrowEntry entry) {
        plugin.getStorageManager().insertEscrow(entry);
    }

    public EscrowEntry getEscrow(int orderId, EscrowEntry.AssetType assetType) {
        return plugin.getStorageManager().getEscrow(orderId, assetType);
    }

    public void deleteEscrow(int orderId, EscrowEntry.AssetType assetType) {
        plugin.getStorageManager().deleteEscrow(orderId, assetType);
    }
}