package com.github.exchange.storage;

import com.github.exchange.model.ExchangeItem;

import java.util.List;

public interface ExchangeItemRepository {
    int insertExchangeItem(ExchangeItem item);
    ExchangeItem getExchangeItem(int id);
    ExchangeItem getExchangeItemByHash(String material, String nbtHash);
    List<ExchangeItem> getAllExchangeItems();
}
