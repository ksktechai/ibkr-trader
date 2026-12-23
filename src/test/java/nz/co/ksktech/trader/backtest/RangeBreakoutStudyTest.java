package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.core.Candle;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RangeBreakoutStudyTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate DAY = LocalDate.of(2025, 3, 4);
    private static final RangeBreakoutStudy.Variant HIS = RangeBreakoutStudy.Variant.preRegistered().get(0);
    private static final RangeBreakoutStudy.Variant UP_ONLY = RangeBreakoutStudy.Variant.preRegistered().get(2);
    private static final RangeBreakoutStudy.Variant CHART = RangeBreakoutStudy.Variant.preRegistered().get(3);

    /** Bars from 9:30, 5 minutes apart: {open, high, low, close}. */
    private static Session day(double[]... ohlc) {
        List<Candle> bars = new ArrayList<>();
        LocalTime t = LocalTime.of(9, 30);
        for (double[] b : ohlc) {
            bars.add(new Candle(DAY.atTime(t).atZone(NY).toInstant(), BigDecimal.valueOf(b[0]), BigDecimal.valueOf(b[1]),
                    BigDecimal.valueOf(b[2]), BigDecimal.valueOf(b[3]), 1000));
            t = t.plusMinutes(5);
        }
        while (t.isBefore(LocalTime.of(16, 0))) {   // quiet rest of day at the last close
            double c = ohlc[ohlc.length - 1][3];
            bars.add(new Candle(DAY.atTime(t).atZone(NY).toInstant(), BigDecimal.valueOf(c), BigDecimal.valueOf(c),
                    BigDecimal.valueOf(c), BigDecimal.valueOf(c), 1000));
            t = t.plusMinutes(5);
        }
        return new Session(DAY, bars);
    }

    // range from the first three bars: high 101, low 99
    private static final double[] R1 = {100, 101, 99.5, 100.5}, R2 = {100.5, 100.8, 99, 99.5}, R3 = {99.5, 100.6, 99.2, 100};

    @Test
    void longBreakHitsTargetAtTwoThirdsR() {
        // 9:45 bar closes 101.2 above 101 -> enter 9:50 open 101.2, stop 99 (R 2.2), target 101.2 + 0.67*2.2 = 102.674
        Session s = day(R1, R2, R3, new double[]{100.9, 101.3, 100.9, 101.2}, new double[]{101.2, 102.8, 101.1, 102.7});
        var t = RangeBreakoutStudy.simulate(HIS, "IWM", s, NY, 0.01).orElseThrow();
        assertThat(t.direction()).isEqualTo(1);
        assertThat(t.entry()).isEqualTo(101.2);
        assertThat(t.stop()).isEqualTo(99.0);
        assertThat(t.reason()).isEqualTo("target");
        assertThat(t.r()).isCloseTo((0.67 * 2.2 - 0.02) / 2.2, org.assertj.core.data.Offset.offset(0.002));
    }

    @Test
    void entryIsTheNextBarsOpenNotTheSignalClose() {
        Session s = day(R1, R2, R3, new double[]{100.9, 101.5, 100.9, 101.4}, new double[]{101.6, 101.7, 101.5, 101.6});
        assertThat(RangeBreakoutStudy.simulate(HIS, "IWM", s, NY, 0).orElseThrow().entry()).isEqualTo(101.6);
    }

    @Test
    void shortBreakAndUpOnlyVariant() {
        Session s = day(R1, R2, R3, new double[]{99.2, 99.3, 98.6, 98.8}, new double[]{98.8, 98.9, 97.0, 97.2});
        var t = RangeBreakoutStudy.simulate(HIS, "IWM", s, NY, 0).orElseThrow();
        assertThat(t.direction()).isEqualTo(-1);
        assertThat(t.stop()).isEqualTo(101.0);
        assertThat(t.reason()).isEqualTo("target");
        assertThat(RangeBreakoutStudy.simulate(UP_ONLY, "IWM", s, NY, 0)).isEmpty();
    }

    @Test
    void stopAndTargetInOneBarCountsAsStop() {
        Session s = day(R1, R2, R3, new double[]{100.9, 101.3, 100.9, 101.2}, new double[]{101.2, 103.5, 98.5, 101});
        var t = RangeBreakoutStudy.simulate(HIS, "IWM", s, NY, 0).orElseThrow();
        assertThat(t.reason()).isEqualTo("stop");
        assertThat(t.r()).isEqualTo(-1.0);
    }

    @Test
    void chartExitWhenABarClosesBackInsideTheRange() {
        Session s = day(R1, R2, R3, new double[]{100.9, 101.3, 100.9, 101.2}, new double[]{101.2, 101.4, 100.4, 100.6});
        var t = RangeBreakoutStudy.simulate(CHART, "IWM", s, NY, 0).orElseThrow();
        assertThat(t.reason()).isEqualTo("back in range");
        assertThat(t.exit()).isEqualTo(100.6);
        assertThat(t.target()).isZero();
    }

    @Test
    void noEntryAfterNoonAndCloseOutAt1550() {
        List<double[]> bars = new ArrayList<>(List.of(R1, R2, R3));
        for (int i = 0; i < 30; i++) bars.add(new double[]{100, 100.5, 99.5, 100});   // inside the range until noon
        bars.add(new double[]{100, 102, 100, 101.5});                                 // 12:15 break: too late
        assertThat(RangeBreakoutStudy.simulate(HIS, "IWM", day(bars.toArray(double[][]::new)), NY, 0)).isEmpty();

        Session drift = day(R1, R2, R3, new double[]{100.9, 101.3, 100.9, 101.2}, new double[]{101.2, 101.5, 101.1, 101.4});
        var t = RangeBreakoutStudy.simulate(HIS, "IWM", drift, NY, 0).orElseThrow();
        assertThat(t.reason()).isEqualTo("close-out");
        assertThat(t.exitAt().atZone(NY).toLocalTime()).isEqualTo(LocalTime.of(15, 45));
    }

    @Test
    void reportJudgesTrainAndTestSeparately() {
        List<RangeBreakoutStudy.Trade> trades = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            LocalDate d = (i < 60 ? LocalDate.of(2024, 1, 2) : LocalDate.of(2025, 1, 2)).plusDays(i % 60 * 2);
            trades.add(new RangeBreakoutStudy.Trade("IWM", d, HIS.name(), 1, d.atStartOfDay(NY).toInstant(), 100, 99,
                    0, d.atStartOfDay(NY).toInstant(), 101, "target", i % 4 == 0 ? -1 : 0.67));
        }
        RangeStudyReport.Row row = RangeStudyReport.row("IWM", HIS, trades);
        assertThat(row.train().trades()).isEqualTo(60);
        assertThat(row.test().trades()).isEqualTo(60);
        assertThat(row.verdict()).isEqualTo("PASS");
        String text = RangeStudyReport.report(List.of(row), List.of(), NY, LocalDate.of(2024, 1, 2),
                LocalDate.of(2025, 4, 30), 0.01, List.of());
        assertThat(text).contains("=== IWM ===", "PASS", "train", "test", "cautious avg");

        RangeStudyReport.Row few = RangeStudyReport.row("IWM", HIS, trades.subList(0, 70));
        assertThat(few.verdict()).startsWith("NOT ENOUGH TEST TRADES");
    }
}
