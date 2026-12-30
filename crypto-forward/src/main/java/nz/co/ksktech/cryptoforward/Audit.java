package nz.co.ksktech.cryptoforward;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Goes through a journal from the first line and works out every decision, fill and balance again from the prices in it. */
public final class Audit {

    public record Outcome(int decisions, int fills, int days, List<String> problems) {}

    private Audit() {}

    static List<Settings.Venue> venues(List<Event> all) { return List.of(Settings.Venue.values()).stream().filter(v -> start(all).contains(v.name())).toList(); }

    static List<Settings.Model> models(List<Event> all) {
        String s = start(all);
        List<String> named = List.of(s.substring(s.lastIndexOf('[') + 1, s.length() - 1).split(", "));
        return List.of(Settings.Model.values()).stream().filter(m -> named.contains(m.name())).toList();
    }

    private static String start(List<Event> all) {
        if (all.isEmpty() || !all.getFirst().type().equals("START")) throw new IllegalArgumentException("the journal doesn't begin with START");
        return all.getFirst().text("settings");
    }

    public static Outcome of(List<Event> all) {
        List<String> bad = new ArrayList<>();
        if (!start(all).startsWith(Settings.fingerprint())) bad.add("the journal was written with other settings: " + start(all));
        Ledger ledger = new Ledger(venues(all), models(all));
        Map<String, Event> seen = new HashMap<>();
        int decisions = 0, fills = 0, days = 0;
        for (Event e : all) {
            if (seen.put(e.id(), e) != null) bad.add("twice in the journal: " + e.id());
            Event again = null;
            try {
                switch (e.type()) {
                    case "DECISION" -> { decisions++; again = ledger.decide(ledger.books.get(e.text("book")), e.coin(), e.day(), e.recorded(), e.yes("late")); }
                    case "FILL" -> { fills++; again = fill(ledger, seen, e); }
                    case "DAY" -> { days++; again = ledger.day(ledger.books.get(e.text("book")), e.day(), e.recorded()); }
                    default -> { }
                }
                if (again != null && !again.data().toString().equals(e.data().toString())) bad.add(e.id() + ": journal " + e.data() + ", worked out again " + again.data());
                ledger.apply(e);
            } catch (RuntimeException x) {
                bad.add(e.id() + ": " + x.getMessage());
            }
        }
        return new Outcome(decisions, fills, days, bad);
    }

    private static Event fill(Ledger ledger, Map<String, Event> seen, Event e) {
        Book b = ledger.books.get(e.text("book"));
        LocalDate day = e.day();
        if (b.order(e.coin(), day) == null) throw new IllegalStateException("a fill without an order");
        Event source = seen.get(e.text("source"));
        if (source == null || !source.day().equals(day) || source.coin() != e.coin() || source.venue() != b.venue) throw new IllegalStateException("a fill without its own price");
        String side = e.text("side");
        if (!b.model.quotes) return ledger.fill(b, e.coin(), Ledger.past(b.model, side, source), e.recorded());
        if (!source.yes("valid")) throw new IllegalStateException("a fill with a rejected quote");
        if (side.equals("BUY") && Ledger.mustWait(b, e.coin(), source)) throw new IllegalStateException("a purchase with money that came after its price");
        return ledger.fill(b, e.coin(), Ledger.quote(b.venue, b.model, side, source, seen.get("LIMITS|" + b.venue + "|" + e.text("coin") + "|" + day)), e.recorded());
    }
}
