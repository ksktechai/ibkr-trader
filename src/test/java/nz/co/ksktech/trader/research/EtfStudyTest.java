package nz.co.ksktech.trader.research;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntToDoubleFunction;

import static nz.co.ksktech.trader.research.EtfStudy.Fees;
import static nz.co.ksktech.trader.research.EtfStudy.Variant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

class EtfStudyTest {

    static final Fees FREE = new Fees(0, 0, 0);
    static final LocalDate START = LocalDate.of(1999, 1, 4);

    /** Weekday bars from 1999-01-04; open = previous close. */
    static DailySeries series(String sym, int days, IntToDoubleFunction closeAt) {
        List<LocalDate> dates = new ArrayList<>();
        LocalDate d = START;
        while (dates.size() < days) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) dates.add(d);
            d = d.plusDays(1);
        }
        double[] c = new double[days], o = new double[days], h = new double[days], l = new double[days];
        for (int i = 0; i < days; i++) {
            c[i] = closeAt.applyAsDouble(i);
            o[i] = i == 0 ? c[i] : c[i - 1];
            h[i] = Math.max(o[i], c[i]);
            l[i] = Math.min(o[i], c[i]);
        }
        return new DailySeries(sym, dates, o, h, l, c);
    }

    /** Sector k grows at (k+1) basis points a day, so the ranking is XLY, XLV, XLU (the last three) for ever. */
    static Map<String, DailySeries> steady(int days, IntToDoubleFunction spy) {
        Map<String, DailySeries> m = new LinkedHashMap<>();
        for (int k = 0; k < EtfStudy.SECTORS.size(); k++) {
            double g = 1 + (k + 1) / 10_000.0;
            m.put(EtfStudy.SECTORS.get(k), series(EtfStudy.SECTORS.get(k), days, i -> 50 * Math.pow(g, i)));
        }
        m.put("SPY", series("SPY", days, spy));
        return m;
    }

    @Test
    void picksTheThreeStrongestAndTradesOnlyWhenTheRankingChanges() {
        var data = steady(900, i -> 100 + 0.01 * i);
        LocalDate from = LocalDate.of(2000, 3, 1), to = LocalDate.of(2002, 6, 28);
        var days = EtfStudy.commonDates(data, List.of("SPY", "XLB"));
        Map<String, Map<LocalDate, Integer>> idx = new HashMap<>();
        for (var e : data.entrySet()) {
            Map<LocalDate, Integer> m = new HashMap<>();
            for (int i = 0; i < e.getValue().size(); i++) m.put(e.getValue().dates().get(i), i);
            idx.put(e.getKey(), m);
        }
        assertThat(EtfStudy.target(data, idx, days, 400, Variant.A1)).containsExactly("XLY", "XLV", "XLU");
        var curve = EtfStudy.rotation(data, Variant.A1, from, to, Fees.REGISTERED);
        assertThat(curve.orders()).isEqualTo(3);                 // bought once, never changed
        assertThat(curve.fees()).isCloseTo(1.20, offset(1e-9));   // three minimum fees
        assertThat(curve.end()).isGreaterThan(EtfStudy.START_USD);
    }

    @Test
    void theSignalNeverUsesTheDayAfterTheMonthEnd() {
        // XLB is the weakest until the first trading day of a month, then jumps 100x: a look-ahead bug would pick it
        // at the month end before the jump.
        int days = 700;
        var data = steady(days, i -> 100 + 0.01 * i);
        var spyDates = data.get("SPY").dates();
        int jump = -1;
        for (int i = 400; i < days; i++) {
            if (spyDates.get(i).getMonthValue() != spyDates.get(i - 1).getMonthValue()) {
                jump = i;
                break;
            }
        }
        int j = jump;
        data.put("XLB", series("XLB", days, i -> i < j ? 50 : 5000));
        var days2 = EtfStudy.commonDates(data, List.of("SPY", "XLB"));
        Map<String, Map<LocalDate, Integer>> idx = new HashMap<>();
        for (var e : data.entrySet()) {
            Map<LocalDate, Integer> m = new HashMap<>();
            for (int i = 0; i < e.getValue().size(); i++) m.put(e.getValue().dates().get(i), i);
            idx.put(e.getKey(), m);
        }
        assertThat(EtfStudy.target(data, idx, days2, jump - 1, Variant.A1)).doesNotContain("XLB");
        assertThat(EtfStudy.target(data, idx, days2, jump, Variant.A1)).contains("XLB");
    }

    @Test
    void trendFilterHoldsCashWhileSpyIsBelowItsAverage() {
        var data = steady(800, i -> 300 - 0.2 * i);   // SPY falls the whole time
        var a2 = EtfStudy.rotation(data, Variant.A2, LocalDate.of(2000, 3, 1), LocalDate.of(2001, 12, 31), Fees.REGISTERED);
        assertThat(a2.orders()).isZero();
        assertThat(a2.end()).isEqualTo(EtfStudy.START_USD);
        var a1 = EtfStudy.rotation(data, Variant.A1, LocalDate.of(2000, 3, 1), LocalDate.of(2001, 12, 31), Fees.REGISTERED);
        assertThat(a1.orders()).isPositive();
    }

    @Test
    void benchmarksWithoutCostsTrackThePrices() {
        var data = steady(800, i -> 100 * Math.pow(1.0003, i));
        LocalDate from = LocalDate.of(2000, 1, 3), to = LocalDate.of(2001, 12, 31);
        var spy = EtfStudy.buyHold(data, "SPY", from, to, FREE);
        DailySeries s = data.get("SPY");
        int a = s.indexOnOrAfter(from), b = s.indexOnOrBefore(to);
        assertThat(spy.end()).isCloseTo(1000 * s.close()[b] / s.open()[a], offset(1e-6));
        var ew = EtfStudy.equalWeight(data, from, to, FREE);
        assertThat(ew.end()).isGreaterThan(1000);
        assertThat(ew.fees()).isZero();
        var ewCosts = EtfStudy.equalWeight(data, from, to, Fees.REGISTERED);
        assertThat(ewCosts.fees()).isGreaterThan(9 * 0.40);   // nine minimum fees on day one, then monthly resizes
        assertThat(ewCosts.end()).isLessThan(ew.end());
    }

    @Test
    void sevenBlocksCoverTheJudgedYears() {
        var blocks = EtfStudy.blocks();
        assertThat(blocks).hasSize(7);
        assertThat(blocks.get(0)[0]).isEqualTo(EtfStudy.JUDGE_FROM);
        assertThat(blocks.get(6)[1]).isEqualTo(EtfStudy.JUDGE_TO);
    }

    @Test
    void verdictNeedsAllFourTests() {
        List<LocalDate> d = new ArrayList<>();
        for (LocalDate x = LocalDate.of(2001, 1, 2); !x.isAfter(LocalDate.of(2021, 12, 31)); x = x.plusDays(1)) {
            if (x.getDayOfWeek().getValue() <= 5) d.add(x);
        }
        double[] spy = new double[d.size()], better = new double[d.size()], worse = new double[d.size()];
        for (int i = 0; i < d.size(); i++) {
            spy[i] = 1000 * Math.pow(1.0003, i) * (1 + 0.02 * Math.sin(i / 15.0));
            better[i] = spy[i] * Math.pow(1.0001, i);
            worse[i] = spy[i] * Math.pow(0.9999, i);
        }
        var spyC = new EtfStudy.Curve("SPY", d, spy, 0, 1);
        var good = EtfStudy.judgeRotation(new EtfStudy.Curve("A1", d, better, 0, 1), spyC, spyC);
        assertThat(good.pass()).isTrue();
        assertThat(good.blocksAhead()).isEqualTo(7);
        var bad = EtfStudy.judgeRotation(new EtfStudy.Curve("A1", d, worse, 0, 1), spyC, spyC);
        assertThat(bad.pass()).isFalse();
        assertThat(bad.cautiousExcess()).isNegative();
    }

    @Test
    void meanReversionReusesTheRegisteredDipRule() {
        assertThat(EtfStudy.dipRule("SPY")).isEqualTo(DailyStrategies.SleeveRule.dip("SPY", 10, 5));
        DailySeries dips = DailyResearchTest.dips(true);
        var r = EtfStudy.dip(dips, dips.dates().get(0), dips.dates().get(dips.size() - 1), Fees.REGISTERED, false);
        assertThat(r.tradeReturns()).isNotEmpty();
        assertThat(r.curve().usd()[0]).isCloseTo(1000, offset(1e-9));
        assertThat(r.pass()).isFalse();   // fewer than 100 trades can never pass
    }

    @Test
    void bNeedsSpyAndBreadth() {
        DailySeries dips = DailyResearchTest.dips(true);
        var one = EtfStudy.dip(dips, dips.dates().get(0), dips.dates().get(dips.size() - 1), Fees.REGISTERED, false);
        assertThat(EtfStudy.judgeMeanReversion(List.of(one))).isFalse();
    }

    @Test
    void reportSaysWhatWasNotRun() {
        var data = new LinkedHashMap<String, DailySeries>();
        data.put("SPY", series("SPY", 300, i -> 100 + i * 0.1));
        String r = EtfStudy.report(data, LocalDate.of(2000, 3, 1), List.of("XLB: no data"));
        assertThat(r).contains("A ").contains("NOT RUN (data missing)").contains("Problems:").contains("XLB: no data");
    }
}
