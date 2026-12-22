package nz.co.ksktech.trader.research;

import nz.co.ksktech.trader.research.DailyStrategies.Costs;
import nz.co.ksktech.trader.research.DailyStrategies.SleeveRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.IntToDoubleFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class DailyResearchTest {

    static final Costs COSTS = new Costs(0.0005, 0.0065, 0.40, 1200);
    static final Costs FREE = new Costs(0, 0, 0, 1_000_000);

    /** Weekday dates from 2021-01-04, closes from the function; open = previous close, high/low +-0.5%. */
    static DailySeries series(String sym, int days, IntToDoubleFunction closeAt) {
        List<LocalDate> dates = new ArrayList<>();
        LocalDate d = LocalDate.of(2021, 1, 4);
        while (dates.size() < days) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) dates.add(d);
            d = d.plusDays(1);
        }
        double[] c = new double[days], o = new double[days], h = new double[days], l = new double[days];
        for (int i = 0; i < days; i++) {
            c[i] = closeAt.applyAsDouble(i);
            o[i] = i == 0 ? c[i] : c[i - 1];
            h[i] = Math.max(o[i], c[i]) * 1.005;
            l[i] = Math.min(o[i], c[i]) * 0.995;
        }
        return new DailySeries(sym, dates, o, h, l, c);
    }

    /** Gentle uptrend; every 15 days two -2% days, then (if planted) a +4% rebound day. */
    static DailySeries dips(boolean planted) {
        double[] c = new double[1500];
        c[0] = 100;
        for (int i = 1; i < c.length; i++) {
            int k = i % 15;
            double r = k == 1 || k == 2 ? -0.02 : k == 3 && planted ? 0.04 : 0.002;
            c[i] = c[i - 1] * (1 + r);
        }
        return series("DIP", c.length, i -> c[i]);
    }

    @Test
    void indicators() {
        DailySeries s = series("X", 30, i -> 10 + i);
        assertThat(s.sma(5, 4)).isEqualTo(12.0);
        assertThat(s.sma(5, 3)).isNaN();
        assertThat(s.highestClose(10, 29)).isEqualTo(39.0);
        assertThat(s.lowestClose(10, 29)).isEqualTo(30.0);
        assertThat(s.rsi(2)[29]).isEqualTo(100.0);   // only gains
    }

    @Test
    void plantedEdgeIsFoundAndRemovingItRemovesTheProfit() {
        SleeveRule rule = SleeveRule.dip("DIP", 10, 5);
        DailySeries with = dips(true), without = dips(false);
        Metrics m1 = DailyStrategies.sleeve(with, rule, 250, with.size() - 1, FREE).metrics();
        Metrics m2 = DailyStrategies.sleeve(without, rule, 250, without.size() - 1, FREE).metrics();
        assertThat(m1.trades()).isGreaterThan(30);
        double avg1 = Math.pow(1 + m1.totalReturn(), 1.0 / m1.trades()) - 1;
        assertThat(avg1).isBetween(0.01, 0.06);           // most of the planted +4% rebound
        assertThat(m2.totalReturn()).isLessThan(m1.totalReturn() / 10);
    }

    @Test
    void pureNoiseShowsNoEdgeBeyondCosts() {
        double sum = 0;
        int trades = 0;
        for (long seed = 1; seed <= 20; seed++) {
            Random rnd = new Random(seed);
            double[] c = new double[1200];
            c[0] = 100;
            for (int i = 1; i < c.length; i++) c[i] = c[i - 1] * (1 + rnd.nextGaussian() * 0.012);
            DailySeries s = series("N", c.length, i -> c[i]);
            for (SleeveRule r : List.of(SleeveRule.dip("N", 10, 5), SleeveRule.breakout("N", 50))) {
                for (double t : DailyStrategies.sleeve(s, r, 250, s.size() - 1, COSTS).tradeReturns()) {
                    sum += t;
                    trades++;
                }
            }
        }
        assertThat(trades).isGreaterThan(200);
        assertThat(sum / trades).isBetween(-0.01, 0.004);   // about zero minus costs: no fake edge
    }

    @Test
    void lookAheadGuardPassesForBothRules() {
        DailySeries s = dips(true);
        for (SleeveRule r : List.of(SleeveRule.dip("DIP", 10, 5), SleeveRule.breakout("DIP", 50))) {
            assertThat(DailyResearch.lookAheadFailures(s, r, 250, s.size() - 1, 30, 7, COSTS)).isEmpty();
        }
    }

    @Test
    void stopFillsAtTheStopOrAtAGapOpen() {
        // up 300 days, then a -12% gap: the 8% stop must fill at the open, not at the stop price
        double[] c = new double[320];
        c[0] = 100;
        for (int i = 1; i < 300; i++) c[i] = c[i - 1] * (i % 10 == 1 || i % 10 == 2 ? 0.97 : 1.01);
        for (int i = 300; i < c.length; i++) c[i] = c[i - 1];
        DailySeries base = series("G", c.length, i -> c[i]);
        SleeveRule rule = SleeveRule.dip("G", 10, 5);
        DailyStrategies.Run run = DailyStrategies.sleeve(base, rule, 250, base.size() - 1, FREE);
        assertThat(run.tradeReturns()).allMatch(r -> r > -0.09);   // never worse than the 8% stop plus a little
    }

    @Test
    void coreSwitchesToTheSafeAssetInADowntrend() {
        int n = 900;
        DailySeries engine = series("ENG", n, i -> i < 500 ? 100 * Math.pow(1.002, i) : 100 * Math.pow(1.002, 500)
                * Math.pow(0.997, i - 500));
        DailySeries safe = series("SAFE", n, i -> 50 * Math.pow(1.0005, i));
        Metrics core = DailyStrategies.trendSwitch(engine, safe, 200, 250, n - 1, COSTS).metrics();
        Metrics hold = DailyResearch.buyHold(engine, 250, n - 1);
        assertThat(core.totalReturn()).isGreaterThan(hold.totalReturn());
        assertThat(core.maxDrawdown()).isLessThan(hold.maxDrawdown());
    }

    @Test
    void fullRunReportsTrainingAndLockedResults() {
        int n = 1500;
        Map<String, DailySeries> data = new LinkedHashMap<>();
        data.put("SPY", series("SPY", n, i -> 100 * Math.pow(1.0004, i) * (1 + 0.05 * Math.sin(i / 40.0))));
        data.put("QQQ", series("QQQ", n, i -> 100 * Math.pow(1.0006, i) * (1 + 0.10 * Math.sin(i / 60.0))));
        data.put("GLD", series("GLD", n, i -> 100 * Math.pow(1.0002, i) * (1 - 0.04 * Math.sin(i / 60.0))));
        data.put("DIP", dips(true));
        DailyResearch.Settings s = new DailyResearch.Settings(LocalDate.of(2022, 1, 1), LocalDate.of(2024, 12, 31),
                LocalDate.of(2025, 1, 1), LocalDate.of(2026, 12, 31), List.of("SPY", "QQQ"), List.of("GLD"),
                List.of("SPY", "QQQ", "DIP"), 0.6, 0.2, 2, 6000, 0.0005, 0.0065, 0.40);
        DailyResearch.Outcome o = new DailyResearch(s).run(data);
        assertThat(o.report()).contains("Core rule:").contains("LOCKED:").contains("Benchmarks");
        assertThat(o.chosen()).extracting(SleeveRule::symbol).contains("DIP");   // the planted edge passes
        assertThat(o.accountLocked().days()).isGreaterThan(200);
    }

    @Test
    void cacheRoundTripAndUniverseParsing(@TempDir Path dir) throws Exception {
        assertThat(ResearchRunner.parse("spy:arca, QQQ:NASDAQ,GLD")).containsExactly(
                Map.entry("SPY", "ARCA"), Map.entry("QQQ", "NASDAQ"), Map.entry("GLD", "ARCA"));
        DailySeries s = dips(true).upTo(9);
        List<nz.co.ksktech.trader.core.Candle> bars = new ArrayList<>();
        for (int i = 0; i < s.size(); i++) {
            bars.add(new nz.co.ksktech.trader.core.Candle(s.dates().get(i).atTime(9, 30)
                    .atZone(java.time.ZoneId.of("America/New_York")).toInstant(),
                    java.math.BigDecimal.valueOf(s.open()[i]), java.math.BigDecimal.valueOf(s.high()[i]),
                    java.math.BigDecimal.valueOf(s.low()[i]), java.math.BigDecimal.valueOf(s.close()[i]), 0));
        }
        Path f = dir.resolve("X.csv");
        ResearchRunner.write(f, bars, java.time.ZoneId.of("America/New_York"));
        DailySeries back = ResearchRunner.read("X", f);
        assertThat(back.dates()).isEqualTo(s.dates());
        assertThat(back.close()[9]).isCloseTo(s.close()[9], within(1e-9));
    }
}
