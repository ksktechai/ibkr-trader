package nz.co.ksktech.trader.history;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.HalfDays;
import nz.co.ksktech.trader.journal.FillRecovery;
import nz.co.ksktech.trader.journal.JournalEvent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Small-cap results if every stop had sold 2 or 5 cents lower (docs/WORSE-FILLS.md, written before the first result). Report
 * only: built from the journal, the virtual trades and the saved minute bars. The cents and the counts below are fixed.
 */
public final class WorseFills {

    /** Cents a share below the recorded price, for shares sold by a stop. 0 = as written down. */
    static final int[] CENTS = {0, 2, 5};
    /** Closed trades before a result means anything: the stop rules' number (docs/STOP-RULES.md). */
    static final int MIN_TRADES = 100;
    static final int MIN_MISSED = 30;

    /** One finished trade. {@code stopShares}: how many of its shares a stop sold. */
    public record Closed(BigDecimal beforeCosts, BigDecimal fees, long stopShares) {

        BigDecimal extra(int cents) {
            return BigDecimal.valueOf(cents * stopShares, 2);
        }

        BigDecimal result(int cents) {
            return beforeCosts.subtract(fees).subtract(extra(cents));
        }
    }

    /** An order that never filled. */
    public record Missed(LocalDate day, String symbol, LocalTime orderedAt, BigDecimal stop, BigDecimal target) {
    }

    /** What the stock did after an order that never filled. */
    public enum Outcome { TARGET, STOP, NEITHER, NO_PRICES }

    /** {@code leftOut}: bought, but still open or without a known result. */
    public record Group(List<Closed> closed, int leftOut, List<Outcome> missed) {

        BigDecimal total(int cents) {
            return closed.stream().map(t -> t.result(cents)).reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    private WorseFills() {
    }

    // ---- paper ---------------------------------------------------------------------------------------------

    /** The small-cap trades in the journal, all of them since the start. */
    public static Group paper(List<JournalEvent> journal, BarHistory bars, ZoneId zone) {
        List<List<JournalEvent>> orders = orders(journal);
        List<Closed> closed = new ArrayList<>();
        List<Outcome> missed = new ArrayList<>();
        int leftOut = 0;
        for (List<JournalEvent> o : orders) {
            JournalEvent sent = o.getFirst();
            long bought = shares(o, JournalEvent.Type.ENTRY_FILLED);
            if (bought == 0) {
                if (o.stream().noneMatch(e -> e.type() == JournalEvent.Type.ENTRY_EXPIRED)) continue;   // refused, or not over yet
                var at = sent.time().atZone(zone);
                Missed m = new Missed(at.toLocalDate(), sent.symbol(), at.toLocalTime(), sent.stop(), sent.target());
                missed.add(outcome(m, bars.load(m.day(), m.symbol()), zone));
                continue;
            }
            Closed t = closed(o, sent.symbol(), bought);
            if (t == null) leftOut++;
            else closed.add(t);
        }
        return new Group(closed, leftOut, missed);
    }

    /** The small-cap buy orders, each with all its lines. */
    static List<List<JournalEvent>> orders(List<JournalEvent> journal) {
        // One list of lines per buy order: a line belongs to its stock's latest order. By time, as a fill found after a restart is written late.
        List<List<JournalEvent>> orders = new ArrayList<>();
        Map<String, List<JournalEvent>> current = new LinkedHashMap<>();
        for (JournalEvent e : journal.stream().sorted(Comparator.comparing(JournalEvent::time)).toList()) {
            if (e.symbol() == null) continue;
            if (e.type() == JournalEvent.Type.ENTRY_SUBMITTED) {
                current.put(e.symbol(), new ArrayList<>());
                if (e.detail() != null && e.detail().contains("SMALLCAP ")) orders.add(current.get(e.symbol()));
            }
            if (current.containsKey(e.symbol())) current.get(e.symbol()).add(e);
        }
        return orders;
    }

    /** Null unless every share bought was sold and every sale has its result. */
    static Closed closed(List<JournalEvent> order, String symbol, long bought) {
        List<JournalEvent> sales = order.stream().filter(e -> e.type() == JournalEvent.Type.EXITED).toList();
        BigDecimal entry = FillRecovery.entryPrice(order, symbol);
        if (order.stream().anyMatch(FillRecovery::uncertain)) return null;   // its price can't be trusted
        if (entry == null || shares(order, JournalEvent.Type.EXITED) != bought) return null;
        BigDecimal before = BigDecimal.ZERO, after = BigDecimal.ZERO;
        long byStop = 0;
        for (JournalEvent s : sales) {
            if (s.pnl() != null) after = after.add(s.pnl());
            if (s.quantity() == null || s.quantity() == 0) continue;   // the result of an earlier sale, booked later
            if (s.price() == null) return null;
            boolean resultLater = sales.stream().anyMatch(r -> r.pnl() != null && Objects.equals(r.detail(), s.detail() + ", result"));
            if (s.pnl() == null && !resultLater) return null;
            before = before.add(s.price().subtract(entry).multiply(BigDecimal.valueOf(s.quantity())));
            if (s.detail() != null && s.detail().startsWith("stop")) byStop += s.quantity();
        }
        before = before.setScale(2, RoundingMode.HALF_UP);
        return new Closed(before, before.subtract(after), byStop);
    }

    private static long shares(List<JournalEvent> order, JournalEvent.Type type) {
        return order.stream().filter(e -> e.type() == type && e.quantity() != null).mapToLong(JournalEvent::quantity).sum();
    }

    // ---- virtual -------------------------------------------------------------------------------------------

    public static Group virtual(List<VirtualLog.Row> rows, BarHistory bars, ZoneId zone) {
        List<Closed> closed = new ArrayList<>();
        List<Outcome> missed = new ArrayList<>();
        for (VirtualLog.Row r : rows) {
            if (r.signalAt() == null) continue;
            if (r.pnl() == null) {
                missed.add(outcome(new Missed(r.day(), r.symbol(), r.signalAt(), r.stop(), r.target()), bars.load(r.day(), r.symbol()), zone));
            } else {
                closed.add(new Closed(r.pnl().add(r.fees()), r.fees(), "stop".equals(r.reason()) ? r.quantity() : 0));
            }
        }
        return new Group(closed, 0, missed);
    }

    // ---- the ones we missed --------------------------------------------------------------------------------

    /** Target or stop first, from the order's minute until 10 minutes before the close. Both in one minute: the stop. */
    static Outcome outcome(Missed m, List<Candle> bars, ZoneId zone) {
        Instant from = m.day().atTime(m.orderedAt().truncatedTo(ChronoUnit.MINUTES)).atZone(zone).toInstant();
        Instant until = m.day().atTime(HalfDays.close(m.day()).minusMinutes(10)).atZone(zone).toInstant();
        boolean any = false;
        for (Candle b : bars.stream().sorted(Comparator.comparing(Candle::start)).toList()) {
            if (b.start().isBefore(from) || !b.start().isBefore(until)) continue;
            any = true;
            if (b.low().compareTo(m.stop()) <= 0) return Outcome.STOP;
            if (b.high().compareTo(m.target()) >= 0) return Outcome.TARGET;
        }
        return any ? Outcome.NEITHER : Outcome.NO_PRICES;
    }

    // ---- message -------------------------------------------------------------------------------------------

    /** Results of finished paper trades that are marked as not verified (corrections.csv). They stay in the registered figures and are named beside them. */
    public static List<Closed> notVerified(List<JournalEvent> journal, nz.co.ksktech.trader.journal.Corrections corrections, BarHistory bars, ZoneId zone) {
        List<Closed> out = new ArrayList<>();
        corrections.lines().stream().filter(l -> l.kind() == nz.co.ksktech.trader.journal.Corrections.Kind.UNVERIFIED)
                .map(l -> List.of(l.day().toString(), l.symbol())).distinct()
                .forEach(k -> out.addAll(paper(journal.stream().filter(e -> k.get(1).equals(e.symbol())
                        && e.time().atZone(zone).toLocalDate().toString().equals(k.get(0))).toList(), bars, zone).closed()));
        return out;
    }

    public static String text(Group paper, Group virtual, List<Closed> notVerified) {
        String t = text(paper, virtual);
        if (notVerified.isEmpty()) return t;
        Group g = new Group(notVerified, 0, List.of());
        return t + "%n  Not verified: %d paper trade%s, %s. The paper lines contain %s; without: %s as written down.".formatted(notVerified.size(), notVerified.size() == 1 ? "" : "s",
                VirtualLog.money(g.total(0)), notVerified.size() == 1 ? "it" : "them", VirtualLog.money(paper.total(0).subtract(g.total(0))));
    }

    public static String text(Group paper, Group virtual) {
        StringBuilder sb = new StringBuilder("Small caps with worse fills (report only, all trades since the start, USD):\n");
        group(sb, "Paper trades", paper);
        int n = paper.closed().size();
        if (n < MIN_TRADES) {
            sb.append("  TOO FEW TO JUDGE: %d of %d closed trades. Don't act on these numbers.%n".formatted(n, MIN_TRADES));
        } else {
            boolean met = java.util.Arrays.stream(CENTS).allMatch(c -> paper.total(c).signum() > 0);
            sb.append("  Stop rules, worse-fills condition: %s (a total above zero in all three lines). It is one of several; the owner decides.%n"
                    .formatted(met ? "MET" : "NOT MET"));
        }
        group(sb, "Virtual trades (every scanned stock, no daily limits)", virtual);
        int v = virtual.closed().size();
        if (v < MIN_TRADES) sb.append("  TOO FEW TO JUDGE: %d of %d closed trades. Don't act on these numbers.%n".formatted(v, MIN_TRADES));
        sb.append("  Information only: these never count for the stop rules.");
        return sb.toString();
    }

    private static void group(StringBuilder sb, String name, Group g) {
        int n = g.closed().size();
        sb.append(n == 0 ? name + ": none closed yet" : "%s: %d closed, %d with a stop".formatted(name, n,
                g.closed().stream().filter(t -> t.stopShares() > 0).count()));
        if (g.leftOut() > 0) sb.append(", ").append(g.leftOut()).append(" left out (open, or result not known)");
        sb.append('\n');
        if (n > 0) for (int c : CENTS) {
            BigDecimal before = average(g.closed().stream().map(Closed::beforeCosts).toList());
            BigDecimal costs = average(g.closed().stream().map(t -> t.fees().add(t.extra(c))).toList());
            BigDecimal left = average(g.closed().stream().map(t -> t.result(c)).toList());
            sb.append("  %s: total %s, a trade %s before costs, %s costs, %s left%n".formatted(c == 0 ? "as written down" : c + " cents worse",
                    VirtualLog.money(g.total(c)), VirtualLog.money(before), costs.toPlainString(), VirtualLog.money(left)));
        }
        if (!g.missed().isEmpty()) {
            long known = g.missed().size() - count(g, Outcome.NO_PRICES);
            sb.append("  Missed (not filled): %d. Target first %d, stop first %d, neither %d, no saved prices %d.%s%n".formatted(g.missed().size(),
                    count(g, Outcome.TARGET), count(g, Outcome.STOP), count(g, Outcome.NEITHER), count(g, Outcome.NO_PRICES),
                    known < MIN_MISSED ? " Too few to judge: " + known + " of " + MIN_MISSED : ""));
        }
    }

    private static long count(Group g, Outcome o) {
        return g.missed().stream().filter(x -> x == o).count();
    }

    private static BigDecimal average(List<BigDecimal> l) {
        return l.stream().reduce(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal.valueOf(l.size()), 2, RoundingMode.HALF_UP);
    }
}
