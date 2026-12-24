package nz.co.ksktech.trader.journal;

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
        Map<String, Fill> latest = new LinkedHashMap<>();   // a repeat or a correction replaces the earlier version
        for (Fill f : fills) latest.merge(root(f.id()), f, (a, b) -> b.id().compareTo(a.id()) >= 0 ? b : a);
        Map<String, List<Fill>> orders = new LinkedHashMap<>();
        for (Fill f : latest.values()) {
            orders.computeIfAbsent(f.orderId() + "|" + f.symbol() + "|" + f.buy(), k -> new ArrayList<>()).add(f);
        }
        List<Found> out = new ArrayList<>();
        for (List<Fill> parts : orders.values()) {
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
        for (JournalEvent e : journal) {
            if (e.type() != type || !u.symbol().equals(e.symbol()) || e.quantity() == null) continue;
            String id = e.orderNumber();
            if (id == null ? day(e.time(), zone).equals(day(time, zone)) : id.equals(u.orderId())) n += e.quantity();
        }
        return n;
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

    /** A closing order the journal says was sent, with no end recorded. {@code sold}: what is known to have been sold. */
    public record OpenClose(String symbol, long sent, long sold, Instant sentAt) {
    }

    public static List<OpenClose> closesWithoutEnd(List<JournalEvent> journal) {
        Map<String, OpenClose> open = new LinkedHashMap<>();
        for (JournalEvent e : journal) {
            if (e.symbol() == null) continue;
            long q = e.quantity() == null ? 0 : e.quantity();
            String detail = e.detail() == null ? "" : e.detail();
            OpenClose c = open.get(e.symbol());
            if (e.type() == JournalEvent.Type.FLATTENED) {
                open.put(e.symbol(), new OpenClose(e.symbol(), q, 0, e.time()));
            } else if (c != null && e.type() == JournalEvent.Type.EXITED && detail.startsWith("closing")) {
                if (c.sold() + q >= c.sent()) open.remove(e.symbol());
                else open.put(e.symbol(), new OpenClose(e.symbol(), c.sent(), c.sold() + q, c.sentAt()));
            } else if (c != null && e.type() == JournalEvent.Type.ORDER_REJECTED && detail.startsWith("CLOSE")) {
                open.remove(e.symbol());
            }
        }
        return List.copyOf(open.values());
    }

    /** IBKR's execution ids end in a version number; a correction is the same id with a higher one. */
    private static String root(String id) {
        int dot = id.lastIndexOf('.');
        return dot < 0 ? id : id.substring(0, dot);
    }

    private static LocalDate day(Instant t, ZoneId zone) {
        return t.atZone(zone).toLocalDate();
    }
}
