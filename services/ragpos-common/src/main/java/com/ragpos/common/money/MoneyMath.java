package com.ragpos.common.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/** Rounding and proration rules shared by Sales, Payment and Report so totals agree across services. */
public final class MoneyMath {

    public static final int MONEY_SCALE = 2;
    public static final int QUANTITY_MAX_SCALE = 3;

    private MoneyMath() {
    }

    public static BigDecimal money(BigDecimal value) {
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal quantity(BigDecimal value, int scale) {
        if (scale < 0 || scale > QUANTITY_MAX_SCALE) {
            throw new IllegalArgumentException("quantity scale must be between 0 and 3");
        }
        return value.setScale(scale, RoundingMode.HALF_UP);
    }

    public static BigDecimal lineAmount(BigDecimal quantity, BigDecimal unitPrice) {
        return money(quantity.multiply(unitPrice));
    }

    /**
     * Splits {@code total} across {@code weights} proportionally. Each share is rounded to 2 decimals and
     * the remainder is assigned to the last non-zero weight so the shares always sum to {@code total}.
     */
    public static List<BigDecimal> prorate(BigDecimal total, List<BigDecimal> weights) {
        BigDecimal sum = weights.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        List<BigDecimal> shares = new ArrayList<>(weights.size());
        if (sum.signum() == 0) {
            for (int i = 0; i < weights.size(); i++) {
                shares.add(BigDecimal.ZERO.setScale(MONEY_SCALE));
            }
            return shares;
        }
        BigDecimal allocated = BigDecimal.ZERO;
        int lastNonZero = -1;
        for (int i = 0; i < weights.size(); i++) {
            BigDecimal share = money(total.multiply(weights.get(i)).divide(sum, 10, RoundingMode.HALF_UP));
            shares.add(share);
            allocated = allocated.add(share);
            if (weights.get(i).signum() != 0) {
                lastNonZero = i;
            }
        }
        BigDecimal remainder = money(total).subtract(allocated);
        if (remainder.signum() != 0 && lastNonZero >= 0) {
            shares.set(lastNonZero, shares.get(lastNonZero).add(remainder));
        }
        return shares;
    }
}
