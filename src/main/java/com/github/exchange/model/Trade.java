package com.github.exchange.model;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.io.Serializable;

public class Trade implements Serializable {
    private static final long serialVersionUID = 1L;

    private int id;
    private int itemId;
    private String buyerUuid;
    private String sellerUuid;
    private BigDecimal price;
    private int quantity;
    private BigDecimal totalAmount;
    private BigDecimal buyerFee;
    private BigDecimal sellerFee;
    private int buyOrderId;
    private int sellOrderId;
    private Timestamp tradedAt;

    public Trade() {}

    public Trade(int id, int itemId, String buyerUuid, String sellerUuid,
                 BigDecimal price, int quantity, BigDecimal totalAmount,
                 BigDecimal buyerFee, BigDecimal sellerFee,
                 int buyOrderId, int sellOrderId, Timestamp tradedAt) {
        this.id = id;
        this.itemId = itemId;
        this.buyerUuid = buyerUuid;
        this.sellerUuid = sellerUuid;
        this.price = price;
        this.quantity = quantity;
        this.totalAmount = totalAmount;
        this.buyerFee = buyerFee;
        this.sellerFee = sellerFee;
        this.buyOrderId = buyOrderId;
        this.sellOrderId = sellOrderId;
        this.tradedAt = tradedAt;
    }

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }

    public int getItemId() { return itemId; }
    public void setItemId(int itemId) { this.itemId = itemId; }

    public String getBuyerUuid() { return buyerUuid; }
    public void setBuyerUuid(String buyerUuid) { this.buyerUuid = buyerUuid; }

    public String getSellerUuid() { return sellerUuid; }
    public void setSellerUuid(String sellerUuid) { this.sellerUuid = sellerUuid; }

    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }

    public int getQuantity() { return quantity; }
    public void setQuantity(int quantity) { this.quantity = quantity; }

    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal totalAmount) { this.totalAmount = totalAmount; }

    public BigDecimal getBuyerFee() { return buyerFee; }
    public void setBuyerFee(BigDecimal buyerFee) { this.buyerFee = buyerFee; }

    public BigDecimal getSellerFee() { return sellerFee; }
    public void setSellerFee(BigDecimal sellerFee) { this.sellerFee = sellerFee; }

    public int getBuyOrderId() { return buyOrderId; }
    public void setBuyOrderId(int buyOrderId) { this.buyOrderId = buyOrderId; }

    public int getSellOrderId() { return sellOrderId; }
    public void setSellOrderId(int sellOrderId) { this.sellOrderId = sellOrderId; }

    public Timestamp getTradedAt() { return tradedAt; }
    public void setTradedAt(Timestamp tradedAt) { this.tradedAt = tradedAt; }
}
