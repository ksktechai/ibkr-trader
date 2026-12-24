package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The NYSE's published half days for 2026 to 2028, and days next to them that are not. */
class EarlyCloseTest {

    @Test
    void publishedHalfDays() {
        for (String d : List.of("2026-11-27", "2026-12-24", "2027-11-26", "2028-07-03", "2028-11-24")) {
            assertThat(EarlyClose.on(LocalDate.parse(d))).as(d).isTrue();
        }
    }

    @Test
    void fullDaysAndHolidays() {
        // 2026-07-03 and 2027-12-24 are Fridays: holidays, not half days; 2026-12-31 is a full day
        for (String d : List.of("2026-11-25", "2026-11-26", "2026-12-25", "2027-07-02", "2027-07-05", "2026-07-03", "2027-12-24", "2026-12-23", "2026-12-28", "2026-12-31", "2026-11-20")) {
            assertThat(EarlyClose.on(LocalDate.parse(d))).as(d).isFalse();
        }
    }
}
