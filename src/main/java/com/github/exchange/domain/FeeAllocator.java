package com.github.exchange.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class FeeAllocator {

    private FeeAllocator() {
    }

    public static BigDecimal allocateProRata(BigDecimal totalFee, int totalQuantity,
                                             int previousFilled, int newFilled) {
        if (totalFee == null || totalQuantity <= 0) return BigDecimal.ZERO;
        int beforeQty = Math.max(0, Math.min(totalQuantity, previousFilled));
        int afterQty = Math.max(beforeQty, Math.min(totalQuantity, newFilled));
        BigDecimal before = totalFee.multiply(BigDecimal.valueOf(beforeQty))
                .divide(BigDecimal.valueOf(totalQuantity), 2, RoundingMode.HALF_UP);
        BigDecimal after = totalFee.multiply(BigDecimal.valueOf(afterQty))
                .divide(BigDecimal.valueOf(totalQuantity), 2, RoundingMode.HALF_UP);
        return after.subtract(before).max(BigDecimal.ZERO);
    }

    public static BigDecimal cumulativeFee(BigDecimal grossTraded,
                                           BigDecimal rate, BigDecimal fixedFee) {
        BigDecimal gross = grossTraded == null ? BigDecimal.ZERO : grossTraded;
        BigDecimal feeRate = rate == null ? BigDecimal.ZERO : rate;
        BigDecimal fixed = fixedFee == null ? BigDecimal.ZERO : fixedFee;
        return gross.multiply(feeRate).add(fixed)
                .setScale(2, RoundingMode.HALF_UP);
    }
}
