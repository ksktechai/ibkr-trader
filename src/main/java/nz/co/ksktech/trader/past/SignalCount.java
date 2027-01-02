package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.history.BarHistory;
import nz.co.ksktech.trader.history.ScanLog;
import nz.co.ksktech.trader.strategy.SmallCapMomentum;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Counts signals on the days the bot saved, for the settings and ideas named in docs/SIGNAL-COUNT.md. Signals only: it knows no order, no fill, no profit, and prints no
 * price. The baseline and the three settings are the bot's own {@link SmallCapMomentum} with one setting changed.
 */
public final class SignalCount {

    /** How far a stock came, in the order of the bot's checks. */
    enum Stage { UNKNOWN, OTHER, PRICE, GAP, VOLUME, LATE, BELOW, WEAK, SIGNAL }

    record Found(Stage stage, LocalTime at) { }

    interface Idea {
        /** The signal or the reason against it, at one check. */
        Stage check(Instrument i, BigDecimal previousClose, List<Candle> bars, Instant now);
    }

    private static final LocalTime OPEN = LocalTime.of(9, 30), RANGE_END = LocalTime.of(9, 35);
    private final ZoneId zone;
    private final Map<String, Idea> ideas = new LinkedHashMap<>();
    private final Map<String, LocalTime> until = new LinkedHashMap<>();
    private final LocalTime from;

    SignalCount() throws IOException {
        TraderConfig base = RegisteredRules.load();
        zone = ZoneId.of(base.schedule().timeZone());
        from = base.smallcap().entryStart();
        setting("Baseline", Map.of());
        setting("Gap 15%", Map.of("trader.smallcap.min-gap-pct", "0.15"));
        setting("Volume 250,000", Map.of("trader.smallcap.min-premarket-volume", "250000"));
        setting("Until 11:30", Map.of("trader.smallcap.entry-end", "11:30"));
        SmallCapMomentum rules = new SmallCapMomentum(base.smallcap(), zone);
        idea("Opening range", base, (i, prev, bars, now) -> afterFilters(rules, i, prev, bars, now, Stage.BELOW, this::openingRange));
        idea("Pullback", base, (i, prev, bars, now) -> afterFilters(rules, i, prev, bars, now, Stage.BELOW, this::pullback));
    }

    private void setting(String name, Map<String, String> changed) throws IOException {
        TraderConfig cfg = RegisteredRules.with(changed);
        SmallCapMomentum rules = new SmallCapMomentum(cfg.smallcap(), zone);
        idea(name, cfg, (i, prev, bars, now) -> stage(rules.evaluate(i, prev, bars, now)));
    }

    private void idea(String name, TraderConfig cfg, Idea idea) {
        ideas.put(name, idea);
        until.put(name, cfg.smallcap().entryEnd());
    }

    Set<String> names() { return ideas.keySet(); }

    static Stage stage(SmallCapMomentum.Evaluation e) {
        String d = e.decision();
        if (e.signal().isPresent()) return Stage.SIGNAL;
        if (d.startsWith("skip: price")) return Stage.PRICE;
        if (d.startsWith("skip: up only")) return Stage.GAP;
        if (d.startsWith("skip: premarket volume") || d.startsWith("skip: no premarket")) return Stage.VOLUME;
        if (d.startsWith("skip: already broke")) return Stage.LATE;
        if (d.contains("still at or below the premarket high")) return Stage.BELOW;
        if (d.startsWith("skip: breakout on weak volume")) return Stage.WEAK;
        return Stage.OTHER;
    }

    private interface Look { boolean signal(List<Candle> today, BigDecimal premarketHigh); }

    /** The baseline's filters (price, gap, volume), then another signal in place of the first close above the premarket high. */
    private Stage afterFilters(SmallCapMomentum rules, Instrument i, BigDecimal prev, List<Candle> bars, Instant now, Stage not, Look look) {
        var e = rules.evaluate(i, prev, bars, now);
        Stage s = stage(e);
        if (s == Stage.PRICE || s == Stage.GAP || s == Stage.VOLUME || e.premarketHigh() == null || e.decision().contains("minutes behind")) return s;
        List<Candle> today = bars.stream().filter(b -> !time(b).isBefore(OPEN) && date(b.start()).equals(date(now)) && !b.start().plusSeconds(60).isAfter(now)).toList();
        return !today.isEmpty() && look.signal(today, e.premarketHigh()) ? Stage.SIGNAL : not;
    }

    /** The newest minute is the first one after 09:35 to close above the highest price of the first five. */
    private boolean openingRange(List<Candle> today, BigDecimal premarketHigh) {
        BigDecimal high = today.stream().filter(b -> time(b).isBefore(RANGE_END)).map(Candle::high).reduce(BigDecimal::max).orElse(null);
        List<Candle> after = today.stream().filter(b -> !time(b).isBefore(RANGE_END)).toList();
        return high != null && !after.isEmpty() && after.getLast().close().compareTo(high) > 0
                && after.subList(0, after.size() - 1).stream().noneMatch(b -> b.close().compareTo(high) > 0);
    }

    /** The newest minute is the first one, after a close above the premarket high, to touch it again and close above it. */
    private boolean pullback(List<Candle> today, BigDecimal high) {
        int k = 0;
        while (k < today.size() && today.get(k).close().compareTo(high) <= 0) k++;
        for (int j = k + 1; j < today.size(); j++) {
            if (today.get(j).low().compareTo(high) <= 0 && today.get(j).close().compareTo(high) > 0) return j == today.size() - 1;
        }
        return false;
    }

    private LocalTime time(Candle b) { return b.start().atZone(zone).toLocalTime(); }

    private LocalDate date(Instant i) { return i.atZone(zone).toLocalDate(); }

    /** One stock on one day: its first signal, or the furthest check it reached. */
    Found look(String idea, Instrument i, BigDecimal previousClose, List<Candle> bars, LocalDate day, LocalTime firstSeen) {
        if (previousClose == null || bars.isEmpty()) return new Found(Stage.UNKNOWN, null);
        Stage furthest = Stage.UNKNOWN;
        LocalTime t = firstSeen.withSecond(0).withNano(0).isAfter(from) ? firstSeen.withSecond(0).withNano(0) : from;
        for (; t.isBefore(until.get(idea)); t = t.plusMinutes(1)) {                          // the check of the last minute comes 15 seconds late, as live
            Stage s = ideas.get(idea).check(i, previousClose, bars, day.atTime(t).atZone(zone).toInstant().plusSeconds(15));
            if (s == Stage.SIGNAL) return new Found(s, t);
            if (s.compareTo(furthest) > 0) furthest = s;
        }
        return new Found(furthest, null);
    }

    /** {@code folder}: the bot's scans/ and history/, and closes.csv (symbol,date,close). */
    String report(Path folder) throws IOException {
        ScanLog scans = new ScanLog(folder.resolve("scans"), zone);
        BarHistory history = new BarHistory(folder.resolve("history"), zone);
        Map<String, java.util.TreeMap<LocalDate, BigDecimal>> closes = new java.util.HashMap<>();
        for (String line : Files.readAllLines(folder.resolve("closes.csv"))) {
            String[] c = line.split(",");
            if (c.length == 3 && !c[0].equals("symbol")) closes.computeIfAbsent(c[0], k -> new java.util.TreeMap<>()).put(LocalDate.parse(c[1]), new BigDecimal(c[2]));
        }
        StringBuilder s = new StringBuilder("Signals only, no profit (docs/SIGNAL-COUNT.md)\n");
        List<LocalDate> days;
        try (var f = Files.list(folder.resolve("scans"))) {
            days = f.map(p -> p.getFileName().toString()).filter(n -> n.matches("\\d{4}-\\d{2}-\\d{2}\\.csv")).map(n -> LocalDate.parse(n.substring(0, 10))).sorted().toList();
        }
        for (LocalDate day : days) {
            var candidates = scans.candidates(day);
            s.append('\n').append(day).append(": ").append(candidates.size()).append(" stocks, scans at ").append(String.join(" ", scans.watchedAt(day).keySet().stream().map(x -> x.withSecond(0).toString()).toList())).append('\n');
            Set<String> stocks = new LinkedHashSet<>();
            for (String idea : names()) {
                Map<Stage, Integer> n = new EnumMap<>(Stage.class);
                List<String> hits = new ArrayList<>();
                for (var c : candidates) {
                    var before = closes.getOrDefault(c.symbol(), new java.util.TreeMap<>()).lowerEntry(day);
                    Found f = look(idea, new Instrument(c.symbol(), "SMART", c.exchange(), "USD"), before == null ? null : before.getValue(), history.load(day, c.symbol()), day, c.firstSeen());
                    n.merge(f.stage(), 1, Integer::sum);
                    if (f.stage() == Stage.SIGNAL) { hits.add(c.symbol() + " " + f.at() + (c.watched() ? "" : " (not watched)")); stocks.add(c.symbol()); }
                }
                s.append("  %-15s %d  %s | %s%n".formatted(idea, hits.size(), String.join(", ", hits), n));
            }
            s.append("  Different stocks with a signal in any column: ").append(stocks.size()).append(' ').append(stocks).append('\n');
        }
        return s.toString();
    }

    public static void main(String[] a) throws IOException { System.out.println(new SignalCount().report(Path.of(a[0]))); }
}
