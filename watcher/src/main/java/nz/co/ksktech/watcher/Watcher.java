package nz.co.ksktech.watcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/** One round a minute: look, decide what to say, say it (or only write it down), and tell Healthchecks.io "I'm here". */
final class Watcher {

    static final Duration STANDSTILL = Duration.ofMinutes(4), HERE = Duration.ofMinutes(5);
    /** 15 minutes after C2's last moment for a decision (UTC), the same moment all year. */
    static final LocalTime DAILY = LocalTime.of(2, 15);

    private final Function<Instant, List<Finding>> checks;
    private final Path quietFile;
    private final Own own;
    /** Null: only written down (the first week). */
    private final Outbox.Sender telegram;
    private final Runnable here;
    private final Consumer<String> log;
    private final Function<Instant, String> clock;
    private final Alarms alarms;
    private final Outbox outbox;
    private final boolean first;
    /** Whether the last round really sent its messages. */
    private boolean wasOn;
    private boolean begun;
    private Instant last, lastHere = Instant.MIN;
    private LocalDate dailyFor;

    Watcher(Function<Instant, List<Finding>> checks, Path quietFile, Own own, Outbox.Sender telegram, Runnable here, ZoneId zone, Consumer<String> log) throws IOException {
        this.checks = checks;
        this.quietFile = quietFile;
        this.own = own;
        this.telegram = telegram;
        this.here = here;
        this.log = log;
        DateTimeFormatter f = DateTimeFormatter.ofPattern("d MMM HH:mm", java.util.Locale.ENGLISH);
        clock = t -> f.format(t.atZone(zone));
        alarms = new Alarms(clock);
        List<String[]> saved = own.read("alarms.tsv"), rounds = own.read("round.tsv");
        alarms.load(saved);
        outbox = new Outbox(own, clock);
        first = rounds.isEmpty();
        if (!first) {
            last = Instant.parse(rounds.getFirst()[0]);
            dailyFor = rounds.getFirst()[1].isEmpty() ? null : LocalDate.parse(rounds.getFirst()[1]);
            wasOn = rounds.getFirst().length > 2 && rounds.getFirst()[2].equals("on");
        }
    }

    /** If what is to be said can't be written down, the round counts as not done: the next one finds and says it again. */
    void round(Instant now) throws IOException {
        List<String[]> before = alarms.save();
        LocalDate daily = dailyFor;
        boolean hadBegun = begun, on = wasOn;
        List<Alarms.Message> say;
        try {
            say = decide(now);
            if (telegram != null) outbox.add(say, now);
            else writeDown(say, now);
        } catch (IOException | RuntimeException e) {
            alarms.load(before);
            dailyFor = daily;
            begun = hadBegun;
            wasOn = on;
            throw e;
        }
        // From here on it can't get lost any more. A crash before the next two lines says it twice.
        own.write("alarms.tsv", alarms.save());
        own.write("round.tsv", List.<String[]>of(new String[]{now.toString(), dailyFor == null ? "" : dailyFor.toString(), telegram != null ? "on" : "off"}));
        last = now;
        if (telegram != null) {
            if (outbox.send(telegram, now)) {
                alarms.tellAgain();                                      // some may count as told that never went out
                own.write("alarms.tsv", alarms.save());
            }
            writeDown(say, now);
        }
        if (here != null && !outbox.failing(now) && !now.isBefore(lastHere.equals(Instant.MIN) ? now : lastHere.plus(HERE))) {
            lastHere = now;
            here.run();
        }
    }

    private void writeDown(List<Alarms.Message> say, Instant now) throws IOException {
        for (Alarms.Message m : say) {
            String line = clock.apply(now) + (telegram == null ? " WOULD SEND: " : " ") + m.text();
            own.append("log/" + now.atZone(ZoneOffset.UTC).toLocalDate() + ".txt", line);
            log.accept(line);
        }
    }

    private List<Alarms.Message> decide(Instant now) {
        List<Alarms.Message> say = new ArrayList<>();
        Quiet quiet = Quiet.read(quietFile);
        List<Finding> found = new ArrayList<>(checks.apply(now));
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        if (first && !begun) {
            alarms.ignoreOld(found, now);
            if (!now.atZone(ZoneOffset.UTC).toLocalTime().isBefore(DAILY)) dailyFor = today;
        } else if (last != null && Duration.between(last, now).compareTo(STANDSTILL) > 0) {
            alarms.startAgain(now);
            Instant from = last;
            if (quiet.times().stream().noneMatch(t -> t.area().equals("all") && t.from().isBefore(now) && t.until().isAfter(from))) {
                say.add(new Alarms.Message("WARNING, Watcher: the Mac or the watcher stood still from " + clock.apply(last) + " to " + clock.apply(now) + ". Nothing was watched then.", false));
            }
        } else if (!begun) alarms.startAgain(now);
        begun = true;
        if (telegram != null && !wasOn) alarms.tellAgain();
        wasOn = telegram != null;

        found.add(Finding.of("quiet-file", "watcher", quiet.unreadable() > 0, false, 0, "a line in the quiet times can't be read, so it makes nothing quiet"));
        for (Quiet.Time t : quiet.times()) if (!now.isBefore(t.from()) && now.isBefore(t.until()) && !alarms.events.containsKey(t.key())) {
            alarms.events.put(t.key(), now);
            say.add(new Alarms.Message("Quiet time for " + t.area() + " until " + clock.apply(t.until()) + (t.reason().isEmpty() ? "" : " (" + t.reason() + ")") + ". Urgent messages are quiet too.", false));
        }
        say.addAll(alarms.round(found, quiet, now));
        if (!today.equals(dailyFor) && !now.atZone(ZoneOffset.UTC).toLocalTime().isBefore(DAILY)) {
            dailyFor = today;
            say.add(new Alarms.Message(alarms.daily(quiet, now), false));
        }

        return say;
    }

    static boolean healthy(Path own, Instant now) {
        try {
            return Instant.parse(Files.readString(own.resolve("round.tsv")).split("\t")[0]).isAfter(now.minusSeconds(300));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
