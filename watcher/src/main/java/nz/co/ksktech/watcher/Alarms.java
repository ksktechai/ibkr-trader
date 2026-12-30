package nz.co.ksktech.watcher;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Pure: turns findings into messages. One when a problem has lasted long enough, one when it is over; an urgent one is repeated every hour, six times at most.
 * A problem that keeps coming and going is told once an hour (urgent: every 15 minutes). In a quiet time nothing is told, and what is still wrong afterwards is told then.
 */
final class Alarms {

    record Message(String text, boolean urgent) { }

    static final Duration AGAIN = Duration.ofHours(1), FLAPPING = Duration.ofHours(1), FLAPPING_URGENT = Duration.ofMinutes(15), KEEP = Duration.ofDays(30);
    static final int REPEATS = 6;
    static final Map<String, String> NAMES = Map.of("ibkr", "IBKR", "tiger", "Tiger trader", "collector", "Tiger collector", "c2", "C2 simulator", "watcher", "Watcher");

    /** A problem that lasts. {@code told} null: not told yet. */
    static final class Problem {
        final String id, area;
        boolean urgent;
        Instant since, told, lastSent;
        int repeats;
        String text;
        Problem(String id, String area) { this.id = id; this.area = area; }
    }

    final Map<String, Problem> open = new TreeMap<>();
    /** When a problem was last told, and which events were: they survive a restart. */
    final Map<String, Instant> lastTold = new HashMap<>(), events = new HashMap<>();
    private final Function<Instant, String> clock;

    Alarms(Function<Instant, String> clock) { this.clock = clock; }

    /** After a standstill the bots get their time again before anything is told. */
    void startAgain(Instant now) {
        for (Problem p : open.values()) if (p.told == null) p.since = now;
    }

    /** Messages were off and are on now, or some were lost: what is still wrong is told once more, for real. What is over, or happened in the meantime, isn't. */
    void tellAgain() {
        for (Problem p : open.values()) if (p.told != null) {
            p.told = null;
            p.lastSent = null;
            p.repeats = 0;
        }
        lastTold.clear();
    }

    /** The very first look: what already happened isn't news. */
    void ignoreOld(List<Finding> all, Instant now) {
        for (Finding f : all) if (f.state() == Finding.State.EVENT) events.put(f.id(), now);
    }

    List<Message> round(List<Finding> all, Quiet quiet, Instant now) {
        List<Message> out = new ArrayList<>();
        for (Finding f : all) {
            boolean silent = quiet.covers(f.area(), now);
            String name = NAMES.get(f.area());
            Problem p = open.get(f.id());
            switch (f.state()) {
                case EVENT -> {
                    if (events.containsKey(f.id())) events.put(f.id(), now);
                    else if (!silent) {
                        events.put(f.id(), now);
                        out.add(new Message("WARNING, " + name + ": " + f.text() + ".", false));
                    }
                }
                case OK, NOT_NOW -> {
                    if (p == null) continue;
                    open.remove(f.id());
                    if (p.told == null) continue;
                    out.add(new Message(f.state() == Finding.State.OK
                            ? "OK again, %s: \"%s\" is over. It began at %s.".formatted(name, p.text, clock.apply(p.since))
                            : "Not watched any more for now, %s: \"%s\" didn't recover while it was.".formatted(name, p.text), false));
                }
                case BAD -> {
                    if (p == null) {
                        p = new Problem(f.id(), f.area());
                        p.since = now;
                        open.put(f.id(), p);
                    }
                    boolean worse = f.urgent() && !p.urgent && p.told != null;
                    p.urgent = f.urgent();
                    p.text = f.text();
                    if (silent) continue;
                    if (p.told == null || worse) {
                        Instant before = lastTold.get(f.id());
                        boolean flapping = !worse && before != null && now.isBefore(before.plus(f.urgent() ? FLAPPING_URGENT : FLAPPING));
                        if (worse || !flapping && !now.isBefore(p.since.plus(f.hold()))) {
                            p.told = p.told == null ? now : p.told;
                            p.lastSent = now;
                            lastTold.put(f.id(), now);
                            out.add(new Message((f.urgent() ? "URGENT, " : "WARNING, ") + name + ": " + f.text() + ".", f.urgent()));
                        }
                    } else if (f.urgent() && p.repeats < REPEATS && !now.isBefore(p.lastSent.plus(AGAIN))) {
                        p.repeats++;
                        p.lastSent = now;
                        out.add(new Message("STILL URGENT since %s, %s: %s.%s".formatted(clock.apply(p.since), name, f.text(), p.repeats == REPEATS ? " This was the last reminder." : ""), true));
                    }
                }
            }
        }
        lastTold.values().removeIf(t -> t.isBefore(now.minus(KEEP)));
        events.values().removeIf(t -> t.isBefore(now.minus(KEEP)));
        return out;
    }

    /** The daily line: its absence is news too. */
    String daily(Quiet quiet, Instant now) {
        List<String> told = open.values().stream().map(p -> NAMES.get(p.area) + ": " + p.text + (p.told == null ? " (not told before: just seen, or a quiet time)" : "")).toList();
        List<String> still = quiet.times().stream().filter(t -> t.covers(t.area().equals("all") ? "ibkr" : t.area(), now)).map(t -> t.area() + " until " + clock.apply(t.until())).toList();
        return (told.isEmpty() ? "All well: IBKR, Tiger trader, collector, C2." : "Open now: " + String.join("; ", told) + ".") + (still.isEmpty() ? "" : " Quiet: " + String.join(", ", still) + ".");
    }

    // ---- kept over a restart -------------------------------------------------------------------------------

    List<String[]> save() {
        List<String[]> out = new ArrayList<>();
        for (Problem p : open.values()) out.add(new String[]{"problem", p.id, p.area, "" + p.urgent, "" + p.since, "" + p.told, "" + p.lastSent, "" + p.repeats, p.text});
        lastTold.forEach((k, v) -> out.add(new String[]{"told", k, v.toString()}));
        events.forEach((k, v) -> out.add(new String[]{"event", k, v.toString()}));
        return out;
    }

    void load(List<String[]> rows) {
        open.clear();
        lastTold.clear();
        events.clear();
        for (String[] r : rows) switch (r[0]) {
            case "problem" -> {
                Problem p = new Problem(r[1], r[2]);
                p.urgent = Boolean.parseBoolean(r[3]);
                p.since = time(r[4]); p.told = time(r[5]); p.lastSent = time(r[6]);
                p.repeats = Integer.parseInt(r[7]);
                p.text = r[8];
                open.put(p.id, p);
            }
            case "told" -> lastTold.put(r[1], time(r[2]));
            case "event" -> events.put(r[1], time(r[2]));
            default -> throw new IllegalStateException("unknown line in the watcher's own records");
        }
    }

    private static Instant time(String s) { return s.equals("null") ? null : Instant.parse(s).truncatedTo(ChronoUnit.SECONDS); }
}
