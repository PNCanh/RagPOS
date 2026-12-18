package com.ragpos.common.money;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MoneyMathTest {

    @Test
    void prorateKeepsTotalAndPushesRemainderToLastLine() {
        List<BigDecimal> shares = MoneyMath.prorate(new BigDecimal("10000"),
                List.of(new BigDecimal("30000"), new BigDecimal("30000"), new BigDecimal("30000")));

        assertThat(shares).containsExactly(new BigDecimal("3333.33"), new BigDecimal("3333.33"), new BigDecimal("3333.34"));
        assertThat(shares.stream().reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("10000");
    }

    @Test
    void prorateSkipsZeroWeightLinesForRemainder() {
        List<BigDecimal> shares = MoneyMath.prorate(new BigDecimal("100"),
                List.of(new BigDecimal("1"), new BigDecimal("2"), BigDecimal.ZERO));

        assertThat(shares.get(2)).isEqualByComparingTo("0");
        assertThat(shares.get(0).add(shares.get(1))).isEqualByComparingTo("100");
    }

    @Test
    void lineAmountRoundsHalfUpToTwoDecimals() {
        assertThat(MoneyMath.lineAmount(new BigDecimal("1.235"), new BigDecimal("1000")))
                .isEqualByComparingTo("1235.00");
    }
}
