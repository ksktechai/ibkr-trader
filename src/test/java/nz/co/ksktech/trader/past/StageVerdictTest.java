package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.backtest.SimTrade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.past.StageVerdict.Mark.*;
import static nz.co.ksktech.trader.past.StageVerdict.Verdict.*;
import static org.assertj.core.api.Assertions.assertThat;

/** The registered marks one by one, with made-up trades of 60 USD risk and 100 shares. */
class StageVerdictTest {
    static final BigDecimal RISK = new BigDecimal("60");
    static final List<LocalDate> DAYS = StageOne.months().stream().flatMap(m -> Tables.tradingDays(m).stream()).toList();

    /** After a Friday no day of the week is left that a missing result could change. */
    static final List<Integer> FRIDAYS = java.util.stream.IntStream.range(0, DAYS.size()).filter(k -> DAYS.get(k).getDayOfWeek() == java.time.DayOfWeek.FRIDAY).boxed().toList();

    static StageOne.Played trade(int day, double pnl, boolean unknown) {
        SimTrade t = new SimTrade(DAYS.get(day), "GAPR", 100, Instant.EPOCH, new BigDecimal("5"), Instant.EPOCH, new BigDecimal("5"), pnl < 0 ? "stop" : "target", new BigDecimal("2"), BigDecimal.valueOf(pnl));
        return new StageOne.Played(DAYS.get(day), "GAPR", Instant.EPOCH, RISK, t, null, false, unknown, false, false, false, 10_000);
    }
    static StageOne.Played unanswered(int day, boolean open) { return new StageOne.Played(DAYS.get(day), "HALT", Instant.EPOCH, RISK, null, "the prices end at 10:15", open, false, false, false, true, 0); }

    /** {@code n} trades, one a day; of every ten, the first {@code wins} win 118, the others lose 62. */
    static List<StageOne.Played> trades(int n, int wins) {
        List<StageOne.Played> out = new ArrayList<>();
        for (int k = 0; k < n; k++) out.add(trade(k, k % 10 < wins ? 118 : -62, false));
        return out;
    }
    static StageVerdict judge(List<StageOne.Played> o) { return new StageVerdict(o, CFG); }
    static final nz.co.ksktech.trader.config.TraderConfig CFG;
    static { try { CFG = RegisteredRules.load(); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); } }

    @Test void aClearAdvantagePasses() {
        var v = judge(trades(200, 5));
        assertThat(v.verdict).isEqualTo(PASS);
        assertThat(v.values.get(TOTAL)).isEqualTo(100 * 118 - 100 * 62);
        assertThat(v.values.get(TWO)).isEqualTo(5600 - 100 * 2.0);                                   // 100 stops x 100 shares x 2 cents
        assertThat(v.values.get(FIVE)).isEqualTo(5600 - 100 * 5.0);
        assertThat(v.values.get(WITHOUT_BEST)).isEqualTo(5600 - 3 * 118);
        assertThat(v.report()).contains("STAGE 1: PASS", "200 on 200   met", "2025: 200 trades", "Won 50%", "not paper fills");
    }

    @Test void aLosingRuleFails() { assertThat(judge(trades(200, 3)).verdict).isEqualTo(FAIL); }

    /** A small profit that the cautious end doesn't confirm: every mark counts, not most of them. */
    @Test void aSmallProfitIsNotShown() {
        List<StageOne.Played> o = new ArrayList<>(trades(200, 3));
        for (int k = 0; k < 28; k++) o.set(k * 7 + 5, trade(k * 7 + 5, 118, false));
        var v = judge(o);
        assertThat(v.values.get(FIVE)).isPositive();
        assertThat(v.values.get(CAUTIOUS)).isNegative();
        assertThat(v.verdict).isEqualTo(FAIL);
    }

    /** Every trade sold by its stop with a gain of 1 USD: with 2 cents less on 100 shares each loses 1, and the cautious end must say so. */
    @Test void theCautiousEndIsWorkedOutWithTwoCentsLess() {
        List<StageOne.Played> o = new ArrayList<>();
        for (int k = 0; k < 160; k++) o.add(new StageOne.Played(DAYS.get(k), "GAPR", Instant.EPOCH, RISK, new SimTrade(DAYS.get(k), "GAPR", 100, Instant.EPOCH, new BigDecimal("5"), Instant.EPOCH,
                new BigDecimal("5"), "stop", new BigDecimal("2"), BigDecimal.ONE), null, false, false, false, false, false, 10_000));
        assertThat(judge(o).values.get(TOTAL)).isEqualTo(160);
        assertThat(judge(o).values.get(CAUTIOUS)).isCloseTo(-1 / 60.0, org.assertj.core.api.Assertions.within(1e-5));
    }

    @Test void threeGoodDaysAreNotEnough() {
        List<StageOne.Played> o = new ArrayList<>();
        for (int k = 0; k < 160; k++) o.add(trade(k, k % 2 == 0 ? 60 : -61, false));
        for (int k = 0; k < 3; k++) o.add(trade(k * 50, 2000, false));
        var v = judge(o);
        assertThat(v.values.get(TOTAL)).isPositive();
        assertThat(v.values.get(WITHOUT_BEST)).isNegative();
        assertThat(v.verdict).isEqualTo(FAIL);
    }

    @Test void tooFewTradesOrDaysIsNoVerdict() {
        assertThat(judge(trades(149, 5)).verdict).isEqualTo(NO_VERDICT);
        assertThat(judge(trades(150, 5)).verdict).isEqualTo(PASS);
        List<StageOne.Played> twoADay = new ArrayList<>(trades(99, 5));
        twoADay.addAll(trades(99, 5));
        assertThat(judge(twoADay).verdict).isEqualTo(NO_VERDICT);                                     // 198 trades, but on 99 days
        assertThat(judge(List.of()).report()).contains("NO VERDICT", "0 on 0   NOT met");
    }

    @Test void anUnansweredOrderCountsForNothingButCanStopAPass() {
        List<StageOne.Played> o = new ArrayList<>(trades(200, 5));
        o.add(unanswered(FRIDAYS.get(3), false));
        var hole = judge(o);
        assertThat(hole.values.get(TOTAL)).isEqualTo(5600);
        assertThat(hole.verdict).isEqualTo(PASS);                                                    // -5 R more or less changes no mark
        o.add(unanswered(FRIDAYS.get(5), true));
        assertThat(judge(o).verdict).isEqualTo(NO_VERDICT);                                           // perhaps held through a halt: no number covers that
        assertThat(judge(o).report()).contains("without an answer 2", "2025-02-07 HALT: the prices end at 10:15", "Each taken for -5.0 R: a mark holds", "Example only, a loss of 1 R each: total +5480.00 USD");
    }

    @Test void enoughUnansweredOrdersTurnAPass() {
        List<StageOne.Played> o = new ArrayList<>(trades(200, 5));
        for (int k = 0; k < 20; k++) o.add(unanswered(k * 9, false));                                // 20 x 300 USD is more than the 5,600
        var v = judge(o);
        assertThat(v.verdict).isEqualTo(NO_VERDICT);
        assertThat(v.report()).contains("a mark TURNS");
    }

    /** Against a fail the missing orders are taken for gains. */
    @Test void aFailCanBeUnsureToo() {
        List<StageOne.Played> o = new ArrayList<>(trades(200, 3));                                    // -1,600
        o.add(unanswered(FRIDAYS.getFirst(), true));
        assertThat(judge(o).verdict).isEqualTo(FAIL);
        for (int k = 0; k < 6; k++) o.add(unanswered(FRIDAYS.get(k + 1), true));                                  // 7 x 300 = 2,100
        assertThat(judge(o).verdict).isEqualTo(NO_VERDICT);
        assertThat(judge(o).reason).contains("turn a pass mark");
    }

    @Test void theStressGrowsWithTheLargestLossSeen() {
        List<StageOne.Played> o = new ArrayList<>(trades(200, 5));
        o.add(trade(12, -480, false));                                                                // -8 R, on a day with +118
        o.add(unanswered(30, false));
        assertThat(judge(o).stress).isEqualTo(8);
    }

    @Test void unknownSizesAreShownApart() {
        List<StageOne.Played> o = new ArrayList<>(trades(200, 5));
        o.set(0, trade(0, 118, true));
        assertThat(judge(o).report()).contains("without stocks of unknown company size: 199 trades");
        assertThat(judge(trades(200, 5)).report()).doesNotContain("unknown company size");
    }

    // ---- found by the independent review of 30 December 2026 ----

    static int on(String day) { return DAYS.indexOf(LocalDate.parse(day)); }
    /** One trade a day from {@code first} on: +108, -58, +108 ... */
    static List<StageOne.Played> upAndDown(String first, int n) {
        List<StageOne.Played> out = new ArrayList<>();
        for (int k = 0; k < n; k++) out.add(trade(on(first) + k, k % 2 == 0 ? 108 : -58, false));
        return out;
    }

    /** The loss nobody saw on Monday could have ended the bot's week, and four of the trades would never have happened. */
    @Test void aMissingLossCanBlockTheRestOfItsWeek() {
        List<StageOne.Played> o = upAndDown("2025-01-14", 150);
        assertThat(judge(o).verdict).isEqualTo(PASS);
        o.addFirst(unanswered(on("2025-01-13"), false));
        assertThat(judge(o).verdict).isEqualTo(NO_VERDICT);
        assertThat(judge(o).report()).contains("150 on 150   met");                                   // the count stays what was seen
    }

    @Test void aMissingFridayTouchesNoOtherDay() {
        List<StageOne.Played> o = upAndDown("2025-01-21", 160);                                       // Monday the 20th was a holiday; a new week starts fresh
        o.addFirst(unanswered(on("2025-01-17"), false));
        assertThat(judge(o).verdict).isEqualTo(PASS);
    }

    /** The week was over after -170. A gain nobody saw would have kept it open. */
    @Test void aMissingGainCanOpenTheRestOfItsWeek() {
        for (boolean friday : List.of(false, true)) {
            List<StageOne.Played> o = new ArrayList<>(trades(200, 2)); 
            o.removeIf(p -> !p.day().isBefore(LocalDate.parse("2025-01-13")) && !p.day().isAfter(LocalDate.parse("2025-01-17")));
            int last = on(friday ? "2025-01-17" : "2025-01-14");
            o.addAll(List.of(trade(on("2025-01-13"), -110, false), trade(last, -60, false), unanswered(last, false)));
            o.sort(java.util.Comparator.comparing(StageOne.Played::day));
            assertThat(judge(o).verdict).isEqualTo(friday ? FAIL : NO_VERDICT);
        }
    }

    @Test void moreThanAMillionthMeansMore() {
        var v = new java.util.EnumMap<StageVerdict.Mark, Double>(judge(trades(200, 5)).values);
        for (int millionths : List.of(0, 1, 2)) {
            v.put(CAUTIOUS, millionths / 1e6);
            assertThat(StageVerdict.passes(v)).as(millionths + " millionths").isEqualTo(millionths == 2);
        }
        assertThat(judge(trades(200, 5)).report()).containsPattern("cautious end +[+-]\\d\\.\\d{6} R");
    }

    /** The two missing losses belong to the two best days, which stay the best. Moved onto one ordinary day they would turn the mark for no reason. */
    @Test void missingDaysStayTheirOwnDays() {
        List<StageOne.Played> o = new ArrayList<>();
        for (int k = 0; k < 160; k++) o.add(trade(k, k == 10 || k == 70 ? 2000 : k % 2 == 0 ? 10 : -6, false));
        o.add(unanswered(10, false));
        o.add(unanswered(70, false));
        assertThat(judge(o).values.get(WITHOUT_BEST)).isEqualTo(290);                                 // 78 x 10 - 80 x 6, less the third best day
        assertThat(judge(o).turnedBy(-5)).doesNotContain(WITHOUT_BEST);
    }

    /** Turned once, a mark stays turned when the amount grows. The search for the first such amount rests on that. */
    @Test void aMarkTurnsOnlyOnce() {
        List<StageOne.Played> pass = new ArrayList<>(trades(200, 5)), mixed = new ArrayList<>();
        for (int k = 0; k < 160; k++) mixed.add(trade(k, k % 2 == 0 ? 60 : -61, false));
        for (int k = 0; k < 3; k++) mixed.add(trade(k * 50, 2000, false));                            // some marks met, others not
        for (var o : List.of(pass, mixed)) for (int k = 0; k < 4; k++) o.add(unanswered(4 + k * 37, false));
        for (var o : List.of(pass, mixed)) for (int side : List.of(-1, 1)) {
            var v = judge(o);
            java.util.Set<StageVerdict.Mark> so = java.util.Set.of();
            for (double r : new double[]{1, 3, 7, 12, 25, 40}) {
                var now = v.turnedBy(side * r);
                assertThat(now).as(side * r + " R").containsAll(so);
                so = now;
            }
        }
    }

    /** The week that hurts most may be one without a finished trade. */
    @Test void aWeekWithOnlyAMissingOrderIsTriedToo() {
        List<StageOne.Played> o = new ArrayList<>(trades(200, 5));
        o.removeIf(p -> !p.day().isBefore(LocalDate.parse("2025-02-03")) && !p.day().isAfter(LocalDate.parse("2025-02-07")));
        o.add(unanswered(on("2025-02-07"), false));
        assertThat(judge(o).weeks()).contains(LocalDate.parse("2025-02-03")).hasSize(judge(trades(200, 5)).weeks().size());
    }

    @Test void theReportSaysWhatWasntPlayed() {
        List<StageOne.Played> o = upAndDown("2025-01-14", 150);
        var p = unanswered(on("2025-01-13"), false);
        o.addFirst(new StageOne.Played(p.day(), "HALT", nz.co.ksktech.trader.TestSupport.at(p.day(), 9, 36), RISK, null, p.why(), false, false, true, false, true, 0));
        assertThat(judge(o).report()).contains("Not played: from 09:36 to 10:30", "because of the weekly limit: [2025-01-13]", "unknown kind of share (kept): 1: 2025-01-13 HALT");
    }

    /** 58 lost on a Monday, 108 won a week later: a week below the old high. */
    @Test void theWayBackBelongsToTheTimeBelowAHigh() {
        assertThat(judge(List.of(trade(on("2025-01-13"), 1, false), trade(on("2025-01-14"), -58, false), trade(on("2025-01-21"), 108, false))).report()).contains("longest time below an old high 8 days. ");
        assertThat(judge(List.of(trade(on("2025-01-13"), 1, false), trade(on("2025-01-21"), 108, false))).report()).contains("longest time below an old high 0 days. ");
    }

    @Test void everyYearIsThereWithItsWinners() {
        List<StageOne.Played> o = new ArrayList<>(trades(20, 5));
        SimTrade t = new SimTrade(DAYS.get(30), "GAPR", 100, Instant.EPOCH, new BigDecimal("5"), Instant.EPOCH, new BigDecimal("5"), "stop", new BigDecimal("2"), new BigDecimal("3"));
        o.add(new StageOne.Played(DAYS.get(30), "GAPR", Instant.EPOCH, RISK, t, null, false, false, false, false, false, 10_000));     // won, but not with 5 cents less
        assertThat(judge(o).report()).contains("2025: 21 trades, 11 / 11 / 10 won", "2026 (January to September only): 0 trades");
    }
}
