package nz.co.ksktech.trader.journal;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.engine.TradingEngine;
import nz.co.ksktech.trader.history.WeeklyReport;
import nz.co.ksktech.trader.reconcile.ReconcileLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The real records of 24 and 28 December 2026 and the two corrections to them. */
class CorrectionsTest {
    static final ZoneId NY = ZoneId.of("America/New_York");
    static final LocalDate THU = LocalDate.of(2026, 12, 24);
    static final String HEAD = "written,kind,day,symbol,was,is,reason\n",
            RESULT = "2026-12-30,RESULT,2026-12-24,,-90.00,-59.94,the day's result was in the account's currency, not USD\n", EHGO = "2026-12-30,UNVERIFIED,2026-12-28,EHGO,,,sold above the day's highest saved price\n";
    static final String RECORDS = """
            {"time":"2026-12-24T14:31:15Z","type":"ENTRY_SUBMITTED","symbol":"RGP","quantity":461,"price":2.83,"stop":2.71,"target":3.07,"detail":"corr 1 | SMALLCAP RGP: up 39.1%"}
            {"time":"2026-12-24T14:31:36Z","type":"ENTRY_FILLED","symbol":"RGP","quantity":461,"price":2.83,"detail":"order 1"}
            {"time":"2026-12-24T14:50:50Z","type":"EXITED","symbol":"RGP","quantity":461,"price":2.71,"pnl":-59.94,"detail":"stop-loss order 3"}
            {"time":"2026-12-24T21:10:00Z","type":"DAY_SUMMARY","pnl":-90.00,"detail":"entries 1"}
            {"time":"2026-12-28T14:35:15Z","type":"ENTRY_SUBMITTED","symbol":"EHGO","quantity":193,"price":4.85,"stop":4.55,"target":5.45,"detail":"corr 2 | SMALLCAP EHGO: up 40.0%"}
            {"time":"2026-12-28T14:40:15Z","type":"ENTRY_FILLED","symbol":"EHGO","quantity":75,"price":4.85,"detail":"order 1, partial, rest cancelled"}
            {"time":"2026-12-28T14:40:15.5Z","type":"EXITED","symbol":"EHGO","quantity":75,"price":5.45,"pnl":43.00,"detail":"take-profit order 2, partial, rest cancelled"}
            {"time":"2026-12-28T21:10:00Z","type":"DAY_SUMMARY","pnl":42.99,"detail":"entries 1"}
            """;
    static final String ROWS = """
            date,strategy,verdict,bt_symbol,bt_qty,bt_sent,bt_entry,bt_exit,bt_reason,bt_pnl,paper_symbol,paper_qty,paper_sent,paper_fill,paper_exit,paper_outcome,paper_pnl,notes
            2026-12-24,smallcap,MATCH,RGP,461,09:31,2.81,2.70,stop,-55.33,RGP,461,09:31,2.83,2.71,stop,-90.00,"x"
            2026-12-28,smallcap,MATCH,EHGO,193,09:35,4.802,4.54,stop,-52.57,EHGO,193,09:35,4.85,5.45,target,42.99,"x"
            """;
    @TempDir Path dir;

    TradeJournal journal() throws Exception {
        if (!Files.exists(dir.resolve("journal.jsonl"))) Files.writeString(dir.resolve("journal.jsonl"), RECORDS);
        return new TradeJournal(dir.resolve("journal.jsonl"), NY);
    }

    void correct(String... lines) throws Exception { Files.writeString(dir.resolve("corrections.csv"), HEAD + String.join("", lines)); }

    WeeklyReport.Report week(LocalDate d) throws Exception {
        Files.writeString(dir.resolve("r.csv"), ROWS);
        return WeeklyReport.build(d, journal().readAll(), journal().corrections(), dir.resolve("r.csv"), "smallcap", null, null, new java.math.BigDecimal("160"), NY);
    }

    @Test void withoutACorrectionEverythingStays() throws Exception {
        assertThat(week(THU).realised()).isEqualByComparingTo("-90.00");
        assertThat(journal().corrected()).isEqualTo(journal().readAll());
    }

    @Test void theWeekAndTheComparisonShowTheRightFigure() throws Exception {
        correct(RESULT, EHGO);
        var w = week(THU);
        assertThat(w.realised()).isEqualByComparingTo("-59.94").isEqualByComparingTo(w.estimated());
        assertThat(w.paperPnl()).isEqualByComparingTo("-59.94");
        assertThat(w.text()).contains("P&L: -59.94 USD", "Weekly loss limit: the bot counts -90.00 of -160 USD. That is a cautious count with the old figure, not a loss: the result is -59.94 USD.", "Corrected: 2026-12-24 was -90.00, is -59.94 USD (the day's result was in the account's currency, not USD).").doesNotContain("Not verified");
        assertThat(week(LocalDate.of(2026, 12, 28)).text()).contains("+42.99 USD", "Not verified: EHGO on 2026-12-28 (+43.00 USD)").doesNotContain("Corrected");
        Files.writeString(dir.resolve("r.csv"), ROWS);
        assertThat(new ReconcileLog(dir.resolve("r.csv"), NY).totals("smallcap", journal().corrections()).paper()).isEqualByComparingTo("-16.95");
        assertThat(new ReconcileLog(dir.resolve("r.csv"), NY).totals("smallcap").paper()).isEqualByComparingTo("-47.01");
        assertThat(Files.readString(dir.resolve("r.csv"))).isEqualTo(ROWS);
        assertThat(Files.readString(dir.resolve("journal.jsonl"))).isEqualTo(RECORDS);
    }

    @Test void aCorrectionNeverGivesTheBotMoreRoom() throws Exception {
        Instant thursday = Instant.parse("2026-12-24T21:30:00Z");
        correct(RESULT);
        assertThat(journal().weekRealised(thursday)).isEqualByComparingTo("-90.00");             // the smaller loss doesn't count for the limit
        correct("2026-12-30,RESULT,2026-12-24,,-90.00,-150.00,bigger\n");
        assertThat(journal().weekRealised(thursday)).isEqualByComparingTo("-150.00");             // a bigger one does
        assertThat(journal().weekRealised(Instant.parse("2026-12-28T21:30:00Z"))).isEqualByComparingTo("42.99");
        assertThat(journal().realisedOn(THU)).isEqualByComparingTo("-59.94");                     // the daily stop uses the trades themselves, never the summary
    }

    @Test void onlyTheFigureItNamesIsReplaced() throws Exception {
        correct("2026-12-30,RESULT,2026-12-24,,-111.00,-59.94,wrong figure\n");
        assertThat(week(THU).realised()).isEqualByComparingTo("-90.00");
        correct(RESULT, RESULT);                                                                   // twice is as good as once
        assertThat(week(THU).realised()).isEqualByComparingTo("-59.94");
        correct(RESULT, "2026-12-31,RESULT,2026-12-24,,-59.94,-60.00,later\n");
        assertThat(week(THU).realised()).isEqualByComparingTo("-60.00");
    }

    @Test void anUnreadableCorrectionIsAnError() throws Exception {
        for (String bad : List.of("2026-12-30,RESULT,2026-12-24,,-90.00,,x\n", "2026-12-30,UNVERIFIED,2026-12-28,,,,x\n", "2026-12-30,RESULT\n", "2026-12-30,OTHER,2026-12-24,,1,2,x\n")) {
            correct(bad);
            assertThatThrownBy(() -> journal().corrections()).as(bad).hasMessageContaining("can't read");
            assertThat(journal().weekRealised(Instant.parse("2026-12-24T21:30:00Z"))).isEqualByComparingTo("-90.00");   // the bot itself goes on
        }
    }

    /** Through the bot itself: the weekly summary writes the corrected week once, and names the unverified trade. */
    @Test void theBotsOwnSummary() throws Exception {
        journal();
        Files.createDirectories(dir.resolve("reconcile"));
        Files.writeString(dir.resolve("reconcile/reconcile.csv"), ROWS);
        Files.createDirectories(dir.resolve("weekly"));
        Files.writeString(dir.resolve("weekly/2026-12-21.txt"), "the old text\n");
        correct(RESULT, EHGO);
        List<String> sent = new ArrayList<>();
        SimulatedBroker broker = new SimulatedBroker();
        broker.connect();
        var engine = new TradingEngine(TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap"), broker, sent::add,
                Clock.fixed(Instant.parse("2026-12-31T21:40:00Z"), ZoneOffset.UTC));
        engine.weeklySummary();
        engine.weeklySummary();
        assertThat(Files.readString(dir.resolve("weekly/2026-12-21-corrected.txt"))).contains("P&L: -59.94 USD", "Corrected: 2026-12-24");
        assertThat(Files.readString(dir.resolve("weekly/2026-12-21.txt"))).isEqualTo("the old text\n");
        assertThat(sent).anyMatch(s -> s.contains("Not verified: EHGO on 2026-12-28"));
        assertThat(sent).anyMatch(s -> s.contains("Not verified: 1 paper trade, +43.00. The paper lines contain it; without: -59.94 as written down."));
        assertThat(sent).noneMatch(s -> s.contains("failed"));
        assertThat(broker.orders()).isEmpty();
    }

    /** All the weekly reports together, with the corrections and the real-size report switched on: each reads the same corrections, and none stops another. */
    @Test void everyWeeklyReportWithTheCorrections() throws Exception {
        journal();
        correct(RESULT, EHGO);
        List<String> sent = new ArrayList<>();
        SimulatedBroker broker = new SimulatedBroker();
        broker.connect();
        new TradingEngine(TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap", "trader.real-size.start-usd", "8000", "trader.real-size.risk-pct", "0.5", "trader.real-size.start-day", "2026-12-24"), broker, sent::add,
                Clock.fixed(Instant.parse("2026-12-31T21:40:00Z"), ZoneOffset.UTC)).weeklySummary();
        assertThat(sent).noneMatch(s -> s.contains("failed"));
        String realSize = Files.readString(dir.resolve("weekly/2026-12-28-real-size.txt"));
        assertThat(sent).anyMatch(s -> realSize.startsWith(s));
        assertThat(realSize).contains("Account now: ", "Without the trades not verified: ");
        assertThat(Files.readString(dir.resolve("weekly/2026-12-28.txt"))).contains("Not verified: EHGO on 2026-12-28 (+43.00 USD)");
        assertThat(Files.readString(dir.resolve("weekly/2026-12-28-worse-fills.txt"))).contains("Not verified: 1 paper trade, +43.00");
        assertThat(Files.readString(dir.resolve("weekly/2026-12-21-corrected.txt"))).contains("P&L: -59.94 USD");
        assertThat(broker.orders()).isEmpty();
    }
}
