package com.github.exchange.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static com.github.exchange.domain.ExchangeRules.ValidationError.FEE_EXCEEDS_TOTAL_AMOUNT;
import static com.github.exchange.domain.ExchangeRules.ValidationError.FEE_RATE_NULL;
import static com.github.exchange.domain.ExchangeRules.ValidationError.FEE_RATE_OUT_OF_RANGE;
import static com.github.exchange.domain.ExchangeRules.ValidationError.FIXED_FEE_NEGATIVE;
import static com.github.exchange.domain.ExchangeRules.ValidationError.INVALID_MAX_QUANTITY;
import static com.github.exchange.domain.ExchangeRules.ValidationError.INVALID_PRICE_RANGE_CONFIG;
import static com.github.exchange.domain.ExchangeRules.ValidationError.INVALID_TICK_SIZE;
import static com.github.exchange.domain.ExchangeRules.ValidationError.PRICE_ABOVE_MAX;
import static com.github.exchange.domain.ExchangeRules.ValidationError.PRICE_BELOW_MIN;
import static com.github.exchange.domain.ExchangeRules.ValidationError.PRICE_NOT_POSITIVE;
import static com.github.exchange.domain.ExchangeRules.ValidationError.PRICE_NULL;
import static com.github.exchange.domain.ExchangeRules.ValidationError.PRICE_TICK_MISMATCH;
import static com.github.exchange.domain.ExchangeRules.ValidationError.QUANTITY_ABOVE_MAX;
import static com.github.exchange.domain.ExchangeRules.ValidationError.QUANTITY_BELOW_MIN;
import static com.github.exchange.domain.ExchangeRules.ValidationError.TOTAL_AMOUNT_NOT_POSITIVE;
import static com.github.exchange.domain.ExchangeRules.ValidationError.TOTAL_AMOUNT_NULL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExchangeRulesTest {

    private static final BigDecimal MIN_PRICE = new BigDecimal("0.01");
    private static final BigDecimal MAX_PRICE = new BigDecimal("1000.00");
    private static final BigDecimal DEFAULT_TICK = new BigDecimal("0.01");

    @Test
    void rejectsNullPrice() {
        ExchangeRules.ValidationResult result =
                ExchangeRules.validatePrice(null, MIN_PRICE, MAX_PRICE, DEFAULT_TICK);

        assertInvalid(result, PRICE_NULL);
    }

    @Test
    void rejectsNegativeAndZeroPrices() {
        assertInvalid(ExchangeRules.validatePrice(
                new BigDecimal("-0.01"), MIN_PRICE, MAX_PRICE, DEFAULT_TICK), PRICE_NOT_POSITIVE);
        assertInvalid(ExchangeRules.validatePrice(
                BigDecimal.ZERO, MIN_PRICE, MAX_PRICE, DEFAULT_TICK), PRICE_NOT_POSITIVE);
    }

    @Test
    void rejectsPricesOutsideConfiguredRange() {
        assertInvalid(ExchangeRules.validatePrice(
                new BigDecimal("0.001"), MIN_PRICE, MAX_PRICE, new BigDecimal("0.001")),
                PRICE_BELOW_MIN);
        assertInvalid(ExchangeRules.validatePrice(
                new BigDecimal("1000.01"), MIN_PRICE, MAX_PRICE, DEFAULT_TICK), PRICE_ABOVE_MAX);
        assertInvalid(ExchangeRules.validatePrice(
                new BigDecimal("10.00"), new BigDecimal("20.00"), MIN_PRICE, DEFAULT_TICK),
                INVALID_PRICE_RANGE_CONFIG);
    }

    @Test
    void validatesTenthTickWithBigDecimalRemainder() {
        BigDecimal tick = new BigDecimal("0.1");

        assertValid(ExchangeRules.validatePrice(
                new BigDecimal("10.1"), new BigDecimal("0.1"), MAX_PRICE, tick));
        assertInvalid(ExchangeRules.validatePrice(
                new BigDecimal("10.15"), new BigDecimal("0.1"), MAX_PRICE, tick),
                PRICE_TICK_MISMATCH);
    }

    @Test
    void validatesThousandthTickWithBigDecimalRemainder() {
        BigDecimal tick = new BigDecimal("0.001");

        assertValid(ExchangeRules.validatePrice(
                new BigDecimal("12.345"), tick, MAX_PRICE, tick));
        assertInvalid(ExchangeRules.validatePrice(
                new BigDecimal("12.3455"), tick, MAX_PRICE, tick), PRICE_TICK_MISMATCH);
    }

    @Test
    void rejectsInvalidPriceRuleConfiguration() {
        assertInvalid(ExchangeRules.validatePrice(
                new BigDecimal("1.00"), MIN_PRICE, MAX_PRICE, BigDecimal.ZERO),
                INVALID_TICK_SIZE);
        assertInvalid(ExchangeRules.validatePrice(
                new BigDecimal("1.00"), BigDecimal.ZERO, MAX_PRICE, DEFAULT_TICK),
                INVALID_PRICE_RANGE_CONFIG);
    }

    @Test
    void enforcesQuantityBounds() {
        assertInvalid(ExchangeRules.validateQuantity(0, 100), QUANTITY_BELOW_MIN);
        assertValid(ExchangeRules.validateQuantity(1, 100));
        assertValid(ExchangeRules.validateQuantity(100, 100));
        assertInvalid(ExchangeRules.validateQuantity(101, 100), QUANTITY_ABOVE_MAX);
        assertInvalid(ExchangeRules.validateQuantity(1, 0), INVALID_MAX_QUANTITY);
    }

    @Test
    void roundsFeeHalfUpToTwoDecimalPlaces() {
        ExchangeRules.FeeResult halfCentUp = ExchangeRules.calculateBuyFee(
                new BigDecimal("10.00"), new BigDecimal("0.1005"), BigDecimal.ZERO);
        ExchangeRules.FeeResult halfCentDown = ExchangeRules.calculateSellFee(
                new BigDecimal("10.00"), new BigDecimal("0.1004"), BigDecimal.ZERO);

        assertTrue(halfCentUp.isValid());
        assertEquals(new BigDecimal("1.01"), halfCentUp.getFee());
        assertEquals(2, halfCentUp.getFee().scale());
        assertTrue(halfCentDown.isValid());
        assertEquals(new BigDecimal("1.00"), halfCentDown.getFee());
        assertEquals(2, halfCentDown.getFee().scale());
    }

    @Test
    void acceptsFeeBoundaryValues() {
        ExchangeRules.FeeResult zeroFee = ExchangeRules.calculateBuyFee(
                new BigDecimal("100.00"), BigDecimal.ZERO, BigDecimal.ZERO);
        ExchangeRules.FeeResult fullRateFee = ExchangeRules.calculateSellFee(
                new BigDecimal("100.00"), BigDecimal.ONE, BigDecimal.ZERO);
        ExchangeRules.FeeResult fixedFeeAtTotal = ExchangeRules.calculateBuyFee(
                new BigDecimal("100.00"), BigDecimal.ZERO, new BigDecimal("100.00"));

        assertEquals(new BigDecimal("0.00"), zeroFee.getFee());
        assertEquals(new BigDecimal("100.00"), fullRateFee.getFee());
        assertEquals(new BigDecimal("100.00"), fixedFeeAtTotal.getFee());
    }

    @Test
    void rejectsInvalidFeeConfigurationAndFeesAboveTotal() {
        ExchangeRules.FeeResult negativeRate = ExchangeRules.calculateBuyFee(
                new BigDecimal("100.00"), new BigDecimal("-0.01"), BigDecimal.ZERO);
        ExchangeRules.FeeResult rateAboveOne = ExchangeRules.calculateSellFee(
                new BigDecimal("100.00"), new BigDecimal("1.01"), BigDecimal.ZERO);
        ExchangeRules.FeeResult negativeFixedFee = ExchangeRules.calculateBuyFee(
                new BigDecimal("100.00"), BigDecimal.ZERO, new BigDecimal("-0.01"));
        ExchangeRules.FeeResult fixedFeeAboveTotal = ExchangeRules.calculateSellFee(
                new BigDecimal("100.00"), BigDecimal.ZERO, new BigDecimal("100.01"));
        ExchangeRules.FeeResult combinedFeeAboveTotal = ExchangeRules.calculateBuyFee(
                new BigDecimal("100.00"), new BigDecimal("0.50"), new BigDecimal("50.01"));

        assertFeeInvalid(negativeRate, FEE_RATE_OUT_OF_RANGE);
        assertFeeInvalid(rateAboveOne, FEE_RATE_OUT_OF_RANGE);
        assertFeeInvalid(negativeFixedFee, FIXED_FEE_NEGATIVE);
        assertFeeInvalid(fixedFeeAboveTotal, FEE_EXCEEDS_TOTAL_AMOUNT);
        assertFeeInvalid(combinedFeeAboveTotal, FEE_EXCEEDS_TOTAL_AMOUNT);
    }

    @Test
    void rejectsNullAndNonPositiveFeeInputs() {
        assertFeeInvalid(ExchangeRules.calculateFee(null, BigDecimal.ZERO, BigDecimal.ZERO),
                TOTAL_AMOUNT_NULL);
        assertFeeInvalid(ExchangeRules.calculateFee(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO),
                TOTAL_AMOUNT_NOT_POSITIVE);
        assertFeeInvalid(ExchangeRules.calculateFee(
                new BigDecimal("100.00"), null, BigDecimal.ZERO), FEE_RATE_NULL);
    }

    private static void assertValid(ExchangeRules.ValidationResult result) {
        assertTrue(result.isValid(), result.getMessage());
        assertEquals(ExchangeRules.ValidationError.NONE, result.getError());
    }

    private static void assertInvalid(ExchangeRules.ValidationResult result,
                                      ExchangeRules.ValidationError expectedError) {
        assertFalse(result.isValid(), result.getMessage());
        assertEquals(expectedError, result.getError());
    }

    private static void assertFeeInvalid(ExchangeRules.FeeResult result,
                                         ExchangeRules.ValidationError expectedError) {
        assertFalse(result.isValid(), result.getMessage());
        assertEquals(expectedError, result.getError());
        assertNull(result.getFee());
    }
}
