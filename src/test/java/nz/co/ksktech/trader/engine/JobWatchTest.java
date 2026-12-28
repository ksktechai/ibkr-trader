package nz.co.ksktech.trader.engine;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JobWatchTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate TUE = LocalDate.of(2026, 12, 22);

    private static Instant at(int h, int m) {
        return TUE.atTime(h, m).atZone(NY).toInstant();
    }

    @Test
    void smallCapScanThatStopsIsReported() {
        JobWatch w = new JobWatch(NY, at(7, 0), TradingScheduler.jobs("smallcap"));
        for (int m = 32; m <= 40; m++) w.ok("IBKR small-cap scan", at(9, m));
        w.ok("IBKR link check", at(9, 40));
        assertThat(w.check(at(9, 44))).isEmpty();
        assertThat(w.check(at(9, 46))).singleElement().asString()
                .startsWith("WARNING: IBKR small-cap scan has not finished since 09:40");
    }

    @Test
    void dailyJobOnlyNeedsOneCleanFinish() {
        JobWatch.Job history = new JobWatch.Job("IBKR history capture", LocalTime.of(16, 30), LocalTime.of(23, 59),
                Duration.ofMinutes(45), true);
        JobWatch w = new JobWatch(NY, at(7, 0), List.of(history));
        w.ok(history.name(), at(16, 32));
        assertThat(w.check(at(18, 0))).isEmpty();            // finished once today: fine all evening

        JobWatch missed = new JobWatch(NY, at(7, 0), List.of(history));
        assertThat(missed.check(at(17, 10))).isEmpty();
        assertThat(missed.check(at(17, 16))).singleElement().asString().contains("IBKR history capture");
    }

    @Test
    void jobsFollowTheStrategyKind() {
        assertThat(TradingScheduler.jobs("orb")).extracting(JobWatch.Job::name)
                .containsExactly("IBKR opening-range check", "IBKR link check", "IBKR history capture",
                        "IBKR SPY forward record");
        assertThat(TradingScheduler.jobs("smallcap")).extracting(JobWatch.Job::name).first()
                .isEqualTo("IBKR small-cap scan");
    }
}
