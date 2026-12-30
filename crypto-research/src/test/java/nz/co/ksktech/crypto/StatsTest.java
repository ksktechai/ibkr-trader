package nz.co.ksktech.crypto;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class StatsTest {
    static final LocalDate D = LocalDate.of(2020, 1, 1);

    @Test void worstFallCountsTheFirstDayAndFindsTheWayBack() {
        double[] c = Stats.changes(new double[]{900, 1100, 550, 825, 1100, 1200});
        var f = Stats.worstFall(c, D, 0, c.length);
        assertThat(f.depth()).isEqualTo(0.5, within(1e-12));
        assertThat(f.top()).isEqualTo(D.plusDays(1));
        assertThat(f.bottom()).isEqualTo(D.plusDays(2));
        assertThat(f.back()).isBetween(D.plusDays(4), D.plusDays(5));
        double[] first = Stats.changes(new double[]{800, 850});
        assertThat(Stats.worstFall(first, D, 0, 2).depth()).isEqualTo(0.2, within(1e-12));
        assertThat(Stats.worstFall(first, D, 0, 2).back()).isNull();
    }

    @Test void aYearHas365Days() {
        assertThat(Stats.yearly(0.21, 730)).isEqualTo(0.10, within(0.0002));
        double[] r = new double[1000];
        for (int i = 0; i < r.length; i++) r[i] = i % 2 == 0 ? 0.01 : -0.01;
        assertThat(Stats.swing(r, 0, r.length)).isEqualTo(0.191, within(0.001));
    }

    @Test void resamplingAConstantGivesTheConstantAndIsRepeatable() {
        double[] d = new double[500];
        Arrays.fill(d, 0.001);
        assertThat(Arrays.stream(Stats.resample(d, 60, 100, 1)).allMatch(v -> Math.abs(v - 0.36525) < 1e-9)).isTrue();
        for (int i = 0; i < d.length; i++) d[i] = Math.sin(i);
        assertThat(Stats.resample(d, 60, 100, 1)).isEqualTo(Stats.resample(d, 60, 100, 1)).isNotEqualTo(Stats.resample(d, 60, 100, 2)).isSorted();
    }

    @Test void theLowestShareIsTheRightPlace() {
        double[] s = new double[10_000];
        for (int i = 0; i < s.length; i++) s[i] = i;
        assertThat(Stats.at(s, Registered.LEVEL)).isEqualTo(83);
        assertThat(Stats.at(s, 0.025)).isEqualTo(250);
    }

    /** The registered level must say "shown" by luck in about 0.83% of cases, not far more. */
    @Test void luckIsRarelyShown() {
        var r = new java.util.Random(5);
        int shown = 0, runs = 600;
        for (int k = 0; k < runs; k++) {
            double[] d = new double[3195];
            for (int i = 0; i < d.length; i++) d[i] = 0.01 * r.nextGaussian();
            if (Stats.at(Stats.resample(d, 60, 1000, k), Registered.LEVEL) > 0) shown++;
        }
        assertThat(shown / (double) runs).isLessThan(0.025);
    }
}
