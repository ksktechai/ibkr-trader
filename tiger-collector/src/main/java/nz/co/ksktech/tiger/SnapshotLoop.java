package nz.co.ksktech.tiger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Which snapshot is due, by the clock. It looks at the clock at least every 30 seconds: one long wait stands still while the computer sleeps, and
 * on 28 December 2026 that cost two snapshots and delayed a third by an hour. What was taken is written down per symbol ({@code DATE.csv}), so
 * a restart takes nothing twice. A snapshot that comes too late isn't taken, because its prices belong to another moment: it is reported once.
 */
public final class SnapshotLoop {

    /** Waits; a computer that sleeps meanwhile makes it longer. */
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** Takes one snapshot of the given symbols and calls {@code done} after each one. */
    public interface Runner {
        void run(List<String> symbols, LocalTime planned, Instant now, Consumer<Collector.Result> done);
    }

    /** Is the file of a planned snapshot already there? A file is complete as soon as it has its name. */
    public interface Saved {
        boolean has(LocalDate day, LocalTime planned, boolean daily, String symbol);
    }

    /** In a day's records: the owner has been told what was missed of this snapshot. */
    static final String ALL = "*", TOLD = "told";

    static final Duration LOOK = Duration.ofSeconds(30);
    static final Duration INTRADAY_LATE = Duration.ofMinutes(10);
    /** Until 5 minutes before the close, on half days too. */
    static final Duration DAILY_LATE = Duration.ofMinutes(25);
    /** How far back a day without the program is still reported. */
    private static final int DAYS_BACK = 7;

    /** One planned snapshot. */
    private record Slot(LocalDate day, LocalTime time, boolean daily) {
        String name() { return (daily ? "daily " : "") + time; }
    }

    private final Path records;
    private final Supplier<Instant> clock;
    private final Sleeper sleeper;
    private final ZoneId zone;
    private final LocalTime dailyTime;
    private final List<LocalTime> intradayTimes;
    private final List<String> dailySymbols;
    private final List<String> intradaySymbols;
    private final Runner daily;
    private final Runner intraday;
    private final Saved saved;
    private final Consumer<String> notifier;
    private final Consumer<String> log;
    /** The very first run isn't blamed for the hours before it. */
    private final Instant started;

    public SnapshotLoop(Path records, Supplier<Instant> clock, Sleeper sleeper, ZoneId zone, LocalTime dailyTime,
                        List<LocalTime> intradayTimes, List<String> dailySymbols, List<String> intradaySymbols,
                        Runner daily, Runner intraday, Saved saved, Consumer<String> notifier, Consumer<String> log) {
        this.records = records;
        this.clock = clock;
        this.sleeper = sleeper;
        this.zone = zone;
        this.dailyTime = dailyTime;
        this.intradayTimes = intradayTimes;
        this.dailySymbols = dailySymbols;
        this.intradaySymbols = intradaySymbols;
        this.daily = daily;
        this.intraday = intraday;
        this.saved = saved;
        this.notifier = notifier;
        this.log = log;
        started = clock.get();
    }

    /** One look at the clock: does what is due, or waits a little. */
    public void round() throws InterruptedException {
        Instant now = clock.get();
        LocalDate today = now.atZone(zone).toLocalDate(), last = lastRecorded(today);
        boolean firstRun = last == null;
        List<Slot> due = new ArrayList<>(), missed = new ArrayList<>();
        for (LocalDate d = firstRun ? today : last; !d.isAfter(today); d = d.plusDays(1)) {
            for (Slot s : slots(d)) {
                Instant at = d.atTime(s.time()).atZone(zone).toInstant();
                if (now.isBefore(at)) continue;
                boolean stillInTime = Duration.between(at, now).compareTo(s.daily() ? DAILY_LATE : INTRADAY_LATE) <= 0;
                for (String x : open(s)) {
                    if (saved.has(d, s.time(), s.daily(), x)) record(s, x, "saved");      // the power went between the file and its record
                    else if (!stillInTime) record(s, x, "missed");
                }
                if (stillInTime && !open(s).isEmpty()) due.add(s);
                Map<String, String> r = recorded(s);
                if (r.containsValue("missed") && !r.containsKey(ALL)) {
                    if (TradingDays.on(d) && !(firstRun && at.isBefore(started))) missed.add(s);
                    else record(s, ALL, "not expected");
                }
            }
        }
        // First the warning, then its record, then the snapshot that is due: a crash in between can say it twice, never lose it.
        if (!missed.isEmpty()) {
            notifier.accept("WARNING: collector snapshots not taken (New York time): " + String.join(", ", missed.stream().map(s -> s.day() + " " + s.name()).toList())
                    + ". The computer was asleep or off, or the collector wasn't running. Trading isn't affected.");
            missed.forEach(s -> record(s, ALL, TOLD));
        }
        if (!due.isEmpty()) {
            Slot s = due.getFirst();
            List<String> open = open(s);
            log.accept("snapshot " + s.name() + " of " + open);
            (s.daily() ? daily : intraday).run(open, s.time(), now, r -> record(s, r.symbol(), r.outcome()));
            return;
        }
        sleeper.sleep(LOOK.toMillis());
    }

    /** A day's planned snapshots, earliest first. On a half day the daily one is at 12:30, and none is taken after the close. */
    private List<Slot> slots(LocalDate d) {
        if (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) return List.of();
        boolean half = EarlyClose.on(d);
        List<Slot> out = new ArrayList<>();
        for (LocalTime t : intradayTimes) if (!half || t.isBefore(EarlyClose.CLOSE)) out.add(new Slot(d, t, false));
        out.add(new Slot(d, half ? EarlyClose.CLOSE.minusMinutes(30) : dailyTime, true));
        out.sort(java.util.Comparator.comparing(Slot::time));
        return out;
    }

    private Path file(LocalDate d) { return records.resolve(d + ".csv"); }

    private LocalDate lastRecorded(LocalDate today) {
        for (int k = 0; k <= DAYS_BACK; k++) if (Files.exists(file(today.minusDays(k)))) return today.minusDays(k);
        return null;
    }

    /** The symbols of a snapshot that aren't settled yet. */
    private List<String> open(Slot s) {
        List<String> open = new ArrayList<>(s.daily() ? dailySymbols : intradaySymbols);
        open.removeAll(recorded(s).keySet());
        return open;
    }

    /** What is settled of a snapshot, by symbol: saved, skipped, failed or missed. */
    private Map<String, String> recorded(Slot s) {
        Map<String, String> out = new HashMap<>();
        if (!Files.exists(file(s.day()))) return out;
        try {
            setAsideCutOffLine(file(s.day()));
            for (String line : Files.readAllLines(file(s.day()))) {
                String[] f = line.split(",", 4);
                if (f.length == 4 && f[0].equals(s.name())) out.putIfAbsent(f[1], f[3]);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    /** A line without its end was cut off by a crash. It goes to a file beside, so that the next line begins cleanly. */
    static void setAsideCutOffLine(Path f) throws IOException {
        byte[] all = Files.readAllBytes(f);
        int end = all.length;
        while (end > 0 && all[end - 1] != '\n') end--;
        if (end == all.length) return;
        Files.write(f.resolveSibling(f.getFileName() + ".cut-off"), (new String(all, end, all.length - end, java.nio.charset.StandardCharsets.UTF_8) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        Files.write(tmp, java.util.Arrays.copyOf(all, end));
        Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    /** What is planned, for the watcher: {@code KIND,TIME,SYMBOL SYMBOL ...}. Written at every start. */
    public void writePlan() {
        StringBuilder p = new StringBuilder("daily," + dailyTime + "," + String.join(" ", dailySymbols) + "\n");
        if (!intradaySymbols.isEmpty()) for (LocalTime t : intradayTimes) p.append("same-day,").append(t).append(',').append(String.join(" ", intradaySymbols)).append('\n');
        try {
            Files.createDirectories(records);
            Path tmp = records.resolve("plan.tmp");
            Files.writeString(tmp, p);
            Files.move(tmp, records.resolve("plan.csv"), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void record(Slot s, String symbol, String outcome) {
        try {
            Files.createDirectories(records);
            if (Files.exists(file(s.day()))) setAsideCutOffLine(file(s.day()));
            Files.writeString(file(s.day()), s.name() + "," + symbol + "," + clock.get().atZone(zone).toLocalDateTime().withNano(0) + ","
                    + outcome.replaceAll("[\\s,]+", " ") + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
