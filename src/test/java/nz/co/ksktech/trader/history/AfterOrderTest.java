package nz.co.ksktech.trader.history;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.backtest.Backtester;
import nz.co.ksktech.trader.backtest.LaterFills;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.journal.JournalEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class AfterOrderTest {
    static final Duration WAITS = Duration.ofMinutes(5);
    final LaterFills bt = new LaterFills(TestSupport.config("trader.strategy.kind", "smallcap"), Backtester.Costs.standard(), LaterFills.Source.EVERY_MINUTE);
    @TempDir Path dir;

    static BigDecimal n(String s) { return new BigDecimal(s); }

    /** Limit 6.64, stop 6.22, target 7.32; signal at 09:32. */
    static VirtualLog.Row row(String seen, String pnl) {
        return new VirtualLog.Row(DAY, "GAPR", LocalTime.of(9, 32), n("6.22"), n("7.32"), 38, pnl == null ? null : "target", pnl == null ? null : n("2"), pnl == null ? null : n(pnl), LocalTime.parse(seen), n("6.64"));
    }

    /** One bar a minute from 09:32: open, high, low, close; the last one goes on until the close. */
    static List<Candle> bars(String... ohlc) {
        List<Candle> out = new ArrayList<>();
        int i = 0;
        for (Instant t = at(DAY, 9, 32); t.isBefore(at(DAY, 16, 0)); t = t.plusSeconds(60)) {
            String[] b = ohlc[Math.min(i++, ohlc.length - 1)].split(" ");
            out.add(bar(t, b[0], b[1], b[2], b[3], 1000));
        }
        return out;
    }

    AfterOrder.Result check(String seen, List<Candle> bars) { return AfterOrder.check(AfterOrder.virtual(List.of(row(seen, "24.60")), ET).getFirst(), bars, bt, WAITS); }

    @Test void aPriceFromBeforeTheOrderIsNoFill() {
        for (String seen : List.of("09:31:15", "09:32:45")) {
            var r = check(seen, bars("6.62 6.90 6.62 6.85", "7.00 7.40 6.95 7.00"));
            assertThat(r.trade()).as(seen).isNull();
            assertThat(r.leftOutTouched()).as(seen).isTrue();                                     // it may have been there after :15 too: counted, not guessed
        }
        assertThat(check("09:31:15", bars("6.70 6.90 6.66 6.85", "7.00 7.40 6.95 7.00")).leftOutTouched()).isFalse();
    }

    @Test void theFirstWholeMinuteCountsAndTheOneInWhichItExpiresDoesNot() {
        assertThat(check("09:31:15", bars("6.70 6.90 6.66 6.85", "6.60 6.70 6.50 6.65", "7.00 7.40 6.95 7.00")).trade()).satisfies(t -> {
            assertThat(t.entryTime()).isEqualTo(at(DAY, 9, 33));
            assertThat(t.entryPrice()).isEqualByComparingTo("6.60");
            assertThat(t.exitReason()).isEqualTo("target");
        });
        String above = "7.00 7.10 6.95 7.00";
        assertThat(check("09:31:15", bars(above, above, above, above, "6.60 6.70 6.50 6.65", above)).trade().entryTime()).isEqualTo(at(DAY, 9, 36));      // the last whole minute
        var late = check("09:31:15", bars(above, above, above, above, above, "6.60 6.70 6.50 6.65", above));                                             // 09:37, and it expires at 09:37:15
        assertThat(late.trade()).isNull();
        assertThat(late.leftOutTouched()).isTrue();
    }

    @Test void theOrdersReallySent() {
        List<JournalEvent> j = List.of(e(9, 35, 17, JournalEvent.Type.ENTRY_SUBMITTED, 193, "4.85", null, "corr 1 | SMALLCAP EHGO: up"), e(9, 40, 15, JournalEvent.Type.ENTRY_FILLED, 75, "4.85", null, "order 1, partial"),
                e(9, 40, 15, JournalEvent.Type.EXITED, 75, "5.45", "43.00", "take-profit order 2"));
        assertThat(AfterOrder.paper(j, ET)).singleElement().satisfies(s -> {
            assertThat(s.at()).isEqualTo(at(DAY, 9, 35).plusSeconds(17));
            assertThat(s.order().quantity()).isEqualTo(75);                                        // filled, not the 193 asked for
            assertThat(s.before()).isEqualByComparingTo("43.00");
        });
        assertThat(AfterOrder.paper(j.subList(0, 2), ET)).isEmpty();                              // still open
    }

    static JournalEvent e(int h, int m, int s, JournalEvent.Type t, long q, String price, String pnl, String detail) {
        return new JournalEvent(at(DAY, h, m).plusSeconds(s), t, "EHGO", q, n(price), n("4.55"), n("5.45"), pnl == null ? null : n(pnl), detail);
    }

    @Test void theReportKeepsBothSeriesApart() {
        BarHistory h = new BarHistory(dir, ET);
        h.save(DAY, "GAPR", bars("6.62 6.90 6.62 6.85", "7.00 7.40 6.95 7.00"));
        assertThat(AfterOrder.report(List.of(row("09:31:15", "24.60")), List.of(), h, bt, WAITS, ET)).contains("Virtual trades: 1 orders with saved prices\n  the old replay: 1 filled, +24.60\n  after the order only: 0 filled, 0.00",
                "touched the limit: 1 of 1", "a second series; the old one stays");
        assertThat(AfterOrder.report(List.of(row("09:31:15", "24.60")), List.of(), new BarHistory(dir.resolve("none"), ET), bt, WAITS, ET)).contains("0 orders with saved prices, 1 without");
        assertThat(Files.exists(dir)).isTrue();
    }

    // ---- from the second review of 29 December ----

    static List<Candle> with(List<Candle> l, int minute, String ohlc, long volume) {
        List<Candle> out = new ArrayList<>(l);
        String[] b = ohlc.split(" ");
        out.set(minute, bar(l.get(minute).start(), b[0], b[1], b[2], b[3], volume));
        return out;
    }

    /** The whole minute after the order lies below the stop: bought at 4.20, and the stop can't sell at 4.54, a price that wasn't there. */
    @Test void aGapBelowTheStopIsNoProfit() {
        var s = new AfterOrder.Sent(DAY, new nz.co.ksktech.trader.core.BracketOrder(new nz.co.ksktech.trader.core.Instrument("X", "SMART", "NASDAQ", "USD"), 100, n("4.85"), n("4.55"), n("5.45")), at(DAY, 9, 32).plusSeconds(15), null);
        var t = AfterOrder.check(s, bars("5.00 5.10 4.95 5.00", "4.20 4.30 4.10 4.15"), bt, WAITS).trade();
        assertThat(t.entryPrice()).isEqualByComparingTo("4.20");
        assertThat(t.exitReason()).isEqualTo("stop");
        assertThat(t.exitPrice()).isLessThanOrEqualTo(n("4.20"));
        assertThat(t.pnl()).isNegative();
    }

    @Test void anOrdinaryStopAndAGapLater() {
        assertThat(check("09:31:15", bars("6.70 6.90 6.66 6.85", "6.60 6.70 6.10 6.20", "6.20 6.30 6.10 6.20")).trade().exitPrice()).isEqualByComparingTo("6.21");    // 6.22 less 0.05%
        assertThat(check("09:31:15", bars("6.70 6.90 6.66 6.85", "6.60 6.70 6.50 6.65", "5.80 5.90 5.70 5.85")).trade().exitPrice()).isEqualByComparingTo("5.79");    // opened below it
    }

    /** The file ends at 10:15: nobody knows what came then. No sale is made up, and it isn't "not filled" either. */
    @Test void aFileThatEndsTooEarlyGivesNoResult() {
        List<Candle> all = bars("6.70 6.90 6.66 6.85", "6.60 6.70 6.50 6.65", "6.70 6.80 6.60 6.70");
        assertThat(check("09:31:15", all.subList(0, 43)).trade()).isNull();
        BarHistory h = new BarHistory(dir, ET);
        h.save(DAY, "GAPR", all.subList(0, 43));
        assertThat(AfterOrder.report(List.of(row("09:31:15", "24.60")), List.of(), h, bt, WAITS, ET)).contains("1 with incomplete prices");
    }

    /** In a pause IBKR goes on sending minutes with the last price and volume 0. Nothing trades in them. */
    @Test void nothingTradesInAMinuteWithoutVolume() {
        List<Candle> pause = bars("6.70 6.90 6.66 6.85", "6.60 6.60 6.60 6.60", "7.00 7.40 6.95 7.00");
        assertThat(check("09:31:15", with(pause, 1, "6.60 6.60 6.60 6.60", 0)).trade()).isNull();
        assertThat(check("09:31:15", pause).trade()).isNotNull();
    }
}
