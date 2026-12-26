package nz.co.ksktech.trader.journal;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Earlier days with orders that never got a day result: the bot was off when they ended. IB Gateway only gives the
 * executions of the current day, so what is missing from the journal can't be read any more (docs/RECOVERY.md).
 * Pure: no I/O, no clock, places nothing.
 */
public final class UnreadDays {

    private UnreadDays() {
    }

    /** {@code open}: the stocks whose orders or shares have no known end that day. Empty = only the day's result is missing. */
    public record Day(LocalDate date, List<String> open) {
    }

    public static List<Day> find(List<JournalEvent> journal, LocalDate from, LocalDate today, ZoneId zone) {
        TreeMap<LocalDate, List<JournalEvent>> days = new TreeMap<>();
        for (JournalEvent e : journal) {
            LocalDate d = e.time().atZone(zone).toLocalDate();
            if (!d.isBefore(from) && d.isBefore(today)) days.computeIfAbsent(d, k -> new ArrayList<>()).add(e);
        }
        List<Day> out = new ArrayList<>();
        days.forEach((d, events) -> {
            if (events.stream().anyMatch(e -> e.type() == JournalEvent.Type.DAY_SUMMARY)) return;
            TreeSet<String> symbols = new TreeSet<>();
            boolean traded = false;
            for (JournalEvent e : events) {
                if (e.symbol() == null) continue;
                switch (e.type()) {
                    case ENTRY_SUBMITTED, FLATTENED -> symbols.add(e.symbol());
                    case ENTRY_FILLED, EXITED -> {
                        symbols.add(e.symbol());
                        traded = true;
                    }
                    default -> { }
                }
            }
            List<String> open = symbols.stream().filter(s -> !ended(events, s)).toList();
            if (traded || !open.isEmpty()) out.add(new Day(d, open));
        });
        return out;
    }

    private static boolean ended(List<JournalEvent> day, String symbol) {
        int sent = 0;
        long bought = 0;
        long sold = 0;
        TreeSet<String> endedOrders = new TreeSet<>();
        int unnumbered = 0;
        boolean closing = false;
        boolean noResult = false;
        for (JournalEvent e : day) {
            if (!symbol.equals(e.symbol())) continue;
            long q = e.quantity() == null ? 0 : e.quantity();
            String detail = e.detail() == null ? "" : e.detail();
            boolean entryEnd = false;
            switch (e.type()) {
                case ENTRY_SUBMITTED -> sent++;
                case ENTRY_FILLED -> {
                    bought += q;
                    entryEnd = true;
                }
                case ENTRY_EXPIRED -> entryEnd = true;
                case EXITED -> {
                    sold += q;
                    if (detail.startsWith("closing")) closing = false;
                    if (q > 0 && e.pnl() == null && day.stream().noneMatch(x -> (detail + ", result").equals(x.detail()))) {
                        noResult = true;
                    }
                }
                case FLATTENED -> closing = true;
                case ORDER_REJECTED -> entryEnd = detail.startsWith("ENTRY");
                default -> { }
            }
            if (entryEnd) {
                if (e.orderNumber() == null) unnumbered++;
                else endedOrders.add(e.orderNumber());
            }
        }
        return endedOrders.size() + unnumbered >= sent && sold >= bought && !closing && !noResult;
    }
}
