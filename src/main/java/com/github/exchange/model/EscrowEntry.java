package com.github.exchange.model;

import java.math.BigDecimal;
import java.io.Serializable;

public class EscrowEntry implements Serializable {
    private static final long serialVersionUID = 1L;

    public enum AssetType {
        MONEY, ITEM
    }

    private int orderId;
    private String playerUuid;
    private AssetType assetType;
    private BigDecimal amount;
    private String itemBase64;
    private int quantity;

    public EscrowEntry() {}

    public EscrowEntry(int orderId, String playerUuid, AssetType assetType,
                       BigDecimal amount, String itemBase64, int quantity) {
        this.orderId = orderId;
        this.playerUuid = playerUuid;
        this.assetType = assetType;
        this.amount = amount;
        this.itemBase64 = itemBase64;
        this.quantity = quantity;
    }

    public int getOrderId() { return orderId; }
    public void setOrderId(int orderId) { this.orderId = orderId; }

    public String getPlayerUuid() { return playerUuid; }
    public void setPlayerUuid(String playerUuid) { this.playerUuid = playerUuid; }

    public AssetType getAssetType() { return assetType; }
    public void setAssetType(AssetType assetType) { this.assetType = assetType; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public String getItemBase64() { return itemBase64; }
    public void setItemBase64(String itemBase64) { this.itemBase64 = itemBase64; }

    public int getQuantity() { return quantity; }
    public void setQuantity(int quantity) { this.quantity = quantity; }
}
