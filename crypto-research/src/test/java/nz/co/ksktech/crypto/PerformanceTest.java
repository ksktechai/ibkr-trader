package nz.co.ksktech.crypto;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class PerformanceTest {
    static final LocalDate S = LocalDate.of(2020, 1, 1);

    static Simulator.Result made(int days, ToDoubleFunction<LocalDate> equity, double... profits) {
        List<Simulator.Day> d = new ArrayList<>();
        for (int i = 0; i < days; i++) d.add(new Simulator.Day(S.plusDays(i), equity.applyAsDouble(S.plusDays(i)), 0, new double[]{0}, new double[]{i == 5 ? 0.4 : 0.1}));
        List<Simulator.RoundTrip> t = new ArrayList<>();
        for (double p : profits) t.add(new Simulator.RoundTrip("A", Instant.EPOCH, 1, Instant.EPOCH, 1, 1, 0, p, "rule"));
        return new Simulator.Result("x", 0.15, Registered.MAIN, d, List.of(), t, 0, 0, 0);
    }

    @Test void monthsAndTwelveMonthStretches() {
        // 2020: 10 more each month; 2021: 20 less each month.
        var p = Performance.of(made(731, d -> d.getYear() == 2020 ? 1000 + 10 * d.getMonthValue() : 1120 - 20 * d.getMonthValue()));
        assertThat(p.months()).isEqualTo(24);
        assertThat(p.monthsUp()).isEqualTo(12);
        assertThat(p.medianMonth()).isEqualTo(-5);
        assertThat(p.rollings()).isEqualTo(13);
        assertThat(p.rollingHighest()).isEqualTo(0.12, within(1e-12));
        assertThat(p.rollingLowest()).isEqualTo(880 / 1120.0 - 1, within(1e-12));
        assertThat(p.stillUnder()).isTrue();
        assertThat(p.back()).isNull();
    }

    @Test void fallAndWayBack() {
        double[] e = {1000, 1100, 1050, 1099, 1100, 1200, 600, 700, 1200, 1150};
        var p = Performance.of(made(31, d -> d.getDayOfMonth() <= e.length ? e[d.getDayOfMonth() - 1] : 1300));
        assertThat(p.worstFall()).isEqualTo(0.5);
        assertThat(p.top()).isEqualTo(S.plusDays(5));
        assertThat(p.back()).isEqualTo(S.plusDays(8));
        assertThat(p.daysUnder()).isEqualTo(3);
        assertThat(p.stillUnder()).isFalse();
        assertThat(p.largestShare()).isEqualTo(0.4);
    }

    @Test void trades() {
        var p = Performance.of(made(31, d -> 1000, 10, -5, -5, 20, -1, -2, -3, 30, 40, 50, 60, 0));
        assertThat(p.profitFactor()).isEqualTo(210 / 16.0);
        assertThat(p.winRate()).isEqualTo(0.5);
        assertThat(p.bestFive()).isEqualTo(200);
        assertThat(p.losingStreak()).isEqualTo(3);
        assertThat(p.profit()).isEqualTo(194);
    }

    /** An outage on the day of a purchase must delay exactly that purchase. */
    @Test void outagesHitTheRealOrders() {
        Prices p = Made.prices("A", S.minusDays(120), S.plusDays(20), d -> d.isBefore(S.plusDays(3)) ? 100 : 200 + 10 * (d.toEpochDay() - S.toEpochDay()));
        var c = new Costs("free", 0, 0, 0);
        var normal = Simulator.run(List.of(p), Rule.C1, 1, c, S, S.plusDays(20), Simulator.Variant.NORMAL);
        double[] e = Performance.outages(List.of(p), Rule.C1, normal, "BUY");
        assertThat(e).hasSize(1);
        assertThat(normal.days().getLast().equity()).isEqualTo(1000 * 400 / 240.0, within(0.01));
        assertThat(e[0]).isEqualTo(1000 * 400 / 270.0, within(0.01));
        assertThat(Performance.outages(List.of(p), Rule.C1, normal, "SELL")).isEmpty();   // the forced sale at the end isn't a decision
    }
}
