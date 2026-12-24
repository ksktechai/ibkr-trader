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
        var r = Scorecard.compute(Scorecard.Gates.monthly(), List.of(StateStore.TRADES_HEADER), START, 10_000, 0.03, null);
        assertThat(r.verdict()).isEqualTo(Scorecard.Verdict.NOT_ENOUGH_DATA);
        assertThat(r.text()).contains("0/30 spreads", "0/12 weeks");
    }

    @Test
    void stressIsTakenFromEverySpread() {
        // 4 orders x 0.03 x 100 = USD 12 per spread
        var r = Scorecard.compute(Scorecard.Gates.monthly(), List.of(row(START, 50), row(START, -100)), START, 10_000, 0.03, null);
        assertThat(r.netPnl()).isEqualTo(-50);
        assertThat(r.stressedPnl()).isEqualTo(-74);
        assertThat(r.expectancy()).isEqualTo(-37);
        assertThat(r.profitFactor()).isEqualTo(38.0 / 112.0);
        assertThat(r.text()).contains("failing so far: expectancy not above 0");
    }

    @Test
    void passesOnlyWithEnoughTradesWeeksAndResults() {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 30; i++) rows.add(row(START.plusDays(i * 3), i % 10 == 9 ? -100 : 50));   // 27 x 38, 3 x -112: a clear edge
        var r = Scorecard.compute(Scorecard.Gates.monthly(), rows, START.plusWeeks(13), 10_000, 0.03, null);
        assertThat(r.trades()).isEqualTo(30);
        assertThat(r.profitFactor()).isGreaterThan(1.35);
        assertThat(r.maxDrawdownPct()).isLessThan(8);
        assertThat(r.verdict()).isEqualTo(Scorecard.Verdict.ALL_GATES_PASSED);
        assertThat(r.text()).contains("live still needs your OK");

        var tooSoon = Scorecard.compute(Scorecard.Gates.monthly(), rows, START.plusWeeks(11), 10_000, 0.03, null);
        assertThat(tooSoon.verdict()).isEqualTo(Scorecard.Verdict.NOT_ENOUGH_DATA);
    }

    @Test
    void aDeepDropAgainstRealCapitalFails() {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 60; i++) rows.add(row(START.plusDays(i), i < 50 ? 30 : -100));   // a losing streak at the end
        var r = Scorecard.compute(Scorecard.Gates.sameDay(), rows, START.plusDays(60), 5_000, 0.03, null);
        assertThat(r.sessions()).isEqualTo(60);
        assertThat(r.maxDrawdownUsd()).isEqualTo(1120);   // 10 x 112
        assertThat(r.verdict()).isEqualTo(Scorecard.Verdict.HOLD_OR_RETIRE);
        assertThat(r.failed()).contains("drawdown above 6%");
    }

    @Test
    void sameDayNeedsDistinctDays() {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 60; i++) rows.add(row(START.plusDays(i / 3), 40));   // 3 a day: only 20 days
        var r = Scorecard.compute(Scorecard.Gates.sameDay(), rows, START.plusDays(30), 10_000, 0.03, null);
        assertThat(r.verdict()).isEqualTo(Scorecard.Verdict.NOT_ENOUGH_DATA);
        assertThat(r.text()).contains("20/60 days");
    }

    @Test
    void onlyTradesUnderTheCurrentRulesCount() {
        String v = RulesVersion.monthly(Rules.perSymbol(java.util.Map.of()));
        List<String> rows = List.of(row(START, -300),                       // before versions existed
                row(START.plusDays(1), 50) + ",vdeadbeef",                    // older rules
                row(START.plusDays(2), 50) + "," + v);
        var r = Scorecard.compute(Scorecard.Gates.monthly(), rows, START.plusDays(3), 10_000, 0.03, v);
        assertThat(r.trades()).isEqualTo(1);
        assertThat(r.olderRules()).isEqualTo(2);
        assertThat(r.text()).contains("(rules " + v + ")", "2 earlier trades under other rules not counted");
    }

    @Test
    void versionChangesWithSettingsButNotWithTheTravelPause() {
        Rules d = Rules.defaults();
        Rules paused = Rules.fromEnv(java.util.Map.of("TIGER_TRADER_PAUSE_ENTRIES", "2027-01-06..2027-01-08"));
        Rules wider = Rules.fromEnv(java.util.Map.of("TIGER_TRADER_MAX_LOSS_USD", "400"));
        assertThat(RulesVersion.monthly(List.of(paused))).isEqualTo(RulesVersion.monthly(List.of(d)));
        assertThat(RulesVersion.monthly(List.of(wider))).isNotEqualTo(RulesVersion.monthly(List.of(d)));
        assertThat(RulesVersion.monthly(List.of(d))).matches("v[0-9a-f]{8}");
        SameDayRules sd = SameDayRules.fromEnv(java.util.Map.of(), d);
        SameDayRules sdLoss = SameDayRules.fromEnv(java.util.Map.of("TIGER_SAMEDAY_DAILY_LOSS_USD", "100"), d);
        assertThat(RulesVersion.sameDay(sdLoss)).isNotEqualTo(RulesVersion.sameDay(sd));
    }

    @Test
    void storeWritesTheVersionOnEveryTrade(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        StateStore s = new StateStore(dir, "SPY").rulesVersion("vabc12345");
        s.save(new Position("SPY", START.plusDays(40), new java.math.BigDecimal("690"), new java.math.BigDecimal("685"), 1,
                Position.Status.SHORT_CLOSED, 2.95, 4.05, 0.5, 5.2, START));
        s.close(s.position().orElseThrow(), START.plusDays(5), 0.1, 1.3, "take profit, early");
        String last = s.trades().getLast();
        assertThat(last).endsWith(",take profit; early,vabc12345");
        assertThat(s.trades().getFirst()).endsWith(",reason,rules");
    }

    @Test
    void monteCarloMustAgreeOnceTheSampleIsComplete() {
        List<String> rows = new ArrayList<>();
        // 30 spreads over 13 weeks: 29 small wins and one big loss in week one
        rows.add(row(START, -900));
        for (int i = 1; i < 30; i++) rows.add(row(START.plusDays(i * 3), 60));
        var r = Scorecard.compute(Scorecard.Gates.monthly(), rows, START.plusWeeks(13), 100_000, 0.03, null);
        assertThat(r.mc().runs()).isEqualTo(2000);
        assertThat(r.text()).contains("Monte Carlo");
        if (!r.mc().cautiousEdgePositive()) {
            assertThat(r.failed()).contains("cautious (Monte Carlo 5%) average not above 0");
            assertThat(r.verdict()).isEqualTo(Scorecard.Verdict.HOLD_OR_RETIRE);
        }
    }

    @Test
    void holdSpyLineComparesTheSameDays() {
        List<String> rows = List.of(row(START, 100), row(START.plusDays(7), 100));
        var r = Scorecard.compute(Scorecard.Gates.monthly(), rows, START.plusDays(10), 10_000, 0.03, null);
        assertThat(r.firstClose()).isEqualTo(START);
        String line = Scorecard.holdSpyLine(r, 10_000, List.of(500.0, 510.0, 520.0));
        assertThat(line).contains("about +4.0%", "+1.8%", "did NOT beat holding");   // 176 stressed on 10,000
        assertThat(Scorecard.holdSpyLine(r, 10_000, List.of(500.0))).isEmpty();
    }

    // ---- the review's arithmetic for a USD 64 credit, 3-wide spread on the planned live amount (S1-S3) ---------------------

    private static Scorecard.Result live(double... pnls) {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < pnls.length; i++) rows.add(row(START.plusDays(i * 3L), pnls[i]));
        return Scorecard.compute(Scorecard.Gates.monthly(), rows, START.plusWeeks(13), 2_000, 0.03, null);
    }

    private static double[] wins(int wins, int losses) {
        double[] p = new double[wins + losses];
        java.util.Arrays.fill(p, 20);
        for (int i = 0; i < losses; i++) p[5 + i * 10] = -140;
        return p;
    }

    @Test
    void theGatesAreTheRegisteredOnes() {
        assertThat(Scorecard.Gates.monthly()).isEqualTo(
                new Scorecard.Gates("Monthly spreads (30-45 days)", 30, 12, 0, 1.35, 8.0));
    }

    @Test
    void targetAndStopOfA64DollarCredit() {
        Position p = new Position("SPY", START.plusDays(38), new java.math.BigDecimal("712"), new java.math.BigDecimal("709"), 1,
                Position.Status.SHORT_CLOSED, 1.00, 1.64, 1.32, 9, START);
        assertThat(p.pnl(1.00, 3)).isEqualTo(20);                                            // bought back at 0.32
        Rules r = Rules.perSymbol(java.util.Map.of("TIGER_TRADER_WIDTHS", "SPY:3")).getFirst();
        ExitRule exit = new ExitRule(r);
        assertThat(exit.decide(0.64, 0.32, START.plusDays(38), START)).isEqualTo(ExitRule.Exit.TAKE_PROFIT);
        assertThat(exit.decide(0.64, 1.91, START.plusDays(38), START)).isEqualTo(ExitRule.Exit.HOLD);
        assertThat(exit.decide(0.64, 1.92, START.plusDays(38), START)).isEqualTo(ExitRule.Exit.STOP_LOSS);
        assertThat(live(20).stressedPnl()).isEqualTo(8);
        assertThat(live(-140).stressedPnl()).isEqualTo(-152);
        assertThat(live(-248).stressedPnl()).isEqualTo(-260);
    }

    @Test
    void oneStopNearlyUsesTheWholeDrawdownBudget() {
        assertThat(live(-140).maxDrawdownPct()).isEqualTo(7.6);
        assertThat(live(-148).failed()).doesNotContain("drawdown above 8%");   // USD 68 credit: exactly 8.0%
        assertThat(live(-152).failed()).contains("drawdown above 8%");         // USD 70 credit: 8.2%
        assertThat(live(20, -140, -140).maxDrawdownUsd()).isEqualTo(304);      // from the peak, in the order they closed
        assertThat(live(20, -140, -140).failed()).contains("drawdown above 8%");
    }

    @Test
    void profitFactorNeedsAbout96PercentWins() {
        var one = live(wins(29, 1));
        assertThat(one.stressedPnl()).isEqualTo(80);
        assertThat(one.profitFactor()).isBetween(1.52, 1.53);
        assertThat(one.failed()).doesNotContain("profit factor below 1.35");
        var two = live(wins(28, 2));
        assertThat(two.stressedPnl()).isEqualTo(-80);
        assertThat(two.profitFactor()).isBetween(0.73, 0.74);
        assertThat(two.failed()).contains("profit factor below 1.35", "expectancy not above 0");
    }

    @Test
    void exitsAreListedSeparately() {
        String abandoned = row(START, -9).replace("take profit", "entry abandoned");
        String time = row(START, 3).replace("take profit", "time");
        assertThat(Scorecard.compute(Scorecard.Gates.monthly(), List.of(row(START, 20), row(START, 22), abandoned, time), START,
                2_000, 0.03, null).text())
                .contains("by exit (net): entry abandoned 1 (-USD 9.00), take profit 2 (+USD 42.00), time 1 (+USD 3.00)");
    }
}
