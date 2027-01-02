package nz.co.ksktech.trader.history;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.journal.Corrections;
import nz.co.ksktech.trader.journal.FillRecovery;
import nz.co.ksktech.trader.journal.JournalEvent;
import nz.co.ksktech.trader.risk.CommissionModel;
import nz.co.ksktech.trader.risk.DailyLossStop;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiFunction;

/**
 * The paper bot's small-cap orders in a small cash account of its own (idea 22). Report only, worked out from the journal each time. How it counts was
 * written down before this code; the amounts come from the owner's settings. Never change a rule here after a result.
 */
public final class RealSize {

    /** The day the method was fixed: earlier trades were known before. */
    static final LocalDate METHOD_FIXED = LocalDate.of(2026, 12, 29);
    static final BigDecimal SEC_FEE = new BigDecimal("0.0000206"), CAT_FEE = new BigDecimal("0.000003");
    static final int MIN_TRADES = 100;

    /**
     * One account: its first day, its money, and the share of that money risked per trade, in percent. The USD amounts follow from these: always from the money at the start, also after gains or
     * losses; the day may lose twice the risk, the week four times. {@code data}: what the price data cost, by the month from which on that was charged; empty if not set.
     * A new price is a new entry, so it never changes the months before it.
     */
    public record Settings(LocalDate from, BigDecimal start, BigDecimal riskPct, java.util.NavigableMap<YearMonth, BigDecimal> data) {

        /** {@code 2026-12=10,2027-03=5}. Null or blank: not set. */
        public static java.util.NavigableMap<YearMonth, BigDecimal> data(String text) {
            TreeMap<YearMonth, BigDecimal> out = new TreeMap<>();
            if (text != null && !text.isBlank()) for (String p : text.split(",")) {
                String[] f = p.trim().split("=");
                if (f.length != 2) throw new IllegalArgumentException("price data: write MONTH=USD, for example 2026-12=10");
                out.put(YearMonth.parse(f[0].trim()), new BigDecimal(f[1].trim()));
            }
            return out;
        }

        BigDecimal dataUntil(YearMonth last) {
            BigDecimal sum = BigDecimal.ZERO;
            for (YearMonth m = YearMonth.from(from); !m.isAfter(last); m = m.plusMonths(1)) if (data.floorEntry(m) != null) sum = sum.add(data.floorEntry(m).getValue());
            return sum;
        }

        /** In USD, a part of a cent dropped. */
        BigDecimal risk() { return start.multiply(riskPct).movePointLeft(2).setScale(2, RoundingMode.DOWN).stripTrailingZeros(); }
        BigDecimal perDay() { return risk().multiply(BigDecimal.valueOf(2)); }
        BigDecimal perWeek() { return risk().multiply(BigDecimal.valueOf(4)); }
    }

    record Sale(Instant at, long shares, BigDecimal price, boolean byStop) { }

    /**
     * One order of the paper bot. {@code bought} 0 and {@code over} set: it ended without a purchase. {@code over} null: still waiting.
     *
     * @param priced   what was paid and got is known; false: its money can't be worked out
     * @param complete every share bought was sold, at a known price
     * @param line     its place in the journal, which decides when two things carry the same time
     */
    record Order(String symbol, Instant sent, BigDecimal limit, BigDecimal stop, Instant over, long bought, BigDecimal entry, List<Sale> sales, boolean priced, boolean complete,
                 boolean unverified, int line) {
        LocalDate day(ZoneId zone) { return sent.atZone(zone).toLocalDate(); }
    }

    /** {@code costs}: commissions and the small fees, already in {@code pnl}. */
    public record Trade(LocalDate day, String symbol, long shares, BigDecimal pnl, BigDecimal costs) { }

    /**
     * @param skipped         reason -> count
     * @param leftOut         bought, but still open or without a known price; their money counts as spent
     * @param incompleteSince the first of those: later orders may have been skipped only because of it
     * @param cut             finished trades for which the risk and the cash allowed more shares than the paper account got
     * @param fallOpen        null if there are no minute prices for any trade
     */
    public record Result(BigDecimal end, List<Trade> trades, Map<String, Integer> skipped, int notFilled, int leftOut, LocalDate incompleteSince, BigDecimal fall, BigDecimal fallOpen,
                         int measured, BigDecimal mostInShares, int cut) {
        BigDecimal pnl(BigDecimal start) { return end.subtract(start); }
    }

    private RealSize() {
    }

    // ---- the orders ----------------------------------------------------------------------------------------

    static List<Order> orders(List<JournalEvent> journal, Corrections corrections, LocalDate from, ZoneId zone) {
        List<Order> out = new ArrayList<>();
        Map<JournalEvent, Integer> line = new java.util.IdentityHashMap<>();
        for (JournalEvent e : journal) line.put(e, line.size());
        for (List<JournalEvent> o : WorseFills.orders(journal)) {
            JournalEvent sent = o.getFirst();
            LocalDate day = sent.time().atZone(zone).toLocalDate();
            if (day.isBefore(from)) continue;
            List<JournalEvent> fills = o.stream().filter(e -> e.type() == JournalEvent.Type.ENTRY_FILLED && e.quantity() != null && e.quantity() > 0).toList();
            long bought = fills.stream().mapToLong(JournalEvent::quantity).sum();
            Instant over = bought > 0 ? fills.getLast().time() : o.stream().filter(e -> e.type() == JournalEvent.Type.ENTRY_EXPIRED || e.type() == JournalEvent.Type.ORDER_REJECTED)
                    .map(JournalEvent::time).findFirst().orElse(null);
            List<Sale> sales = o.stream().filter(e -> e.type() == JournalEvent.Type.EXITED && e.quantity() != null && e.quantity() > 0 && e.price() != null)
                    .map(e -> new Sale(e.time(), e.quantity(), e.price(), e.detail() != null && e.detail().startsWith("stop"))).toList();
            if (bought > 0 && !sales.isEmpty() && sales.getFirst().at().isBefore(over)) over = sales.getFirst().at();   // a purchase written down after its sale
            BigDecimal entry = bought > 0 ? FillRecovery.entryPrice(o, sent.symbol()) : null;
            boolean priced = o.stream().noneMatch(FillRecovery::uncertain) && (bought == 0 || entry != null);
            out.add(new Order(sent.symbol(), sent.time(), sent.price(), sent.stop(), over, bought, entry, sales, priced,
                    priced && sales.stream().mapToLong(Sale::shares).sum() == bought, corrections.unverified(day, sent.symbol()), line.get(sent)));
        }
        return out;
    }

    // ---- the account ---------------------------------------------------------------------------------------

    private static final class Held {
        final Order order;
        long planned, shares, left;
        BigDecimal setAside = BigDecimal.ZERO, pnl = BigDecimal.ZERO, costs = BigDecimal.ZERO;
        /** What it had paid and got, and how many shares it held, from each moment on. */
        final TreeMap<Instant, BigDecimal> money = new TreeMap<>();
        final TreeMap<Instant, Long> holding = new TreeMap<>();
        Instant end;

        Held(Order o) { order = o; }
    }

    /** {@code sale}: -1 the order is sent, -2 it is over, else which sale. */
    private record Step(Instant at, Held h, int sale) { }

    /** Runs the account from the start. {@code cents}: how much lower every stop sells. */
    static Result run(List<Order> orders, Settings s, CommissionModel commissions, int cents, BiFunction<LocalDate, String, List<Candle>> bars, ZoneId zone) {
        List<Step> steps = new ArrayList<>();
        int leftOut = 0;
        LocalDate incomplete = null;
        for (Order o : orders) {
            Held h = new Held(o);
            if (o.bought() > 0 && !o.complete()) {
                leftOut++;
                if (incomplete == null) incomplete = o.day(zone);
            }
            steps.add(new Step(o.sent(), h, -1));
            if (!o.priced()) continue;                                   // its money stays set aside: nobody knows how much came back
            Instant at = o.over();
            if (at == null) continue;
            if (at.isBefore(o.sent())) at = o.sent();
            steps.add(new Step(at, h, -2));
            for (int i = 0; i < o.sales().size(); i++) {
                if (o.sales().get(i).at().isAfter(at)) at = o.sales().get(i).at();
                steps.add(new Step(at, h, i));
            }
        }
        // At the same moment, an order's own steps stay in their order, and an earlier order goes first. (List.sort keeps the order of equals.)
        steps.sort(Comparator.comparing(Step::at).thenComparing(x -> x.h().order.line()));

        BigDecimal settled = s.start(), equity = s.start(), best = s.start(), fall = BigDecimal.ZERO, inShares = BigDecimal.ZERO, most = BigDecimal.ZERO;
        TreeMap<LocalDate, BigDecimal> coming = new TreeMap<>();      // money of sales, by the day of the sale
        Map<String, Integer> skipped = new TreeMap<>();
        List<Held> open = new ArrayList<>(), done = new ArrayList<>();
        List<Trade> trades = new ArrayList<>();
        int notFilled = 0;
        for (Step st : steps) {
            Held h = st.h();
            Order o = h.order;
            LocalDate today = st.at().atZone(zone).toLocalDate();
            while (!coming.isEmpty() && coming.firstKey().isBefore(today)) settled = settled.add(coming.pollFirstEntry().getValue());   // orders exist on trading days only
            if (st.sale() == -1) {
                BigDecimal day = sum(trades, t -> t.day().equals(today)), week = sum(trades, t -> WeeklyReport.monday(t.day()).equals(WeeklyReport.monday(today)));
                BigDecimal free = settled.subtract(open.stream().map(x -> x.setAside).reduce(BigDecimal.ZERO, BigDecimal::add));
                String no = null;
                if (DailyLossStop.reached(day, s.perDay(), s.risk())) no = "stop for the day";
                else if (week.negate().compareTo(s.perWeek()) >= 0) no = "stop for the week";
                else {
                    long q = byRisk(o, s, commissions);
                    if (q == 0) no = "too small for the risk";
                    else {
                        while (q > 0 && cost(q, o.limit(), commissions).compareTo(free) > 0) q--;
                        if (q == 0) no = "not enough settled cash";
                    }
                    h.planned = q;
                }
                if (no != null) { skipped.merge(no, 1, Integer::sum); h.planned = 0; continue; }
                h.setAside = cost(h.planned, o.limit(), commissions);
                open.add(h);
            } else if (h.planned == 0) {
                continue;                                               // an order we skipped
            } else if (st.sale() == -2) {
                h.setAside = BigDecimal.ZERO;
                if (o.bought() == 0) { notFilled++; open.remove(h); continue; }
                h.shares = h.left = Math.min(h.planned, o.bought());
                BigDecimal paid = cost(h.shares, o.entry(), commissions);
                settled = settled.subtract(paid);
                h.pnl = paid.negate();
                h.costs = paid.subtract(value(h.shares, o.entry()));
                h.money.put(st.at(), h.pnl);
                h.holding.put(st.at(), h.shares);
                inShares = inShares.add(value(h.shares, o.entry()));
                most = most.max(inShares);
            } else {
                Sale sale = o.sales().get(st.sale());
                boolean last = o.complete() && st.sale() == o.sales().size() - 1;
                long q = last ? h.left : h.shares * sale.shares() / o.bought();
                if (q > 0) {
                    BigDecimal price = sale.price().subtract(BigDecimal.valueOf(sale.byStop() ? cents : 0, 2));
                    BigDecimal got = value(q, price).subtract(commissions.perOrder(q, price)).subtract(up(value(q, price).multiply(SEC_FEE))).subtract(up(CAT_FEE.multiply(BigDecimal.valueOf(q))));
                    coming.merge(today, got, BigDecimal::add);
                    h.pnl = h.pnl.add(got);
                    h.costs = h.costs.add(value(q, price).subtract(got));
                    h.left -= q;
                    h.money.put(st.at(), h.pnl);
                    h.holding.put(st.at(), h.left);
                    inShares = inShares.subtract(value(q, o.entry()));
                }
                if (last) {
                    h.end = st.at();
                    open.remove(h);
                    done.add(h);
                    trades.add(new Trade(today, o.symbol(), h.shares, h.pnl, h.costs));
                    equity = equity.add(h.pnl);
                    best = best.max(equity);
                    fall = fall.max(best.subtract(equity));
                }
            }
        }
        BigDecimal[] fallOpen = {fall};
        int measured = open(done, s.start(), bars, zone, fallOpen);
        return new Result(equity, List.copyOf(trades), skipped, notFilled, leftOut, incomplete, fall, measured == 0 ? null : fallOpen[0], measured, most,
                (int) done.stream().filter(h -> h.planned > h.shares).count());
    }

    /**
     * The fall with the worst price of every whole minute in which shares were held: what was paid and got until then, and the shares still held at that price. In a
     * minute with a partial sale the shares from its beginning count. Returns for how many trades there were such minutes.
     */
    private static int open(List<Held> done, BigDecimal start, BiFunction<LocalDate, String, List<Candle>> bars, ZoneId zone, BigDecimal[] fall) {
        TreeMap<Instant, BigDecimal> minutes = new TreeMap<>();
        int measured = 0;
        for (Held h : done) {
            boolean any = false;
            for (Candle b : bars.apply(h.order.day(zone), h.order.symbol())) {
                if (b.start().isBefore(h.holding.firstKey()) || b.start().plus(1, ChronoUnit.MINUTES).isAfter(h.end)) continue;
                minutes.merge(b.start(), h.money.floorEntry(b.start()).getValue().add(value(h.holding.floorEntry(b.start()).getValue(), b.low())), BigDecimal::add);
                any = true;
            }
            if (any) measured++;
        }
        for (var m : minutes.entrySet()) {
            BigDecimal equity = start, best = start;
            for (Held h : done) if (!h.end.isAfter(m.getKey())) { equity = equity.add(h.pnl); best = best.max(equity); }
            fall[0] = fall[0].max(best.subtract(equity.add(m.getValue())));
        }
        return measured;
    }

    /** The most shares whose stop-out, both commissions included, loses no more than the risk. */
    private static long byRisk(Order o, Settings s, CommissionModel commissions) {
        BigDecimal perShare = o.limit().subtract(o.stop());
        if (perShare.signum() <= 0) return 0;
        long q = s.risk().divide(perShare, 0, RoundingMode.DOWN).longValue();
        while (q > 0 && value(q, perShare).add(commissions.roundTrip(q, o.limit(), o.stop())).compareTo(s.risk()) > 0) q--;
        return q;
    }

    private static BigDecimal cost(long q, BigDecimal price, CommissionModel c) {
        return value(q, price).add(c.perOrder(q, price)).add(up(CAT_FEE.multiply(BigDecimal.valueOf(q))));
    }

    private static BigDecimal value(long q, BigDecimal price) { return price.multiply(BigDecimal.valueOf(q)); }

    private static BigDecimal up(BigDecimal v) { return v.setScale(2, RoundingMode.UP); }

    private static BigDecimal sum(List<Trade> t, java.util.function.Predicate<Trade> p) {
        return t.stream().filter(p).map(Trade::pnl).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // ---- message -------------------------------------------------------------------------------------------

    public static String report(List<JournalEvent> journal, Corrections corrections, Settings s, CommissionModel commissions, BarHistory history, LocalDate today, ZoneId zone) {
        List<Order> orders = orders(journal, corrections, s.from(), zone);
        Result r = run(orders, s, commissions, 0, history::load, zone);
        int n = r.trades().size();
        StringBuilder sb = new StringBuilder("Small caps at the real size (report only; %s USD on %s, %s risk a trade, settled cash only):\n".formatted(s.start().toPlainString(), s.from(), s.risk().toPlainString()));
        if (n == 0) sb.append("No closed trade yet.\n");
        else {
            BigDecimal pnl = r.pnl(s.start());
            long won = r.trades().stream().filter(t -> t.pnl().signum() > 0).count();
            sb.append("Account now: %s USD, %s after trading costs. %d closed: %d won, %d not. Average %s R.%n".formatted(two(r.end()), money(pnl), n, won, n - won,
                    pnl.divide(s.risk().multiply(BigDecimal.valueOf(n)), 2, RoundingMode.HALF_UP).toPlainString()));
            sb.append("  Trading costs paid: %s (commissions and small fees, in the figure above)%n".formatted(two(r.trades().stream().map(Trade::costs).reduce(BigDecimal.ZERO, BigDecimal::add))));
            sb.append("  Stops 2 cents lower: %s | 5 cents lower: %s%n".formatted(money(run(orders, s, commissions, 2, history::load, zone).pnl(s.start())),
                    money(run(orders, s, commissions, 5, history::load, zone).pnl(s.start()))));
            if (orders.stream().anyMatch(o -> o.unverified() && o.complete())) {
                sb.append("  Without the trades not verified: %s%n".formatted(money(run(orders.stream().filter(o -> !o.unverified()).toList(), s, commissions, 0, history::load, zone).pnl(s.start()))));
            }
            if (r.cut() > 0) sb.append("  Cut to the shares the paper account got: %d of %d. The risk allowed more, so these results are smaller than a full %s USD risk would give.%n".formatted(r.cut(), n, s.risk().toPlainString()));
            sb.append("  Largest fall: %s with closed trades; with the worst price while holding: %s%n".formatted(two(r.fall()),
                    r.fallOpen() == null ? "not available (no minute prices)" : two(r.fallOpen()) + " (minute prices for " + r.measured() + " of " + n + ")"));
            sb.append(levels(r, s));
            sb.append("  Most money in shares at one time: %s%n".formatted(two(r.mostInShares())));
            long known = r.trades().stream().filter(t -> t.day().isBefore(METHOD_FIXED)).count();
            if (known > 0) sb.append("  Known before the method was fixed: %d (%s). After it: %d (%s)%n".formatted(known, money(sum(r.trades(), t -> t.day().isBefore(METHOD_FIXED))),
                    n - known, money(sum(r.trades(), t -> !t.day().isBefore(METHOD_FIXED)))));
        }
        sb.append("  Orders not filled: %d".formatted(r.notFilled()));
        r.skipped().forEach((why, k) -> sb.append(", skipped (%s): %d".formatted(why, k)));
        if (r.leftOut() > 0) sb.append(", left out (open, or price not known): ").append(r.leftOut());
        sb.append('\n');
        if (r.incompleteSince() != null) sb.append("  INCOMPLETE since %s: the money of the trades left out counts as spent, so later orders may be missing only because of that.%n".formatted(r.incompleteSince()));
        if (!s.data().isEmpty()) {
            BigDecimal data = s.dataUntil(YearMonth.from(today));
            sb.append("  Price data, not a trading cost and not in the figures above: %s for the months begun (your own entry, not an invoice). After it: %s%n".formatted(two(data), money(r.pnl(s.start()).subtract(data))));
        }
        if (n < MIN_TRADES) sb.append("  TOO FEW TO JUDGE: %d of %d closed trades. Don't act on these numbers.%n".formatted(n, MIN_TRADES));
        sb.append("  Information only: not one of the registered gates.");
        return sb.toString();
    }

    /** The stop rules' levels (docs/STOP-RULES.md), as information: nothing here stops anything. */
    private static String levels(Result r, Settings s) {
        BigDecimal back = s.start().multiply(new BigDecimal("0.15")), top = s.start().multiply(new BigDecimal("0.20")), end = s.start().multiply(new BigDecimal("0.25"));
        BigDecimal equity = s.start(), best = s.start();
        String reached = "not reached";
        for (Trade t : r.trades()) {
            equity = equity.add(t.pnl());
            best = best.max(equity);
            if (s.start().subtract(equity).compareTo(end) >= 0) { reached = "THE END reached on " + t.day(); break; }
            if (reached.equals("not reached") && (s.start().subtract(equity).compareTo(back) >= 0 || best.subtract(equity).compareTo(top) >= 0)) reached = "BACK TO PAPER reached on " + t.day();
        }
        return "  Stop-rule levels, information only: back to paper at -%s from the start or -%s from the best point, the end at -%s: %s%n".formatted(plain(back), plain(top), plain(end), reached);
    }

    private static String plain(BigDecimal v) { return v.stripTrailingZeros().toPlainString(); }

    private static String two(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP).toPlainString(); }

    private static String money(BigDecimal v) { return VirtualLog.money(v.setScale(2, RoundingMode.HALF_UP)); }
}
