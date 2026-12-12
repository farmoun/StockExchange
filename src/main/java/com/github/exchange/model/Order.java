package com.github.exchange.model;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.io.Serializable;

public class Order implements Serializable {
    private static final long serialVersionUID = 1L;

    public enum OrderType {
        BUY, SELL
    }

    public enum OrderStatus {
        OPEN, PARTIAL, CLOSED, CANCELLED
    }

    private int id;
    private OrderType orderType;
    private int itemId;
    private String playerUuid;
    private String playerName;
    private BigDecimal price;
    private int quantity;
    private int filledQty;
    private OrderStatus status;
    private Timestamp createdAt;
    private Timestamp updatedAt;
    private BigDecimal grossTraded = BigDecimal.ZERO;
    private BigDecimal feePaid = BigDecimal.ZERO;

    public Order() {}

    public Order(int id, OrderType orderType, int itemId, String playerUuid,
                 BigDecimal price, int quantity, int filledQty, OrderStatus status,
                 Timestamp createdAt, Timestamp updatedAt) {
        this.id = id;
        this.orderType = orderType;
        this.itemId = itemId;
        this.playerUuid = playerUuid;
        this.price = price;
        this.quantity = quantity;
        this.filledQty = filledQty;
        this.status = status;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public int getRemainingQty() {
        return quantity - filledQty;
    }

    public boolean isActive() {
        return status == OrderStatus.OPEN || status == OrderStatus.PARTIAL;
    }

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }

    public OrderType getOrderType() { return orderType; }
    public void setOrderType(OrderType orderType) { this.orderType = orderType; }

    public int getItemId() { return itemId; }
    public void setItemId(int itemId) { this.itemId = itemId; }

    public String getPlayerUuid() { return playerUuid; }
    public void setPlayerUuid(String playerUuid) { this.playerUuid = playerUuid; }

    public String getPlayerName() { return playerName; }
    public void setPlayerName(String playerName) { this.playerName = playerName; }

    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }

    public int getQuantity() { return quantity; }
    public void setQuantity(int quantity) { this.quantity = quantity; }

    public int getFilledQty() { return filledQty; }
    public void setFilledQty(int filledQty) { this.filledQty = filledQty; }

    public OrderStatus getStatus() { return status; }
    public void setStatus(OrderStatus status) { this.status = status; }

    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp createdAt) { this.createdAt = createdAt; }

    public Timestamp getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Timestamp updatedAt) { this.updatedAt = updatedAt; }

    public BigDecimal getGrossTraded() { return grossTraded; }
    public void setGrossTraded(BigDecimal grossTraded) { this.grossTraded = grossTraded; }

    public BigDecimal getFeePaid() { return feePaid; }
    public void setFeePaid(BigDecimal feePaid) { this.feePaid = feePaid; }
}
