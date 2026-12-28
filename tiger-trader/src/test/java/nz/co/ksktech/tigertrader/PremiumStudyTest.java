package nz.co.ksktech.tigertrader;

import nz.co.ksktech.tigertrader.PremiumStudy.Row;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Expected against real swing (docs/PREMIUM-STUDY.md). */
class PremiumStudyTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate DAY = LocalDate.of(2027, 2, 1);   // a Monday
    private static final LocalDate EXP = LocalDate.of(2027, 3, 12);  // a Friday
    private static final Rules RULES = Rules.defaults().forSymbol("SPY", 3);
    private static final BigDecimal SOLD = new BigDecimal("690");

    @TempDir
    Path dir;

    private FakeBroker broker;
    private ExitStudy exits;
    private PremiumStudy study;
    private final List<String> log = new ArrayList<>();

    @BeforeEach
    void setUp() {
        broker = new FakeBroker();
        broker.closes = new ArrayList<>(Collections.nCopies(20, 690.0));
        broker.expirations = List.of(EXP);
        broker.chains.put(EXP, chain(702, 0.05, 0.05));
        study = new PremiumStudy(dir, List.of(RULES), Main.closesOnly(broker), log::add, NY);
        exits = new ExitStudy(dir, List.of(RULES), "v1", Main.pricesOnly(broker), log::add, NY).tell(study);
    }

    /** Puts and calls priced with one swing at the price and another from 690 down. */
    private static List<OptionQuote> chain(double forward, double atPrice, double lower) {
        List<OptionQuote> out = new ArrayList<>();
        for (double k : new double[]{681, 684, 687, 690, 695, 700, 705, 710}) {
            double put = LiveDelta.putPrice(forward, k, k <= 690 ? lower : atPrice), call = put + forward - k;
            out.add(new OptionQuote(EXP, BigDecimal.valueOf(k), "PUT", put - 0.01, put + 0.01, null));
            out.add(new OptionQuote(EXP, BigDecimal.valueOf(k), "CALL", call - 0.01, call + 0.01, null));
        }
        return out;
    }

    private void at(LocalDate day, int h, int m, List<Position> bot) {
        ZonedDateTime t = ZonedDateTime.of(day, LocalTime.of(h, m), NY);
        broker.spot = FakeBroker.spotAt(702, t.toInstant());
        exits.cycle(t, bot);
        study.cycle(t);
    }

    private List<Row> saved() {
        try {
            Path f = dir.resolve("premium/spreads.csv");
            return Files.exists(f) ? Files.readAllLines(f).stream().skip(1).map(Row::parse).toList() : List.of();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** Every trading day (15 February is Presidents' Day) from entry to expiry, moving up and down by the same step: a swing that can be worked out by hand. */
    private void closes(double step) {
        broker.dated.clear();
        double p = 702;
        int n = 0;
        for (LocalDate d = DAY; !d.isAfter(EXP.plusDays(5)); d = d.plusDays(1)) {
            if (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY || d.equals(LocalDate.of(2027, 2, 15))) continue;
            p *= Math.exp(n++ % 2 == 0 ? step : -step);
            broker.dated.add(new Broker.DayClose(d, p));
        }
    }

    private static void near(double actual, double wanted, double by) {
        assertThat(Math.abs(actual - wanted) <= by).as(actual + " should be within " + by + " of " + wanted).isTrue();
    }

    // ---- the two numbers ------------------------------------------------------------------------------------

    @Test
    void theExpectedSwingIsTheOneTheOptionsWerePricedWith() {
        PremiumStudy.Expected e = PremiumStudy.expected(chain(702, 0.050, 0.060), EXP, SOLD, 0.10).orElseThrow();
        near(e.atPrice(), 0.050, 0.0002);
        near(e.atShortPut(), 0.060, 0.0002);
    }

    @Test
    void noExpectedSwingWithoutTrustedPrices() {
        List<OptionQuote> good = chain(702, 0.05, 0.05);
        assertThat(PremiumStudy.expected(good.stream().filter(q -> "PUT".equals(q.right())).toList(), EXP, SOLD, 0.10)).as("no calls").isEmpty();
        assertThat(PremiumStudy.expected(good, EXP, new BigDecimal("691"), 0.10)).as("the sold put is missing").isEmpty();
        assertThat(PremiumStudy.expected(good.stream().filter(q -> q.strike().doubleValue() < 702).toList(), EXP, SOLD, 0.10))
                .as("nothing above the price").isEmpty();
        assertThat(PremiumStudy.expected(List.of(), EXP, SOLD, 0.10)).isEmpty();
        List<OptionQuote> old = good.stream().map(q -> "CALL".equals(q.right()) && q.strike().doubleValue() == 705
                ? new OptionQuote(EXP, q.strike(), "CALL", q.bid() + 1, q.ask() + 1, null) : q).toList();
        assertThat(PremiumStudy.expected(old, EXP, SOLD, 0.10)).as("one old price: calls and puts disagree").isEmpty();
    }

    @Test
    void theRealSwingAddsUpTheDailyMoves() {
        closes(0.01);
        List<Broker.DayClose> own = broker.dated.stream().filter(c -> !c.day().isAfter(EXP)).toList();
        assertThat(own).hasSize(29);
        near(PremiumStudy.real(702, own, DAY, EXP).orElseThrow(), 0.01 * Math.sqrt(29), 1e-9);
    }

    @Test
    void closesThatDontCoverTheDaysGiveNoSwing() {
        closes(0.01);
        List<Broker.DayClose> own = broker.dated.stream().filter(c -> !c.day().isAfter(EXP)).toList();
        assertThat(PremiumStudy.real(702, List.of(), DAY, EXP)).isEmpty();
        assertThat(PremiumStudy.real(702, own.subList(1, 29), DAY, EXP)).as("entry day missing").isEmpty();
        assertThat(PremiumStudy.real(702, own.subList(0, 28), DAY, EXP)).as("expiry day missing").isEmpty();
        List<Broker.DayClose> hole = new ArrayList<>(own);
        hole.subList(10, 15).clear();
        assertThat(PremiumStudy.real(702, hole, DAY, EXP)).as("a week missing").isEmpty();
        List<Broker.DayClose> zero = new ArrayList<>(own);
        zero.set(5, new Broker.DayClose(own.get(5).day(), 0));
        assertThat(PremiumStudy.real(702, zero, DAY, EXP)).as("a price of zero").isEmpty();
        assertThat(PremiumStudy.real(1404, own, DAY, EXP)).as("a share split").isEmpty();
    }

    // ---- from opening to expiry -----------------------------------------------------------------------------

    @Test
    void aPracticeSpreadIsWrittenDownThenFinishedAfterItsExpiry() {
        at(DAY, 10, 15, List.of());
        assertThat(saved()).as(String.join("\n", log)).hasSize(1);
        Row r = saved().getFirst();
        assertThat(r.source()).isEqualTo("practice");
        assertThat(r.rules()).isEqualTo("v1");
        assertThat(r.price()).isEqualTo(702.0);
        near(r.expected(), 0.05, 0.0005);
        assertThat(r.finished()).isFalse();

        closes(0.005);
        broker.chains.clear();
        at(EXP, 15, 45, List.of());
        assertThat(broker.datedAsked).as("nothing is asked before the expiry day is over").isZero();
        at(EXP.plusDays(3), 9, 50, List.of());
        at(EXP.plusDays(3), 9, 51, List.of());
        assertThat(broker.datedAsked).as("once a day at most").isEqualTo(1);
        near(saved().getFirst().real(), 0.005 * Math.sqrt(29), 1e-5);
        at(EXP.plusDays(4), 9, 50, List.of());
        assertThat(broker.datedAsked).as("a finished spread is never asked about again").isEqualTo(1);
        assertThat(broker.orders).isEmpty();
    }

    @Test
    void theBotsOwnSpreadCountsOnlyFromItsFirstDay() {
        Position today = new Position("SPY", EXP, SOLD, new BigDecimal("687"), 1, Position.Status.OPEN, 3.0, 4.0, null, 6, DAY);
        Position older = new Position("SPY", EXP, new BigDecimal("695"), new BigDecimal("687"), 1, Position.Status.OPEN, 3.0, 4.0, null, 6, DAY.minusDays(1));
        at(DAY, 9, 45, List.of(today, older));
        at(DAY, 10, 0, List.of(today, older));
        assertThat(saved()).hasSize(1);
        assertThat(saved().getFirst().source()).isEqualTo("bot");
        assertThat(saved().getFirst().openedOn()).isEqualTo(DAY);
    }

    @Test
    void aLookWithoutTrustedPricesIsTriedAgainTheSameDay() {
        Position p = new Position("SPY", EXP, SOLD, new BigDecimal("687"), 1, Position.Status.OPEN, 3.0, 4.0, null, 6, DAY);
        broker.chains.put(EXP, chain(702, 0.05, 0.05).stream().filter(q -> q.strike().doubleValue() < 702).toList());
        at(DAY, 9, 45, List.of(p));
        assertThat(saved()).isEmpty();
        broker.chains.put(EXP, chain(702, 0.05, 0.05));
        at(DAY, 10, 16, List.of(p));
        assertThat(saved()).isNotEmpty();
    }

    @Test
    void missingClosesAreTriedAgainAndGivenUpAfterThirtyDays() {
        at(DAY, 10, 15, List.of());
        broker.chains.clear();
        at(EXP.plusDays(3), 9, 50, List.of());   // Tiger has nothing yet
        assertThat(saved().getFirst().finished()).isFalse();
        assertThat(saved().getFirst().leftOut(EXP.plusDays(30))).isFalse();
        assertThat(saved().getFirst().leftOut(EXP.plusDays(31))).isTrue();
        closes(0.005);
        at(EXP.plusDays(4), 9, 50, List.of());
        assertThat(saved().getFirst().finished()).isTrue();
    }

    // ---- it can't disturb anything --------------------------------------------------------------------------

    @Test
    void aFailureNeverEscapesAndIsTriedThreeTimes() throws IOException {
        at(DAY, 10, 15, List.of());
        broker.chains.clear();
        broker.closesError = new IllegalStateException("Tiger 2: network read timeout");
        for (int m = 50; m < 57; m++) at(EXP.plusDays(3), 9, m, List.of());
        assertThat(broker.datedAsked).isEqualTo(3);
        Path f = dir.resolve("premium/spreads.csv");
        Files.writeString(f, "practice,rubbish\n");
        at(EXP.plusDays(4), 9, 50, List.of());
        assertThat(Files.readString(f)).as("an unreadable file is left alone").isEqualTo("practice,rubbish\n");
        assertThat(PremiumStudy.report(dir, "v1", DAY)).contains("cannot read");
    }

    /** The exit study is a registered test: this one must not change a single thing it writes. */
    @Test
    void theExitStudyWritesTheSameWithAndWithoutIt() throws IOException {
        at(DAY, 10, 15, List.of());
        at(DAY, 10, 45, List.of());
        Path alone = Files.createDirectory(dir.resolve("alone"));
        ExitStudy without = new ExitStudy(alone, List.of(RULES), "v1", Main.pricesOnly(broker), s -> { }, NY);
        for (int m : new int[]{15, 45}) without.cycle(ZonedDateTime.of(DAY, LocalTime.of(10, m), NY), List.of());
        assertThat(Files.readString(dir.resolve("exits/spreads.csv"))).isEqualTo(Files.readString(alone.resolve("exits/spreads.csv")));
    }

    @Test
    void itCannotSendOrders() throws IOException {
        String s = Files.readString(Path.of("src/main/java/nz/co/ksktech/tigertrader/PremiumStudy.java"));
        assertThat(s).doesNotContain("placeLimit", "cancel(", "Executor", "TigerApi", "StateStore");
        assertThat(PremiumStudy.Feed.class.getMethods()).extracting(java.lang.reflect.Method::getName).containsExactlyInAnyOrder("spot", "closesFrom");
    }

    // ---- the registered judgement ---------------------------------------------------------------------------

    private static final LocalDate LATER = LocalDate.of(2029, 1, 1);
    private final Map<String, Double> results = new HashMap<>();

    /** Two spreads a week. Every other week is calm (3% expected, else 6%); results differ by {@code calmResult} and {@code livelyResult}. */
    private List<Row> history(int weeks, double realShare, double calmResult, double livelyResult) {
        List<Row> out = new ArrayList<>();
        for (int w = 0; w < weeks; w++) for (String u : List.of("QQQ", "SPY")) {
            LocalDate d = DAY.plusWeeks(w);
            double expected = (w % 2 == 0 ? 0.03 : 0.06) + w * 1e-5;
            Row r = new Row("practice", u, d, d.plusDays(39), SOLD, new BigDecimal("687"), "v1", 700, expected, expected + 0.01, expected * realShare, 700.0);
            results.put(r.key(), w % 2 == 0 ? calmResult : livelyResult);
            out.add(r);
        }
        return out;
    }

    private String report(List<Row> all) {
        return PremiumStudy.report(all, results, "v1", LATER);
    }

    @Test
    void tooEarlyWithoutEnoughSpreadsOrWeeks() {
        assertThat(report(history(29, 0.8, 1, 1))).contains("TOO EARLY").contains("58 of 60 spreads, 29 of 30").doesNotContain("YES");
        assertThat(report(List.of())).contains("nothing written down yet");
        assertThat(PremiumStudy.report(history(40, 0.8, 1, 1), results, "v2", LATER)).contains("80 under other rules").contains("TOO EARLY");
    }

    @Test
    void aClearPremiumIsAYesAndNoneIsNot() {
        assertThat(report(history(30, 0.8, 1, 1))).contains("JUDGED ONCE, on the first 60 spreads").contains("premium worth it? YES");
        assertThat(report(history(30, 1.2, 1, 1))).contains("premium worth it? NOT SHOWN");
    }

    /** Usually a little calmer than expected, then one crash of six weeks: the average alone would still say yes. */
    @Test
    void aFewBadWeeksKeepItFromAYes() {
        List<Row> l = history(30, 0.8, 1, 1);
        for (int i = 20; i < 32; i++) l.set(i, l.get(i).ended(l.get(i).expected() + 0.025, 600));
        assertThat(l.stream().mapToDouble(Row::margin).average().orElseThrow()).isPositive();
        assertThat(PremiumStudy.judgePremium(l)).contains("NOT SHOWN");
    }

    @Test
    void calmMarketsAreCalledWorseOnlyWhenTheyAre() {
        assertThat(report(history(30, 0.8, -20, 15))).contains("calm markets worse? YES").contains("calm -USD 20.00, lively +USD 15.00");
        assertThat(report(history(30, 0.8, 15, -20))).contains("calm markets worse? NOT SHOWN");
        List<Row> l = history(30, 0.8, -20, 15);
        results.clear();
        assertThat(report(l)).contains("calm markets worse? NOT SHOWN: too few spreads with a result");
    }

    /** QQQ always swings more than SPY: calm means calm for that fund. */
    @Test
    void calmIsJudgedWithinEachFund() {
        List<Row> l = new ArrayList<>();
        for (int w = 0; w < 3; w++) for (String u : List.of("QQQ", "SPY")) {
            LocalDate d = DAY.plusWeeks(w);
            double e = (u.equals("QQQ") ? 0.07 : 0.03) + w * 0.001;
            l.add(new Row("practice", u, d, d.plusDays(39), SOLD, new BigDecimal("687"), "v1", 700, e, e, e, 700.0));
        }
        assertThat(PremiumStudy.calm(l)).containsExactlyInAnyOrder(l.get(0).key(), l.get(1).key(), l.get(2).key(), l.get(3).key());
    }

    @Test
    void laterSpreadsNeverChangeTheVerdictAndAnUnfinishedOneHoldsItBack() {
        List<Row> all = history(50, 0.8, 1, 1);
        for (int i = 60; i < 100; i++) all.set(i, all.get(i).ended(0.5, 400));
        assertThat(PremiumStudy.sample(all, LATER).orElseThrow()).hasSize(60);
        assertThat(report(all)).contains("premium worth it? YES");
        Row r = all.get(58);
        all.set(58, new Row(r.source(), r.underlying(), r.openedOn(), r.expiry(), r.shortStrike(), r.longStrike(), r.rules(), r.price(), r.expected(),
                r.expectedShort(), null, null));
        assertThat(PremiumStudy.sample(all, r.expiry().plusDays(1))).as("still waiting").isEmpty();
        assertThat(PremiumStudy.sample(all, LATER).orElseThrow()).as("left out: the next whole week fills the gap").hasSize(61);
    }

    @Test
    void theFileKeepsEverythingAndTheReportReadsBothStudies() throws IOException {
        Row r = history(1, 0.8, 1, 1).getFirst();
        assertThat(Row.parse(r.line()).line()).isEqualTo(r.line());
        at(DAY, 10, 15, List.of());
        assertThat(PremiumStudy.report(dir, "v1", DAY)).contains("0 finished, 1 waiting for their expiry").contains("TOO EARLY");
    }

    // ---- exactly one close per trading day (review of 27 December 2026)

    private static final LocalDate MON = LocalDate.of(2026, 12, 14), FRI = MON.plusDays(4);

    private static List<Broker.DayClose> week(double... prices) {
        List<Broker.DayClose> out = new ArrayList<>();
        for (int k = 0; k < prices.length; k++) out.add(new Broker.DayClose(MON.plusDays(k), prices[k]));
        return out;
    }

    @Test
    void oneMissingDayGivesNoSwing() {
        List<Broker.DayClose> all = week(100, 100, 110, 100, 100);
        near(PremiumStudy.real(100, all, MON, FRI).orElseThrow(), 0.13478895, 1e-8);
        for (int k = 0; k < 5; k++) {
            List<Broker.DayClose> hole = new ArrayList<>(all);
            hole.remove(k);
            assertThat(PremiumStudy.real(100, hole, MON, FRI)).as("day " + k + " missing").isEmpty();
        }
    }

    @Test
    void aDayGivenTwiceGivesNoSwing() {
        for (double again : new double[]{110, 90}) {                 // the same price, and another one
            List<Broker.DayClose> twice = week(100, 100, 110, 100, 100);
            twice.add(3, new Broker.DayClose(MON.plusDays(2), again));
            assertThat(PremiumStudy.real(100, twice, MON, FRI)).as("twice: " + again).isEmpty();
        }
    }

    /** 24 December 2026 is a half day and counts; the 25th is a holiday, so a close for it is a mistake. */
    @Test
    void halfDaysCountAndHolidaysDont() {
        LocalDate from = LocalDate.of(2026, 12, 23), to = LocalDate.of(2026, 12, 28);
        Broker.DayClose a = new Broker.DayClose(from, 100), half = new Broker.DayClose(from.plusDays(1), 101),
                holiday = new Broker.DayClose(from.plusDays(2), 101), b = new Broker.DayClose(to, 100);
        assertThat(PremiumStudy.real(100, List.of(a, half, b), from, to)).isPresent();
        assertThat(PremiumStudy.real(100, List.of(a, b), from, to)).as("the half day is missing").isEmpty();
        assertThat(PremiumStudy.real(100, List.of(a, half, holiday, b), from, to)).as("a close on a holiday").isEmpty();
    }

    @Test
    void anIncompleteSpreadWaitsAndIsFinishedOnceWhenThePricesAreThere() {
        at(DAY, 10, 15, List.of());
        closes(0.005);
        broker.chains.clear();
        Broker.DayClose missing = broker.dated.remove(10);
        at(EXP.plusDays(3), 9, 50, List.of());
        assertThat(saved().getFirst().finished()).isFalse();
        assertThat(log).anyMatch(l -> l.contains("trying again tomorrow"));
        broker.dated.add(10, missing);
        at(EXP.plusDays(4), 9, 50, List.of());
        near(saved().getFirst().real(), 0.005 * Math.sqrt(29), 1e-5);
        at(EXP.plusDays(5), 9, 50, List.of());
        assertThat(broker.datedAsked).isEqualTo(2);
    }
}
