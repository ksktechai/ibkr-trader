package nz.co.ksktech.trader.history;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.history.WorseFills.Closed;
import nz.co.ksktech.trader.history.WorseFills.Group;
import nz.co.ksktech.trader.history.WorseFills.Missed;
import nz.co.ksktech.trader.history.WorseFills.Outcome;
import nz.co.ksktech.trader.journal.JournalEvent;
import nz.co.ksktech.trader.journal.JournalEvent.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Small-cap results with stops selling 2 and 5 cents lower (docs/WORSE-FILLS.md). */
class WorseFillsTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 28);

    @TempDir
    Path dir;

    private static Instant at(LocalDate d, int h, int m) {
        return d.atTime(h, m, 15).atZone(NY).toInstant();
    }

    private static BigDecimal n(String s) {
        return s == null ? null : new BigDecimal(s);
    }

    private static JournalEvent ev(Instant t, Type type, String sym, Long qty, String price, String pnl, String detail) {
        return new JournalEvent(t, type, sym, qty, n(price), null, null, n(pnl), detail);
    }

    private static JournalEvent sent(Instant t, String sym, long qty, String limit, String stop, String target) {
        return new JournalEvent(t, Type.ENTRY_SUBMITTED, sym, qty, n(limit), n(stop), n(target), null, "corr 1 | SMALLCAP " + sym + ": up 39%");
    }

    /** The bot's real trade of 24 December 2026. Worked out by hand on 25 December: 60, 69 and 83 dollars lost. */
    private static List<JournalEvent> rgp() {
        LocalDate d = LocalDate.of(2026, 12, 24);
        return List.of(sent(at(d, 9, 31), "RGP", 461, "2.83", "2.71", "3.07"),
                ev(at(d, 9, 31), Type.ENTRY_FILLED, "RGP", 461L, "2.83", null, "order 1"),
                ev(at(d, 9, 50), Type.EXITED, "RGP", 461L, "2.71", "-59.94", "stop-loss order 3"));
    }

    private Group paper(List<JournalEvent> journal) {
        return WorseFills.paper(journal, bars(), NY);
    }

    private BarHistory bars() {
        return new BarHistory(dir.resolve("history"), NY);
    }

    @Test
    void theRealTradeGivesTheFiguresWorkedOutByHand() {
        Group g = paper(rgp());
        assertThat(g.closed()).hasSize(1);
        assertThat(g.total(0)).isEqualByComparingTo("-59.94");
        assertThat(g.total(2)).isEqualByComparingTo("-69.16");
        assertThat(g.total(5)).isEqualByComparingTo("-82.99");
        assertThat(g.closed().getFirst().beforeCosts()).isEqualByComparingTo("-55.32");
    }

    @Test
    void onlyStopsGetWorse() {
        List<JournalEvent> j = List.of(sent(at(DAY, 9, 35), "WINR", 100, "10.00", "9.50", "11.00"),
                ev(at(DAY, 9, 35), Type.ENTRY_FILLED, "WINR", 100L, "10.00", null, "order 1"),
                ev(at(DAY, 10, 5), Type.EXITED, "WINR", 100L, "11.00", "98.00", "take-profit order 2"),
                sent(at(DAY, 10, 10), "LATE", 100, "5.00", "4.70", "5.60"),
                ev(at(DAY, 10, 10), Type.ENTRY_FILLED, "LATE", 100L, "5.00", null, "order 4"),
                ev(at(DAY, 15, 49), Type.FLATTENED, "LATE", 100L, null, null, "close order sent before the bell"),
                ev(at(DAY, 15, 50), Type.EXITED, "LATE", 100L, "5.10", "8.00", "closing order 7"));
        Group g = paper(j);
        assertThat(g.closed()).hasSize(2);
        assertThat(g.total(0)).isEqualByComparingTo("106.00");
        assertThat(g.total(5)).isEqualByComparingTo("106.00");
    }

    /** Bought in two parts, sold partly by the target and partly by the stop, one result booked later as a 0-share line. */
    @Test
    void onlyTheSharesTheStopSoldGetWorse() {
        List<JournalEvent> j = List.of(sent(at(DAY, 9, 35), "PART", 100, "10.00", "9.50", "11.00"),
                ev(at(DAY, 9, 36), Type.EXITED, "PART", 30L, "9.50", null, "stop-loss order 3"),
                ev(at(DAY, 9, 37), Type.ENTRY_FILLED, "PART", 80L, "10.00", null, "order 1, partial, rest cancelled"),
                ev(at(DAY, 9, 37), Type.EXITED, "PART", 0L, "9.50", "-17.00", "stop-loss order 3, result"),
                ev(at(DAY, 9, 50), Type.EXITED, "PART", 50L, "11.00", "48.00", "take-profit order 2"));
        Closed t = paper(j).closed().getFirst();
        assertThat(t.stopShares()).isEqualTo(30);
        assertThat(t.result(0)).isEqualByComparingTo("31.00");
        assertThat(t.result(2)).isEqualByComparingTo("30.40");
        assertThat(t.beforeCosts()).isEqualByComparingTo("35.00");
    }

    @Test
    void aTradeWhosePriceIsntCertainIsLeftOutAndCounted() {
        List<JournalEvent> j = new ArrayList<>(List.of(sent(at(DAY, 9, 35), "ODD", 100, "10.00", "9.50", "11.00"),
                ev(at(DAY, 9, 35), Type.ENTRY_FILLED, "ODD", 100L, "10.00", null, "order 1, price not certain"),
                ev(at(DAY, 9, 50), Type.EXITED, "ODD", 100L, "11.00", "98.00", "take-profit order 2")));
        j.addAll(rgp());
        Group g = paper(j);
        assertThat(g.closed()).hasSize(1);
        assertThat(g.leftOut()).isEqualTo(1);
    }

    @Test
    void openAndUnknownTradesAreLeftOutAndCounted() {
        List<JournalEvent> j = new ArrayList<>(List.of(sent(at(DAY, 9, 35), "OPEN", 100, "10.00", "9.50", "11.00"),
                ev(at(DAY, 9, 35), Type.ENTRY_FILLED, "OPEN", 100L, "10.00", null, "order 1"),
                sent(at(DAY, 9, 45), "HALF", 100, "10.00", "9.50", "11.00"),
                ev(at(DAY, 9, 45), Type.ENTRY_FILLED, "HALF", 100L, "10.00", null, "order 4"),
                ev(at(DAY, 9, 50), Type.EXITED, "HALF", 40L, "9.50", "-22.00", "stop-loss order 6"),
                sent(at(DAY, 9, 55), "NORES", 100, "10.00", "9.50", "11.00"),
                ev(at(DAY, 9, 55), Type.ENTRY_FILLED, "NORES", 100L, "10.00", null, "order 7"),
                ev(at(DAY, 9, 58), Type.EXITED, "NORES", 100L, "9.50", null, "stop-loss order 9")));
        j.addAll(rgp());
        Group g = paper(j);
        assertThat(g.closed()).hasSize(1);
        assertThat(g.leftOut()).isEqualTo(3);
    }

    @Test
    void openingRangeTradesDontCount() {
        JournalEvent orb = new JournalEvent(at(DAY, 9, 50), Type.ENTRY_SUBMITTED, "SOXL", 15L, n("31.24"), n("30.40"), null, null, "corr 2 | ORB breakout");
        Group g = paper(List.of(orb, ev(at(DAY, 9, 50), Type.ENTRY_FILLED, "SOXL", 15L, "31.24", null, "order 1"),
                ev(at(DAY, 10, 0), Type.EXITED, "SOXL", 15L, "30.40", "-14.60", "stop-loss order 3")));
        assertThat(g.closed()).isEmpty();
        assertThat(g.leftOut()).isZero();
    }

    // ---- virtual trades -------------------------------------------------------------------------------------

    private void virtual(LocalDate d, String... rows) throws IOException {
        List<String> out = new ArrayList<>(List.of(VirtualLog.HEADER));
        out.addAll(List.of(rows));
        Files.createDirectories(dir.resolve("virtual"));
        Files.write(dir.resolve("virtual").resolve(d + ".csv"), out);
    }

    private Group virtualGroup() {
        return WorseFills.virtual(new VirtualLog(dir.resolve("virtual"), NY).rows(), bars(), NY);
    }

    @Test
    void virtualTradesComeFromEveryDaySaved() throws Exception {
        virtual(DAY, "GAPR,NASDAQ,09:31:15,yes,09:32,6.64,6.30,7.32,170,yes,09:33,6.62,09:34,7.32,target,2.00,117.00,2.02",
                "SECO,NYSE,09:36:15,no,,,,,,,,,,,,,,");
        virtual(DAY.plusDays(1), "STOP,NYSE,09:31:15,no,09:32,5.00,4.70,5.60,200,yes,09:33,5.00,09:40,4.70,stop,2.00,-62.00,-1.03");
        Files.writeString(dir.resolve("virtual").resolve("notes.txt"), "not a day");
        Group g = virtualGroup();
        assertThat(g.closed()).hasSize(2);
        assertThat(g.total(0)).isEqualByComparingTo("55.00");
        assertThat(g.total(2)).isEqualByComparingTo("51.00");
        assertThat(g.total(5)).isEqualByComparingTo("45.00");
    }

    // ---- the ones we missed ---------------------------------------------------------------------------------

    private static Candle minute(LocalDate d, int h, int m, String low, String high) {
        return new Candle(d.atTime(h, m).atZone(NY).toInstant(), n(low), n(high), n(low), n(high), 1000);
    }

    private static Outcome outcome(LocalDate d, Candle... bars) {
        return WorseFills.outcome(new Missed(d, "X", LocalTime.of(9, 32, 15), n("4.70"), n("5.60")), List.of(bars), NY);
    }

    @Test
    void whatAMissedStockDidNext() {
        assertThat(outcome(DAY, minute(DAY, 9, 33, "5.10", "5.65"), minute(DAY, 9, 40, "4.60", "5.00"))).isEqualTo(Outcome.TARGET);
        assertThat(outcome(DAY, minute(DAY, 9, 33, "4.70", "5.10"), minute(DAY, 9, 40, "5.00", "5.70"))).isEqualTo(Outcome.STOP);
        assertThat(outcome(DAY, minute(DAY, 9, 33, "4.60", "5.70"))).as("both in one minute: the stop counts").isEqualTo(Outcome.STOP);
        assertThat(outcome(DAY, minute(DAY, 9, 33, "5.00", "5.20"))).isEqualTo(Outcome.NEITHER);
        assertThat(outcome(DAY)).isEqualTo(Outcome.NO_PRICES);
    }

    @Test
    void onlyMinutesWithTheOrderAndBeforeTheSaleCount() {
        assertThat(outcome(DAY, minute(DAY, 9, 31, "4.60", "5.00"), minute(DAY, 9, 33, "5.00", "5.20"))).as("before the order").isEqualTo(Outcome.NEITHER);
        assertThat(outcome(DAY, minute(DAY, 9, 32, "5.00", "5.60"))).as("the order's own minute").isEqualTo(Outcome.TARGET);
        assertThat(outcome(DAY, minute(DAY, 15, 49, "5.00", "5.60"))).isEqualTo(Outcome.TARGET);
        assertThat(outcome(DAY, minute(DAY, 9, 40, "5.00", "5.20"), minute(DAY, 15, 50, "5.00", "5.60"))).as("after the sale").isEqualTo(Outcome.NEITHER);
        LocalDate half = LocalDate.of(2026, 12, 24);
        assertThat(outcome(half, minute(half, 9, 40, "5.00", "5.20"), minute(half, 12, 50, "5.00", "5.60"))).as("half day").isEqualTo(Outcome.NEITHER);
        assertThat(outcome(half, minute(DAY, 9, 40, "5.00", "5.60"))).as("another day's prices").isEqualTo(Outcome.NO_PRICES);
    }

    @Test
    void missedOrdersOfBothGroupsUseTheSavedMinutes() throws Exception {
        bars().save(DAY, "MISS", List.of(minute(DAY, 9, 34, "5.10", "5.70")));
        virtual(DAY, "MISS,NYSE,09:31:15,no,09:32,5.00,4.70,5.60,200,no,,,,,,,,", "GONE,NYSE,09:31:15,no,09:32,5.00,4.70,5.60,200,no,,,,,,,,");
        assertThat(virtualGroup().missed()).containsExactly(Outcome.TARGET, Outcome.NO_PRICES);
        assertThat(virtualGroup().closed()).isEmpty();
        Group g = paper(List.of(sent(at(DAY, 9, 32), "MISS", 200, "5.00", "4.70", "5.60"),
                ev(at(DAY, 9, 37), Type.ENTRY_EXPIRED, "MISS", null, null, null, "order 1 cancelled"),
                sent(at(DAY, 9, 40), "REFU", 200, "5.00", "4.70", "5.60"),
                ev(at(DAY, 9, 40), Type.ORDER_REJECTED, "REFU", 0L, null, null, "ENTRY order 4: no")));
        assertThat(g.missed()).as("a refused order is not a missed one").containsExactly(Outcome.TARGET);
        assertThat(g.leftOut()).isZero();
    }

    // ---- the message ----------------------------------------------------------------------------------------

    private static Group group(int stops, int wins) {
        List<Closed> l = new ArrayList<>(Collections.nCopies(stops, new Closed(n("-58.00"), n("2.00"), 200)));
        l.addAll(Collections.nCopies(wins, new Closed(n("120.00"), n("2.00"), 0)));
        return new Group(l, 0, List.of());
    }

    @Test
    void tooFewTradesNeverGetAVerdict() {
        String s = WorseFills.text(group(50, 49), group(50, 49));
        assertThat(s).contains("Paper trades: 99 closed").contains("TOO FEW TO JUDGE: 99 of 100").contains("Virtual trades").doesNotContain("MET");
        assertThat(s.substring(s.indexOf("Virtual trades"))).as("said for each group").contains("TOO FEW TO JUDGE: 99 of 100");
        assertThat(WorseFills.text(group(0, 0), group(0, 0))).contains("Paper trades: none closed yet", "no daily limits): none closed yet");
    }

    @Test
    void fromAHundredPaperTradesTheConditionIsStated() {
        // 66 stops of -60 and 34 wins of +118: +52 as written down, -212 with 2 cents
        assertThat(WorseFills.text(group(66, 34), group(0, 0))).contains("NOT MET").contains("one of several");
        // 64 stops, 36 wins: +408, +152 with 2 cents, -232 with 5
        assertThat(WorseFills.text(group(64, 36), group(0, 0))).as("fails at 5 cents only").contains("NOT MET");
        assertThat(WorseFills.text(group(50, 50), group(0, 0))).contains("condition: MET").doesNotContain("NOT MET").contains("the owner decides");
    }

    @Test
    void virtualTradesNeverCountAsTheCondition() {
        assertThat(WorseFills.text(group(1, 0), group(50, 60))).contains("TOO FEW TO JUDGE: 1 of 100").doesNotContain("condition: MET")
                .contains("Information only");
    }

    @Test
    void averagesStandBesideTheirCosts() {
        // one stop of 200 shares: before costs -58, costs 2.00 / 6.00 / 12.00, left -60 / -64 / -70
        assertThat(WorseFills.text(group(1, 0), group(0, 0))).contains("as written down: total -60.00, a trade -58.00 before costs, 2.00 costs, -60.00 left")
                .contains("2 cents worse: total -64.00, a trade -58.00 before costs, 6.00 costs, -64.00 left")
                .contains("5 cents worse: total -70.00, a trade -58.00 before costs, 12.00 costs, -70.00 left");
    }

    @Test
    void missedOnesAreCountedAndTooFewIsSaid() {
        Group g = new Group(List.of(), 0, List.of(Outcome.TARGET, Outcome.TARGET, Outcome.STOP, Outcome.NEITHER, Outcome.NO_PRICES));
        assertThat(WorseFills.text(g, group(0, 0))).contains("Missed (not filled): 5. Target first 2, stop first 1, neither 1, no saved prices 1. Too few to judge: 4 of 30");
        Group many = new Group(List.of(), 0, Collections.nCopies(30, Outcome.TARGET));
        assertThat(WorseFills.text(many, group(0, 0))).contains("Target first 30").doesNotContain("Too few to judge: 30");
    }

    @Test
    void itOnlyReadsFiles() throws Exception {
        String s = Files.readString(Path.of("src/main/java/nz/co/ksktech/trader/history/WorseFills.java"));
        assertThat(s).doesNotContain("broker", "Broker", "Files.write", "RiskGuard", ".save(");
    }
}
