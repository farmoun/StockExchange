package com.github.exchange.storage;

import com.github.exchange.model.Order;

import java.util.List;

public interface OrderRepository {
    int insertOrder(Order order);
    boolean updateOrder(Order order);
    Order getOrder(int id);
    List<Order> getAllActiveOrders();
    List<Order> getActiveOrdersByItem(int itemId, Order.OrderType orderType);
    List<Order> getOrdersByPlayer(String playerUuid);
}
