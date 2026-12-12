package com.github.exchange.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.io.Serializable;

public class ItemStatus implements Serializable {
    private static final long serialVersionUID = 1L;

    private int itemId;
    private boolean suspended;
    private BigDecimal lastClose;
    private BigDecimal lastOpen;
    private BigDecimal highToday;
    private BigDecimal lowToday;
    private int volumeToday;
    private LocalDate tradingDate;

    public ItemStatus() {}

    public ItemStatus(int itemId, boolean suspended, BigDecimal lastClose,
                      BigDecimal lastOpen, BigDecimal highToday,
                      BigDecimal lowToday, int volumeToday) {
        this.itemId = itemId;
        this.suspended = suspended;
        this.lastClose = lastClose;
        this.lastOpen = lastOpen;
        this.highToday = highToday;
        this.lowToday = lowToday;
        this.volumeToday = volumeToday;
    }

    public int getItemId() { return itemId; }
    public void setItemId(int itemId) { this.itemId = itemId; }

    public boolean isSuspended() { return suspended; }
    public void setSuspended(boolean suspended) { this.suspended = suspended; }

    public BigDecimal getLastClose() { return lastClose; }
    public void setLastClose(BigDecimal lastClose) { this.lastClose = lastClose; }

    public BigDecimal getLastOpen() { return lastOpen; }
    public void setLastOpen(BigDecimal lastOpen) { this.lastOpen = lastOpen; }

    public BigDecimal getHighToday() { return highToday; }
    public void setHighToday(BigDecimal highToday) { this.highToday = highToday; }

    public BigDecimal getLowToday() { return lowToday; }
    public void setLowToday(BigDecimal lowToday) { this.lowToday = lowToday; }

    public int getVolumeToday() { return volumeToday; }
    public void setVolumeToday(int volumeToday) { this.volumeToday = volumeToday; }

    public LocalDate getTradingDate() { return tradingDate; }
    public void setTradingDate(LocalDate tradingDate) { this.tradingDate = tradingDate; }
}
