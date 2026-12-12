package com.github.exchange.util;

import com.github.exchange.StockExchangePlugin;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class PriceFormatter {

    private PriceFormatter() {
    }

    public static String format(BigDecimal price) {
        if (price == null) return "0.00";
        StockExchangePlugin plugin = StockExchangePlugin.getInstance();
        BigDecimal tick = plugin == null
                ? new BigDecimal("0.01")
                : BigDecimal.valueOf(plugin.getPriceTick());
        int scale = Math.max(2, Math.min(8, tick.stripTrailingZeros().scale()));
        return price.setScale(scale, RoundingMode.HALF_UP).toPlainString();
    }
}
