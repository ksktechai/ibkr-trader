package nz.co.ksktech.trader.reconcile;

import nz.co.ksktech.trader.backtest.Backtester;
import nz.co.ksktech.trader.backtest.SimTrade;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Compares the backtest's replay of a day with what the paper account did, and words it for Telegram and the CSV.
 * Pure: no I/O.
 */
public final class Reconciler {

    public enum Verdict {
        MATCH("same trade"),
        BOTH_NO_TRADE("no trade, as expected"),
        DIFFERENT_TRADE("different trade"),
        BACKTEST_ONLY("backtest traded, paper didn't"),
        PAPER_ONLY("paper traded, backtest didn't"),
        FILL_DIFFERS("same signal, but only one of them filled");

        public final String words;

        Verdict(String words) {
            this.words = words;
        }

        public boolean agrees() {
            return this == MATCH || this == BOTH_NO_TRADE;
        }
    }

    /** {@code backtest} holds the replay's orders (or one entry without an order if there were none). */
    public record Result(Verdict verdict, String strategy, List<Backtester.DayReplay> backtest, PaperDay paper,
                         BigDecimal backtestPnl, BigDecimal paperPnl, List<String> notes) {

        List<Backtester.DayReplay> orders() {
            return backtest.stream().filter(r -> r.order() != null).toList();
        }
    }

    private final ZoneId zone;

    public Reconciler(ZoneId zone) {
        this.zone = zone;
    }

    public Result compare(String strategy, Backtester.DayReplay bt, PaperDay paper) {
        return compare(strategy, List.of(bt), paper);
    }

    /** Compares every order of the day, in order: same stocks and same fill outcomes is a match. */
    public Result compare(String strategy, List<Backtester.DayReplay> bt, PaperDay paper) {
        List<String> notes = new ArrayList<>();
        List<Backtester.DayReplay> orders = bt.stream().filter(r -> r.order() != null).toList();
        List<PaperDay.Trade> trades = paper.trades();
        List<String> btSyms = orders.stream().map(r -> r.order().instrument().symbol()).toList();
        List<String> paperSyms = trades.stream().map(PaperDay.Trade::symbol).toList();
        Verdict v;
        if (orders.isEmpty() && trades.isEmpty()) {
            v = Verdict.BOTH_NO_TRADE;
        } else if (trades.isEmpty()) {
            v = Verdict.BACKTEST_ONLY;
        } else if (orders.isEmpty()) {
            v = Verdict.PAPER_ONLY;
        } else if (!btSyms.equals(paperSyms)) {
            v = Verdict.DIFFERENT_TRADE;
            notes.add("backtest %s, paper %s".formatted(btSyms, paperSyms));
        } else {
            boolean sameFills = true;
            for (int k = 0; k < orders.size(); k++) {
                if ((orders.get(k).trade() != null) != trades.get(k).filled()) sameFills = false;
            }
            v = sameFills ? Verdict.MATCH : Verdict.FILL_DIFFERS;
        }

        boolean many = Math.max(orders.size(), trades.size()) > 1;
        for (int k = 0; k < Math.min(orders.size(), trades.size()); k++) {
            var b = orders.get(k);
            var pt = trades.get(k);
            if (!b.order().instrument().symbol().equals(pt.symbol())) continue;
            String who = many ? pt.symbol() + ": " : "";
            long minutes = Math.abs(java.time.Duration.between(b.sentAt(), pt.sentAt()).toMinutes());
            if (minutes > 1) notes.add(who + "order sent %d min apart (backtest %s, paper %s)".formatted(minutes,
                    time(b.sentAt()), time(pt.sentAt())));
            if (b.order().quantity() != pt.quantity()) {
                notes.add(who + "size %d vs %d shares".formatted(b.order().quantity(), pt.quantity()));
            }
            if (b.trade() != null && pt.filled()) {
                BigDecimal slip = pt.fillPrice().subtract(b.trade().entryPrice());
                notes.add(who + "entry %s vs backtest %s (%s%s a share)".formatted(pt.fillPrice(),
                        b.trade().entryPrice(), slip.signum() > 0 ? "paid " : slip.signum() < 0 ? "saved " : "",
                        slip.abs()));
                String btExit = b.trade().exitReason();
                if (pt.exitAt() != null && !btExit.equals(pt.outcome())) {
                    notes.add(who + "exit: paper %s, backtest %s".formatted(pt.outcome(), btExit));
                }
            }
        }
        if (trades.isEmpty() && !paper.skipped().isEmpty()) {
            notes.add("paper skipped: " + String.join("; ", paper.skipped()));
        }

        BigDecimal btPnl = orders.stream().filter(r -> r.trade() != null).map(r -> r.trade().pnl())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal estimate = trades.stream().map(PaperDay.Trade::estimatedPnl).filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal paperPnl = paper.realised() != null ? paper.realised() : estimate;
        if (trades.stream().anyMatch(PaperDay.Trade::filled) && paper.realised() == null) {
            notes.add("no IBKR realised P&L in the journal; paper P&L is the bot's estimate");
        }
        return new Result(v, strategy, bt, paper, btPnl, paperPnl, List.copyOf(notes));
    }

    /** The Telegram message: today's two trades side by side, the verdict, and the running totals. */
    public String message(Result r, Totals totals) {
        StringBuilder m = new StringBuilder("Paper vs backtest %s (%s)".formatted(r.paper().date(), r.strategy()));
        var orders = r.orders();
        if (orders.isEmpty()) {
            m.append("\nBacktest: ").append(describe(r.backtest().getFirst()));
        } else {
            for (int k = 0; k < orders.size(); k++) {
                m.append(k == 0 ? "\nBacktest: " : "\n          ").append(describe(orders.get(k)));
            }
        }
        if (r.paper().trades().isEmpty()) {
            m.append("\nPaper:    ").append(r.paper().skipped().isEmpty() ? "no order" : "no order (skipped by risk checks)");
        } else {
            for (int k = 0; k < r.paper().trades().size(); k++) {
                m.append(k == 0 ? "\nPaper:    " : "\n          ").append(describe(r.paper().trades().get(k)));
            }
        }
        m.append("\nResult: ").append(r.verdict().agrees() ? "OK, " : "DIFFERENT, ").append(r.verdict().words);
        if (!orders.isEmpty() || !r.paper().trades().isEmpty()) {
            m.append(" | P&L paper %s vs backtest %s (gap %s)".formatted(usd(r.paperPnl()), usd(r.backtestPnl()),
                    usd(r.paperPnl().subtract(r.backtestPnl()))));
        }
        r.notes().forEach(n -> m.append("\n- ").append(n));
        if (totals.days() > 0) {
            m.append("\nSo far (%d days): %d agree, %d differ | paper %s vs backtest %s (gap %s)".formatted(
                    totals.days(), totals.agree(), totals.days() - totals.agree(), usd(totals.paper()),
                    usd(totals.backtest()), usd(totals.paper().subtract(totals.backtest()))));
        }
        return m.toString();
    }

    /** Running totals over the days in the comparison log. */
    public record Totals(int days, int agree, BigDecimal backtest, BigDecimal paper) {
    }

    private String describe(Backtester.DayReplay bt) {
        if (bt.order() == null) {
            return bt.signals() == 0 ? "no signal" : "no trade (%d signals, all skipped by risk/size)".formatted(bt.signals());
        }
        var o = bt.order();
        String head = "BUY %d %s limit %s at %s".formatted(o.quantity(), o.instrument().symbol(), o.entryLimit(),
                time(bt.sentAt()));
        SimTrade t = bt.trade();
        if (t == null) return head + ", not filled";
        return head + ", filled %s -> %s %s at %s, %s".formatted(t.entryPrice(), t.exitReason(), t.exitPrice(),
                time(t.exitTime()), usd(t.pnl()));
    }

    private String describe(PaperDay.Trade t) {
        String head = "BUY %d %s limit %s at %s".formatted(t.quantity(), t.symbol(), t.limit(), time(t.sentAt()));
        if (!t.filled()) return head + ", " + t.outcome();
        String exit = t.exitAt() == null ? ", still open?" : " -> %s%s at %s".formatted(t.outcome(),
                t.exitPrice() == null ? "" : " " + t.exitPrice(), time(t.exitAt()));
        return head + ", filled " + t.fillPrice() + exit;
    }

    private String time(Instant i) {
        return i == null ? "?" : LocalTime.ofInstant(i, zone).withSecond(0).withNano(0).toString();
    }

    static String usd(BigDecimal v) {
        BigDecimal x = v.setScale(2, RoundingMode.HALF_UP);
        return (x.signum() < 0 ? "-" : "+") + x.abs().toPlainString();
    }
}
