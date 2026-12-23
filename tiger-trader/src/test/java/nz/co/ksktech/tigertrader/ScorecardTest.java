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
}
