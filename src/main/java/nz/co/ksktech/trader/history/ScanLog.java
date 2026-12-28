package nz.co.ksktech.trader.history;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Every row IBKR's scanner returned, kept or dropped, with the reason: data/scans/DATE.csv. IBKR keeps no history
 * of past scans, so this file is the only record of which stocks were gapping on a day. The nightly history capture
 * reads it to know whose bars to save, and a future small-cap backtest can replay those days.
 */
public final class ScanLog {

    public static final String HEADER = "time_ny,purpose,rank,symbol,exchange,currency,stock_type,decision";

    /** One scanner row and what the bot did with it. {@code stockType} may be empty when it wasn't looked up. */
    public record Row(int rank, String symbol, String exchange, String currency, String stockType, String decision) {
    }

    private final Path dir;
    private final ZoneId zone;

    public ScanLog(Path dir, ZoneId zone) {
        this.dir = dir;
        this.zone = zone;
    }

    public Path file(LocalDate day) {
        return dir.resolve(day + ".csv");
    }

    /** Appends one scan's rows. {@code purpose} says which scan: "trading" (09:31-10:00) or "movers" (16:15). */
    public synchronized void append(Instant at, String purpose, List<Row> rows) {
        if (rows.isEmpty()) return;
        var t = at.atZone(zone);
        Path f = file(t.toLocalDate());
        String time = t.toLocalTime().withNano(0).toString();
        List<String> lines = new ArrayList<>();
        for (Row r : rows) {
            lines.add(String.join(",", time, purpose, Integer.toString(r.rank()), clean(r.symbol()), clean(r.exchange()),
                    clean(r.currency()), clean(r.stockType()), "\"" + r.decision().replace("\"", "'") + "\""));
        }
        try {
            Files.createDirectories(dir);
            if (!Files.exists(f)) Files.writeString(f, HEADER + "\n");
            Files.write(f, lines, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The US-listed, USD stocks that appeared in any scan on {@code day}, in first-seen order: whose bars to keep.
     * Foreign listings are left out (the bot can't trade them, so their bars are no use to a backtest).
     */
    public List<String> symbolsToKeep(LocalDate day, Set<String> usExchanges) {
        Path f = file(day);
        Set<String> out = new LinkedHashSet<>();
        if (!Files.exists(f)) return List.of();
        try {
            for (String line : Files.readAllLines(f)) {
                if (line.isBlank() || line.startsWith("time_ny")) continue;
                String[] c = line.split(",", 8);
                if (c.length < 8) continue;
                if ("USD".equals(c[5]) && usExchanges.contains(c[4]) && c[3].matches("[A-Z]{1,5}")) out.add(c[3]);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return List.copyOf(out);
    }

    /** The symbols the bot watched on {@code day} (decision "watched" in a trading scan). */
    public List<String> watched(LocalDate day) {
        Path f = file(day);
        Set<String> out = new LinkedHashSet<>();
        if (!Files.exists(f)) return List.of();
        try {
            for (String line : Files.readAllLines(f)) {
                if (line.isBlank() || line.startsWith("time_ny")) continue;
                String[] c = line.split(",", 8);
                if (c.length == 8 && "trading".equals(c[1]) && c[7].equals("\"watched\"")) out.add(c[3]);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return List.copyOf(out);
    }

    /** What the bot watched after each trading scan of {@code day}, by the scan's own time. */
    public java.util.SortedMap<java.time.LocalTime, List<String>> watchedAt(LocalDate day) {
        java.util.SortedMap<java.time.LocalTime, List<String>> out = new java.util.TreeMap<>();
        Path f = file(day);
        if (!Files.exists(f)) return out;
        try {
            for (String line : Files.readAllLines(f)) {
                String[] c = line.split(",", 8);
                if (c.length < 8 || !"trading".equals(c[1])) continue;
                List<String> at = out.computeIfAbsent(java.time.LocalTime.parse(c[0]), k -> new ArrayList<>());
                if (c[7].equals("\"watched\"")) at.add(c[3]);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    /**
     * A stock the trading scan offered that the bot's rules could have traded: watched, or left out only because
     * the bot already watched its maximum. {@code firstSeen} is its first scan; {@code watched} whether it was ever
     * in the bot's own watch list.
     */
    public record Candidate(String symbol, String exchange, java.time.LocalTime firstSeen, boolean watched) {
    }

    /** The day's {@link Candidate}s in first-seen order. Dropped rows (ETFs, foreign listings) are left out. */
    public List<Candidate> candidates(LocalDate day) {
        Path f = file(day);
        java.util.Map<String, Candidate> out = new java.util.LinkedHashMap<>();
        if (!Files.exists(f)) return List.of();
        try {
            for (String line : Files.readAllLines(f)) {
                if (line.isBlank() || line.startsWith("time_ny")) continue;
                String[] c = line.split(",", 8);
                if (c.length < 8 || !"trading".equals(c[1])) continue;
                boolean watched = c[7].equals("\"watched\"");
                if (!watched && !c[7].startsWith("\"not watched: already watching")) continue;
                java.time.LocalTime at = java.time.LocalTime.parse(c[0]);
                Candidate prev = out.get(c[3]);
                out.put(c[3], prev == null ? new Candidate(c[3], c[4], at, watched)
                        : new Candidate(c[3], prev.exchange(), prev.firstSeen(), prev.watched() || watched));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return List.copyOf(out.values());
    }

    /** The exchange each symbol was listed on in the day's scans (the last seen), for building contracts. */
    public java.util.Map<String, String> exchanges(LocalDate day) {
        Path f = file(day);
        java.util.Map<String, String> out = new java.util.HashMap<>();
        if (!Files.exists(f)) return out;
        try {
            for (String line : Files.readAllLines(f)) {
                if (line.isBlank() || line.startsWith("time_ny")) continue;
                String[] c = line.split(",", 8);
                if (c.length >= 8) out.put(c[3], c[4]);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    private static String clean(String v) {
        return v == null ? "" : v.replace(",", " ").replace("\"", "'");
    }
}
