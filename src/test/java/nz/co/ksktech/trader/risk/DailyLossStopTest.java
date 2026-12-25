package nz.co.ksktech.trader.risk;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** Small caps: USD 120 a day, USD 60 a trade. */
class DailyLossStopTest {

    private static boolean reached(String realised) {
        return DailyLossStop.reached(new BigDecimal(realised), new BigDecimal("120"), new BigDecimal("60"));
    }

    @Test
    void twoFullLossesStopTheDayEvenJustUnderTheLimit() {
        assertThat(reached("-119.88")).isTrue();     // 2 x 59.94, the size of the first real loss
        assertThat(reached("-120")).isTrue();
        assertThat(reached("-135.20")).isTrue();     // stops filled worse than planned
    }

    @Test
    void oneFullLossDoesNotEvenWithABadFill() {
        assertThat(reached("-59.94")).isFalse();
        assertThat(reached("-75")).isFalse();
    }

    @Test
    void stopsOnceLessThanHalfATradeIsLeft() {
        assertThat(reached("-90")).isFalse();
        assertThat(reached("-90.01")).isTrue();
    }

    @Test
    void neverBeforeALoss() {
        assertThat(DailyLossStop.reached(BigDecimal.ZERO, BigDecimal.ONE, new BigDecimal("60"))).isFalse();
        assertThat(reached("200")).isFalse();
    }
}
