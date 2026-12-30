package nz.co.ksktech.trader.reconcile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** data/reconcile/reconcile.csv: one row per day and strategy. Running the comparison again replaces that row. */
public final class ReconcileLog {

    static final String HEADER = "date,strategy,verdict,bt_symbol,bt_qty,bt_sent,bt_entry,bt_exit,bt_reason,bt_pnl,"
            + "paper_symbol,paper_qty,paper_sent,paper_fill,paper_exit,paper_outcome,paper_pnl,notes";
    private static final int COLUMNS = 18;

    private final Path file;
    private final ZoneId zone;

    public ReconcileLog(Path file, ZoneId zone) {
        this.file = file;
        this.zone = zone;
    }

    public synchronized void save(Reconciler.Result r) {
        try {
            List<String> rows = new ArrayList<>();
            String key = r.paper().date() + "," + r.strategy() + ",";
            if (Files.exists(file)) {
                for (String line : Files.readAllLines(file)) {
                    if (!line.equals(HEADER) && !line.isBlank() && !line.startsWith(key)) rows.add(line);
                }
            }
            rows.add(row(r));
            rows.sort(null);
            Files.createDirectories(file.getParent());
            List<String> out = new ArrayList<>();
            out.add(HEADER);
            out.addAll(rows);
            Files.write(file, out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized Reconciler.Totals totals(String strategy) {
        return totals(strategy, nz.co.ksktech.trader.journal.Corrections.NONE);
    }

    /** Totals over every saved day of one strategy, with corrected paper results. The rows stay as they were saved. */
    public synchronized Reconciler.Totals totals(String strategy, nz.co.ksktech.trader.journal.Corrections corrections) {
        int days = 0, agree = 0;
        BigDecimal bt = BigDecimal.ZERO, paper = BigDecimal.ZERO;
        try {
            if (!Files.exists(file)) return new Reconciler.Totals(0, 0, bt, paper);
            for (String line : Files.readAllLines(file)) {
                if (line.equals(HEADER) || line.isBlank()) continue;
                String[] f = line.split(",", COLUMNS);
                if (f.length < COLUMNS || !f[1].equals(strategy)) continue;
                days++;
                if (Reconciler.Verdict.valueOf(f[2]).agrees()) agree++;
                bt = bt.add(new BigDecimal(f[9]));
                paper = paper.add(corrections.result(LocalDate.parse(f[0]), new BigDecimal(f[16])));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new Reconciler.Totals(days, agree, bt, paper);
    }

    private String row(Reconciler.Result r) {
        // Several trades in a day: symbols joined with '|'; the other columns describe the first trade.
        var orders = r.orders();
        var first = orders.isEmpty() ? r.backtest().getFirst() : orders.getFirst();
        var o = first.order();
        var t = first.trade();
        var p = r.paper().trades().isEmpty() ? null : r.paper().trades().getFirst();
        String btSyms = String.join("|", orders.stream().map(x -> x.order().instrument().symbol()).toList());
        String paperSyms = String.join("|", r.paper().trades().stream().map(PaperDay.Trade::symbol).toList());
        return String.join(",", r.paper().date().toString(), r.strategy(), r.verdict().name(),
                btSyms, o == null ? "" : Long.toString(o.quantity()),
                time(first.sentAt()), t == null ? "" : t.entryPrice().toPlainString(),
                t == null ? "" : t.exitPrice().toPlainString(), t == null ? (o == null ? "" : "not filled") : t.exitReason(),
                r.backtestPnl().toPlainString(),
                paperSyms, p == null ? "" : Long.toString(p.quantity()), p == null ? "" : time(p.sentAt()),
                p == null || p.fillPrice() == null ? "" : p.fillPrice().toPlainString(),
                p == null || p.exitPrice() == null ? "" : p.exitPrice().toPlainString(), p == null ? "" : p.outcome(),
                r.paperPnl().toPlainString(),
                "\"" + String.join("; ", r.notes()).replace("\"", "'") + "\"");
    }

    private String time(java.time.Instant i) {
        return i == null ? "" : LocalTime.ofInstant(i, zone).withSecond(0).withNano(0).toString();
    }

    /** The stocks the small-cap bot checked on {@code day}, from its candidate log, with when each first appeared. */
    public static List<SmallCapReplay.Watched> watched(Path candidateDir, LocalDate day) {
        Path f = candidateDir.resolve(day + ".csv");
        List<SmallCapReplay.Watched> out = new ArrayList<>();
        if (!Files.exists(f)) return out;
        try {
            for (String line : Files.readAllLines(f)) {
                if (line.startsWith("time_ny") || line.isBlank()) continue;
                String[] c = line.split(",", 4);
                String symbol = c[1], exchange = c[2];
                if (out.stream().noneMatch(w -> w.instrument().symbol().equals(symbol))) {
                    out.add(new SmallCapReplay.Watched(
                            new nz.co.ksktech.trader.core.Instrument(symbol, "SMART", exchange, "USD"),
                            LocalTime.parse(c[0])));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }
}
