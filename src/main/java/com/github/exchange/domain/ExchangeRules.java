package com.github.exchange.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Pure price, quantity, and fee rules shared by exchange entry points.
 */
public final class ExchangeRules {

    public static final int FEE_SCALE = 2;

    private static final RoundingMode FEE_ROUNDING_MODE = RoundingMode.HALF_UP;

    private ExchangeRules() {
    }

    public enum ValidationError {
        NONE,
        INVALID_PRICE_RANGE_CONFIG,
        INVALID_TICK_SIZE,
        INVALID_MAX_QUANTITY,
        PRICE_NULL,
        PRICE_NOT_POSITIVE,
        PRICE_BELOW_MIN,
        PRICE_ABOVE_MAX,
        PRICE_TICK_MISMATCH,
        QUANTITY_BELOW_MIN,
        QUANTITY_ABOVE_MAX,
        TOTAL_AMOUNT_NULL,
        TOTAL_AMOUNT_NOT_POSITIVE,
        FEE_RATE_NULL,
        FEE_RATE_OUT_OF_RANGE,
        FIXED_FEE_NULL,
        FIXED_FEE_NEGATIVE,
        FEE_EXCEEDS_TOTAL_AMOUNT
    }

    public static final class ValidationResult {
        private static final ValidationResult VALID =
                new ValidationResult(ValidationError.NONE, "输入有效。");

        private final ValidationError error;
        private final String message;

        private ValidationResult(ValidationError error, String message) {
            this.error = error;
            this.message = message;
        }

        public boolean isValid() {
            return error == ValidationError.NONE;
        }

        public ValidationError getError() {
            return error;
        }

        public String getMessage() {
            return message;
        }
    }

    public static final class FeeResult {
        private final ValidationResult validation;
        private final BigDecimal fee;

        private FeeResult(ValidationResult validation, BigDecimal fee) {
            this.validation = validation;
            this.fee = fee;
        }

        public boolean isValid() {
            return validation.isValid();
        }

        public ValidationError getError() {
            return validation.getError();
        }

        public String getMessage() {
            return validation.getMessage();
        }

        public BigDecimal getFee() {
            return fee;
        }

        public ValidationResult getValidation() {
            return validation;
        }
    }

    public static ValidationResult validatePrice(BigDecimal price, BigDecimal minPrice,
                                                 BigDecimal maxPrice, BigDecimal tickSize) {
        if (price == null) {
            return invalid(ValidationError.PRICE_NULL, "价格不能为空。");
        }
        if (!isValidPriceRange(minPrice, maxPrice)) {
            return invalid(ValidationError.INVALID_PRICE_RANGE_CONFIG, "价格范围配置无效。");
        }
        if (tickSize == null || tickSize.compareTo(BigDecimal.ZERO) <= 0) {
            return invalid(ValidationError.INVALID_TICK_SIZE, "价格步长必须大于 0。");
        }
        if (price.compareTo(BigDecimal.ZERO) <= 0) {
            return invalid(ValidationError.PRICE_NOT_POSITIVE, "价格必须大于 0。");
        }
        if (price.compareTo(minPrice) < 0) {
            return invalid(ValidationError.PRICE_BELOW_MIN, "价格低于允许的最小值。");
        }
        if (price.compareTo(maxPrice) > 0) {
            return invalid(ValidationError.PRICE_ABOVE_MAX, "价格高于允许的最大值。");
        }
        if (price.remainder(tickSize).compareTo(BigDecimal.ZERO) != 0) {
            return invalid(ValidationError.PRICE_TICK_MISMATCH, "价格必须是价格步长的整数倍。");
        }
        return valid();
    }

    public static ValidationResult validateQuantity(int quantity, int maxQuantity) {
        if (maxQuantity < 1) {
            return invalid(ValidationError.INVALID_MAX_QUANTITY, "最大数量配置必须至少为 1。");
        }
        if (quantity < 1) {
            return invalid(ValidationError.QUANTITY_BELOW_MIN, "数量必须至少为 1。");
        }
        if (quantity > maxQuantity) {
            return invalid(ValidationError.QUANTITY_ABOVE_MAX, "数量超过允许的最大值。");
        }
        return valid();
    }

    /**
     * Calculates a fee as totalAmount * feeRate + fixedFee.
     * The feeRate is a decimal ratio: 0.001 means 0.1 percent.
     */
    public static FeeResult calculateBuyFee(BigDecimal totalAmount, BigDecimal feeRate,
                                            BigDecimal fixedFee) {
        return calculateFee(totalAmount, feeRate, fixedFee);
    }

    /**
     * Calculates a fee as totalAmount * feeRate + fixedFee.
     * The feeRate is a decimal ratio: 0.001 means 0.1 percent.
     */
    public static FeeResult calculateSellFee(BigDecimal totalAmount, BigDecimal feeRate,
                                             BigDecimal fixedFee) {
        return calculateFee(totalAmount, feeRate, fixedFee);
    }

    public static FeeResult calculateFee(BigDecimal totalAmount, BigDecimal feeRate,
                                         BigDecimal fixedFee) {
        if (totalAmount == null) {
            return feeInvalid(ValidationError.TOTAL_AMOUNT_NULL, "成交额不能为空。");
        }
        if (totalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            return feeInvalid(ValidationError.TOTAL_AMOUNT_NOT_POSITIVE, "成交额必须大于 0。");
        }
        if (feeRate == null) {
            return feeInvalid(ValidationError.FEE_RATE_NULL, "手续费率不能为空。");
        }
        if (feeRate.compareTo(BigDecimal.ZERO) < 0 || feeRate.compareTo(BigDecimal.ONE) > 0) {
            return feeInvalid(ValidationError.FEE_RATE_OUT_OF_RANGE,
                    "手续费率必须在 0 到 1 之间。");
        }
        if (fixedFee == null) {
            return feeInvalid(ValidationError.FIXED_FEE_NULL, "固定手续费不能为空。");
        }
        if (fixedFee.compareTo(BigDecimal.ZERO) < 0) {
            return feeInvalid(ValidationError.FIXED_FEE_NEGATIVE, "固定手续费不能为负数。");
        }
        if (fixedFee.compareTo(totalAmount) > 0) {
            return feeInvalid(ValidationError.FEE_EXCEEDS_TOTAL_AMOUNT,
                    "手续费不能超过成交额。");
        }

        BigDecimal fee = totalAmount.multiply(feeRate)
                .add(fixedFee)
                .setScale(FEE_SCALE, FEE_ROUNDING_MODE);
        if (fee.compareTo(totalAmount) > 0) {
            return feeInvalid(ValidationError.FEE_EXCEEDS_TOTAL_AMOUNT,
                    "手续费不能超过成交额。");
        }
        return new FeeResult(valid(), fee);
    }

    private static boolean isValidPriceRange(BigDecimal minPrice, BigDecimal maxPrice) {
        return minPrice != null
                && maxPrice != null
                && minPrice.compareTo(BigDecimal.ZERO) > 0
                && maxPrice.compareTo(BigDecimal.ZERO) > 0
                && minPrice.compareTo(maxPrice) <= 0;
    }

    private static ValidationResult valid() {
        return ValidationResult.VALID;
    }

    private static ValidationResult invalid(ValidationError error, String message) {
        return new ValidationResult(error, message);
    }

    private static FeeResult feeInvalid(ValidationError error, String message) {
        return new FeeResult(invalid(error, message), null);
    }
}
