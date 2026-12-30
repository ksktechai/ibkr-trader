package nz.co.ksktech.fillcheck;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Every trade stays in the count and keeps its booked result. What a flag would change is shown apart, and no other result is ever put in its place. */
final class Report {

    record Checked(Fills.Trade trade, Map<Fills.Part, Check.Finding> parts) {
        /** Not checked unless every order agrees with the broker's records; else the worst of its fills. */
        Check.Label label() {
            if (!trade.matched()) return Check.Label.NOT_CHECKED;               // whatever the market shows: it isn't shown to be about these fills
            var l = parts.values().stream().map(Check.Finding::label).toList();
            if (l.contains(Check.Label.HALT)) return Check.Label.HALT;
            if (l.contains(Check.Label.UNVERIFIED)) return Check.Label.UNVERIFIED;
            return l.isEmpty() || l.contains(Check.Label.NOT_CHECKED) ? Check.Label.NOT_CHECKED : Check.Label.SUPPORTED;
        }
    }

    private Report() { }

    static String text(List<Checked> all, List<String> problems, String records, Instant now) {
        List<Checked> done = all.stream().filter(c -> c.trade().result() != null).toList();
        StringBuilder s = new StringBuilder("Were the small-cap paper fills possible? " + now.toString().substring(0, 16).replace('T', ' ') + " UTC. Times are New York's.\nReport only. \"Consistent with nearby market activity\" is no proof: a fitting trade can come after the paper fill, and nobody can tell that a buyer was waiting at that instant.\n");
        for (String p : problems) s.append("\nNOT DONE: ").append(p);
        if (!problems.isEmpty()) s.append('\n');
        s.append('\n').append(records).append('\n');
        s.append("\nTotals (USD, the results in the bot's journal; the broker's own accounting can differ by cents)\n");
        s.append(sum("  all finished trades", done, c -> true));
        s.append(sum("  of these: consistent", done, c -> c.label() == Check.Label.SUPPORTED));
        s.append(sum("  halt overlap / unverified", done, c -> c.label() == Check.Label.HALT));
        s.append(sum("  unverified", done, c -> c.label() == Check.Label.UNVERIFIED));
        s.append(sum("  not checked", done, c -> c.label() == Check.Label.NOT_CHECKED));
        s.append(verdict(done));
        s.append("\nWinners and losers\n").append(split("  won", done, c -> c.trade().result().signum() > 0)).append(split("  lost", done, c -> c.trade().result().signum() <= 0));
        s.append("\nKinds of fill\n");
        for (Fills.Kind k : Fills.Kind.values()) {
            Map<Check.Label, Integer> n = new EnumMap<>(Check.Label.class);
            for (Checked c : all) c.parts().forEach((p, f) -> { if (p.kind() == k) n.merge(f.label(), 1, Integer::sum); });
            if (!n.isEmpty()) s.append("  ").append(name(k)).append(": ").append(counts(n)).append('\n');
        }
        s.append("\nTrade by trade\n");
        for (Checked c : all) {
            Fills.Trade t = c.trade();
            s.append("  ").append(t.sent().atZone(Halts.NY).toLocalDate()).append(' ').append(t.symbol()).append(", ").append(t.bought()).append(" shares, ")
                    .append(t.result() == null ? "not finished" : money(t.result())).append(": ").append(c.label().text).append('\n');
            for (String why : t.open()) s.append("    journal and broker don't agree: ").append(why).append('\n');
            c.parts().forEach((p, f) -> s.append("    ").append(name(p.kind())).append(' ').append(time(p.first().at(), false)).append(", ").append(p.shares()).append(" at ").append(p.first().price().toPlainString())
                    .append(": ").append(f.label().text).append(f.why().isEmpty() ? "" : " (" + f.why() + ")").append("\n      seen: ").append(f.seen()).append('\n'));
        }
        return s.toString();
    }

    /** Does a conclusion hang on trades that can't be relied on? */
    private static String verdict(List<Checked> done) {
        long flagged = done.stream().filter(c -> c.label() != Check.Label.SUPPORTED).count();
        if (flagged == 0) return "";
        int with = total(done, c -> true).signum(), without = total(done, c -> c.label() == Check.Label.SUPPORTED).signum();
        return "  " + (with != without ? "NO VERDICT MAY REST ON THIS: without the " + flagged + " flagged or unchecked trades the total isn't on the same side of zero.\n"
                : flagged + " of " + done.size() + " trades are flagged or unchecked. The total is on the same side of zero without them; every pass mark must be looked at both ways before a verdict.\n");
    }

    private static BigDecimal total(List<Checked> l, Predicate<Checked> p) { return l.stream().filter(p).map(c -> c.trade().result()).reduce(BigDecimal.ZERO, BigDecimal::add); }

    private static String sum(String name, List<Checked> l, Predicate<Checked> p) { return "%-30s %3d, %s%n".formatted(name, l.stream().filter(p).count(), money(total(l, p))); }

    private static String split(String name, List<Checked> l, Predicate<Checked> p) {
        Map<Check.Label, Integer> n = new EnumMap<>(Check.Label.class);
        l.stream().filter(p).forEach(c -> n.merge(c.label(), 1, Integer::sum));
        return name + ": " + (n.isEmpty() ? "none" : counts(n)) + "\n";
    }

    private static String counts(Map<Check.Label, Integer> n) { return String.join(", ", n.entrySet().stream().map(e -> e.getValue() + " " + e.getKey().text).toList()); }

    private static String name(Fills.Kind k) { return switch (k) { case ENTRY -> "purchase"; case STOP -> "stop"; case TARGET -> "target"; case OTHER_SALE -> "other sale"; }; }

    private static String money(BigDecimal b) { return (b.signum() > 0 ? "+" : "") + b.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(); }

    static String time(Instant i, boolean millis) { return DateTimeFormatter.ofPattern(millis ? "HH:mm:ss.SSS" : "HH:mm:ss").format(i.atZone(Halts.NY)); }
}
