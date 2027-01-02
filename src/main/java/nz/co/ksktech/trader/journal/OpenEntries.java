package nz.co.ksktech.trader.journal;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The buy orders whose end isn't in the journal: they may still buy, or have bought something nobody knows of. An end is that
 * order's own refusal or expiry, all of its shares bought, or a part bought and the rest cancelled. What happens to its
 * target or stop isn't, and neither is time: not a new day, and not the day's summary. What the broker can't settle, the
 * owner does: the bot pauses with {@link #question} as the reason, and the /resume after that is his answer. If the order
 * turns up at the broker after that, a line with {@link #openAgain} takes the answer back. Pure.
 */
public final class OpenEntries {

    private static final Pattern NUMBER = Pattern.compile(" \\| entry order (\\S+)$");

    private OpenEntries() {
    }

    /**
     * {@code orderId}: its number, written down before it was sent; null in lines of older versions.
     * {@code asked}: the owner has been asked and hasn't answered yet.
     */
    public record OpenEntry(String symbol, String orderId, long quantity, long bought, Instant sentAt, boolean asked) {
    }

    /** What is added to the text of a buy order's line in the journal. */
    public static String withNumber(String detail, String orderId) {
        return detail + " | entry order " + orderId;
    }

    /** What the owner is asked about an order of an earlier day. Names exactly this order. */
    public static String question(OpenEntry o, ZoneId zone) {
        return "how the buy order%s of %s of %s ended isn't known".formatted(o.orderId() == null ? "" : " " + o.orderId(), o.symbol(),
                o.sentAt().atZone(zone).toLocalDate());
    }

    /** The journal's line (ERROR) for an order that the owner had settled and that the broker lists after all. */
    public static String openAgain(OpenEntry o, ZoneId zone) {
        return "BUY ORDER OPEN AGAIN: " + question(o, zone);
    }

    public static List<OpenEntry> find(List<JournalEvent> journal, ZoneId zone) {
        return read(journal, zone, new ArrayList<>());
    }

    /** Those that only the owner's word ended. An order number given again since then isn't the old order's any more. */
    public static List<OpenEntry> endedByOwner(List<JournalEvent> journal, ZoneId zone) {
        List<OpenEntry> answered = new ArrayList<>();
        read(journal, zone, answered);
        return List.copyOf(answered);
    }

    private static List<OpenEntry> read(List<JournalEvent> journal, ZoneId zone, List<OpenEntry> answered) {
        List<OpenEntry> open = new ArrayList<>();
        for (JournalEvent e : journal) {
            if (e.type() == JournalEvent.Type.PAUSED) open.replaceAll(o -> question(o, zone).equals(e.detail()) ? with(o, true) : o);
            if (e.type() == JournalEvent.Type.RESUMED) {
                open.stream().filter(OpenEntry::asked).forEach(answered::add);
                open.removeIf(OpenEntry::asked);
            }
            if (e.type() == JournalEvent.Type.ERROR) {
                answered.stream().filter(o -> openAgain(o, zone).equals(e.detail())).forEach(o -> open.add(with(o, false)));
                answered.removeIf(o -> openAgain(o, zone).equals(e.detail()));
            }
            if (e.symbol() == null) continue;
            String detail = e.detail() == null ? "" : e.detail();
            if (e.type() == JournalEvent.Type.ENTRY_SUBMITTED) {
                Matcher m = NUMBER.matcher(detail);
                String id = m.find() ? m.group(1) : null;
                open.add(new OpenEntry(e.symbol(), id, e.quantity() == null ? 0 : e.quantity(), 0, e.time(), false));
                answered.removeIf(o -> id != null && id.equals(o.orderId()));
                continue;
            }
            int k = about(open, e);
            if (k < 0) continue;
            OpenEntry o = open.get(k);
            switch (e.type()) {
                case ENTRY_EXPIRED -> open.remove(k);
                case ORDER_REJECTED -> {
                    if (detail.startsWith("ENTRY")) open.remove(k);
                }
                case ENTRY_FILLED -> {
                    long bought = o.bought() + (e.quantity() == null ? 0 : e.quantity());
                    if (bought >= o.quantity() || detail.contains("rest cancelled")) open.remove(k);
                    else open.set(k, new OpenEntry(o.symbol(), o.orderId(), o.quantity(), bought, o.sentAt(), o.asked()));
                }
                default -> { }
            }
        }
        return List.copyOf(open);
    }

    private static OpenEntry with(OpenEntry o, boolean asked) {
        return new OpenEntry(o.symbol(), o.orderId(), o.quantity(), o.bought(), o.sentAt(), asked);
    }

    /** The open entry this line is about: same stock, and the same number if both have a real one. */
    private static int about(List<OpenEntry> open, JournalEvent e) {
        for (int k = open.size() - 1; k >= 0; k--) {
            OpenEntry o = open.get(k);
            if (!o.symbol().equals(e.symbol())) continue;
            String n = e.orderNumber();
            boolean other = n != null && o.orderId() != null && n.matches("\\d+") && o.orderId().matches("\\d+") && !n.equals(o.orderId());
            if (!other) return k;
        }
        return -1;
    }
}
