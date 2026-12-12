package com.github.exchange.storage;

/**
 * Aggregates the storage capabilities used by the plugin.
 *
 * Consumers that only need one capability should depend on the corresponding
 * repository interface rather than this aggregate.
 */
public interface StorageManager extends
        StorageLifecycle,
        ExchangeItemRepository,
        OrderRepository,
        TradeRepository,
        EscrowRepository,
        WarehouseRepository,
        MarketStatusRepository {
}
