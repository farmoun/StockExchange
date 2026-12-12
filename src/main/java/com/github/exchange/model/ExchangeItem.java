package com.github.exchange.model;

import java.sql.Timestamp;
import java.io.Serializable;

public class ExchangeItem implements Serializable {
    private static final long serialVersionUID = 1L;

    private int id;
    private String material;
    private String nbtHash;
    private String itemBase64;
    private String displayName;
    private String itemName;
    private String itemLore;
    private Timestamp createdAt;

    public ExchangeItem() {}

    public ExchangeItem(int id, String material, String nbtHash, String itemBase64, String displayName, Timestamp createdAt) {
        this.id = id;
        this.material = material;
        this.nbtHash = nbtHash;
        this.itemBase64 = itemBase64;
        this.displayName = displayName;
        this.createdAt = createdAt;
    }

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }

    public String getMaterial() { return material; }
    public void setMaterial(String material) { this.material = material; }

    public String getNbtHash() { return nbtHash; }
    public void setNbtHash(String nbtHash) { this.nbtHash = nbtHash; }

    public String getItemBase64() { return itemBase64; }
    public void setItemBase64(String itemBase64) { this.itemBase64 = itemBase64; }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public String getItemName() { return itemName; }
    public void setItemName(String itemName) { this.itemName = itemName; }

    public String getItemLore() { return itemLore; }
    public void setItemLore(String itemLore) { this.itemLore = itemLore; }

    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp createdAt) { this.createdAt = createdAt; }
}
