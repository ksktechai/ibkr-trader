package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The scans of old mornings over the downloaded prices. The code check and stage 1 use this one class, so what the check has found right is what stage 1 runs. Taken out of
 * {@link CodeCheck} unchanged.
 */
final class Mornings {

    /** The download skips these by the month's list (price-download, Candidates.NOT_SHARES). */
    static final Set<String> NOT_DOWNLOADED = Set.of("ETF", "ETN", "ETV", "ETS", "WARRANT", "RIGHT", "UNIT", "PFD", "FUND", "SP", "INDEX", "BOND", "BASKET", "LT", "AGEN", "EQLK",
            "ADRW", "ADRP", "ADRR");

    /**
     * Amendment 3 (docs/STUDY-AMENDMENT-3.md): in these months Massive has no minutes for these symbols. They aren't company shares, so no scan could pick them: two funds that
     * began after the month's list was made, and the exchanges' test symbols. Only the missing file is forgiven, and only here. Never add one without a new amendment.
     */
    static final Map<YearMonth, Set<String>> NO_MINUTES_NEEDED = Map.of(YearMonth.of(2026, 11), Set.of("IQEE", "IQEI"),
            YearMonth.of(2026, 12), Set.of("ATEST", "MTEST", "NTEST", "PTEST"));

    private final PriceFolder prices;
    private final List<YearMonth> months;
    private final Predicate<YearMonth> noShortcut;
    private final PastScan scanner;
    private Map<String, List<PriceFolder.Split>> splits;
    private Tables tables;
    private final Map<YearMonth, Map<String, PriceFolder.Listing>> lists = new HashMap<>();
    private final Map<LocalDate, Map<LocalTime, List<PastScan.Seen>>> seen = new TreeMap<>();
    private final Set<String> wanted = new TreeSet<>();
    /** By day, the minutes in which any downloaded stock traded: tells a hole in the prices from a quiet or halted stock. */
    private final Map<LocalDate, Set<Instant>> traded = new HashMap<>();
    private final Map<String, Map<LocalDate, List<Candle>>> cache = new java.util.LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Map<LocalDate, List<Candle>>> e) {
            return size() > 40;
        }
    };

    /** {@code noShortcut}: months for which the stocks below the 10% shortcut are needed too. */
    Mornings(PriceFolder prices, List<YearMonth> months, Predicate<YearMonth> noShortcut, TraderConfig cfg) {
        this.prices = prices;
        this.months = months;
        this.noShortcut = noShortcut;
        this.scanner = new PastScan(cfg);
    }

    Tables read() throws IOException {
        splits = prices.splits();
        return tables = new Tables(prices, months, splits);
    }

    Set<String> wanted() { return wanted; }

    /** Days on which some scan saw a stock. */
    Set<LocalDate> days() { return seen.keySet(); }

    /** Nobody traded in that minute, as far as was downloaded. */
    boolean nobodyTraded(LocalDate day, Instant minute) { return !traded.getOrDefault(day, Set.of()).contains(minute); }

    /** Stock-days left out because only an older close was known. */
    int olderOnly() { return tables.olderOnly; }

    BigDecimal previousClose(LocalDate day, String ticker) {
        Tables.Stock s = tables.busy.getOrDefault(day, Map.of()).get(ticker);
        return s == null ? null : s.previous();
    }

    String outside(PastScan.Seen s) { return scanner.outside(s); }

    /** How many files are needed and not there. */
    int missing(Consumer<String> say) throws IOException {
        int n = tables.missing.size();
        if (n > 0) say.accept("Missing: " + n + " daily tables, the first is " + tables.missing.getFirst());
        for (YearMonth m : months) {
            var list = prices.list(m);
            lists.put(m, list == null ? Map.of() : list);
            if (list == null || !prices.hasSplits(m)) {
                say.accept("Missing: the splits or the list of stocks of " + m);
                n++;
            }
            int files = 0;
            List<String> forgiven = new ArrayList<>();
            for (String t : needed(m)) {
                if (prices.hasMinutes(m, t)) continue;
                if (NO_MINUTES_NEEDED.getOrDefault(m, Set.of()).contains(t)) forgiven.add(t);
                else files++;
            }
            if (!forgiven.isEmpty()) say.accept("No minutes, and none needed (amendment 3): " + String.join(", ", forgiven) + " in " + m);
            if (files > 0) say.accept("Missing: minutes of " + files + " stocks in " + m);
            n += files;
        }
        return n;
    }

    Set<String> needed(YearMonth m) {
        Set<String> out = new TreeSet<>();
        for (LocalDate d : Tables.tradingDays(m)) {
            tables.busy.getOrDefault(d, Map.of()).forEach((t, s) -> {
                if ((s.rising() || noShortcut.test(m)) && !NOT_DOWNLOADED.contains(type(m, t))) out.add(t);
            });
        }
        return out;
    }

    String type(YearMonth m, String ticker) {
        var l = lists.get(m).get(ticker);
        return l == null ? "" : l.type();
    }

    /** What each scan sees, stock by stock, so that never more than one month of one stock is in memory. */
    void look(YearMonth m, Function<LocalDate, Set<LocalTime>> times) throws IOException {
        for (String t : needed(m)) {
            for (var e : prices.minutes(m, t).entrySet()) {
                LocalDate day = e.getKey();
                Set<Instant> any = traded.computeIfAbsent(day, k -> new java.util.HashSet<>());
                for (Candle c : e.getValue()) if (c.volume() > 0) any.add(c.start());
                Tables.Stock s = tables.busy.getOrDefault(day, Map.of()).get(t);
                if (s == null) continue;
                for (LocalTime at : times.apply(day)) {
                    PastScan.Seen x = PastScan.see(t, s.previous(), e.getValue(), instant(day, at));
                    if (scanner.outside(x) == null) seen.computeIfAbsent(day, k -> new TreeMap<>()).computeIfAbsent(at, k -> new ArrayList<>()).add(x);
                }
            }
        }
    }

    static Instant instant(LocalDate day, LocalTime at) {
        return day.atTime(at).atZone(PriceFolder.NY).toInstant();
    }

    PastScan.Result scan(LocalDate day, LocalTime at, boolean shortcut) throws IOException {
        List<PastScan.Seen> rows = seen.getOrDefault(day, Map.of()).getOrDefault(at, List.of());
        if (shortcut) rows = rows.stream().filter(s -> tables.busy.get(day).get(s.ticker()).rising()).toList();
        var r = scanner.scan(rows, facts(day));
        r.wanted().forEach(t -> wanted.add(day + "," + t));
        return r;
    }

    private PastScan.Facts facts(LocalDate day) {
        return new PastScan.Facts() {
            @Override
            public PriceFolder.Listing listing(String t) throws IOException {
                PriceFolder.Listing l = prices.details(day, t);
                if (l == null || !l.exchange().isEmpty()) return l;
                var month = lists.get(YearMonth.from(day)).get(t);
                return new PriceFolder.Listing(l.type(), month == null ? "" : month.exchange(), l.cik());
            }

            @Override
            public Optional<BigDecimal> shares(PriceFolder.Listing l, String t) throws IOException {
                if (l.cik().isEmpty()) return Optional.empty();
                var filings = prices.filings(l.cik());
                return filings == null ? null : Sizes.shares(filings, day, splits.getOrDefault(t, List.of()));
            }
        };
    }

    List<Candle> minutes(LocalDate day, String t) throws IOException {
        YearMonth m = YearMonth.from(day);
        var month = cache.get(m + t);
        if (month == null) cache.put(m + t, month = prices.minutes(m, t));
        return month.getOrDefault(day, List.of());
    }
}
