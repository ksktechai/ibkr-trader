package nz.co.ksktech.trader.core;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;

import static org.assertj.core.api.Assertions.assertThat;

class HalfDaysTest {

    @Test
    void theRegularHalfDays() {
        for (String d : new String[]{"2026-11-27", "2026-12-24", "2028-07-03"}) {
            assertThat(HalfDays.close(LocalDate.parse(d))).as(d).isEqualTo(LocalTime.of(13, 0));
        }
        for (String d : new String[]{"2026-11-20", "2026-12-23", "2026-12-28", "2027-12-24", "2026-07-03"}) {
            assertThat(HalfDays.close(LocalDate.parse(d))).as(d).isEqualTo(LocalTime.of(16, 0));
        }
    }
}
