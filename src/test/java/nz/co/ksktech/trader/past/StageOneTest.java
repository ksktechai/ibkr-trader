package nz.co.ksktech.trader.past;

import com.fasterxml.jackson.databind.node.ObjectNode;
import nz.co.ksktech.trader.core.Candle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static nz.co.ksktech.trader.TestSupport.at;
import static nz.co.ksktech.trader.TestSupport.bar;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * January 2025 with made-up prices. GAPR breaks its high in the 09:31 minute, so the order goes out at 09:32:15 with a limit of 6.64, a stop of 6.30 and a target of 7.32. By hand: 60 USD of risk
 * buys 170 shares (170 x 0.34 = 57.80, and two commissions of 1.00).
 */
class StageOneTest {
    static final YearMonth JAN = YearMonth.of(2025, 1);
    static final List<LocalDate> DAYS = Tables.tradingDays(JAN);
    @TempDir Path dir;
    MadeUpQuarter q;
    final Map<LocalDate, List<Candle>> gapr = new HashMap<>();
    final List<String> said = new ArrayList<>();

    @BeforeEach void setUp() throws Exception {
        q = new MadeUpQuarter(dir);
        for (LocalDate d : DAYS) gapr.put(d, day(d, "6.60", "6.40", "7.40"));
        save();
    }

    /** {@code low}: of the 09:33 minute, in which the order can fill for the first time. Then a fall to {@code dip} at 09:40 and a rise to {@code top} at 09:41. */
    static List<Candle> day(LocalDate d, String low, String dip, String top) {
        List<Candle> b = new ArrayList<>(MadeUpQuarter.day(d).subList(0, 5));
        b.add(bar(at(d, 9, 32), "6.62", "6.90", "6.61", "6.85", 90_000));
        b.add(bar(at(d, 9, 33), "6.85", "6.90", low, "6.70", 2_000));
        for (var t = at(d, 9, 34); t.isBefore(at(d, 16, 0)); t = t.plusSeconds(60)) b.add(bar(t, "6.70", "6.75", "6.68", "6.70", 10_000));
        put(b, bar(at(d, 9, 40), "6.70", "6.75", dip, "6.70", 10_000));
        put(b, bar(at(d, 9, 41), "6.70", top, "6.68", "6.70", 10_000));
        return b;
    }
    static void put(List<Candle> b, Candle c) { b.replaceAll(x -> x.start().equals(c.start()) ? c : x); }

    void save() throws Exception {
        for (LocalDate d : DAYS) {
            q.tables.put(d, new ArrayList<>(List.of(new String[]{"GAPR", "6.40", "7.40", "5.00", "3000000"}, new String[]{"BUSY", "5.00", "5.60", "5.00", "900000"},
                    d.equals(second) ? new String[]{"LATE", "6.40", "7.40", "5.00", "3000000"} : new String[]{"LATE", "5", "5", "5.00", "1000"})));
            q.details(d, "LATE", "CS", "XNAS", "0000000001");
            q.details(d, "GAPR", "CS", "XNAS", "0000000001");
            q.details(d, "BUSY", "CS", "XNAS", "0000000001");
        }
        q.tables.put(LocalDate.parse("2024-12-31"), new ArrayList<>(List.of(new String[]{"GAPR", "5", "5", "5.00", "1000"}, new String[]{"BUSY", "5", "5", "5.00", "1000"})));
        q.saveTables();
        q.filings("0000000001", "2024-08-01", "2024-08-10", 20_000_000);
        ObjectNode list = MadeUpQuarter.page(), a = MadeUpQuarter.page(), b = MadeUpQuarter.page();
        for (String s : List.of("GAPR", "BUSY")) list.withArray("results").addObject().put("ticker", s).put("type", "CS").put("primary_exchange", "XNAS");
        q.save("tickers/" + JAN, list);
        q.save("splits/" + JAN, MadeUpQuarter.page());
        for (LocalDate d : DAYS) {
            MadeUpQuarter.minutes(a, gapr.get(d));
            List<Candle> other = new ArrayList<>();
            for (var t = at(d, 9, 30); t.isBefore(at(d, 16, 0)); t = t.plusSeconds(60)) if (!hole.contains(t.atZone(PriceFolder.NY).toLocalTime())) other.add(bar(t, "5.00", "5.05", "5.00", "5.00", 900));
            if (!d.equals(without)) MadeUpQuarter.minutes(b, other);
        }
        if (second != null) {
            ObjectNode l = MadeUpQuarter.page();
            List<Candle> late = new ArrayList<>(MadeUpQuarter.day(second).subList(0, 4));                 // waits below 6.50, breaks it at 09:45, comes back at 09:47
            for (var t = at(second, 9, 31); t.isBefore(at(second, 16, 0)); t = t.plusSeconds(60)) late.add(bar(t, "6.40", "6.45", "6.38", "6.40", 10_000));
            put(late, bar(at(second, 9, 45), "6.45", "6.62", "6.40", "6.60", 80_000));
            late.removeIf(c -> hole.contains(c.start().atZone(PriceFolder.NY).toLocalTime()));
            MadeUpQuarter.minutes(l, late);
            q.save("minutes/" + JAN + "/LATE", l);
        }
        q.save("minutes/" + JAN + "/GAPR", a);
        q.save("minutes/" + JAN + "/BUSY", b);
    }
    final List<LocalTime> hole = new ArrayList<>();
    LocalDate without;
    /** On this day a second stock, LATE, gives a signal of its own a quarter of an hour later. */
    LocalDate second;

    StageOne stage() throws Exception {
        StageOne s = new StageOne(new PriceFolder(q.prices), List.of(JAN), RegisteredRules.load(), said::add);
        assertThat(s.prepare()).as(String.join("\n", said)).isTrue();
        assertThat(s.wanted()).isEmpty();
        return s;
    }
    List<StageOne.Played> play() throws Exception { return stage().walk(new PastDay(RegisteredRules.load()), RegisteredRules.load(), StageOne.CASH).orders(); }

    @Test void oneDayByHand() throws Exception {
        var o = play();
        assertThat(o).hasSize(20);                                                                    // January 2025 had 20 trading days: not the 1st, the 9th (a day of mourning) and the 20th
        var first = o.getFirst();
        assertThat(first.trade().quantity()).isEqualTo(170);
        assertThat(first.trade().entryTime()).isEqualTo(at(DAYS.getFirst(), 9, 33));                  // never the minute the order was sent in, although 6.61 was there
        assertThat(first.trade().entryPrice()).isEqualByComparingTo("6.64");
        assertThat(first.trade().pnl()).isEqualByComparingTo("113.60");                               // 170 x (7.32 - 6.64) - 2.00
        assertThat(first.risk()).isEqualByComparingTo("57.80");
        assertThat(first.minuteVolume()).isEqualTo(2_000);
        assertThat(StageOne.cut(o.subList(0, 1), new nz.co.ksktech.trader.risk.CommissionModel(RegisteredRules.load().commission()))).isEqualByComparingTo("66.00");  // 100 shares: 68.00 - 2.00
    }

    @Test void aPriceThatWasOnlyThereBeforeTheOrderDoesntFill() throws Exception {
        gapr.put(DAYS.get(3), day(DAYS.get(3), "6.65", "6.65", "7.40"));
        save();
        var o = play().get(3);
        assertThat(o.trade()).isNull();
        assertThat(o.why()).isNull();
        assertThat(o.edge()).isTrue();                                                                // 6.61 in the 09:32 minute, which doesn't count
    }

    /** Losses of one week are carried to its next days: after the third one 160 USD are lost and the week is over. The next week starts fresh. */
    @Test void theWeeklyLimitHolds() throws Exception {
        for (LocalDate d : DAYS) gapr.put(d, day(d, "6.60", "6.20", "6.80"));
        save();
        var o = play();
        assertThat(o).allSatisfy(x -> assertThat(x.trade().exitReason()).isEqualTo("stop"));
        assertThat(o.stream().filter(x -> !x.day().isBefore(LocalDate.parse("2025-01-13")) && x.day().isBefore(LocalDate.parse("2025-01-18"))).map(StageOne.Played::day))
                .containsExactly(LocalDate.parse("2025-01-13"), LocalDate.parse("2025-01-14"), LocalDate.parse("2025-01-15"));
        assertThat(o.stream().filter(x -> x.day().equals(LocalDate.parse("2025-01-21")))).hasSize(1);
    }

    @Test void pricesThatEndEarlyAreNoResult() throws Exception {
        LocalDate d = DAYS.get(5);
        gapr.put(d, gapr.get(d).stream().filter(c -> c.start().isBefore(at(d, 10, 15))).toList());
        save();
        var o = play();
        assertThat(o.get(5).trade()).isNull();
        assertThat(o.get(5).why()).isEqualTo("the prices end at 10:14, perhaps a halt");
        assertThat(o.get(5).open()).isTrue();
        assertThat(o).hasSize(20);
    }

    /** No trade in GAPR from 09:33 to 09:36: quiet if BUSY went on, a hole in the prices if it is missing there too. */
    @Test void missingOrQuiet() throws Exception {
        LocalDate d = DAYS.get(2);
        gapr.put(d, gapr.get(d).stream().filter(c -> c.start().isBefore(at(d, 9, 33)) || !c.start().isBefore(at(d, 9, 37))).toList());
        save();
        assertThat(play().get(2).why()).isNull();
        hole.addAll(List.of(LocalTime.of(9, 34)));
        save();
        assertThat(play().get(2).why()).isEqualTo("minutes are missing for every stock while the order waited");
        assertThat(play().get(2).open()).isFalse();
        assertThat(play().get(3).why()).as("GAPR traded in that minute on this day").isNull();
    }

    /** After an order whose end isn't known, nobody knows what the bot would have done next. */
    @Test void theDayEndsWithAnOrderThatHasNoAnswer() throws Exception {
        second = DAYS.get(2);
        gapr.put(second, gapr.get(second).stream().filter(c -> c.start().isBefore(at(second, 9, 33)) || !c.start().isBefore(at(second, 9, 37))).toList());
        save();
        assertThat(play().stream().filter(x -> x.day().equals(second)).map(StageOne.Played::symbol)).containsExactly("GAPR", "LATE");
        hole.add(LocalTime.of(9, 34));
        save();
        assertThat(play().stream().filter(x -> x.day().equals(second)).map(StageOne.Played::symbol)).containsExactly("GAPR");
    }

    @Test void theInformationAccountSizesItsOwnTrades() throws Exception {
        var own = StageOne.account(new BigDecimal("4000"), new BigDecimal("2"));                      // 80 a trade, 160 a day, 320 a week
        assertThat(own.risk().maxLossPerTradeUsd()).isEqualByComparingTo("80");
        assertThat(own.smallcap().dailyLossLimitUsd()).isEqualByComparingTo("160");
        assertThat(own.risk().weeklyLossLimitUsd()).isEqualByComparingTo("320");
        assertThat(own.risk().maxPositionUsd()).isEqualByComparingTo("3000");
        assertThat(stage().walk(new PastDay(own), own, new BigDecimal("4000")).orders().getFirst().trade().quantity()).isEqualTo(228);   // 228 x 0.34 + 2 x 1.14 = 79.80
        String t = stage().run(new BigDecimal("4000"), new BigDecimal("2")).orElseThrow();
        assertThat(t).startsWith("STAGE 1: NO VERDICT: too few").contains("20 on 20   NOT met", "FAULTY, only for comparison", "INFORMATION ONLY, amendment 2", "20 trades wanted more than 5%")
                .doesNotContain("6.64", "7.32", "6.30");                                              // no price in the result
    }

    @Test void missingFactsGiveNoResult() throws Exception {
        Files.delete(q.prices.resolve("details/" + DAYS.get(4) + "/GAPR.json.gz"));
        StageOne s = new StageOne(new PriceFolder(q.prices), List.of(JAN), RegisteredRules.load(), said::add);
        assertThat(s.prepare()).isTrue();
        assertThat(s.wanted()).containsExactly(DAYS.get(4) + ",GAPR");
        assertThat(s.run(null, null)).isEmpty();
        Files.delete(q.prices.resolve("minutes/" + JAN + "/GAPR.json.gz"));
        assertThat(new StageOne(new PriceFolder(q.prices), List.of(JAN), RegisteredRules.load(), said::add).prepare()).isFalse();
    }

    // ---- found by the independent review of 30 December 2026 ----

    /** GAPR has no trade in {@code quiet}; BUSY hasn't either if {@code everywhere}. */
    StageOne.Played gap(LocalTime quiet, boolean everywhere, boolean touchAfter) throws Exception {
        LocalDate d = DAYS.get(2);
        List<Candle> b = new ArrayList<>(day(d, "6.60", "6.40", "7.40"));
        if (touchAfter) put(b, bar(at(d, 9, 34), "6.70", "6.75", "6.60", "6.70", 10_000));
        b.removeIf(c -> c.start().equals(at(d, quiet.getHour(), quiet.getMinute())));
        gapr.put(d, b);
        hole.clear();
        if (everywhere) hole.add(quiet);
        save();
        return play().get(2);
    }

    @Test void aHoleBeforeTheFirstFillIsNoAnswer() throws Exception {
        assertThat(gap(LocalTime.of(9, 33), false, true).trade().entryTime()).isEqualTo(at(DAYS.get(2), 9, 34));      // quiet: others traded
        var p = gap(LocalTime.of(9, 33), true, true);
        assertThat(p.trade()).isNull();
        assertThat(p.why()).contains("for every stock");
        assertThat(p.open()).isFalse();
    }

    @Test void aHoleWhileHoldingIsNoAnswer() throws Exception {
        assertThat(gap(LocalTime.of(9, 37), false, false).trade().exitReason()).isEqualTo("target");
        assertThat(gap(LocalTime.of(9, 37), true, false).trade()).isNull();                            // the stop could have been in it, before the target of 09:41
    }

    @Test void aHoleAfterTheSaleChangesNothing() throws Exception {
        assertThat(gap(LocalTime.of(9, 50), true, false).trade().exitReason()).isEqualTo("target");
    }

    /** Without the day before the first month the 2nd of January has no earlier close, and would look like a day without signals. */
    @Test void theDayBeforeTheFirstMonthIsNeeded() throws Exception {
        Path before = q.prices.resolve("grouped/2024-12-31.json.gz");
        Files.move(before, q.prices.resolve("grouped/2024-12-30.json.gz"));                            // only an older one
        assertThat(new StageOne(new PriceFolder(q.prices), List.of(JAN), RegisteredRules.load(), said::add).prepare()).isFalse();
        assertThat(said).anyMatch(x -> x.contains("2024-12-31"));
        Files.delete(q.prices.resolve("grouped/2024-12-30.json.gz"));                                  // none
        assertThat(new StageOne(new PriceFolder(q.prices), List.of(JAN), RegisteredRules.load(), said::add).prepare()).isFalse();
    }

    /** One day without a single minute anywhere is missing data, not a quiet morning. */
    @Test void aWholeDayWithoutMinutesStopsTheRun() throws Exception {
        LocalDate d = DAYS.get(7);
        gapr.put(d, List.of());
        without = d;
        save();
        assertThat(new StageOne(new PriceFolder(q.prices), List.of(JAN), RegisteredRules.load(), said::add).prepare()).isFalse();
        assertThat(said).anyMatch(x -> x.contains("on 1 days") && x.contains(d.toString()));
    }

    @Test void aNewListingIsntAMissingFile() throws Exception {
        q.tables.get(LocalDate.parse("2024-12-31")).removeIf(r -> r[0].equals("GAPR"));
        q.saveTables();
        assertThat(play()).hasSize(19);                                                                // no order on its first day, then as always
    }

    @Test void fivePercentIsCountedInWholeShares() throws Exception {
        var fees = new nz.co.ksktech.trader.risk.CommissionModel(RegisteredRules.load().commission());
        for (var e : Map.of(1_980L, 99, 2_000L, 100, 2_019L, 100, 2_020L, 101).entrySet()) {
            assertThat(StageOne.cut(List.of(bought(101, e.getKey())), fees)).as("volume " + e.getKey()).isEqualByComparingTo(BigDecimal.valueOf(e.getValue() - 2));   // 1 USD a share, 2 of commission
        }
    }
    static StageOne.Played bought(long shares, long volume) {
        var t = new nz.co.ksktech.trader.backtest.SimTrade(DAYS.getFirst(), "GAPR", shares, at(DAYS.getFirst(), 9, 33), new BigDecimal("5"), at(DAYS.getFirst(), 9, 40), new BigDecimal("6"), "target", new BigDecimal("2"), BigDecimal.valueOf(shares - 2));
        return new StageOne.Played(DAYS.getFirst(), "GAPR", at(DAYS.getFirst(), 9, 32), new BigDecimal("60"), t, null, false, false, false, false, false, volume);
    }

    // ---- found by the second review, 30 December 2026 ----

    BigDecimal yesterday(LocalDate day, String ticker) throws Exception {
        PriceFolder f = new PriceFolder(q.prices);
        return new Tables(f, List.of(JAN), f.splits()).busy.get(day).get(ticker).previous();
    }
    void drop(LocalDate day, String ticker) throws Exception {
        q.tables.get(day).removeIf(r -> r[0].equals(ticker));
        q.saveTables();
    }

    /** GAPR isn't in the table of 31 December. An extra, older file with a close of 5.00 must change nothing. */
    @Test void anOlderCloseIsntYesterdays() throws Exception {
        drop(LocalDate.parse("2024-12-31"), "GAPR");
        for (boolean older : List.of(false, true)) {
            if (older) {
                q.tables.put(LocalDate.parse("2024-12-30"), new ArrayList<>(List.of(new String[]{"GAPR", "5", "5", "5.00", "1000"}, new String[]{"OLD", "5", "5", "5.00", "1000"})));
                q.tables.get(DAYS.getFirst()).add(new String[]{"OLD", "5.00", "5.10", "5.00", "900000"});       // no minutes were downloaded for this one, and none are needed
                q.saveTables();
            }
            assertThat(yesterday(DAYS.getFirst(), "GAPR")).as("older file: " + older).isNull();
            assertThat(play().getFirst().day()).as("older file: " + older).isEqualTo(DAYS.get(1));
        }
    }

    @Test void aStockMissingForOneDayStartsAgain() throws Exception {
        drop(DAYS.get(5), "GAPR");
        assertThat(yesterday(DAYS.get(6), "GAPR")).isNull();
        assertThat(yesterday(DAYS.get(7), "GAPR")).isEqualByComparingTo("5.00");
        assertThat(play().stream().map(StageOne.Played::day)).hasSize(18).doesNotContain(DAYS.get(5), DAYS.get(6));
        assertThat(stage().run(null, null).orElseThrow()).contains("didn't trade on the day before: 1.");
    }

    /** The last trading day, not the last date: over a weekend, a day of mourning (9 January), a long weekend (20 January). */
    @Test void yesterdayIsTheLastTradingDay() throws Exception {
        for (var e : Map.of("2025-01-13", "2025-01-10", "2025-01-10", "2025-01-08", "2025-01-21", "2025-01-17").entrySet()) {
            q.tables.get(LocalDate.parse(e.getValue())).stream().filter(r -> r[0].equals("GAPR")).forEach(r -> r[3] = "5.25");
            q.saveTables();
            assertThat(yesterday(LocalDate.parse(e.getKey()), "GAPR")).as(e.getKey()).isEqualByComparingTo("5.25");
        }
    }

    @Test void aSplitConvertsYesterdaysCloseOnly() throws Exception {
        LocalDate day = DAYS.get(8);
        ObjectNode splits = MadeUpQuarter.page();
        splits.withArray("results").addObject().put("ticker", "GAPR").put("execution_date", day.toString()).put("split_from", 10).put("split_to", 1);
        q.save("splits/" + JAN, splits);
        q.tables.get(DAYS.get(7)).stream().filter(r -> r[0].equals("GAPR")).forEach(r -> r[3] = "0.50");
        q.saveTables();
        assertThat(yesterday(day, "GAPR")).isEqualByComparingTo("5.00");
        drop(DAYS.get(7), "GAPR");
        assertThat(yesterday(day, "GAPR")).isNull();
    }

    /** A row with 0 shares isn't a trade, so it can't show that the prices of that minute are there. */
    @Test void aRowWithoutSharesDoesntHideAHole() throws Exception {
        LocalDate d = DAYS.get(2);
        hole.add(LocalTime.of(9, 37));
        put(gapr.get(d), bar(at(d, 9, 37), "6.70", "6.70", "6.70", "6.70", 0));
        save();
        assertThat(play().get(2).why()).contains("for every stock");
        assertThat(stage().run(null, null).orElseThrow()).contains("no downloaded stock traded: 1: " + d + " (1).");
        hole.clear();
        save();
        assertThat(stage().run(null, null).orElseThrow()).contains("no downloaded stock traded: 0.");
        assertThat(play().get(2).trade()).isNotNull();                                                // others traded: only GAPR was quiet
    }

    // ---- the way to a run ----

    int main(Map<String, String> env) throws Exception { return Main.run(new String[]{"stage1"}, env, q.prices, q.bot, Files.createDirectories(dir.resolve("wanted"))); }

    @Test void itNeverStartsByItself() throws Exception {
        Map<String, String> all = Map.of("HISTORY_STAGE1_APPROVED", "yes", "TRADER_REAL_SIZE_START_USD", "4000", "HISTORY_STAGE1_RISK_PCT", "2");
        assertThat(main(Map.of())).isEqualTo(1);                                                       // no yes
        assertThat(main(Map.of("HISTORY_STAGE1_APPROVED", "yes"))).isEqualTo(1);                       // no account for the information
        assertThat(main(all)).isEqualTo(1);                                                            // the other 20 months aren't there
        Files.delete(q.prices.resolve("splits/2026-11.json.gz"));
        assertThat(main(all)).isEqualTo(1);                                                            // the code check doesn't pass
        assertThat(dir.resolve("wanted/" + Main.RESULT)).doesNotExist();
        Files.writeString(dir.resolve("wanted/" + Main.RESULT), "done");
        assertThat(main(all)).isEqualTo(1);                                                            // once
        assertThat(dir.resolve("wanted/" + Main.RESULT)).hasContent("done");
    }

    /** Two real programs at the same time: one result, and the other one is refused. */
    @Test void twoStartsGiveOneResult() throws Exception {
        Path wanted = Files.createDirectories(dir.resolve("two"));
        Process a = start(wanted, "A"), b = start(wanted, "B");
        String said = new String(a.getInputStream().readAllBytes()) + new String(b.getInputStream().readAllBytes());
        assertThat(List.of(a.waitFor(), b.waitFor())).as(said).containsExactlyInAnyOrder(0, 1);
        assertThat(wanted.resolve(Main.RESULT)).content().containsAnyOf("result A", "result B");
        assertThat(said).contains("already running").containsOnlyOnce("result ");
        try (var f = Files.list(wanted)) { assertThat(f.map(x -> x.getFileName().toString())).containsExactlyInAnyOrder(Main.RESULT, "stage1.lock"); }
    }
    static Process start(Path wanted, String name) throws Exception {
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path"), Slow.class.getName(), wanted.toString(), name).redirectErrorStream(true).start();
    }
    /** Ready to publish only when both programs are running, or the other one has given up. */
    static final class Slow {
        public static void main(String[] a) throws Exception { System.exit(Main.once(Path.of(a[0]), () -> { Thread.sleep(3_000); return java.util.Optional.of("result " + a[1]); })); }
    }

    @Test void aRunWithoutAResultCanBeRepeatedAndAResultIsNeverReplaced() throws Exception {
        Path wanted = Files.createDirectories(dir.resolve("again"));
        assertThat(Main.once(wanted, java.util.Optional::empty)).isEqualTo(1);
        assertThatThrownBy(() -> Main.once(wanted, () -> { throw new java.io.IOException("the Mac went to sleep"); })).isInstanceOf(java.io.IOException.class);
        assertThat(Main.once(wanted, () -> java.util.Optional.of("first"))).isZero();
        assertThat(Main.once(wanted, () -> java.util.Optional.of("second"))).isEqualTo(1);
        assertThat(wanted.resolve(Main.RESULT)).hasContent("first");
        Files.delete(wanted.resolve(Main.RESULT));
        assertThatThrownBy(() -> Main.once(wanted, () -> { Files.writeString(wanted.resolve(Main.RESULT), "from elsewhere"); return java.util.Optional.of("late"); })).isInstanceOf(java.nio.file.FileAlreadyExistsException.class);
        assertThat(wanted.resolve(Main.RESULT)).hasContent("from elsewhere");
    }

    @Test void theMonthsAsRegistered() {
        assertThat(StageOne.months()).hasSize(21).startsWith(YearMonth.of(2025, 1)).endsWith(YearMonth.of(2026, 9));
        assertThat(StageOne.months().stream().mapToInt(m -> Tables.tradingDays(m).size()).sum()).isEqualTo(250 + 187);   // 2025, and January to September 2026
    }
}
