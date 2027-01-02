package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.backtest.Backtester;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.history.BarHistory;
import nz.co.ksktech.trader.history.ScanLog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.at;
import static nz.co.ksktech.trader.TestSupport.bar;
import static nz.co.ksktech.trader.past.CodeCheck.Verdict.*;
import static org.assertj.core.api.Assertions.assertThat;

/** A quarter in which everything is right passes; then one thing at a time is wrong. */
class CodeCheckTest {

    @TempDir
    Path dir;
    private MadeUpQuarter q;
    private final List<String> said = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        q = new MadeUpQuarter(dir);
    }

    private CodeCheck.Outcome run() throws Exception {
        said.clear();
        return new CodeCheck(q.prices, q.bot, RegisteredRules.load(), said::add).run();
    }

    private String text() {
        return String.join("\n", said);
    }

    @Test
    void aRightQuarterPasses() throws Exception {
        var o = run();
        assertThat(o.checks()).as(text()).containsOnlyKeys("found", "same prices", "same trades", "same picks", "vanished", "splits", "complete");
        assertThat(o.overall()).as(text()).isEqualTo(PASS);
        assertThat(o.wanted()).isEmpty();
        assertThat(text()).contains("Found: 7 of 7 stock-days the bot watched, over 7 days", "120 of 120 scans in 2026-11", "20 of 20 have minutes", "10 of the 10 largest", "0 differences",
                "Stage 1 may run");
    }

    /** GAPR misses one day in November: the next one has no close from the day before. The check and a run over November alone must see the same, and the picks stay the same with and without the shortcut. */
    @Test
    void theCheckAndTheStudyFindTheSameYesterday() throws Exception {
        LocalDate gone = LocalDate.parse("2026-11-10");
        q.tables.get(gone).removeIf(r -> r[0].equals("GAPR"));
        q.saveTables();
        assertThat(run().overall()).as(text()).isEqualTo(PASS);
        PriceFolder f = new PriceFolder(q.prices);
        Tables check = new Tables(f, CodeCheck.MONTHS, f.splits()), study = new Tables(f, List.of(YearMonth.of(2026, 11)), f.splits());
        assertThat(check.busy.get(gone.plusDays(1)).get("GAPR").previous()).isNull();
        for (LocalDate d : Tables.tradingDays(YearMonth.of(2026, 11))) assertThat(check.busy.get(d)).as(d.toString()).isEqualTo(study.busy.get(d));
        Files.delete(q.prices.resolve("grouped/2026-09-30.json.gz"));
        assertThat(run().overall()).as("the day before October is needed").isEqualTo(NOT_YET);
    }

    /** Nobody may tune on this output. */
    @Test
    void itSaysNothingAboutMoney() throws Exception {
        run();
        assertThat(text().toLowerCase()).doesNotContain("p&l", "pnl", "win rate", " won", " lost", "usd", "r-multiple", "average r");
        assertThat(text()).doesNotContain("6.64", "6.30", "7.32", "6.62", "6.50", "5.00");
    }

    @Test
    void aStockTheProgramMissesIsListedWithItsReason() throws Exception {
        for (LocalDate d : MadeUpQuarter.botDays().subList(0, 2)) q.details(d, "GAPR", "ETF", "XNAS", "0000000001");
        var o = run();
        assertThat(o.checks()).containsEntry("found", FAIL);   // 5 of 7 is 71%
        assertThat(text()).contains("Found: 5 of 7", "2026-12-22 GAPR: not ordinary shares (ETF)", "2026-12-23 GAPR");
        q.details(MadeUpQuarter.botDays().getFirst(), "GAPR", "CS", "XNAS", "0000000001");
        assertThat(run().checks()).containsEntry("found", PASS);   // 6 of 7 is 86%
    }

    @Test
    void fewerThanFiveDaysOfTheBotIsNoVerdict() throws Exception {
        for (LocalDate d : MadeUpQuarter.botDays().subList(0, 3)) Files.delete(q.bot.resolve("scans/" + d + ".csv"));
        assertThat(run().checks()).containsEntry("found", NOT_YET);
    }

    @Test
    void otherPricesAreNoticed() throws Exception {
        var h = new BarHistory(q.bot.resolve("history"), PriceFolder.NY);
        for (LocalDate d : MadeUpQuarter.botDays()) {
            List<Candle> b = new ArrayList<>(MadeUpQuarter.day(d));
            for (int k = b.size() - 10; k < b.size(); k++) b.set(k, bar(b.get(k).start(), "7.00", "7.05", "6.95", "7.02", 10_000));   // 10 of 150 closes, 2 cents off
            h.save(d, "GAPR", b);
        }
        assertThat(run().checks()).as(text()).containsEntry("same prices", FAIL).containsEntry("same trades", PASS);
        for (LocalDate d : MadeUpQuarter.botDays()) {
            List<Candle> b = new ArrayList<>(MadeUpQuarter.day(d));
            for (int k = b.size() - 10; k < b.size(); k++) b.set(k, bar(b.get(k).start(), "7.00", "7.05", "6.95", "7.01", 10_000));   // 1 cent is fine
            h.save(d, "GAPR", b);
        }
        assertThat(run().checks()).containsEntry("same prices", PASS);
    }

    /** Night minutes on the bot's side don't count; a tenth more premarket shares on one day of seven does. */
    @Test
    void theSharesBeforeTheOpenAreCompared() throws Exception {
        var h = new BarHistory(q.bot.resolve("history"), PriceFolder.NY);
        LocalDate d = MadeUpQuarter.botDays().getFirst();
        List<Candle> b = new ArrayList<>(MadeUpQuarter.day(d));
        b.addFirst(bar(at(d, 1, 0), "5", "9", "5", "5", 9_000_000));
        h.save(d, "GAPR", b);
        assertThat(run().checks()).containsEntry("same prices", PASS);
        b.add(1, bar(at(d, 4, 0), "5.5", "5.5", "5.5", "5.5", 70_000));   // 670,000 against 600,000
        h.save(d, "GAPR", b);
        assertThat(run().checks()).as(text()).containsEntry("same prices", FAIL);
    }

    @Test
    void aStockOnlyTheFullMonthHasIsNoticed() throws Exception {
        // BUSY rises 40% before the open, but its day's high in the table says otherwise: the shortcut would lose it.
        var p = MadeUpQuarter.page();
        for (LocalDate d : Tables.tradingDays(CodeCheck.NO_SHORTCUT)) {
            MadeUpQuarter.minutes(p, List.of(bar(at(d, 8, 0), "7", "7.05", "7", "7", 700_000), bar(at(d, 9, 30), "7", "7.05", "7", "7", 9_000)));
            q.details(d, "BUSY", "CS", "XNAS", "");
        }
        q.save("minutes/2026-11/BUSY", p);
        var o = run();
        assertThat(o.checks()).as(text()).containsEntry("same picks", FAIL).containsEntry("found", PASS);
    }

    @Test
    void vanishedCompaniesWithoutTheirLastDayDontCount() throws Exception {
        q.save("minutes/2026-10/VA", MadeUpQuarter.page());
        assertThat(run().checks()).containsEntry("vanished", FAIL);
        assertThat(text()).contains("19 of 20");
        Files.delete(q.prices.resolve("tickers/delisted.json.gz"));
        assertThat(run().checks()).containsEntry("vanished", NOT_YET);
    }

    /** With prices changed for later splits the morning of the split shows no jump. */
    @Test
    void changedPricesAreNoticed() throws Exception {
        q.tables.forEach((d, rows) -> rows.replaceAll(r -> r[0].equals("SPC") ? new String[]{"SPC", "5.10", "5.20", "5.00", "1000"} : r));
        q.saveTables();
        assertThat(run().checks()).containsEntry("splits", FAIL);
        assertThat(text()).contains("not: 2026-10-15 SPC");
    }

    @Test
    void somethingMissingIsNeverAVerdict() throws Exception {
        Files.delete(q.prices.resolve("grouped/2026-12-30.json.gz"));
        assertThat(run().overall()).isEqualTo(NOT_YET);
        q.saveTables();
        Files.delete(q.prices.resolve("minutes/2026-11/BUSY.json.gz"));
        assertThat(run().overall()).isEqualTo(NOT_YET);
        assertThat(text()).contains("minutes of 1 stocks in 2026-11");
        q.save("minutes/2026-10/VA", MadeUpQuarter.page());   // would be a fail, but the prices aren't complete
        assertThat(run().checks().values()).containsOnly(NOT_YET);
    }

    /** Amendment 3: six symbols that aren't company shares have no minutes, and need none. Everything else stays as it was. */
    @Test
    void theSixOfAmendmentThreeNeedNoMinutes() throws Exception {
        run();
        List<String> before = List.copyOf(said);
        LocalDate nov = LocalDate.parse("2026-11-17"), dec = LocalDate.parse("2026-12-24");
        for (String t : List.of("IQEE", "IQEI")) q.tables.get(nov).add(new String[]{t, "25.10", "25.40", "25.20", "900000"});
        for (String t : List.of("ATEST", "MTEST", "NTEST", "PTEST")) {
            q.tables.get(dec.minusDays(1)).add(new String[]{t, "10", "10", "10", "1000"});      // it needs yesterday's close to count as risen
            q.tables.get(dec).add(new String[]{t, "10", "20", "10", "900000"});
        }
        q.saveTables();
        assertThat(run().overall()).as(text()).isEqualTo(PASS);
        assertThat(text()).contains("No minutes, and none needed (amendment 3): IQEE, IQEI in 2026-11", "ATEST, MTEST, NTEST, PTEST in 2026-12").doesNotContain("Missing:");
        said.removeIf(l -> l.contains("amendment 3"));
        assertThat(said).isEqualTo(before);
    }

    /** Only these six, and only in the month in which they were missing. */
    @Test
    void anyOtherMissingFileStillBlocks() throws Exception {
        LocalDate nov = LocalDate.parse("2026-11-17"), dec = LocalDate.parse("2026-12-24"), oct = LocalDate.parse("2026-10-20");
        for (var e : java.util.Map.of("IQES", nov, "NTEST", nov, "IQEE", dec, "PTEST", oct).entrySet()) {
            String[] row = {e.getKey(), "10", "20", "10", "900000"}, yesterday = {e.getKey(), "10", "10", "10", "1000"};
            q.tables.get(e.getValue().minusDays(1)).add(yesterday);
            q.tables.get(e.getValue()).add(row);
            q.saveTables();
            assertThat(run().checks().values()).as(e.toString()).containsOnly(NOT_YET);
            assertThat(text()).contains("Missing: minutes of 1 stocks in " + YearMonth.from(e.getValue()));
            q.tables.get(e.getValue()).remove(row);
            q.tables.get(e.getValue().minusDays(1)).remove(yesterday);
        }
    }

    @Test
    void missingFactsAreAskedFor() throws Exception {
        LocalDate d = LocalDate.parse("2026-11-05");
        Files.delete(q.prices.resolve("details/2026-11-05/GAPR.json.gz"));
        var o = run();
        assertThat(o.wanted()).containsExactly("2026-11-05,GAPR");
        assertThat(o.overall()).isEqualTo(NOT_YET);
        q.details(d, "GAPR", "CS", "XNAS", "0000000009");   // a company whose filings we don't have yet
        assertThat(run().wanted()).containsExactly("2026-11-05,GAPR");
        for (LocalDate b : MadeUpQuarter.botDays()) Files.delete(q.prices.resolve("details/" + b + "/GAPR.json.gz"));
        assertThat(run().checks()).as("not found, but only because its facts are missing").containsEntry("found", NOT_YET);
    }

    /** Since 6 December Massive has night minutes too. They count nowhere. */
    @Test
    void nightMinutesInThePricesAreLeftOut() throws Exception {
        var p = MadeUpQuarter.page();
        for (LocalDate d : Tables.tradingDays(YearMonth.of(2026, 12))) {
            MadeUpQuarter.minutes(p, List.of(bar(at(d.minusDays(1), 21, 0), "5", "9", "5", "9", 9_000_000), bar(at(d, 3, 59), "9", "9.5", "9", "9", 9_000_000)));
            MadeUpQuarter.minutes(p, MadeUpQuarter.day(d));
        }
        q.save("minutes/2026-12/GAPR", p);
        assertThat(run().overall()).as(text()).isEqualTo(PASS);
    }

    @Test
    void theCommandWritesWhatIsStillNeededAndNeverTouchesThePrices() throws Exception {
        Path w = Files.createDirectories(dir.resolve("wanted"));
        assertThat(Main.run(new String[]{"check"}, java.util.Map.of(), q.prices, q.bot, w)).isZero();
        assertThat(Files.readString(w.resolve("stocks.csv"))).isEmpty();
        Files.delete(q.prices.resolve("details/2026-11-05/GAPR.json.gz"));
        Main.run(new String[]{"check"}, java.util.Map.of(), q.prices, q.bot, w);
        assertThat(Files.readString(w.resolve("stocks.csv"))).isEqualTo("2026-11-05,GAPR\n");
        assertThat(Main.run(new String[]{}, java.util.Map.of(), q.prices, q.bot, w)).isEqualTo(2);
    }

    /** The comparison itself must be able to fail, and it names what differs without a number. */
    @Test
    void everyDifferenceHasAName() {
        Instrument a = new Instrument("GAPR", "SMART", "NASDAQ", "USD");
        var t = at(LocalDate.parse("2026-12-22"), 9, 32);
        var one = order(a, 100, "6.64", "6.30", "7.32");
        assertThat(CodeCheck.differences(List.of(new Backtester.DayReplay(one, t, null, 1, 0)), List.of(new PastDay.Order(t, one, null)))).isEmpty();
        assertThat(CodeCheck.differences(List.of(new Backtester.DayReplay(one, t, null, 1, 0)), List.of())).containsExactly("the number of orders");
        var trade = new nz.co.ksktech.trader.backtest.SimTrade(LocalDate.parse("2026-12-22"), "GAPR", 100, t, BigDecimal.ONE, t, BigDecimal.TEN, "target", BigDecimal.ONE, BigDecimal.TEN);
        var other = new PastDay.Order(t.plusSeconds(60), order(new Instrument("X", "SMART", "NYSE", "USD"), 99, "6.65", "6.31", "7.33"), trade);
        assertThat(CodeCheck.differences(List.of(new Backtester.DayReplay(one, t, null, 1, 0)), List.of(other)))
                .containsExactly("the stock", "the signal's time", "the number of shares", "the entry", "the stop", "the target", "the fill or the exit");
    }

    private static BracketOrder order(Instrument i, long n, String e, String s, String t) {
        return new BracketOrder(i, n, new BigDecimal(e), new BigDecimal(s), new BigDecimal(t));
    }

    @Test
    void whatTheBotWatchedAtEachScan() {
        ScanLog log = new ScanLog(dir.resolve("s"), PriceFolder.NY);
        LocalDate d = LocalDate.parse("2026-12-22");
        log.append(at(d, 9, 31).plusSeconds(16), "trading", List.of(new ScanLog.Row(0, "A", "NYSE", "USD", "COMMON", "watched"), new ScanLog.Row(1, "B", "NYSE", "USD", "ETF", "dropped: not ordinary shares")));
        log.append(at(d, 9, 36).plusSeconds(15), "trading", List.of(new ScanLog.Row(0, "B", "NYSE", "USD", "", "dropped: x")));
        log.append(at(d, 16, 15), "movers", List.of(new ScanLog.Row(0, "C", "NYSE", "USD", "", "watched")));
        assertThat(log.watchedAt(d)).hasToString("{09:31:16=[A], 09:36:15=[]}");
        assertThat(log.watchedAt(d.plusDays(1))).isEmpty();
        assertThat(YearMonth.from(d)).isEqualTo(YearMonth.of(2026, 12));
    }
}
