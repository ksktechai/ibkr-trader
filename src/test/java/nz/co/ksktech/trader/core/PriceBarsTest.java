package nz.co.ksktech.trader.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PriceBarsTest {

    private static final Candle GOOD = bar(at(DAY, 9, 30), "3.00", "3.10", "2.90", "3.05", 100);
    private static final Candle ZERO_LOW = bar(at(DAY, 9, 31), "3.00", "3.10", "0", "3.05", 100);
    private static final Candle MINUS = bar(at(DAY, 9, 32), "-1", "-1", "-1", "-1", 0);

    @Test
    void barsWithoutARealPriceAreLeftOut() {
        assertThat(PriceBars.intraday(List.of(GOOD, ZERO_LOW, MINUS, GOOD))).containsExactly(GOOD, GOOD);
    }

    private static Candle day(int daysAgo, String low) {
        return bar(at(DAY.minusDays(daysAgo), 9, 30), "3.00", "3.10", low, "3.05", 100);
    }

    @Test
    void aBadDayIsLeftOutButABadYesterdayIsAnError() {
        assertThat(PriceBars.daily(List.of(day(2, "0"), day(1, "2.90")), DAY, ET)).containsExactly(day(1, "2.90"));
        // today's unfinished bar must not stop the morning
        assertThat(PriceBars.daily(List.of(day(1, "2.90"), day(0, "-1")), DAY, ET)).containsExactly(day(1, "2.90"));
        assertThatThrownBy(() -> PriceBars.daily(List.of(day(2, "2.90"), day(1, "0"), day(0, "2.90")), DAY, ET))
                .hasMessageContaining("without a price");
        assertThat(PriceBars.daily(List.of(), DAY, ET)).isEmpty();
    }

    @Test
    void aNumberThatIsNoneIsNoPrice() {
        assertThat(PriceBars.price(Double.NaN)).isZero();
        assertThat(PriceBars.price(3.05)).isEqualByComparingTo("3.05");
    }
}
