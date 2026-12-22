package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ScorecardTest {

    private static final LocalDate START = LocalDate.of(2027, 1, 4);

    private static String row(LocalDate d, double pnl) {
        return d + ",SPY,2027-02-19,690,685,1,2.95,4.05,0.5,1.1,1.1,5.2," + pnl + ",take profit";
    }

    @Test
    void emptyIsNotEnoughData() {
        var r = Scorecard.compute(Scorecard.Gates.monthly(), List.of(StateStore.TRADES_HEADER), START, 10_000, 0.03);
        assertThat(r.verdict()).isEqualTo(Scorecard.Verdict.NOT_ENOUGH_DATA);
        assertThat(r.text()).contains("0/30 spreads", "0/12 weeks");
    }

    @Test
    void stressIsTakenFromEverySpread() {
        // 4 orders x 0.03 x 100 = USD 12 per spread
        var r = Scorecard.compute(Scorecard.Gates.monthly(), List.of(row(START, 50), row(START, -100)), START, 10_000, 0.03);
        assertThat(r.netPnl()).isEqualTo(-50);
        assertThat(r.stressedPnl()).isEqualTo(-74);
        assertThat(r.expectancy()).isEqualTo(-37);
        assertThat(r.profitFactor()).isEqualTo(38.0 / 112.0);
        assertThat(r.text()).contains("failing so far: expectancy not above 0");
    }

    @Test
    void passesOnlyWithEnoughTradesWeeksAndResults() {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 30; i++) rows.add(row(START.plusDays(i * 3), i % 5 == 4 ? -100 : 50));   // 24 x 38, 6 x -112
        var r = Scorecard.compute(Scorecard.Gates.monthly(), rows, START.plusWeeks(13), 10_000, 0.03);
        assertThat(r.trades()).isEqualTo(30);
        assertThat(r.profitFactor()).isGreaterThan(1.35);
        assertThat(r.maxDrawdownPct()).isLessThan(8);
        assertThat(r.verdict()).isEqualTo(Scorecard.Verdict.ALL_GATES_PASSED);
        assertThat(r.text()).contains("live still needs your OK");

        var tooSoon = Scorecard.compute(Scorecard.Gates.monthly(), rows, START.plusWeeks(11), 10_000, 0.03);
        assertThat(tooSoon.verdict()).isEqualTo(Scorecard.Verdict.NOT_ENOUGH_DATA);
    }

    @Test
    void aDeepDropAgainstRealCapitalFails() {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 60; i++) rows.add(row(START.plusDays(i), i < 50 ? 30 : -100));   // a losing streak at the end
        var r = Scorecard.compute(Scorecard.Gates.sameDay(), rows, START.plusDays(60), 5_000, 0.03);
        assertThat(r.sessions()).isEqualTo(60);
        assertThat(r.maxDrawdownUsd()).isEqualTo(1120);   // 10 x 112
        assertThat(r.verdict()).isEqualTo(Scorecard.Verdict.HOLD_OR_RETIRE);
        assertThat(r.failed()).contains("drawdown above 6%");
    }

    @Test
    void sameDayNeedsDistinctDays() {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 60; i++) rows.add(row(START.plusDays(i / 3), 40));   // 3 a day: only 20 days
        var r = Scorecard.compute(Scorecard.Gates.sameDay(), rows, START.plusDays(30), 10_000, 0.03);
        assertThat(r.verdict()).isEqualTo(Scorecard.Verdict.NOT_ENOUGH_DATA);
        assertThat(r.text()).contains("20/60 days");
    }
}
