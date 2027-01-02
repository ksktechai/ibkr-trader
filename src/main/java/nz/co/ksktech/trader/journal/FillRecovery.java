package nz.co.ksktech.trader.journal;

import nz.co.ksktech.trader.broker.Executions;
import nz.co.ksktech.trader.broker.Fill;
import nz.co.ksktech.trader.broker.OrderUpdate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Compares the broker's executions with the journal (docs/RECOVERY.md). Pure: no I/O, no clock, places nothing.
 */
public final class FillRecovery {

    private FillRecovery() {
    }

    /** What one finished order really did, in the form the engine books. {@code time} is null if the broker's was unreadable. */
    public record Found(OrderUpdate update, Instant time) {
    }

    /**
     * One result per finished order, oldest first and a purchase before a sale. Orders that can still fill are left
     * out: their end is reported normally. The caller books only what the journal doesn't have yet
     * ({@link #booked}).
     */
    public static List<Found> finishedOrders(List<JournalEvent> journal, List<Fill> fills, ZoneId zone) {
        List<Found> out = new ArrayList<>();
        for (List<Fill> parts : byOrder(journal, fills, zone)) {
            if (parts.stream().anyMatch(Fill::orderWorking)) continue;
            long qty = parts.stream().mapToLong(Fill::quantity).sum();
            if (qty <= 0) continue;
            BigDecimal price = parts.stream().map(f -> f.price().multiply(BigDecimal.valueOf(f.quantity())))
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .divide(BigDecimal.valueOf(qty), 4, RoundingMode.HALF_UP).stripTrailingZeros();
            Instant time = parts.stream().map(Fill::time).anyMatch(t -> t == null) ? null
                    : parts.stream().map(Fill::time).max(Comparator.naturalOrder()).orElseThrow();
            Fill f = parts.getFirst();
            out.add(new Found(new OrderUpdate(f.orderId(), role(journal, f, price, time, zone), f.symbol(),
                    OrderUpdate.Status.FILLED, qty, price, ""), time));
        }
        out.sort(Comparator.comparing(Found::time, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(x -> x.update().role() == OrderUpdate.Role.ENTRY ? 0 : 1));
        return out;
    }

    /**
     * The trades of each order. An order is known by the broker's lasting number. Without one, by its own number, stock and
     * side within one trade of that stock: its number can begin again at 1. An order that sells on two days stays one order.
     * What can't be told apart is an error, never a guess.
     */
    private static List<List<Fill>> byOrder(List<JournalEvent> journal, List<Fill> fills, ZoneId zone) {
        Map<String, List<Fill>> orders = new LinkedHashMap<>();
        Map<String, java.util.Set<Long>> lasting = new LinkedHashMap<>();
        for (Fill f : Executions.current(fills)) {
            String own = f.orderId() + "|" + f.symbol() + "|" + f.buy();
            String within = own + "|" + tradeAt(journal, f.symbol(), f.time());
            lasting.computeIfAbsent(within, k -> new java.util.HashSet<>()).add(f.permId());
            orders.computeIfAbsent(f.permId() != 0 ? own + "|lasting " + f.permId() : within, k -> new ArrayList<>()).add(f);
        }
        lasting.forEach((order, numbers) -> {
            if (numbers.size() > 1) throw new Executions.Contradiction("order " + order + " has the lasting numbers " + new java.util.TreeSet<>(numbers));
        });
        for (List<Fill> parts : orders.values()) {
            Fill f = parts.getFirst();
            if (f.buy() && f.permId() == 0 && parts.stream().filter(p -> p.time() != null).map(p -> day(p.time(), zone)).distinct().count() > 1) {
                throw new Executions.Contradiction("buy order " + f.orderId() + " of " + f.symbol() + " traded on two days");   // it lasts minutes
            }
        }
        return List.copyOf(orders.values());
    }

    /**
     * Trades that may be another order's ({@code unclear}) must not be booked, and must not be overlooked either: they may be
     * the bot's. So they are an error, unless the journal has all of that order's shares already.
     */
    public static void refuseUnclear(List<JournalEvent> journal, List<Fill> fills, Predicate<Fill> unclear, Instant now, ZoneId zone) {
        if (fills.stream().noneMatch(unclear)) return;
        for (List<Fill> parts : byOrder(journal, fills, zone)) {
            if (parts.stream().noneMatch(unclear)) continue;
            Fill f = parts.getFirst();
            long traded = parts.stream().mapToLong(Fill::quantity).sum();
            OrderUpdate u = new OrderUpdate(f.orderId(), f.buy() ? OrderUpdate.Role.ENTRY : OrderUpdate.Role.STOP_LOSS, f.symbol(),
                    OrderUpdate.Status.FILLED, traded, f.price(), "");
            if (traded > booked(journal, u, f.time() == null ? now : f.time(), zone)) {
                throw new Executions.Contradiction("a trade of %d %s with the number of order %s may be another order's"
                        .formatted(traded, f.symbol(), f.orderId()));
            }
        }
    }

    /** The broker's times are in whole seconds, and its clock isn't ours. */
    private static final int CLOCK_SECONDS = 5;

    /** Which trade of this stock a moment belongs to: the number of buy orders sent until then. Unknown time: the latest. */
    private static long tradeAt(List<JournalEvent> journal, String symbol, Instant time) {
        return journal.stream().filter(e -> e.type() == JournalEvent.Type.ENTRY_SUBMITTED && symbol.equals(e.symbol())
                && (time == null || !e.time().isAfter(time.plusSeconds(CLOCK_SECONDS)))).count();
    }

    /** Shares of this stock that the bot's orders sold by the broker's records and that the journal doesn't have yet. */
    public static long soldButNotBooked(List<JournalEvent> journal, List<Fill> fills, String symbol, Instant now, ZoneId zone) {
        long n = 0;
        for (List<Fill> parts : byOrder(journal, fills, zone)) {
            Fill f = parts.getFirst();
            if (f.buy() || !f.symbol().equals(symbol)) continue;
            long sold = parts.stream().mapToLong(Fill::quantity).sum();
            OrderUpdate u = new OrderUpdate(f.orderId(), OrderUpdate.Role.STOP_LOSS, symbol, OrderUpdate.Status.FILLED, sold, f.price(), "");
            n += Math.max(0, sold - booked(journal, u, f.time() == null ? now : f.time(), zone));
        }
        return n;
    }

    /**
     * A sale is the bot's close-out if the journal says one was sent that day before it. Otherwise it was the stop or
     * the target: a target only ever sells at its price or better, a stop is always below it.
     */
    private static OrderUpdate.Role role(List<JournalEvent> journal, Fill f, BigDecimal price, Instant time, ZoneId zone) {
        if (f.buy()) return OrderUpdate.Role.ENTRY;
        BigDecimal target = null;
        for (JournalEvent e : journal) {
            if (!f.symbol().equals(e.symbol())) continue;
            if (e.type() == JournalEvent.Type.ENTRY_SUBMITTED) target = e.target();
            // The broker's times are in whole seconds, and its clock isn't ours: allow a few seconds.
            if (e.type() == JournalEvent.Type.FLATTENED && (time == null || day(e.time(), zone).equals(day(time, zone))
                    && !e.time().isAfter(time.plusSeconds(5)))) {
                return OrderUpdate.Role.CLOSE;
            }
        }
        return target != null && price.compareTo(target) >= 0 ? OrderUpdate.Role.TAKE_PROFIT : OrderUpdate.Role.STOP_LOSS;
    }

    /**
     * Shares of this order the journal already has. A line without an order number counts for every order of that
     * stock and side on the same day: better one missed booking (reported when the holdings don't match) than two.
     */
    public static long booked(List<JournalEvent> journal, OrderUpdate u, Instant time, ZoneId zone) {
        JournalEvent.Type type = u.role() == OrderUpdate.Role.ENTRY ? JournalEvent.Type.ENTRY_FILLED
                : JournalEvent.Type.EXITED;
        long n = 0;
        long trade = tradeAt(journal, u.symbol(), time);
        for (JournalEvent e : journal) {
            if (e.type() != type || !u.symbol().equals(e.symbol()) || e.quantity() == null) continue;
            String id = e.orderNumber();
            // IBKR's numbers can begin again at 1 (seen between 24 and 28 Dec 2026): in an earlier trade it was another order.
            if (!day(e.time(), zone).equals(day(time, zone)) && tradeAt(journal, u.symbol(), e.time()) != trade) continue;
            if (id == null ? day(e.time(), zone).equals(day(time, zone)) : id.equals(u.orderId())) n += e.quantity();
        }
        return n;
    }

    /** Where this stock's latest trade begins: the line of the last buy order, or 0. */
    private static int lastPurchase(List<JournalEvent> journal, String symbol) {
        for (int k = journal.size() - 1; k >= 0; k--) {
            if (journal.get(k).type() == JournalEvent.Type.ENTRY_SUBMITTED && symbol.equals(journal.get(k).symbol())) return k;
        }
        return 0;
    }

    /** This order's own lines in the journal since the last buy order: buys for an entry, sales for an exit. Matched by its number. */
    public static List<JournalEvent> sameOrder(List<JournalEvent> journal, OrderUpdate u) {
        JournalEvent.Type type = u.role() == OrderUpdate.Role.ENTRY ? JournalEvent.Type.ENTRY_FILLED : JournalEvent.Type.EXITED;
        return journal.stream().skip(lastPurchase(journal, u.symbol())).filter(e -> e.type() == type && u.symbol().equals(e.symbol())
                && e.quantity() != null && e.price() != null && u.orderId().equals(e.orderNumber())).toList();
    }

    /** Shares times price, added up. */
    public static BigDecimal value(List<JournalEvent> lines) {
        return lines.stream().map(e -> e.price().multiply(BigDecimal.valueOf(e.quantity()))).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Ends the detail of a line whose price or result can't be trusted, because the broker's prices didn't fit together. */
    public static final String UNCERTAIN = ", price not certain";

    public static boolean uncertain(JournalEvent e) {
        return e.detail() != null && e.detail().contains(UNCERTAIN);
    }

    /**
     * What the {@code rest} shares that aren't booked yet really cost. The broker reports the average of the whole order,
     * so what was booked at another price comes off first: 5 at 31.20, then 15 at 31.22 on average = 10 at 31.23.
     * Empty if that can't be worked out or can't be true: then nobody knows the price, and a person has to look.
     */
    public static Optional<BigDecimal> priceOfTheRest(List<JournalEvent> journal, OrderUpdate u, long rest) {
        if (u.averagePrice() == null || u.averagePrice().signum() <= 0) return Optional.empty();
        List<JournalEvent> before = sameOrder(journal, u).stream().filter(e -> e.quantity() > 0).toList();
        long booked = before.stream().mapToLong(JournalEvent::quantity).sum();
        if (booked + rest != u.filledQuantity()) return Optional.empty();
        if (booked == 0) return Optional.of(u.averagePrice());
        BigDecimal price = u.averagePrice().multiply(BigDecimal.valueOf(u.filledQuantity())).subtract(value(before))
                .divide(BigDecimal.valueOf(rest), 6, RoundingMode.HALF_UP).stripTrailingZeros();
        if (price.signum() <= 0) return Optional.empty();
        return Optional.of(price.scale() < 2 ? price.setScale(2) : price);
    }

    /** Average price of the bot's latest purchase of this stock, or null if the journal has none. */
    public static BigDecimal entryPrice(List<JournalEvent> journal, String symbol) {
        List<JournalEvent> buys = journal.stream()
                .filter(e -> e.type() == JournalEvent.Type.ENTRY_FILLED && symbol.equals(e.symbol())
                        && e.price() != null && e.quantity() != null && e.quantity() > 0).toList();
        if (buys.isEmpty()) return null;
        JournalEvent last = buys.getLast();
        List<JournalEvent> same = last.orderNumber() == null ? List.of(last)
                : buys.stream().filter(e -> last.orderNumber().equals(e.orderNumber())).toList();
        long qty = same.stream().mapToLong(JournalEvent::quantity).sum();
        return same.stream().map(e -> e.price().multiply(BigDecimal.valueOf(e.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal.valueOf(qty), 4, RoundingMode.HALF_UP);
    }

    /**
     * A closing order the journal says was sent, with no end recorded. {@code sold}: what is known to have been sold.
     * {@code orderId}: its number, written down before it was sent; null in lines of older versions.
     */
    public record OpenClose(String symbol, long sent, long sold, Instant sentAt, String orderId) {
    }

    private static final java.util.regex.Pattern CLOSE = java.util.regex.Pattern.compile("^close order (\\S+) sent.*");

    private static String closeId(String detail) {
        var m = CLOSE.matcher(detail);
        return m.matches() ? m.group(1) : null;
    }

    /** Is this line about another closing order than {@code c}? Only if both have a real number. */
    private static boolean otherOrder(OpenClose c, JournalEvent e) {
        String n = e.orderNumber();
        return c != null && c.orderId() != null && n != null && c.orderId().matches("\\d+") && n.matches("\\d+") && !n.equals(c.orderId());
    }

    public static List<OpenClose> closesWithoutEnd(List<JournalEvent> journal) {
        Map<String, OpenClose> open = new LinkedHashMap<>();
        for (JournalEvent e : journal) {
            if (e.symbol() == null) continue;
            long q = e.quantity() == null ? 0 : e.quantity();
            String detail = e.detail() == null ? "" : e.detail();
            OpenClose c = open.get(e.symbol());
            if (e.type() == JournalEvent.Type.FLATTENED) {
                open.put(e.symbol(), new OpenClose(e.symbol(), q, 0, e.time(), closeId(detail)));
            } else if (otherOrder(c, e)) {
                continue;
            } else if (c != null && e.type() == JournalEvent.Type.EXITED && detail.startsWith("closing")) {
                if (c.sold() + q == c.sent()) open.remove(e.symbol());
                else open.put(e.symbol(), new OpenClose(e.symbol(), c.sent(), c.sold() + q, c.sentAt(), c.orderId()));
            } else if (c != null && e.type() == JournalEvent.Type.ORDER_REJECTED && detail.startsWith("CLOSE")) {
                open.remove(e.symbol());
            }
        }
        return List.copyOf(open.values());
    }

    private static LocalDate day(Instant t, ZoneId zone) {
        return t.atZone(zone).toLocalDate();
    }
}
