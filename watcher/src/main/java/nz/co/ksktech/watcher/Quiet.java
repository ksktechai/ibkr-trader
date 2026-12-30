package nz.co.ksktech.watcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Quiet times for planned work, from a small file the owner writes on the Mac (watcher/quiet.sh). Every one has an end, at most three days after its start, so a
 * forgotten one can't switch the watcher off. A line that can't be read makes nothing quiet, and is said.
 */
record Quiet(List<Time> times, int unreadable) {

    record Time(Instant from, Instant until, String area, String reason) {
        boolean covers(String a, Instant now) { return !now.isBefore(from) && now.isBefore(until) && (area.equals("all") || area.equals(a)); }
        String key() { return "quiet " + from + " " + until + " " + area; }
    }

    static final Duration LONGEST = Duration.ofDays(3);
    static final Set<String> AREAS = Set.of("all", "ibkr", "tiger", "collector", "c2", "watcher");

    static Quiet read(Path file) {
        List<Time> out = new ArrayList<>();
        int bad = 0;
        try {
            if (Files.exists(file)) for (String l : Files.readAllLines(file)) {
                if (l.isBlank() || l.startsWith("#")) continue;
                try {
                    String[] f = l.split(",", 4);
                    Instant from = OffsetDateTime.parse(f[0].trim()).toInstant(), until = OffsetDateTime.parse(f[1].trim()).toInstant();
                    String area = f[2].trim();
                    if (!AREAS.contains(area) || !until.isAfter(from)) throw new IllegalArgumentException();
                    if (until.isAfter(from.plus(LONGEST))) until = from.plus(LONGEST);
                    out.add(new Time(from, until, area, f.length > 3 ? f[3].replaceAll("[^\\p{L}\\p{N} .,:-]", "").strip() : ""));
                } catch (RuntimeException e) {
                    bad++;
                }
            }
        } catch (IOException e) {
            bad++;
        }
        return new Quiet(List.copyOf(out), bad);
    }

    boolean covers(String area, Instant now) { return times.stream().anyMatch(t -> t.covers(area, now)); }
}
