package nz.co.ksktech.trader.history;

import nz.co.ksktech.trader.journal.JournalEvent;
import nz.co.ksktech.trader.journal.JournalEvent.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WeeklyReportTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate MON = LocalDate.of(2026, 12, 21);

    @TempDir
    Path dir;

    private static java.time.Instant at(LocalDate d, int h, int m) {
        return ZonedDateTime.of(d.atTime(h, m), NY).toInstant();
    }

    private static JournalEvent ev(java.time.Instant t, Type type, String sym, Long qty, String price, String stop,
                                   String target, String pnl, String detail) {
        return new JournalEvent(t, type, sym, qty, price == null ? null : new BigDecimal(price),
                stop == null ? null : new BigDecimal(stop), target == null ? null : new BigDecimal(target),
                pnl == null ? null : new BigDecimal(pnl), detail);
    }

    private List<JournalEvent> week() {
        LocalDate tue = MON.plusDays(1), wed = MON.plusDays(2);
        return List.of(
                // Monday: one order, never filled
                ev(at(MON, 9, 44), Type.ENTRY_SUBMITTED, "CSBR", 100L, "5.00", "4.70", "5.60", null, null),
                ev(at(MON, 9, 49), Type.ENTRY_EXPIRED, "CSBR", null, null, null, null, null, "not filled"),
                // Tuesday: filled 2 cents under the limit, stopped out 3 cents under the stop
                ev(at(tue, 9, 33), Type.ENTRY_SUBMITTED, "GAPR", 170L, "6.64", "6.30", "7.32", null, null),
                ev(at(tue, 9, 33), Type.ENTRY_FILLED, "GAPR", 170L, "6.62", null, null, null, null),
                ev(at(tue, 9, 40), Type.EXITED, "GAPR", 170L, "6.27", null, null, "-61.50", "stop filled"),
                ev(at(tue, 16, 10), Type.DAY_SUMMARY, null, null, null, null, null, "-61.50", null),
                // Wednesday: a target hit
                ev(at(wed, 9, 35), Type.ENTRY_SUBMITTED, "WINR", 100L, "10.00", "9.50", "11.00", null, null),
                ev(at(wed, 9, 35), Type.ENTRY_FILLED, "WINR", 100L, "10.00", null, null, null, null),
                ev(at(wed, 10, 5), Type.EXITED, "WINR", 100L, "11.00", null, null, "98.00", "take profit"),
                ev(at(wed, 16, 10), Type.DAY_SUMMARY, null, null, null, null, null, "98.00", null),
                // Next Monday: outside this week
                ev(at(MON.plusDays(7), 9, 35), Type.ENTRY_SUBMITTED, "NEXT", 10L, "1", "0.9", "1.2", null, null));
    }

    @Test
    void sumsTheWeekAndMeasuresHowFarFillsWereFromTheirPrices() throws Exception {
        Path csv = dir.resolve("reconcile.csv");
        Files.write(csv, List.of(
                "date,strategy,verdict,bt_symbol,bt_qty,bt_sent,bt_entry,bt_exit,bt_reason,bt_pnl,paper_symbol,"
                        + "paper_qty,paper_sent,paper_fill,paper_exit,paper_outcome,paper_pnl,notes",
                "2026-12-21,smallcap,FILL_DIFFERS,CSBR,100,09:44,5.00,5.60,target,118.44,CSBR,100,09:44,,,not filled,0.00,\"late data\"",
                "2026-12-22,smallcap,MATCH,GAPR,170,09:33,6.64,6.30,stop,-60.00,GAPR,170,09:33,6.62,6.27,stop,-61.50,\"\"",
                "2026-12-22,orb,BOTH_NO_TRADE,,,,,,,0.00,,,,,,,0.00,\"\"",
                "2026-12-29,smallcap,MATCH,X,1,09:33,1,1,stop,-5.00,X,1,09:33,1,1,stop,-5.00,\"\""));

        var r = WeeklyReport.build(MON.plusDays(4), week(), csv, "smallcap",
                new WeeklyReport.ScanStats(40, 9, 38),
                new VirtualLog.Stats(40, 6, 5, 3, new BigDecimal("72.10"), 4), new BigDecimal("160"), NY);

        assertThat(r.monday()).isEqualTo(MON);
        assertThat(r.tradingDays()).isEqualTo(3);
        assertThat(r.orders()).isEqualTo(3);
        assertThat(r.filled()).isEqualTo(2);
        assertThat(r.wins()).isEqualTo(1);
        assertThat(r.losses()).isEqualTo(1);
        assertThat(r.realised()).isEqualByComparingTo("36.50");
        assertThat(r.stops()).isEqualTo(1);
        assertThat(r.stopSlippage()).isEqualByComparingTo("5.10");      // (6.30 - 6.27) x 170
        assertThat(r.entryImprovement()).isEqualByComparingTo("3.40");  // (6.64 - 6.62) x 170
        assertThat(r.comparedDays()).isEqualTo(2);
        assertThat(r.agreeDays()).isEqualTo(1);
        assertThat(r.backtestPnl()).isEqualByComparingTo("58.44");
        assertThat(r.text()).contains("Week 2026-12-21 to 2026-12-25 (smallcap)",
                "orders 3 · filled 2 · not filled 1", "Closed trades 2: 1 won, 1 lost (50%)",
                "+36.50 USD from IBKR after fees", "entries 3.40 USD better than the limit prices",
                "1 stop filled 5.10 USD worse than the stop prices", "2 days, 1 agreed",
                "Scanner: 40 stocks seen, 9 watched, minute bars saved for 38",
                "Virtual trades (all scanned stocks, no limits): 6 signals, 5 filled, 3 won, +72.10 USD", "Weekly loss limit: 0.00 of -160");
    }

    @Test
    void anEmptyWeekSaysSoPlainly() {
        var r = WeeklyReport.build(MON, List.of(), dir.resolve("missing.csv"), "smallcap",
                new WeeklyReport.ScanStats(0, 0, 0), null, null, NY);
        assertThat(r.text()).contains("orders 0", "Closed trades: none", "no days compared")
                .doesNotContain("Scanner:", "Fills:", "Virtual");
    }
}
