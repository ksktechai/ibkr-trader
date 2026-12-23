package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WatchdogTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate TUE = LocalDate.of(2026, 12, 22);
    private static final Watchdog.Job JOB = new Watchdog.Job("Tiger monthly-spread check", LocalTime.of(9, 46),
            LocalTime.of(15, 50), Duration.ofMinutes(15));

    private static Instant at(LocalDate d, int h, int m) {
        return d.atTime(h, m).atZone(NY).toInstant();
    }

    @Test
    void warnsOnceWhenWorkStopsAndOnceWhenItRecovers() {
        Watchdog w = new Watchdog(NY, at(TUE, 7, 0), List.of(JOB));
        assertThat(w.check(at(TUE, 9, 55))).isEmpty();        // window opened 9:46: not late yet
        w.ok(JOB.name(), at(TUE, 10, 0));
        assertThat(w.check(at(TUE, 10, 14))).isEmpty();
        List<String> late = w.check(at(TUE, 10, 16));
        assertThat(late).singleElement().asString().startsWith("WARNING: Tiger monthly-spread check has not finished since 10:00");
        assertThat(w.check(at(TUE, 10, 30))).isEmpty();       // no repeat
        w.ok(JOB.name(), at(TUE, 10, 31));
        assertThat(w.check(at(TUE, 10, 32))).singleElement().asString().startsWith("OK again");
    }

    @Test
    void quietOutsideItsWindowAndAtWeekends() {
        Watchdog w = new Watchdog(NY, at(TUE, 7, 0), List.of(JOB));
        assertThat(w.check(at(TUE, 9, 0))).isEmpty();
        assertThat(w.check(at(TUE, 17, 0))).isEmpty();
        assertThat(w.check(at(LocalDate.of(2026, 12, 26), 12, 0))).isEmpty();   // Saturday
        assertThat(w.check(at(TUE, 10, 5))).singleElement().asString().contains("since 09:46");
    }
}
