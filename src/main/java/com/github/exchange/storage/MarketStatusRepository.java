package com.github.exchange.storage;

import com.github.exchange.model.ItemStatus;

public interface MarketStatusRepository {
    boolean upsertItemStatus(ItemStatus status);
    ItemStatus getItemStatus(int itemId);
}
