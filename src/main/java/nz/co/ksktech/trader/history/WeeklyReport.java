package nz.co.ksktech.trader.history;

import nz.co.ksktech.trader.journal.Corrections;
import nz.co.ksktech.trader.journal.JournalEvent;
import nz.co.ksktech.trader.reconcile.PaperDay;
import nz.co.ksktech.trader.reconcile.Reconciler;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * The week in one message (Friday after the close, or /week): orders, fills, wins and losses, P&L, how far the fills
 * were from the prices the orders aimed for, and paper vs backtest. Pure: built from the journal, the reconcile log
 * and the scan log, so it reads the same however often it is run.
 */
public final class WeeklyReport {

    /** Scanner activity for the week: stocks seen, stocks watched, stocks whose bars were saved. */
    public record ScanStats(int seen, int watched, int barsSaved) {
    }

    /** Sums for the week; {@code text} is what goes to Telegram and data/weekly/. */
    public record Report(LocalDate monday, int tradingDays, int orders, int filled, int wins, int losses,
                         BigDecimal realised, BigDecimal estimated, int stops, BigDecimal stopSlippage,
                         BigDecimal entryImprovement, int comparedDays, int agreeDays, BigDecimal backtestPnl,
                         BigDecimal paperPnl, String text) {
    }

    private WeeklyReport() {
    }

    /** The Monday of the week holding {@code day}. */
    public static LocalDate monday(LocalDate day) {
        return day.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    public static Report build(LocalDate anyDayOfWeek, List<JournalEvent> journal, Path reconcileCsv, String strategy,
                               ScanStats scans, VirtualLog.Stats virtual, BigDecimal weeklyLossLimit,
                               ZoneId zone) {
        return build(anyDayOfWeek, journal, Corrections.NONE, reconcileCsv, strategy, scans, virtual, weeklyLossLimit, zone);
    }

    /** {@code journal} as recorded; the corrections are applied here, to the day results and to the saved comparison. */
    public static Report build(LocalDate anyDayOfWeek, List<JournalEvent> recorded, Corrections corrections, Path reconcileCsv,
                               String strategy, ScanStats scans, VirtualLog.Stats virtual, BigDecimal weeklyLossLimit,
                               ZoneId zone) {
        List<JournalEvent> journal = corrections.apply(recorded, zone);
        List<String> notes = new java.util.ArrayList<>();
        LocalDate mon = monday(anyDayOfWeek);
        LocalDate fri = mon.plusDays(4);
        int days = 0, orders = 0, filled = 0, wins = 0, losses = 0, stops = 0;
        BigDecimal realised = BigDecimal.ZERO, estimated = BigDecimal.ZERO;
        BigDecimal stopSlip = BigDecimal.ZERO, entryBetter = BigDecimal.ZERO;
        for (LocalDate d = mon; !d.isAfter(fri); d = d.plusDays(1)) {
            PaperDay p = PaperDay.from(journal, d, zone);
            if (p.trades().isEmpty() && p.realised() == null) continue;
            days++;
            for (PaperDay.Trade t : p.trades()) if (t.fillPrice() != null && corrections.unverified(d, t.symbol())) {
                notes.add("Not verified: %s on %s (%s USD). The figures above contain it.".formatted(t.symbol(), d, t.estimatedPnl() == null ? "?" : money(t.estimatedPnl())));
            }
            for (Corrections.Line l : corrections.results()) if (l.day().equals(d)) {
                notes.add("Corrected: %s was %s, is %s USD (%s).".formatted(d, money(l.was()), money(l.is()), l.reason()));
            }
            if (p.realised() != null) realised = realised.add(p.realised());
            for (PaperDay.Trade t : p.trades()) {
                orders++;
                if (t.fillPrice() == null) continue;
                filled++;
                if (t.limit() != null) entryBetter = entryBetter.add(t.limit().subtract(t.fillPrice())
                        .multiply(BigDecimal.valueOf(t.quantity())));
                if (t.estimatedPnl() != null) {
                    estimated = estimated.add(t.estimatedPnl());
                    if (t.estimatedPnl().signum() > 0) wins++;
                    else losses++;
                }
                if ("stop".equals(t.outcome()) && t.exitPrice() != null && t.stop() != null) {
                    stops++;
                    stopSlip = stopSlip.add(t.stop().subtract(t.exitPrice()).multiply(BigDecimal.valueOf(t.quantity())));
                }
            }
        }
        int compared = 0, agree = 0;
        BigDecimal bt = BigDecimal.ZERO, paper = BigDecimal.ZERO;
        try {
            if (reconcileCsv != null && Files.exists(reconcileCsv)) {
                for (String line : Files.readAllLines(reconcileCsv)) {
                    if (line.isBlank() || line.startsWith("date,")) continue;
                    String[] f = line.split(",", 18);
                    if (f.length < 18 || !f[1].equals(strategy)) continue;
                    LocalDate d = LocalDate.parse(f[0]);
                    if (d.isBefore(mon) || d.isAfter(fri)) continue;
                    compared++;
                    try {
                        if (Reconciler.Verdict.valueOf(f[2]).agrees()) agree++;
                    } catch (IllegalArgumentException e) {
                        // a verdict from an older version: counted, not as agreeing
                    }
                    bt = bt.add(new BigDecimal(f[9]));
                    paper = paper.add(corrections.result(d, new BigDecimal(f[16])));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String text = text(mon, fri, strategy, days, orders, filled, wins, losses, realised, estimated, stops, stopSlip,
                entryBetter, compared, agree, bt, paper, scans, virtual, weeklyLossLimit);
        BigDecimal guard = guard(recorded, corrections, mon, zone);
        if (weeklyLossLimit != null && guard.compareTo(realised) != 0) {
            // The corrected result and what the limit counts are two different figures: the limit never gets looser through a correction.
            text = text.substring(0, text.indexOf("Weekly loss limit:")) + "Weekly loss limit: the bot counts %s of -%s USD. That is a cautious count with the old figure, not a loss: the result is %s USD."
                    .formatted(money(guard.min(BigDecimal.ZERO)), weeklyLossLimit.stripTrailingZeros().toPlainString(), money(realised));
        }
        if (!notes.isEmpty()) text += "\n" + String.join("\n", notes);
        return new Report(mon, days, orders, filled, wins, losses, realised, estimated, stops, stopSlip, entryBetter,
                compared, agree, bt, paper, text);
    }

    private static String text(LocalDate mon, LocalDate fri, String strategy, int days, int orders, int filled,
                               int wins, int losses, BigDecimal realised, BigDecimal estimated, int stops,
                               BigDecimal stopSlip, BigDecimal entryBetter, int compared, int agree, BigDecimal bt,
                               BigDecimal paper, ScanStats scans, VirtualLog.Stats virtual, BigDecimal limit) {
        StringBuilder sb = new StringBuilder();
        sb.append("Week %s to %s (%s)%n".formatted(mon, fri, strategy));
        sb.append("Days with orders: %d · orders %d · filled %d · not filled %d%n"
                .formatted(days, orders, filled, orders - filled));
        int closed = wins + losses;
        sb.append(closed == 0 ? "Closed trades: none\n" : "Closed trades %d: %d won, %d lost (%d%%)%n"
                .formatted(closed, wins, losses, Math.round(100.0 * wins / closed)));
        sb.append("P&L: %s USD from IBKR after fees (bot's estimate %s)%n".formatted(money(realised), money(estimated)));
        if (filled > 0) {
            sb.append("Fills: entries %s USD %s the limit prices".formatted(plain(entryBetter.abs()),
                    entryBetter.signum() >= 0 ? "better than" : "worse than"));
            sb.append(stops == 0 ? "\n" : "; %d stop%s filled %s USD %s the stop prices%n".formatted(stops,
                    stops == 1 ? "" : "s", plain(stopSlip.abs()), stopSlip.signum() > 0 ? "worse than" : "better than"));
        }
        sb.append(compared == 0 ? "Paper vs backtest: no days compared\n"
                : "Paper vs backtest: %d day%s, %d agreed · backtest %s, paper %s USD%n".formatted(compared,
                compared == 1 ? "" : "s", agree, money(bt), money(paper)));
        if (scans != null && scans.seen() > 0) {
            sb.append("Scanner: %d stocks seen, %d watched, minute bars saved for %d%n"
                    .formatted(scans.seen(), scans.watched(), scans.barsSaved()));
        }
        if (virtual != null && virtual.checked() > 0) {
            sb.append(virtual.signals() == 0 ? "Virtual trades: no signals in %d stocks checked%n".formatted(virtual.checked())
                    : "Virtual trades (all scanned stocks, no limits): %d signals, %d filled, %d won, %s USD%n"
                    .formatted(virtual.signals(), virtual.filled(), virtual.wins(), VirtualLog.money(virtual.pnl())));
        }
        if (limit != null) sb.append("Weekly loss limit: %s of -%s USD used".formatted(money(realised.min(BigDecimal.ZERO)),
                limit.stripTrailingZeros().toPlainString()));
        return sb.toString().strip();
    }

    /** What {@code TradeJournal.weekRealised} counts for this week: per day the worse of the recorded and the corrected result. */
    private static BigDecimal guard(List<JournalEvent> recorded, Corrections corrections, LocalDate monday, ZoneId zone) {
        return recorded.stream().filter(e -> e.type() == JournalEvent.Type.DAY_SUMMARY && e.pnl() != null)
                .filter(e -> monday(e.time().atZone(zone).toLocalDate()).equals(monday))
                .map(e -> e.pnl().min(corrections.result(e.time().atZone(zone).toLocalDate(), e.pnl()))).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String plain(BigDecimal v) {
        return v.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private static String money(BigDecimal v) {
        BigDecimal r = v.setScale(2, java.math.RoundingMode.HALF_UP);
        return (r.signum() > 0 ? "+" : "") + r.toPlainString();
    }
}
