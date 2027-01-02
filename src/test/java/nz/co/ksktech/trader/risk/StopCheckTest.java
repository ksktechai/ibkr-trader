package nz.co.ksktech.trader.risk;

import nz.co.ksktech.trader.core.Candle;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class StopCheckTest {

    private static final Instant BOUGHT = at(DAY, 9, 31).plusSeconds(29);

    private static Candle minute(int h, int m, String close, long volume) {
        return bar(at(DAY, h, m), close, close, close, close, volume);
    }

    private static boolean missed(Candle... bars) {
        return StopCheck.missed(List.of(bars), new BigDecimal("5.21"), BOUGHT, ET).isPresent();
    }

    @Test
    void exactlyAtTheStopCountsAndOneCentAboveDoesNot() {
        assertThat(missed(minute(9, 32, "5.21", 100), minute(9, 33, "5.30", 100))).isTrue();
        assertThat(missed(minute(9, 32, "5.22", 100), minute(9, 33, "5.22", 100))).isFalse();
    }

    @Test
    void theNewestMinuteAloneIsNeverEnough() {
        assertThat(missed(minute(9, 32, "5.30", 100), minute(9, 33, "5.00", 100))).isFalse();
    }

    @Test
    void minutesWithoutATradeProveNothing() {
        assertThat(missed(minute(9, 32, "5.00", 100), minute(9, 33, "5.00", 0), minute(9, 34, "5.00", 0))).isFalse();
        assertThat(missed(minute(9, 32, "5.00", 0), minute(9, 33, "5.30", 100))).isFalse();
    }

    // ---- review of b5782b6, finding 4

    @Test
    void theSameMinuteTwiceIsNotALaterTrade() {
        assertThat(missed(minute(9, 33, "5.12", 100), minute(9, 33, "5.12", 100))).isFalse();
    }

    @Test
    void theOrderOfTheListDoesNotMatter() {
        assertThat(missed(minute(9, 33, "5.12", 100), minute(9, 32, "5.40", 100))).isFalse();
        assertThat(missed(minute(9, 34, "5.30", 100), minute(9, 33, "5.12", 100))).isTrue();
    }

    /** Two versions of one minute: neither is evidence, and neither is a later trade. */
    @Test
    void aMinuteThatContradictsItselfIsNotUsed() {
        assertThat(missed(minute(9, 33, "5.12", 100), minute(9, 33, "5.40", 100), minute(9, 34, "5.40", 100))).isFalse();
        assertThat(missed(minute(9, 33, "5.12", 100), minute(9, 34, "5.10", 100), minute(9, 34, "5.40", 100))).isFalse();
        assertThat(missed(minute(9, 33, "5.12", 100), minute(9, 33, "5.12", 100), minute(9, 34, "5.10", 100))).isTrue();
    }

    /** Shares carried overnight: IBKR's stop sleeps before 09:30 and after 16:00. */
    @Test
    void onlyTheRegularSessionCounts() {
        Instant yesterday = BOUGHT.minusSeconds(86_400);
        assertThat(StopCheck.missed(List.of(minute(8, 0, "5.00", 100), minute(9, 29, "5.00", 100), minute(9, 30, "5.30", 100),
                minute(9, 31, "5.30", 100), minute(16, 0, "5.00", 100), minute(16, 1, "5.00", 100)),
                new BigDecimal("5.21"), yesterday, ET)).isEmpty();
        assertThat(StopCheck.missed(List.of(minute(9, 30, "5.00", 100), minute(9, 31, "5.30", 100)),
                new BigDecimal("5.21"), yesterday, ET)).isPresent();
    }
}
