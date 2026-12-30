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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Was the work done? Reads what the bots leave behind and changes nothing (docs/WATCHER.md has the same list in words). Each area is looked at on its own: if one
 * can't be read, that is said, its problems stay as they were, and the others go on.
 */
public final class Checks {

    static final ZoneId NY = ZoneId.of("America/New_York");
    static final Duration SCAN = Duration.ofMinutes(10), SIGN = Duration.ofMinutes(10), PRICES = Duration.ofMinutes(15), SAME_PRICE = Duration.ofMinutes(30);
    static final long LOW_DISK = 10_000_000_000L;
    /** How many minutes after its planned time a snapshot must be there. */
    static final int INTRADAY_AFTER = 15, DAILY_AFTER = 30;

    /** @param health the answer of the IBKR bot's health page: 200, 503, or 0 for no answer */
    public record Places(Path ibkr, Path tiger, Path collector, Path c2, IntSupplier health, java.util.function.LongSupplier freeDisk) { }

    private interface Area { void look(List<Finding> out) throws IOException; }

    private final Places at;

    public Checks(Places at) { this.at = at; }

    public List<Finding> all(Instant now) {
        List<Finding> out = new ArrayList<>();
        area("ibkr", out, o -> ibkr(now, o));
        area("tiger", out, o -> tiger(now, o));
        area("collector", out, o -> collector(now, o));
        area("c2", out, o -> c2(now, o));
        area("watcher", out, o -> {
            long free = at.freeDisk().getAsLong();
            o.add(Finding.of("disk", "watcher", free < LOW_DISK, false, 5, "Docker's disk has only %.1f GB left".formatted(free / 1e9)));
        });
        return out;
    }

    private static void area(String name, List<Finding> all, Area a) {
        List<Finding> out = new ArrayList<>();
        String problem = null;
        try {
            a.look(out);
            all.addAll(out);
        } catch (IOException | RuntimeException e) {
            problem = e.getClass().getSimpleName();                     // never the message: it could hold a line of a bot's file
        }
        all.add(Finding.of("read-" + name, name, problem != null, false, 5, "the watcher can't read the records (" + problem + "), so it sees nothing here"));
    }

    // ---- IBKR ----------------------------------------------------------------------------------------------

    private void ibkr(Instant now, List<Finding> out) throws IOException {
        var t = now.atZone(NY);
        LocalDate day = t.toLocalDate();
        LocalTime time = t.toLocalTime(), close = TradingDays.close(day);
        boolean open = TradingDays.on(day);

        if (open && within(time, "08:00", "17:00")) {
            int h = at.health().getAsInt();
            out.add(Finding.of("ibkr-health", "ibkr", h != 200, true, 10, h == 503 ? "the bot runs, but isn't connected to IBKR" : "the bot doesn't answer"));
        } else out.add(Finding.notNow("ibkr-health", "ibkr"));

        List<String> journal = lines(at.ibkr(), "journal.jsonl");
        boolean orderToday = false, paused = false, summary = false;
        Map<String, Long> held = new TreeMap<>();
        for (String l : journal) {
            String type = field(l, "type"), when = field(l, "time");
            if (type == null || when == null) continue;
            LocalDate d = Instant.parse(when).atZone(NY).toLocalDate();
            if (type.equals("PAUSED")) paused = true;
            if (type.equals("RESUMED")) paused = false;
            if (d.equals(day)) {
                orderToday |= type.equals("ENTRY_SUBMITTED");
                summary |= type.equals("DAY_SUMMARY");
            }
            if (!d.isBefore(day.minusDays(7)) && (type.equals("ENTRY_FILLED") || type.equals("EXITED")) && number(l, "quantity") != null) {
                held.merge(field(l, "symbol"), type.equals("EXITED") ? -number(l, "quantity") : number(l, "quantity"), Long::sum);
            }
        }
        held.values().removeIf(q -> q <= 0);
        boolean marketOpen = open && !time.isBefore(LocalTime.of(9, 30)) && time.isBefore(close.plusMinutes(5));
        out.add(marketOpen ? Finding.notNow("ibkr-held", "ibkr") : Finding.of("ibkr-held", "ibkr", !held.isEmpty(), true, 0,
                "shares bought and not sold, and the market is closed: " + String.join(", ", held.keySet())));

        // The scan. Not judged once an order was sent (the bot then has reasons to stop looking), while paused, or when nothing is on its list.
        String scans = "scans/" + day + ".csv", checks = "smallcap/" + day + ".csv";
        if (open && within(time, "09:42", "10:30") && !orderToday && !paused) {
            LocalTime lastScan = null, lastCheck = null;
            boolean watching = false;
            for (String l : lines(at.ibkr(), scans)) {
                String[] f = l.split(",", 8);
                if (f.length < 8 || !f[1].equals("trading")) continue;
                LocalTime s = LocalTime.parse(f[0]);
                if (!s.equals(lastScan)) watching = false;
                lastScan = s;
                watching |= f[7].equals("\"watched\"");
            }
            TreeMap<LocalTime, Boolean> late = new TreeMap<>();              // each minute: were all its prices late?
            for (String l : lines(at.ibkr(), checks)) {
                String[] f = l.split(",", 3);
                if (f.length < 3 || !f[0].matches("\\d\\d:\\d\\d.*")) continue;
                lastCheck = LocalTime.parse(f[0]);
                late.merge(lastCheck.truncatedTo(java.time.temporal.ChronoUnit.MINUTES), l.contains("minutes behind"), Boolean::logicalAnd);
            }
            LocalTime last = lastScan == null ? lastCheck : lastCheck == null || lastScan.isAfter(lastCheck) ? lastScan : lastCheck;
            boolean quietIsFine = last != null && time.isAfter(LocalTime.of(10, 0)) && !watching;
            out.add(Finding.of("ibkr-scan", "ibkr", !quietIsFine && (last == null || Duration.between(last, time).compareTo(SCAN) > 0), false, 2,
                    last == null ? "no scan of small caps today (or the scan found nothing)" : "no new small-cap check since " + last.withNano(0) + " New York"));
            boolean stale = late.size() >= 3 && late.descendingMap().values().stream().limit(3).allMatch(x -> x);
            out.add(Finding.of("ibkr-prices", "ibkr", stale, false, 0, "IBKR's prices come late, so the bot doesn't trade. Is the price subscription still active?"));
        } else {
            out.add(Finding.notNow("ibkr-scan", "ibkr"));
            out.add(Finding.notNow("ibkr-prices", "ibkr"));
        }
        out.add(open && within(time, "16:30", "23:59") ? Finding.of("ibkr-day", "ibkr", !summary, false, 0, "no summary of the day") : Finding.notNow("ibkr-day", "ibkr"));
        if (open && within(time, "18:00", "23:59") && Files.exists(at.ibkr().resolve(scans))) {
            out.add(Finding.of("ibkr-bars", "ibkr", !hasFiles(at.ibkr().resolve("history").resolve(day.toString())), false, 0, "the day's minute prices weren't saved"));
        } else out.add(Finding.notNow("ibkr-bars", "ibkr"));
    }

    // ---- Tiger trader --------------------------------------------------------------------------------------

    private void tiger(Instant now, List<Finding> out) throws IOException {
        var t = now.atZone(NY);
        LocalDate day = t.toLocalDate();
        LocalTime time = t.toLocalTime(), end = TradingDays.close(day).minusMinutes(10);
        out.add(Finding.of("tiger-halt", "tiger", Files.exists(at.tiger().resolve("HALT")), true, 0, "the trader has HALTED itself and needs you (its own message says why)"));

        Map<String, String> h = new HashMap<>();
        for (String l : lines(at.tiger(), "heartbeat.txt")) if (l.contains("=")) h.put(l.substring(0, l.indexOf('=')), l.substring(l.indexOf('=') + 1));
        Instant sign = later(instant(h.get("round_started")), instant(h.get("round_finished")));
        String spreads = h.getOrDefault("open", "unknown");
        boolean nothingOpen = spreads.equals("0");
        String what = nothingOpen ? "no spread is open" : spreads.equals("unknown") ? "whether a spread is open isn't known" : "a spread is open (" + spreads.replaceFirst("^\\d+ ", "") + ")";
        boolean hours = TradingDays.on(day) && !time.isBefore(LocalTime.of(9, 46)) && time.isBefore(end);
        boolean silent = older(sign, now, SIGN);
        out.add(Finding.of("tiger-alive", "tiger", silent, hours && !nothingOpen, 5, (sign == null ? "no sign of life" : "no sign of life since " + sign.atZone(NY).toLocalDateTime().withNano(0) + " New York") + "; " + what));

        // The rest needs a trader that is alive: otherwise it would be the same news twice.
        if (hours && !silent) {
            Instant from = day.atTime(9, 46).atZone(NY).toInstant(), ok = later(instant(h.get("check_ok")), from);
            out.add(Finding.of("tiger-check", "tiger", older(ok, now, SIGN), !nothingOpen, 5, "the trader runs, but no check has gone well since " + ok.atZone(NY).toLocalTime().withNano(0) + " New York; " + what));
        } else if (!hours) out.add(Finding.notNow("tiger-check", "tiger"));
        if (hours && !silent && !nothingOpen && !spreads.equals("unknown") && time.isAfter(LocalTime.of(10, 5))) {
            Instant from = later(instant(h.get("program_started")), day.atTime(9, 46).atZone(NY).toInstant());
            Map<String, String> got = perSpread(h.get("open_prices")), moved = perSpread(h.get("open_moved"));
            String none = null, same = null;
            for (String s : spreads.replaceFirst("^\\d+ ?", "").split(" ")) {
                Instant g = got.getOrDefault(s, "never").equals("never") ? null : instant(got.get(s)), m = moved.getOrDefault(s, "never").equals("never") ? null : instant(moved.get(s));
                if (older(later(g, from), now, PRICES)) none = s;
                else if (g != null && older(later(m, from), g, SAME_PRICE)) same = s;
            }
            out.add(Finding.of("tiger-prices", "tiger", none != null || same != null, false, 5, none != null
                    ? "the open spread " + none + " has had no usable bid and ask for over 15 minutes" : "the prices of the open spread " + same + " haven't changed for over 30 minutes, so they may be old (how old isn't known)"));
        } else if (!hours || nothingOpen) out.add(Finding.notNow("tiger-prices", "tiger"));
    }

    private static Map<String, String> perSpread(String s) {
        Map<String, String> out = new HashMap<>();
        if (s != null) for (String p : s.split(" ")) if (p.contains("=")) out.put(p.substring(0, p.indexOf('=')), p.substring(p.indexOf('=') + 1));
        return out;
    }

    // ---- collector -----------------------------------------------------------------------------------------

    private void collector(Instant now, List<Finding> out) throws IOException {
        var t = now.atZone(NY);
        LocalDate day = t.toLocalDate();
        if (!TradingDays.on(day)) return;
        LocalTime close = TradingDays.close(day);
        // What is planned comes from the collector itself, so other settings there can't fool the watcher.
        List<String> plan = lines(at.collector(), "snapshots/plan.csv");
        out.add(Finding.of("collector-plan", "collector", plan.isEmpty(), false, 5, "the collector has left no plan of its snapshots, so they aren't watched (an older version, or it never started)"));
        Map<String, Map<String, String>> got = new HashMap<>();
        for (String l : lines(at.collector(), "snapshots/" + day + ".csv")) {
            String[] f = l.split(",", 4);
            if (f.length == 4) got.computeIfAbsent(f[0], k -> new HashMap<>()).putIfAbsent(f[1], f[3]);
        }
        for (String p : plan) {
            String[] f = p.split(",", 3);
            boolean daily = f[0].equals("daily");
            LocalTime s = daily && close.isBefore(LocalTime.of(16, 0)) ? close.minusMinutes(30) : LocalTime.parse(f[1]);
            if (!daily && !s.isBefore(close) || t.toLocalTime().isBefore(s.plusMinutes(daily ? DAILY_AFTER : INTRADAY_AFTER))) continue;
            String name = (daily ? "daily " : "") + s;
            Map<String, String> r = got.getOrDefault(name, Map.of());
            List<String> planned = java.util.Arrays.stream(f[2].split(" ")).filter(x -> !x.isBlank()).distinct().toList();
            List<String> missing = planned.stream().filter(x -> !r.getOrDefault(x, "").equals("saved") && !r.getOrDefault(x, "").startsWith("skipped")).toList();
            boolean closed = !planned.isEmpty() && planned.stream().allMatch(x -> r.getOrDefault(x, "").startsWith("skipped: no trade today"));
            if (!missing.isEmpty()) {
                out.add(Finding.event("collector " + day + " " + name, "collector", "the " + name + " snapshot of " + day + (missing.size() == planned.size() ? " isn't there" : " is incomplete, missing: " + String.join(", ", missing)) + ". Trading isn't affected"));
            } else if (closed) out.add(Finding.event("collector " + day + " " + name, "collector", "nothing was saved in the " + name + " snapshot of " + day + ": Tiger showed no trade today. Is the exchange closed? Trading isn't affected"));
        }
    }

    // ---- C2 simulator --------------------------------------------------------------------------------------

    private void c2(Instant now, List<Finding> out) throws IOException {
        if (!Files.isDirectory(at.c2())) throw new java.nio.file.NoSuchFileException("storage");
        Path sign = at.c2().resolve("alive");
        Instant alive = null;
        try {
            if (Files.exists(sign)) alive = instant(Files.readString(sign));
        } catch (java.time.format.DateTimeParseException e) {
            return;                                                     // being written this moment: look again next time
        }
        out.add(Finding.of("c2-alive", "c2", older(alive, now, SIGN), false, 5, "the simulator gives no sign of life" + (alive == null ? "" : " since " + alive.toString().substring(0, 16).replace('T', ' ') + " UTC")));
        var t = now.atZone(ZoneOffset.UTC);
        String today = t.toLocalDate().toString();
        boolean kraken = false, binance = false;
        int alerts = 0;
        for (String l : lines(at.c2(), "journal.jsonl")) {
            String type = field(l, "type");
            if ("DECIDED".equals(type) && today.equals(field(l, "day"))) {
                kraken |= "KRAKEN".equals(field(l, "venue"));
                binance |= "BINANCE".equals(field(l, "venue"));
            }
            if ("ALERT".equals(type)) {
                alerts++;
                out.add(Finding.event("c2 " + field(l, "id"), "c2", "the simulator's own alert: " + field(l, "text")));
            }
        }
        if (t.toLocalTime().isBefore(LocalTime.of(1, 30))) out.add(Finding.notNow("c2-decision", "c2"));
        else out.add(Finding.of("c2-decision", "c2", !(kraken && binance), false, 0, "no decision today for " + (kraken ? "Binance" : binance ? "Kraken" : "either market")));
    }

    // ---- reading -------------------------------------------------------------------------------------------

    /** Every finished line. The last one is left out while it has no line end: a bot may be writing it. No file: nothing. No storage: an error. */
    private static List<String> lines(Path storage, String file) throws IOException {
        if (!Files.isDirectory(storage)) throw new java.nio.file.NoSuchFileException("storage");
        Path f = storage.resolve(file);
        if (!Files.exists(f)) return List.of();
        String s = Files.readString(f);
        return s.substring(0, s.lastIndexOf('\n') + 1).lines().filter(l -> !l.isBlank()).toList();
    }

    private static boolean hasFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return false;
        try (Stream<Path> s = Files.list(dir)) { return s.findAny().isPresent(); }
    }

    private static boolean within(LocalTime t, String from, String to) { return !t.isBefore(LocalTime.parse(from)) && t.isBefore(LocalTime.parse(to)); }

    private static boolean older(Instant t, Instant now, Duration than) { return t == null || Duration.between(t, now).compareTo(than) > 0; }

    private static Instant later(Instant a, Instant b) { return a == null ? b : b == null || a.isAfter(b) ? a : b; }

    private static Instant instant(String s) { return s == null || s.isBlank() ? null : Instant.parse(s.trim()); }

    /** A text field of one JSON line. Quotes inside a text are escaped there, so they can't look like a field. */
    static String field(String line, String name) {
        Matcher m = Pattern.compile("(?<!\\\\)\"" + name + "\":\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(line);
        return m.find() ? m.group(1) : null;
    }

    static Long number(String line, String name) {
        Matcher m = Pattern.compile("(?<!\\\\)\"" + name + "\":(\\d+)[,}]").matcher(line);
        return m.find() ? Long.valueOf(m.group(1)) : null;
    }
}
