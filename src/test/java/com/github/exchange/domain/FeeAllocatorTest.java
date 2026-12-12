package com.github.exchange.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FeeAllocatorTest {

    @Test
    void allocatesRoundedFeeWithoutExceedingReserve() {
        BigDecimal total = new BigDecimal("0.01");
        BigDecimal first = FeeAllocator.allocateProRata(total, 10, 0, 5);
        BigDecimal second = FeeAllocator.allocateProRata(total, 10, 5, 10);

        assertEquals(new BigDecimal("0.01"), first);
        assertEquals(new BigDecimal("0.00"), second);
        assertEquals(total, first.add(second));
    }

    @Test
    void finalAllocationAlwaysUsesFullReservedFee() {
        BigDecimal total = new BigDecimal("0.03");
        BigDecimal previous = new BigDecimal("0.02");
        BigDecimal last = FeeAllocator.allocateProRata(total, 3, 2, 3);

        assertEquals(new BigDecimal("0.01"), last);
        assertEquals(total, previous.add(last));
    }

    @Test
    void cumulativeFeeUsesActualGrossAndRoundsOncePerFill() {
        BigDecimal rate = new BigDecimal("0.001");
        assertEquals(new BigDecimal("0.00"),
                FeeAllocator.cumulativeFee(new BigDecimal("2.00"), rate, BigDecimal.ZERO));
        assertEquals(new BigDecimal("0.01"),
                FeeAllocator.cumulativeFee(new BigDecimal("10.00"), rate, BigDecimal.ZERO));
        assertEquals(new BigDecimal("1.00"),
                FeeAllocator.cumulativeFee(new BigDecimal("10.00"), BigDecimal.ZERO,
                        BigDecimal.ONE));
    }
}
