package nz.co.ksktech.trader.core;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LiquidHoursTest {

    private static final String HOURS =
            "20261223:0930-20261223:1600;20261224:0930-20261224:1300;20261225:CLOSED;20261228:0930-20261228:1600";

    @Test
    void normalHalfAndHolidayDays() {
        assertThat(LiquidHours.close(HOURS, LocalDate.of(2026, 12, 23))).contains(LocalTime.of(16, 0));
        assertThat(LiquidHours.close(HOURS, LocalDate.of(2026, 12, 24))).contains(LocalTime.of(13, 0));
        assertThat(LiquidHours.close(HOURS, LocalDate.of(2026, 12, 25))).isEmpty();
    }

    @Test
    void olderFormatAndMissingDay() {
        assertThat(LiquidHours.close("20261224:0930-1300;20261225:CLOSED", LocalDate.of(2026, 12, 24)))
                .contains(LocalTime.of(13, 0));
        assertThatThrownBy(() -> LiquidHours.close(HOURS, LocalDate.of(2027, 1, 4)))
                .hasMessageContaining("no trading hours");
    }
}
