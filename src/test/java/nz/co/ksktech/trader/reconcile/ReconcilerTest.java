package nz.co.ksktech.trader.reconcile;

import nz.co.ksktech.trader.backtest.Backtester;
import nz.co.ksktech.trader.backtest.SimTrade;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.journal.JournalEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.reconcile.ReplayFixture.GAPR;
import static org.assertj.core.api.Assertions.assertThat;

class ReconcilerTest {

    @TempDir
    Path dir;

    private final Reconciler reconciler = new Reconciler(ET);
    private final BracketOrder order = new BracketOrder(GAPR, 40, new BigDecimal("6.64"), new BigDecimal("6.30"),
            new BigDecimal("7.32"));
    private final SimTrade simTrade = new SimTrade(DAY, "GAPR", 40, at(DAY, 9, 32), new BigDecimal("6.62"),
            at(DAY, 9, 33), new BigDecimal("7.32"), "target", new BigDecimal("2.00"), new BigDecimal("26.00"));
    private final Backtester.DayReplay btTrade = new Backtester.DayReplay(order, at(DAY, 9, 32).plusSeconds(15),
            simTrade, 1, 0);
    private final Backtester.DayReplay btNone = new Backtester.DayReplay(null, null, null, 0, 0);

    private static JournalEvent ev(int h, int m, JournalEvent.Type type, String symbol, Long qty, String price,
                                   String pnl, String detail) {
        return new JournalEvent(at(DAY, h, m), type, symbol, qty, price == null ? null : new BigDecimal(price),
                type == JournalEvent.Type.ENTRY_SUBMITTED ? new BigDecimal("6.30") : null,
                type == JournalEvent.Type.ENTRY_SUBMITTED ? new BigDecimal("7.32") : null,
                pnl == null ? null : new BigDecimal(pnl), detail);
    }

    private List<JournalEvent> paperTrade(String fill, String exitDetail, String exitPrice, String pnl) {
        List<JournalEvent> j = new ArrayList<>();
        j.add(ev(9, 32, JournalEvent.Type.ENTRY_SUBMITTED, "GAPR", 40L, "6.64", null, "corr x"));
        if (fill != null) j.add(ev(9, 32, JournalEvent.Type.ENTRY_FILLED, "GAPR", 40L, fill, null, ""));
        if (exitDetail != null) j.add(ev(9, 33, JournalEvent.Type.EXITED, "GAPR", 40L, exitPrice, pnl, exitDetail));
        return j;
    }

    @Test
    void journalIsReadIntoTrades() {
        List<JournalEvent> j = paperTrade("6.64", "take-profit order 43", "7.32", "25.20");
        j.add(ev(9, 0, JournalEvent.Type.ENTRY_REJECTED, "ABCD", null, null, null, "position too large"));
        j.add(ev(16, 10, JournalEvent.Type.DAY_SUMMARY, null, null, null, "24.90", "entries 1"));
        j.add(new JournalEvent(at(DAY.minusDays(1), 9, 40), JournalEvent.Type.ENTRY_SUBMITTED, "OLD", 1L,
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, null, ""));  // another day: ignored
        PaperDay p = PaperDay.from(j, DAY, ET);
        assertThat(p.trades()).hasSize(1);
        var t = p.trades().getFirst();
        assertThat(t.fillPrice()).isEqualByComparingTo("6.64");
        assertThat(t.outcome()).isEqualTo("target");
        assertThat(t.estimatedPnl()).isEqualByComparingTo("25.20");
        assertThat(p.realised()).isEqualByComparingTo("24.90");
        assertThat(p.skipped()).containsExactly("ABCD: position too large");
    }

    @Test
    void flattenAndExpiryAreRecognised() {
        List<JournalEvent> j = paperTrade("6.64", null, null, null);
        j.add(JournalEvent.of(at(DAY, 15, 50), JournalEvent.Type.FLATTENED, "[GAPR 40]"));
        assertThat(PaperDay.from(j, DAY, ET).trades().getFirst().outcome()).isEqualTo("close");

        List<JournalEvent> k = paperTrade(null, null, null, null);
        k.add(ev(9, 37, JournalEvent.Type.ENTRY_EXPIRED, "GAPR", null, null, null, "order 41"));
        assertThat(PaperDay.from(k, DAY, ET).trades().getFirst().outcome()).isEqualTo("not filled");
    }

    @Test
    void sameTradeIsAMatchAndSlippageIsReported() {
        List<JournalEvent> j = paperTrade("6.66", "take-profit order 43", "7.32", "24.40");
        j.add(ev(16, 10, JournalEvent.Type.DAY_SUMMARY, null, null, null, "24.10", ""));
        var r = reconciler.compare("smallcap", btTrade, PaperDay.from(j, DAY, ET));
        assertThat(r.verdict()).isEqualTo(Reconciler.Verdict.MATCH);
        assertThat(r.paperPnl()).isEqualByComparingTo("24.10");  // IBKR's figure wins over the estimate
        assertThat(r.notes()).anyMatch(n -> n.contains("entry 6.66 vs backtest 6.62 (paid 0.04 a share)"));
        String msg = reconciler.message(r, new Reconciler.Totals(1, 1, new BigDecimal("26.00"), new BigDecimal("24.10")));
        assertThat(msg).contains("OK, same trade", "gap -1.90", "So far (1 days): 1 agree, 0 differ");
    }

    @Test
    void verdictsForEachMismatch() {
        PaperDay none = PaperDay.from(List.of(), DAY, ET);
        assertThat(reconciler.compare("orb", btNone, none).verdict()).isEqualTo(Reconciler.Verdict.BOTH_NO_TRADE);
        assertThat(reconciler.compare("orb", btTrade, none).verdict()).isEqualTo(Reconciler.Verdict.BACKTEST_ONLY);
        PaperDay traded = PaperDay.from(paperTrade("6.64", "stop-loss order 44", "6.30", "-15.60"), DAY, ET);
        assertThat(reconciler.compare("orb", btNone, traded).verdict()).isEqualTo(Reconciler.Verdict.PAPER_ONLY);
        PaperDay unfilled = PaperDay.from(paperTrade(null, null, null, null), DAY, ET);
        assertThat(reconciler.compare("orb", btTrade, unfilled).verdict()).isEqualTo(Reconciler.Verdict.FILL_DIFFERS);
        var other = new Backtester.DayReplay(new BracketOrder(
                new nz.co.ksktech.trader.core.Instrument("ZZZZ", "SMART", "NYSE", "USD"), 10, BigDecimal.TEN,
                BigDecimal.ONE, new BigDecimal("20")), at(DAY, 9, 40), null, 1, 0);
        assertThat(reconciler.compare("orb", other, traded).verdict()).isEqualTo(Reconciler.Verdict.DIFFERENT_TRADE);
        var r = reconciler.compare("orb", btTrade, traded);
        assertThat(r.verdict()).isEqualTo(Reconciler.Verdict.MATCH);
        assertThat(r.notes()).anyMatch(n -> n.contains("exit: paper stop, backtest target"));
    }

    @Test
    void logKeepsOneRowPerDayAndAddsUpTotals() throws Exception {
        ReconcileLog log = new ReconcileLog(dir.resolve("reconcile").resolve("reconcile.csv"), ET);
        PaperDay none = PaperDay.from(List.of(), DAY, ET);
        log.save(reconciler.compare("smallcap", btTrade, none));
        log.save(reconciler.compare("smallcap", btTrade, none));  // run again: replaces the row
        PaperDay nextDay = PaperDay.from(List.of(), DAY.plusDays(1), ET);
        log.save(reconciler.compare("smallcap", btNone, nextDay));
        log.save(reconciler.compare("orb", btNone, nextDay));

        List<String> lines = Files.readAllLines(dir.resolve("reconcile").resolve("reconcile.csv"));
        assertThat(lines).hasSize(4);
        assertThat(lines.getFirst()).isEqualTo(ReconcileLog.HEADER);
        var totals = log.totals("smallcap");
        assertThat(totals.days()).isEqualTo(2);
        assertThat(totals.agree()).isEqualTo(1);
        assertThat(totals.backtest()).isEqualByComparingTo("26.00");
        assertThat(totals.paper()).isEqualByComparingTo("0");
    }

    @Test
    void candidateLogGivesTheWatchedStocksInOrder() throws Exception {
        Path d = dir.resolve("smallcap");
        Files.createDirectories(d);
        Files.writeString(d.resolve(DAY + ".csv"), """
                time_ny,symbol,exchange,last,gap_pct,premarket_volume,premarket_high,decision
                09:31:15,GAPR,NASDAQ,6.45,29.0,600000,6.50,"watching: a, b"
                09:31:15,BIGM,NYSE,3.10,40.0,900000,3.20,"watching"
                09:32:15,GAPR,NASDAQ,6.60,32.0,600000,6.50,"SIGNAL"
                """);
        var w = ReconcileLog.watched(d, DAY);
        assertThat(w).extracting(x -> x.instrument().symbol()).containsExactly("GAPR", "BIGM");
        assertThat(w.get(1).instrument().primaryExchange()).isEqualTo("NYSE");
        assertThat(w.get(0).firstSeen()).isEqualTo(java.time.LocalTime.of(9, 31, 15));
        assertThat(ReconcileLog.watched(d, DAY.plusDays(1))).isEmpty();
    }
}
