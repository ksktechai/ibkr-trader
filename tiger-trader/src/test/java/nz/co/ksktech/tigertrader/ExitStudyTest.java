package nz.co.ksktech.tigertrader;

import nz.co.ksktech.tigertrader.ExitStudy.End;
import nz.co.ksktech.tigertrader.ExitStudy.Followed;
import nz.co.ksktech.tigertrader.ExitStudy.Variant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The log-only exit comparison (docs/EXIT-STUDY.md). */
class ExitStudyTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate DAY = LocalDate.of(2027, 2, 1);   // a Monday
    private static final LocalDate EXP = LocalDate.of(2027, 3, 12);
    private static final Rules RULES = Rules.defaults().forSymbol("SPY", 3);   // the live-size paper rules: 3 wide, 0.60

    @TempDir
    Path dir;

    private FakeBroker broker;
    private ExitStudy study;
    private final List<String> log = new ArrayList<>();
    private int chainCalls;
    private RuntimeException chainError;

    @BeforeEach
    void setUp() {
        broker = new FakeBroker();
        broker.closes = new ArrayList<>(Collections.nCopies(20, 690.0));
        broker.expirations = List.of(DAY.plusDays(10), EXP);
        prices(4.00, 4.04, 3.20, 3.24);
        study = study();
    }

    private ExitStudy study() {
        ExitStudy.Feed real = Main.pricesOnly(broker);
        return new ExitStudy(dir, List.of(RULES), "v1", new ExitStudy.Feed() {
            @Override public Broker.Spot spot(String u) { return real.spot(u); }
            @Override public List<Double> dailyCloses(String u, int days, LocalDate today) { return real.dailyCloses(u, days, today); }
            @Override public List<LocalDate> expirations(String u) { return real.expirations(u); }
            @Override public List<OptionQuote> chain(String u, LocalDate e) {
                chainCalls++;
                if (chainError != null) throw chainError;
                return real.chain(u, e);
            }
        }, log::add, NY);
    }

    private void prices(double sBid, double sAsk, Double lBid, double lAsk) {
        broker.chains.put(EXP, List.of(FakeBroker.put(EXP, 700, 6.00, 6.04, 0),
                FakeBroker.put(EXP, 690, sBid, sAsk, 0),
                new OptionQuote(EXP, new BigDecimal("687.0"), "PUT", lBid, lAsk, null)));
    }

    private void at(LocalDate day, int h, int m) {
        ZonedDateTime t = ZonedDateTime.of(day, LocalTime.of(h, m), NY);
        broker.spot = FakeBroker.spotAt(700, t.toInstant());
        study.cycle(t, List.of());
    }

    private List<Followed> saved() {
        try {
            Path f = dir.resolve("exits/spreads.csv");
            return Files.exists(f) ? Files.readAllLines(f).stream().skip(1).map(Followed::parse).toList() : List.of();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private Followed only() {
        assertThat(saved()).hasSize(1);
        return saved().getFirst();
    }

    /** A practice spread 690/687 with a credit of 0.76: short put at its bid, long put at its ask. */
    private void open() {
        at(DAY, 10, 15);
        assertThat(only().credit).as(String.join("\n", log)).isEqualTo(0.76);
    }

    @Test
    void aPracticeSpreadIsWrittenDownAndNoOrderIsSent() {
        open();
        Followed f = only();
        assertThat(f.source).isEqualTo("practice");
        assertThat(f.shortStrike).isEqualByComparingTo("690");
        assertThat(f.longStrike).isEqualByComparingTo("687");
        assertThat(f.rules).isEqualTo("v1");
        assertThat(broker.orders).isEmpty();
    }

    @Test
    void onePracticeSpreadAWeekAndOneTryADay() {
        prices(4.00, 4.04, 3.50, 3.54);   // credit too small
        at(DAY, 10, 15);
        at(DAY, 10, 45);
        assertThat(saved()).isEmpty();
        assertThat(chainCalls).isEqualTo(1);
        prices(4.00, 4.04, 3.20, 3.24);
        at(DAY.plusDays(1), 10, 15);
        at(DAY.plusDays(2), 10, 15);
        assertThat(saved()).hasSize(1);
        broker.expirations = List.of(EXP);
        at(DAY.plusDays(7), 10, 15);
        assertThat(saved()).hasSize(2);
    }

    /** As on 22 December: 0.60 at the mid, which the bot would try, but less at bid/ask. It counts, booked at the worse price. */
    @Test
    void theMinimumCreditIsJudgedAtTheMidLikeTheBot() {
        prices(4.00, 4.08, 3.40, 3.46);
        at(DAY, 10, 15);
        assertThat(only().credit).isEqualTo(0.54);
    }

    @Test
    void noPracticeSpreadBelowTheAverageOrBeforeTen15() {
        at(DAY, 9, 45);
        assertThat(saved()).isEmpty();
        broker.closes = new ArrayList<>(Collections.nCopies(20, 710.0));
        at(DAY, 10, 15);
        assertThat(saved()).isEmpty();
        assertThat(log.getLast()).contains("below its 20-day average");
    }

    @Test
    void theTargetClosesTwoOfTheThree() {
        open();
        prices(1.00, 1.02, 0.66, 0.68);   // 0.36 to close, target 0.38
        at(DAY.plusDays(3), 11, 15);
        Followed f = only();
        assertThat(f.ends.keySet()).containsExactly(Variant.CURRENT, Variant.NO_STOP);
        assertThat(f.ends.get(Variant.CURRENT)).isEqualTo(new End(DAY.plusDays(3), 0.36, 4, "take profit"));
        assertThat(f.pnl(Variant.CURRENT)).isEqualTo(27.60);   // 40 less four orders of 3.10
    }

    @Test
    void theStopClosesOnlyTheCurrentExits() {
        open();
        prices(9.00, 9.04, 6.70, 6.74);   // 2.34 to close, stop at 2.28
        at(DAY.plusDays(3), 11, 15);
        assertThat(only().ends.keySet()).containsExactly(Variant.CURRENT);
        assertThat(only().ends.get(Variant.CURRENT).reason()).isEqualTo("stop loss");
        assertThat(only().worstCost).isEqualTo(2.34);
        prices(1.00, 1.02, 0.66, 0.68);   // it recovers: without the stop it reaches the target
        at(DAY.plusDays(8), 11, 15);
        Followed f = saved().getFirst();
        assertThat(f.ends.get(Variant.CURRENT).cost()).as("a variant ends once").isEqualTo(2.34);
        assertThat(f.ends.get(Variant.NO_STOP).reason()).isEqualTo("take profit");
    }

    @Test
    void quotesTooWideToTrustTriggerNothing() {
        open();
        prices(9.00, 9.60, 6.70, 6.74);
        at(DAY.plusDays(3), 11, 15);
        assertThat(only().ends).isEmpty();
        assertThat(only().looks).isEqualTo(1);
    }

    @Test
    void timeAndExpiryClose() {
        open();
        broker.closes = new ArrayList<>(Collections.nCopies(20, 710.0));   // no further practice spreads
        at(EXP.minusDays(21), 9, 45);
        Followed f = only();
        assertThat(f.ends.get(Variant.CURRENT).reason()).isEqualTo("time");
        assertThat(f.ends.get(Variant.NO_STOP).reason()).isEqualTo("time");
        prices(0.01, 0.02, null, 0.01);   // worthless: nobody bids for the long put
        at(EXP, 15, 15);
        assertThat(only().finished()).isFalse();
        at(EXP, 15, 46);
        f = only();
        assertThat(f.finished()).isTrue();
        assertThat(f.ends.get(Variant.HOLD)).isEqualTo(new End(EXP, 0.02, 3, "expiry day"));
        assertThat(f.pnl(Variant.HOLD)).isEqualTo(64.70);
        int calls = chainCalls;
        at(EXP.plusDays(3), 9, 45);
        assertThat(chainCalls).as("a finished spread isn't looked at again").isEqualTo(calls);
    }

    @Test
    void aMissedLastLookLeavesTheSpreadOut() {
        open();
        broker.closes = new ArrayList<>(Collections.nCopies(20, 710.0));
        at(EXP.minusDays(21), 9, 45);
        int calls = chainCalls;
        at(EXP.plusDays(3), 9, 45);
        assertThat(chainCalls).isEqualTo(calls);
        assertThat(only().missed(EXP.plusDays(3))).isTrue();
        assertThat(ExitStudy.report(dir, "v1", EXP.plusDays(3))).contains("0 finished, 0 still followed, 1 left out").contains("TOO EARLY");
    }

    @Test
    void theBotsOwnSpreadIsFollowedWithItsRealCredit() {
        Position p = new Position("SPY", EXP, new BigDecimal("690"), new BigDecimal("687"), 1, Position.Status.OPEN, 3.00, 3.80, null, 6.05, DAY);
        ZonedDateTime t = ZonedDateTime.of(DAY, LocalTime.of(9, 45), NY);
        broker.spot = FakeBroker.spotAt(700, t.toInstant());
        study.cycle(t, List.of(p));
        study.cycle(t.plusMinutes(30), List.of(p));
        assertThat(saved()).filteredOn(f -> f.source.equals("bot")).hasSize(1).allSatisfy(f -> assertThat(f.credit).isEqualTo(0.80));
        study.cycle(t.plusMinutes(60), List.of(p.withStatus(Position.Status.LONG_ONLY)));
        assertThat(saved()).filteredOn(f -> f.source.equals("bot")).hasSize(1);
    }

    @Test
    void aRestartGoesOnWhereItStopped() {
        open();
        study = study();
        at(DAY, 10, 45);
        assertThat(only().looks).isEqualTo(1);
    }

    @Test
    void looksAreHalfHourlyAndOnlyInMarketHours() {
        assertThat(ExitStudy.due(DAY, LocalTime.of(9, 44))).isNull();
        assertThat(ExitStudy.due(DAY, LocalTime.of(9, 45))).isEqualTo(LocalTime.of(9, 45));
        assertThat(ExitStudy.due(DAY, LocalTime.of(10, 14))).isEqualTo(LocalTime.of(9, 45));
        assertThat(ExitStudy.due(DAY, LocalTime.of(15, 58))).isEqualTo(LocalTime.of(15, 45));
        assertThat(ExitStudy.due(DAY, LocalTime.of(15, 59))).isNull();
        assertThat(ExitStudy.due(LocalDate.of(2026, 12, 24), LocalTime.of(12, 50))).isEqualTo(LocalTime.of(12, 45));
        assertThat(ExitStudy.due(LocalDate.of(2026, 12, 24), LocalTime.of(13, 0))).isNull();
        assertThat(ExitStudy.due(DAY.plusDays(5), LocalTime.of(11, 0))).isNull();
        open();
        at(DAY, 10, 16);
        assertThat(only().looks).as("the same look isn't taken twice").isZero();
    }

    @Test
    void nothingOnAHoliday() {
        ZonedDateTime t = ZonedDateTime.of(DAY, LocalTime.of(10, 15), NY);
        broker.spot = FakeBroker.spotAt(700, t.minusDays(3).toInstant());
        study.cycle(t, List.of());
        assertThat(chainCalls).isZero();
        assertThat(saved()).isEmpty();
    }

    /** Whatever goes wrong here must never reach the trading loop. */
    @Test
    void aFailureNeverEscapesAndIsTriedThreeTimes() throws IOException {
        open();
        int calls = chainCalls;
        chainError = new IllegalStateException("Tiger 2: network read timeout");
        for (int m = 45; m < 52; m++) at(DAY, 10, m);
        assertThat(chainCalls - calls).isEqualTo(3);
        chainError = null;
        at(DAY, 11, 15);
        assertThat(only().looks).isEqualTo(1);

        Path f = dir.resolve("exits/spreads.csv");
        Files.writeString(f, "practice,rubbish\n");
        at(DAY, 11, 45);
        assertThat(Files.readString(f)).as("an unreadable file is left alone").isEqualTo("practice,rubbish\n");
        assertThat(ExitStudy.report(dir, "v1", DAY)).contains("cannot read");
    }

    @Test
    void itCannotSendOrders() throws IOException {
        String s = Files.readString(Path.of("src/main/java/nz/co/ksktech/tigertrader/ExitStudy.java"));
        assertThat(s).doesNotContain("placeLimit", "cancel(", "Executor", "TigerApi", "StateStore");
        assertThat(ExitStudy.Feed.class.getMethods()).extracting(java.lang.reflect.Method::getName)
                .containsExactlyInAnyOrder("spot", "dailyCloses", "expirations", "chain");
    }

    // ---- the registered judgement ---------------------------------------------------------------------------

    /** Week by week: two spreads each. {@code cost} per variant; every {@code stopEvery}-th week is stopped out. */
    private static List<Followed> history(int weeks, int stopEvery, double stopCost, double noStopAfter, double holdAfter) {
        List<Followed> out = new ArrayList<>();
        for (int w = 0; w < weeks; w++) for (String u : List.of("QQQ", "SPY")) {
            LocalDate d = DAY.plusWeeks(w);
            Followed f = new Followed("practice", u, d, d.plusDays(39), new BigDecimal("690"), new BigDecimal("687"), 0.76, "v1");
            boolean bad = stopEvery > 0 && w % stopEvery == 0;
            f.ends.put(Variant.CURRENT, bad ? new End(d.plusDays(5), stopCost, 4, "stop loss") : new End(d.plusDays(9), 0.38, 4, "take profit"));
            f.ends.put(Variant.NO_STOP, bad ? new End(d.plusDays(18), noStopAfter, 4, "time") : new End(d.plusDays(9), 0.38, 4, "take profit"));
            f.ends.put(Variant.HOLD, new End(d.plusDays(39), bad ? holdAfter : 0.02, 4, "expiry day"));
            out.add(f);
        }
        return out;
    }

    private static final LocalDate LATER = LocalDate.of(2029, 1, 1);

    @Test
    void tooEarlyWithoutEnoughSpreadsWeeksOrStops() {
        assertThat(ExitStudy.report(history(29, 5, 2.30, 0.38, 0.02), "v1", LATER)).contains("TOO EARLY").contains("58 of 60 spreads, 29 of 30");
        assertThat(ExitStudy.report(history(60, 0, 0, 0, 0), "v1", LATER)).as("a calm market never tested the stop").contains("TOO EARLY")
                .contains("stop hit 0 of 10");
        assertThat(ExitStudy.report(history(40, 20, 2.30, 0.38, 0.02), "v1", LATER)).contains("TOO EARLY").contains("in 2 of 3 weeks");
        assertThat(ExitStudy.report(List.of(), "v1", LATER)).contains("nothing followed yet");
    }

    @Test
    void aClearlyBetterVariantPasses() {
        String r = ExitStudy.report(history(30, 5, 2.30, 0.38, 0.02), "v1", LATER);   // every stopped spread would have recovered
        assertThat(r).contains("JUDGED ONCE, on the first 60 spreads").contains("no stop: PASS").contains("hold: PASS").contains("the owner decides");
    }

    @Test
    void deepLossesFail() {
        String r = ExitStudy.report(history(30, 5, 2.30, 2.95, 3.00), "v1", LATER);   // the stop saved money
        assertThat(r).contains("no stop: FAIL (not reliably better than the current exits").contains("hold: ");
        assertThat(ExitStudy.judge(history(30, 5, 0.80, 3.00, 3.00), Variant.HOLD)).contains("worst drop too deep");
        assertThat(ExitStudy.judge(history(30, 1, 2.90, 2.00, 2.00), Variant.NO_STOP)).as("better, yet a loser").contains("FAIL (loses money itself)");
    }

    /** One lucky week carries the average: the cautious end must not be fooled. */
    @Test
    void oneLuckyWeekIsNotEnough() {
        List<Followed> l = history(30, 5, 0.40, 0.40, 0.40);
        l.forEach(f -> f.ends.put(Variant.HOLD, new End(f.expiry, 0.42, 4, "expiry day")));   // a little worse every week
        l.getFirst().ends.put(Variant.HOLD, new End(EXP, -3.0, 4, "expiry day"));              // but one windfall
        assertThat(ExitStudy.judge(l, Variant.HOLD)).startsWith("hold: FAIL (not reliably better");
        assertThat(l.stream().mapToDouble(f -> f.pnl(Variant.HOLD) - f.pnl(Variant.CURRENT)).average().orElseThrow()).isPositive();
    }

    @Test
    void laterSpreadsNeverChangeTheVerdict() {
        List<Followed> all = history(80, 5, 2.30, 0.38, 0.02);
        all.subList(60, 160).forEach(f -> f.ends.put(Variant.HOLD, new End(f.expiry, 3.0, 4, "expiry day")));
        assertThat(ExitStudy.sample(all, LATER).orElseThrow()).hasSize(60);
        assertThat(ExitStudy.report(all, "v1", LATER)).contains("hold: PASS");
    }

    @Test
    void anUnfinishedOrOtherSpreadHoldsTheVerdictBackOrStaysOut() {
        List<Followed> all = history(30, 5, 2.30, 0.38, 0.02);
        all.get(4).ends.remove(Variant.HOLD);
        LocalDate before = all.get(4).expiry;
        assertThat(ExitStudy.sample(all, before)).as("still followed").isEmpty();
        assertThat(ExitStudy.sample(all, LATER)).as("missed: one short of 60").isEmpty();
        List<Followed> older = history(30, 5, 2.30, 0.38, 0.02);
        assertThat(ExitStudy.report(older, "v2", LATER)).contains("0 finished").contains("60 under other rules").contains("TOO EARLY");
    }

    @Test
    void theCautiousEndIsRepeatable() {
        List<Followed> l = history(30, 4, 2.30, 0.38, 0.02);
        assertThat(ExitStudy.cautiousDifference(l, Variant.HOLD)).isEqualTo(ExitStudy.cautiousDifference(l, Variant.HOLD));
    }
}
