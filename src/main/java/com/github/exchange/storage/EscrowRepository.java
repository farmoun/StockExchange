package com.github.exchange.storage;

import com.github.exchange.model.EscrowEntry;

import java.util.List;

public interface EscrowRepository {
    boolean insertEscrow(EscrowEntry entry);
    EscrowEntry getEscrow(int orderId, EscrowEntry.AssetType assetType);
    List<EscrowEntry> getAllEscrowEntries();
    boolean deleteEscrow(int orderId, EscrowEntry.AssetType assetType);
}
