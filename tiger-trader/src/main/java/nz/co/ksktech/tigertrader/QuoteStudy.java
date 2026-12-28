package nz.co.ksktech.tigertrader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Keeps one row per look at an option chain (quotes/DATE.csv) and turns ten or more sessions into a report. For
 * finding out how old Tiger's option quotes are; no limit is applied to trading.
 */
public final class QuoteStudy implements Consumer<QuoteLook.Look> {

    static final int SESSIONS_NEEDED = 10;
    /** The external review's trial limits: counted, never applied. */
    static final double TRIAL_AGE_S = 30, TRIAL_SKEW_S = 10, TRIAL_DELTA = 0.010;
    /** Two looks closer together than this may honestly be the same. */
    static final double FROZEN_AFTER_S = 25;

    private final Path dir;
    private final ZoneId zone;
    private final Map<String, QuoteLook.Look> last = new HashMap<>();
    private final java.util.Set<Path> headerWritten = new java.util.HashSet<>();

    public QuoteStudy(Path dataDir, ZoneId zone) {
        this.dir = dataDir.resolve("quotes");
        this.zone = zone;
    }

    /** Never throws: a problem here must not reach the trading code that asked for the prices. */
    @Override
    public void accept(QuoteLook.Look look) {
        try {
            String key = look.underlying() + " " + look.expiry();
            String row = QuoteLook.row(look, last.get(key), zone);
            last.put(key, look);
            Path f = dir.resolve(look.received().atZone(zone).toLocalDate() + ".csv");
            Files.createDirectories(dir);
            // a new version of the bot may have other columns: its rows then follow their own header line
            if (!headerWritten.contains(f)) {
                boolean there = Files.exists(f) && Files.readAllLines(f).stream().filter(l -> l.startsWith("received_ms"))
                        .reduce((first, second) -> second).map(QuoteLook.HEADER::equals).orElse(false);
                if (!there) Files.writeString(f, QuoteLook.HEADER + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                headerWritten.add(f);
            }
            Files.writeString(f, row + "\n", StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            System.out.println("quote study: " + e);
        }
    }

    public String report(List<String> entryRows) {
        List<String> rows = new ArrayList<>();
        if (Files.isDirectory(dir)) {
            try (Stream<Path> files = Files.list(dir)) {
                for (Path f : files.filter(p -> p.toString().endsWith(".csv")).sorted().toList()) rows.addAll(Files.readAllLines(f));
            } catch (IOException e) {
                return "Quote study: cannot read " + dir + " (" + e.getMessage() + ")";
            }
        }
        return report(rows, entryRows);
    }

    /**
     * What one of Tiger's times did when the bid or ask changed, and when it didn't. Quotes without the time in both looks
     * are counted apart: they say nothing either way, and must not make the agreement look worse or better.
     */
    private static final class Steps {
        final String name;
        long missing, forward, same, back;

        Steps(String name) {
            this.name = name;
        }

        void add(Row r, String prefix) {
            missing += r.count(prefix + "_missing");
            forward += r.count(prefix + "_forward");
            same += r.count(prefix + "_same");
            back += r.count(prefix + "_back");
        }

        long comparable() {
            return forward + same + back;
        }

        String text() {
            long all = comparable() + missing;
            return String.format("%s %d quotes: time in both looks for %d (coverage %s), missing %d; of those %d, later %d (%s), "
                    + "unchanged %d, earlier %d", name, all, comparable(), pct(comparable(), all), missing, comparable(), forward,
                    pct(forward, comparable()), same, back);
        }
    }

    /** Ages of the quotes behind a decision, and how many of those quotes carried the time at all. */
    private static final class Ages {
        final List<Double> ages = new ArrayList<>();
        long expected;

        /** The oldest age in this row, or minus infinity. */
        double add(Row r, String quotes, String column) {
            expected += r.count(quotes);
            double worst = Double.NEGATIVE_INFINITY;
            for (String a : r.text(column).split("\\|")) {
                if (a.isEmpty()) continue;
                ages.add(Double.valueOf(a));
                worst = Math.max(worst, Double.parseDouble(a));
            }
            return worst;
        }

        String text() {
            return String.format("%s; coverage %s, missing %d of %d", spread(ages), pct(ages.size(), expected), expected - ages.size(), expected);
        }
    }

    private record Row(String[] f, Map<String, Integer> col) {
        String text(String c) {
            return f[col.get(c)];
        }

        long count(String c) {
            return Long.parseLong(text(c));
        }

        double number(String c, List<Double> into) {
            if (text(c).isEmpty()) return Double.NEGATIVE_INFINITY;
            into.add(Double.valueOf(text(c)));
            return Double.parseDouble(text(c));
        }
    }

    /** Pure: the diagnostic report. Says plainly when there are too few usable sessions to conclude anything. */
    static String report(List<String> rows, List<String> entryRows) {
        Map<String, Integer> col = new HashMap<>();
        String[] h = QuoteLook.HEADER.split(",");
        for (int i = 0; i < h.length; i++) col.put(h[i], i);
        boolean current = true;
        int otherColumns = 0;
        TreeSet<String> days = new TreeSet<>(), usable = new TreeSet<>();
        Steps midChanged = new Steps("bid/ask changed on"), midSame = new Steps("unchanged on"),
                markChanged = new Steps("bid/ask changed on"), markSame = new Steps("unchanged on");
        Ages parityMid = new Ages(), legMid = new Ages(), parityMark = new Ages(), legMark = new Ages();
        List<Double> parityMidSkew = new ArrayList<>(), legMidSkew = new ArrayList<>(), parityMarkSkew = new ArrayList<>(),
                legMarkSkew = new ArrayList<>(), allMidSkew = new ArrayList<>(), allMarkSkew = new ArrayList<>(), gaps = new ArrayList<>(), deltas = new ArrayList<>();
        Map<String, Integer> problems = new TreeMap<>(), refusals = new TreeMap<>();
        int looks = 0, pairs = 0, spaced = 0, frozen = 0, strikeChanges = 0, picked = 0, oldKey = 0, badSkew = 0, badDelta = 0, staleKey = 0;
        long quotes = 0, matches = 0, tigerMids = 0;
        for (String line : rows) {
            String[] f = line.split(",", -1);
            if (f[0].equals("received_ms")) {
                current = line.equals(QuoteLook.HEADER);
                continue;
            }
            if (!current || f.length != h.length) {
                otherColumns++;
                continue;
            }
            Row r = new Row(f, col);
            looks++;
            days.add(r.text("day"));
            quotes += r.count("two_sided");
            matches += r.count("tiger_mid_matches");
            tigerMids += r.count("tiger_mid_available");
            double oldest = Math.max(parityMid.add(r, "parity_quotes", "parity_mid_ages_s"), legMid.add(r, "leg_quotes", "leg_mid_ages_s"));
            parityMark.add(r, "parity_quotes", "parity_mark_ages_s");
            legMark.add(r, "leg_quotes", "leg_mark_ages_s");
            if (oldest > TRIAL_AGE_S) oldKey++;
            r.number("parity_mid_skew_s", parityMidSkew);
            r.number("leg_mid_skew_s", legMidSkew);
            if (r.number("decision_mid_skew_s", allMidSkew) > TRIAL_SKEW_S) badSkew++;
            r.number("decision_mark_skew_s", allMarkSkew);
            r.number("parity_mark_skew_s", parityMarkSkew);
            r.number("leg_mark_skew_s", legMarkSkew);
            r.number("gap", gaps);
            if (!r.text("problem").isEmpty()) problems.merge(r.text("problem").replaceAll("[0-9][0-9.-]*", "#"), 1, Integer::sum);
            if (!r.text("delta").isEmpty()) {
                picked++;
                double d = Double.parseDouble(r.text("delta")), off = 0;
                for (String c : List.of("delta_mild", "delta_steep")) {
                    if (!r.text(c).isEmpty()) off = Math.max(off, Math.abs(Double.parseDouble(r.text(c)) - d));
                }
                deltas.add(off);
                if (off > TRIAL_DELTA) badDelta++;
                if (r.text("strikes_possible").contains("|")) strikeChanges++;
            }
            if (r.count("compared") == 0) continue;
            pairs++;
            Steps here = new Steps("");
            here.add(r, "changed_mid");
            here.add(r, "unchanged_mid");
            if (here.comparable() > 0) usable.add(r.text("day"));
            midChanged.add(r, "changed_mid");
            midSame.add(r, "unchanged_mid");
            markChanged.add(r, "changed_mark");
            markSame.add(r, "unchanged_mark");
            if (Double.parseDouble(r.text("seconds_since_last_look")) >= FROZEN_AFTER_S) {
                spaced++;
                if (r.count("changed") == 0) frozen++;
                else if (r.count("key_unchanged") > 0) staleKey++;
            }
        }
        for (String line : entryRows) {
            String[] f = line.split(",", -1);
            if (f.length >= 8 && f[2].equals(StateStore.REFUSED)) refusals.merge(f[6], 1, Integer::sum);
        }
        StringBuilder sb = new StringBuilder(String.format("Tiger quote study: %d looks on %d dates%s; %d sessions with usable comparisons "
                + "(two looks in one session, with mid times in both)", looks, days.size(),
                days.isEmpty() ? "" : " (" + days.first() + " to " + days.last() + ")", usable.size()));
        sb.append(usable.size() < SESSIONS_NEEDED ? String.format(". %d needed: don't conclude anything yet.", SESSIONS_NEEDED) : ".");
        sb.append("\nHow old the quotes behind a decision are is NOT verified. No limit below is applied to trading.");
        if (otherColumns > 0) sb.append(String.format("%n%d rows from another version of the study are left out.", otherColumns));
        if (looks == 0) return sb.append("\n  entry refusals: ").append(counts(refusals)).toString();
        sb.append(String.format("%nDoes a time follow the quote? %d pairs of looks, %d comparable mid times, %d comparable mark times", pairs,
                midChanged.comparable() + midSame.comparable(), markChanged.comparable() + markSame.comparable()));
        sb.append("\n  mid time: ").append(midChanged.text()).append("\n  mid time: ").append(midSame.text());
        sb.append("\n  mark time: ").append(markChanged.text()).append("\n  mark time: ").append(markSame.text());
        sb.append(String.format("%n  Tiger's own mid price: given for %d of %d two-sided quotes (coverage %s), missing %d; equal to the middle of "
                + "bid and ask for %d of those %d (%s)", tigerMids, quotes, pct(tigerMids, quotes), quotes - tigerMids, matches, tigerMids,
                pct(matches, tigerMids)));
        sb.append("\nAge on arrival, if the times mean that (s)");
        sb.append("\n  parity quotes, mid time: ").append(parityMid.text()).append("\n  parity quotes, mark time: ").append(parityMark.text());
        sb.append("\n  the two legs, mid time: ").append(legMid.text()).append("\n  the two legs, mark time: ").append(legMark.text());
        sb.append("\nOldest to newest within one look (s)");
        sb.append("\n  parity quotes: mid ").append(spread(parityMidSkew)).append("; mark ").append(spread(parityMarkSkew));
        sb.append("\n  the two legs: mid ").append(spread(legMidSkew)).append("; mark ").append(spread(legMarkSkew));
        sb.append("\n  all of them together: mid ").append(spread(allMidSkew)).append("; mark ").append(spread(allMarkSkew));
        sb.append(String.format("%nPrices%n  frozen chains: %d of %d pairs at least %.0f s apart; chain moved but a quote behind the decision "
                + "didn't: %d (can be honest)", frozen, spaced, FROZEN_AFTER_S, staleKey));
        sb.append("\n  strikes disagree by (USD, below 0 = they agree): ").append(spread(gaps, "%.2f")).append("\n  chains that would be refused: ").append(counts(problems));
        sb.append("\n  delta could be off by: ").append(spread(deltas, "%.4f")).append(String.format("; strike would change in %d of %d", strikeChanges, picked));
        sb.append(String.format("%n  trial limits, counted only: age over %.0f s %d looks, skew over %.0f s %d, delta over %.3f %d",
                TRIAL_AGE_S, oldKey, TRIAL_SKEW_S, badSkew, TRIAL_DELTA, badDelta));
        return sb.append("\n  entry refusals: ").append(counts(refusals)).toString();
    }

    private static String spread(List<Double> v) {
        return spread(v, "%.1f");
    }

    private static String spread(List<Double> v, String fmt) {
        if (v.isEmpty()) return "none";
        List<Double> s = v.stream().sorted().toList();
        return String.format("median " + fmt + ", p95 " + fmt + ", max " + fmt, QuoteLook.percentile(s, 0.5), QuoteLook.percentile(s, 0.95), s.getLast());
    }

    private static String pct(long part, long whole) {
        return whole == 0 ? "n/a" : String.format("%.1f%%", 100.0 * part / whole);
    }

    private static String counts(Map<String, Integer> m) {
        return m.isEmpty() ? "none" : String.join(", ", m.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList());
    }
}
