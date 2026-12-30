package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.backtest.Backtester;
import nz.co.ksktech.trader.backtest.SimTrade;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.HalfDays;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.history.BarHistory;
import nz.co.ksktech.trader.history.ScanLog;
import nz.co.ksktech.trader.reconcile.SmallCapReplay;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * The code check of docs/SMALLCAP-HISTORY-TEST.md: is the program right, on October to December 2026? It says nothing about money: no profit, no loss, no win
 * rate, no price. How it counts was written down before it was built.
 */
public final class CodeCheck {

    static final List<YearMonth> MONTHS = List.of(YearMonth.of(2026, 10), YearMonth.of(2026, 11), YearMonth.of(2026, 12));
    static final YearMonth NO_SHORTCUT = YearMonth.of(2026, 11);
    static final LocalDate FIRST_FULL_DAY = LocalDate.of(2026, 12, 22);
    static final List<LocalTime> SCANS = List.of(LocalTime.of(9, 31, 15), LocalTime.of(9, 36, 15), LocalTime.of(9, 41, 15), LocalTime.of(9, 46, 15), LocalTime.of(9, 51, 15),
            LocalTime.of(9, 56, 15));
    static final int LEAST_ORDERS = 10, LEAST_VANISHED = 20, SPLITS = 10, LEAST_DAYS = 5;
    /** The download skips these by the month's list (price-download, Candidates.NOT_SHARES). */
    static final Set<String> NOT_DOWNLOADED = Set.of("ETF", "ETN", "ETV", "ETS", "WARRANT", "RIGHT", "UNIT", "PFD", "FUND", "SP", "INDEX", "BOND", "BASKET", "LT", "AGEN", "EQLK",
            "ADRW", "ADRP", "ADRR");

    enum Verdict {PASS, FAIL, NOT_YET}

    /** {@code wanted}: "date,ticker" lines whose facts must be downloaded first. */
    public record Outcome(Map<String, Verdict> checks, Set<String> wanted) {
        public Verdict overall() {
            if (checks.containsValue(Verdict.FAIL)) return Verdict.FAIL;
            return checks.containsValue(Verdict.NOT_YET) || !wanted.isEmpty() ? Verdict.NOT_YET : Verdict.PASS;
        }
    }

    private final PriceFolder prices;
    private final ScanLog scans;
    private final BarHistory bars;
    private final TraderConfig cfg;
    private final Consumer<String> say;
    private final PastScan scanner;
    private final BigDecimal cash;

    private Map<String, List<PriceFolder.Split>> splits;
    private Tables tables;
    private final Map<YearMonth, Map<String, PriceFolder.Listing>> lists = new HashMap<>();
    private final Map<LocalDate, Map<LocalTime, List<PastScan.Seen>>> seen = new TreeMap<>();
    private final Set<String> wanted = new TreeSet<>();
    private final Map<String, Verdict> checks = new java.util.LinkedHashMap<>();
    private final Map<String, Map<LocalDate, List<Candle>>> cache = new java.util.LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Map<LocalDate, List<Candle>>> e) {
            return size() > 40;
        }
    };

    public CodeCheck(Path priceFolder, Path botData, TraderConfig cfg, Consumer<String> say) {
        this.prices = new PriceFolder(priceFolder);
        this.scans = new ScanLog(botData.resolve("scans"), PriceFolder.NY);
        this.bars = new BarHistory(botData.resolve("history"), PriceFolder.NY);
        this.cfg = cfg;
        this.say = say;
        this.scanner = new PastScan(cfg);
        this.cash = cfg.risk().maxPositionUsd().multiply(BigDecimal.TWO);   // the same on both sides, so any amount will do
    }

    public Outcome run() throws IOException {
        splits = prices.splits();
        say.accept("Reading the daily tables ...");
        tables = new Tables(prices, MONTHS, splits);
        int missing = missing();
        say.accept("Reading the minutes ...");
        look();

        // Each day's six scans, as the test will do them.
        Map<LocalDate, List<Instrument>> watched = new TreeMap<>();
        Set<String> all = new HashSet<>(), unknown = new HashSet<>();
        for (LocalDate day : seen.keySet()) {
            Map<String, Instrument> today = new java.util.LinkedHashMap<>();
            for (LocalTime t : SCANS) {
                var r = scan(day, t, true);
                r.watched().forEach(i -> today.putIfAbsent(i.symbol(), i));
                r.watched().forEach(i -> all.add(day + "," + i.symbol()));
                r.unknownSize().forEach(s -> unknown.add(day + "," + s));
            }
            watched.put(day, List.copyOf(today.values()));
        }

        found();
        samePrices();
        sameTrades(watched);
        samePicks();
        vanished();
        splitsJump();
        checks.put("complete", missing == 0 ? Verdict.PASS : Verdict.NOT_YET);
        say.accept("");
        say.accept("Watched by the program: " + all.size() + " stock-days, " + unknown.size() + " of them with an unknown company size (kept).");
        if (!wanted.isEmpty()) {
            say.accept("Facts still to download: " + wanted.size() + " stock-days. Run scripts/prices.sh details, then this check again.");
            checks.replaceAll((k, v) -> v == Verdict.PASS ? Verdict.NOT_YET : v);
            // Without the facts the picks aren't certain, so neither is a fail that rests on them.
            for (String k : List.of("found", "same picks")) checks.put(k, Verdict.NOT_YET);
        }
        if (missing > 0) checks.replaceAll((k, v) -> Verdict.NOT_YET);
        Outcome out = new Outcome(checks, wanted);
        say.accept("");
        checks.forEach((k, v) -> say.accept("%-18s %s".formatted(k, v.name().replace('_', ' '))));
        say.accept("CODE CHECK: " + switch (out.overall()) {
            case PASS -> "PASS. Stage 1 may run.";
            case FAIL -> "FAIL. Stage 1 may not run. Find out why first; the limits don't move.";
            case NOT_YET -> "NOT YET. Something is still missing, so there is no verdict.";
        });
        return out;
    }

    /** How many files the check needs and doesn't have. */
    private int missing() throws IOException {
        int n = tables.missing.size();
        if (n > 0) say.accept("Missing: " + n + " daily tables, the first is " + tables.missing.getFirst());
        for (YearMonth m : MONTHS) {
            var list = prices.list(m);
            lists.put(m, list == null ? Map.of() : list);
            if (list == null || !prices.hasSplits(m)) {
                say.accept("Missing: the splits or the list of stocks of " + m);
                n++;
            }
            int files = 0;
            for (String t : needed(m)) if (!prices.hasMinutes(m, t)) files++;
            if (files > 0) say.accept("Missing: minutes of " + files + " stocks in " + m);
            n += files;
        }
        return n;
    }

    private Set<String> needed(YearMonth m) {
        Set<String> out = new TreeSet<>();
        for (LocalDate d : Tables.tradingDays(m)) {
            tables.busy.getOrDefault(d, Map.of()).forEach((t, s) -> {
                if ((s.rising() || m.equals(NO_SHORTCUT)) && !NOT_DOWNLOADED.contains(type(m, t))) out.add(t);
            });
        }
        return out;
    }

    private String type(YearMonth m, String ticker) {
        var l = lists.get(m).get(ticker);
        return l == null ? "" : l.type();
    }

    private Set<LocalTime> times(LocalDate day) {
        Set<LocalTime> out = new TreeSet<>(SCANS);
        if (!day.isBefore(FIRST_FULL_DAY)) out.addAll(scans.watchedAt(day).keySet());
        return out;
    }

    /** What each scan sees, stock by stock, so that never more than one month of one stock is in memory. */
    private void look() throws IOException {
        for (YearMonth m : MONTHS) {
            for (String t : needed(m)) {
                for (var e : prices.minutes(m, t).entrySet()) {
                    LocalDate day = e.getKey();
                    Tables.Stock s = tables.busy.getOrDefault(day, Map.of()).get(t);
                    if (s == null) continue;
                    for (LocalTime at : times(day)) {
                        PastScan.Seen x = PastScan.see(t, s.previous(), e.getValue(), instant(day, at));
                        if (scanner.outside(x) == null) seen.computeIfAbsent(day, k -> new TreeMap<>()).computeIfAbsent(at, k -> new ArrayList<>()).add(x);
                    }
                }
            }
        }
    }

    private static Instant instant(LocalDate day, LocalTime at) {
        return day.atTime(at).atZone(PriceFolder.NY).toInstant();
    }

    private PastScan.Result scan(LocalDate day, LocalTime at, boolean shortcut) throws IOException {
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

    /** 1. The stocks the bot really watched, at the scans' real times. */
    private void found() throws IOException {
        int stocks = 0, hit = 0, rows = 0, rowHits = 0, days = 0;
        List<String> misses = new ArrayList<>();
        for (LocalDate day : botDays()) {
            Map<String, String> why = new TreeMap<>();
            Set<String> ok = new HashSet<>();
            for (var e : scans.watchedAt(day).entrySet()) {
                var r = scan(day, e.getKey(), true);
                Set<String> mine = new HashSet<>(r.watched().stream().map(Instrument::symbol).toList());
                for (String t : e.getValue()) {
                    rows++;
                    why.putIfAbsent(t, "");
                    if (mine.contains(t)) {
                        rowHits++;
                        ok.add(t);
                    } else {
                        why.put(t, reason(day, e.getKey(), t, r));
                    }
                }
            }
            if (why.isEmpty()) continue;
            days++;
            stocks += why.size();
            hit += ok.size();
            why.forEach((t, w) -> {
                if (!ok.contains(t)) misses.add("  " + day + " " + t + ": " + w);
            });
        }
        say.accept("");
        say.accept("1. Found: " + hit + " of " + stocks + " stock-days the bot watched, over " + days + " days (at least 80% over " + LEAST_DAYS + " days). At every single scan: " + rowHits + " of " + rows + ".");
        misses.forEach(say);
        checks.put("found", days < LEAST_DAYS ? Verdict.NOT_YET : 100L * hit >= 80L * stocks ? Verdict.PASS : Verdict.FAIL);
    }

    private List<LocalDate> botDays() {
        return FIRST_FULL_DAY.datesUntil(MONTHS.getLast().atEndOfMonth().plusDays(1)).filter(d -> !scans.watchedAt(d).isEmpty()).toList();
    }

    private String reason(LocalDate day, LocalTime at, String t, PastScan.Result r) throws IOException {
        if (r.wanted().contains(t)) return "its facts aren't downloaded yet";
        if (r.why().containsKey(t)) return r.why().get(t);
        Tables.Stock s = tables.busy.getOrDefault(day, Map.of()).get(t);
        if (s == null) return "under 500,000 shares that day in Massive's table, or not in it";
        if (!s.rising()) return "never up 10% that day in Massive's table";
        YearMonth m = YearMonth.from(day);
        if (NOT_DOWNLOADED.contains(type(m, t))) return "not ordinary shares (" + type(m, t) + ", month's list)";
        List<Candle> minutes = minutes(day, t);
        if (minutes.isEmpty()) return "no minutes";
        String no = scanner.outside(PastScan.see(t, s.previous(), minutes, instant(day, at)));
        return no == null ? "not decided" : no;
    }

    private List<Candle> minutes(LocalDate day, String t) throws IOException {
        YearMonth m = YearMonth.from(day);
        var month = cache.get(m + t);
        if (month == null) cache.put(m + t, month = prices.minutes(m, t));
        return month.getOrDefault(day, List.of());
    }

    /** 2. Massive's minutes against the ones the bot saved from IBKR. */
    private void samePrices() throws IOException {
        long both = 0, near = 0, onlyBot = 0, onlyMassive = 0;
        int stocks = 0, volumeOk = 0;
        for (LocalDate day : botDays()) {
            for (String t : scans.symbolsToKeep(day, nz.co.ksktech.trader.risk.RiskGuard.SCANNER_EXCHANGES)) {
                List<Candle> bot = bars.load(day, t).stream().filter(b -> PriceFolder.day(b.start().atZone(PriceFolder.NY).toLocalTime())).toList();
                List<Candle> massive = minutes(day, t);
                if (bot.isEmpty() || massive.isEmpty()) continue;
                stocks++;
                Instant open = instant(day, LocalTime.of(9, 30)), close = instant(day, HalfDays.close(day));
                Map<Instant, BigDecimal> theirs = new HashMap<>();
                for (Candle c : massive) if (!c.start().isBefore(open) && c.start().isBefore(close)) theirs.put(c.start(), c.close());
                for (Candle c : bot) {
                    if (c.start().isBefore(open) || !c.start().isBefore(close)) continue;
                    BigDecimal x = theirs.remove(c.start());
                    if (x == null) {
                        onlyBot++;
                        continue;
                    }
                    both++;
                    if (x.subtract(c.close()).abs().compareTo(new BigDecimal("0.01")) <= 0) near++;
                }
                onlyMassive += theirs.size();
                long a = before(bot, open), b = before(massive, open);
                if (a == b || a > 0 && 10L * Math.abs(a - b) < a) volumeOk++;
            }
        }
        say.accept("");
        say.accept("2. Same prices: " + stocks + " stock-days with both. Closes within 1 cent: " + pct(near, both) + " of " + both + " minutes (at least 95%). Only the bot has " + onlyBot
                + " minutes, only Massive " + onlyMassive + ".");
        say.accept("   Shares before the open less than 10% apart: " + volumeOk + " of " + stocks + " (at least 9 of 10).");
        checks.put("same prices", stocks == 0 || both == 0 ? Verdict.NOT_YET : 100 * near >= 95 * both && 10 * volumeOk >= 9 * stocks ? Verdict.PASS : Verdict.FAIL);
    }

    private static long before(List<Candle> bars, Instant open) {
        return bars.stream().filter(b -> b.start().isBefore(open)).mapToLong(Candle::volume).sum();
    }

    private static String pct(long part, long whole) {
        return whole == 0 ? "none" : "%.1f%%".formatted(100.0 * part / whole);
    }

    /** 3. The program's walk through a day against the bot's own replay, on the same minutes and with the replay's fills. The study itself fills later (docs/STUDY-AMENDMENT-1.md). */
    private void sameTrades(Map<LocalDate, List<Instrument>> watched) throws IOException {
        int[] n = {0, 0};   // orders, differences
        say.accept("");
        List<String> lines = new ArrayList<>();
        for (var e : watched.entrySet()) {
            for (Instrument i : e.getValue()) compare(e.getKey(), List.of(new SmallCapReplay.Watched(i, LocalTime.of(9, 31))), false, n, lines);
        }
        for (LocalDate day : botDays()) {
            var list = scans.candidates(day).stream().filter(ScanLog.Candidate::watched)
                    .map(c -> new SmallCapReplay.Watched(new Instrument(c.symbol(), "SMART", c.exchange(), "USD"), c.firstSeen())).toList();
            for (boolean own : new boolean[]{false, true}) {
                for (var w : list) compare(day, List.of(w), own, n, lines);
                compare(day, list, own, n, lines);
            }
        }
        say.accept("3. Same trades (LEGACY COMPARISON ONLY: the walk through the day, with the fills of the bot's own replay; the study fills later): " + n[0] + " orders compared (at least " + LEAST_ORDERS + "), " + n[1] + " differences (none allowed).");
        lines.forEach(say);
        checks.put("same trades", n[1] > 0 ? Verdict.FAIL : n[0] < LEAST_ORDERS ? Verdict.NOT_YET : Verdict.PASS);
    }

    private void compare(LocalDate day, List<SmallCapReplay.Watched> list, boolean own, int[] n, List<String> lines) throws IOException {
        Map<String, List<Candle>> minutes = new HashMap<>();
        Map<String, BigDecimal> closes = new HashMap<>();
        for (var w : list) {
            String t = w.instrument().symbol();
            minutes.put(w.instrument().key(), own ? bars.load(day, t) : minutes(day, t));
            Tables.Stock s = tables.busy.getOrDefault(day, Map.of()).get(t);
            if (s != null && s.previous() != null) closes.put(w.instrument().key(), s.previous());
        }
        LocalTime close = HalfDays.close(day);
        var bot = new SmallCapReplay(cfg).replay(day, list, minutes, closes, cash, close).stream().filter(r -> r.order() != null).toList();
        var mine = PastDay.asTheReplayFills(cfg).run(day, (t, now) -> list.stream().filter(w -> !t.isBefore(w.firstSeen().withSecond(0))).map(SmallCapReplay.Watched::instrument).toList(), true,
                new PastDay.Prices() {
                    @Override
                    public List<Candle> minutes(Instrument i) {
                        return minutes.get(i.key());
                    }

                    @Override
                    public BigDecimal previousClose(Instrument i) {
                        return closes.get(i.key());
                    }
                }, cash, BigDecimal.ZERO, close);
        n[0] += Math.max(bot.size(), mine.size());
        for (String d : differences(bot, mine)) {
            n[1]++;
            lines.add("  " + day + " " + String.join("+", list.stream().map(w -> w.instrument().symbol()).toList()) + ": " + d + (own ? " (on the bot's minutes)" : ""));
        }
    }

    /** What differs, by name only: a price or a result here would tell something about money. */
    static List<String> differences(List<Backtester.DayReplay> bot, List<PastDay.Order> mine) {
        List<String> out = new ArrayList<>();
        if (bot.size() != mine.size()) out.add("the number of orders");
        for (int k = 0; k < Math.min(bot.size(), mine.size()); k++) {
            BracketOrder a = bot.get(k).order(), b = mine.get(k).order();
            SimTrade x = bot.get(k).trade(), y = mine.get(k).trade();
            if (!a.instrument().equals(b.instrument())) out.add("the stock");
            if (!bot.get(k).sentAt().equals(mine.get(k).sentAt())) out.add("the signal's time");
            if (a.quantity() != b.quantity()) out.add("the number of shares");
            if (a.entryLimit().compareTo(b.entryLimit()) != 0) out.add("the entry");
            if (a.stop().compareTo(b.stop()) != 0) out.add("the stop");
            if (a.target().compareTo(b.target()) != 0) out.add("the target");
            if (!Objects.equals(x, y)) out.add("the fill or the exit");
        }
        return out;
    }

    /** 4. November with and without the 10% shortcut. */
    private void samePicks() throws IOException {
        int n = 0, other = 0;
        List<String> lines = new ArrayList<>();
        for (LocalDate day : Tables.tradingDays(NO_SHORTCUT)) {
            if (!tables.busy.containsKey(day)) continue;
            for (LocalTime t : SCANS) {
                n++;
                if (!scan(day, t, true).watched().equals(scan(day, t, false).watched())) {
                    other++;
                    lines.add("  " + day + " " + t);
                }
            }
        }
        say.accept("");
        say.accept("4. Same picks with and without the 10% shortcut: " + (n - other) + " of " + n + " scans in " + NO_SHORTCUT + " (all).");
        lines.forEach(say);
        checks.put("same picks", n == 0 ? Verdict.NOT_YET : other == 0 ? Verdict.PASS : Verdict.FAIL);
    }

    /** 5. Companies that no longer trade have minutes up to their last day. */
    private void vanished() throws IOException {
        List<String> gone = prices.delistedShares();
        say.accept("");
        if (gone == null) {
            say.accept("5. Vanished companies: the list of delisted stocks isn't there yet. scripts/prices.sh details fetches it.");
            checks.put("vanished", Verdict.NOT_YET);
            return;
        }
        int n = 0, ok = 0;
        for (String t : new TreeSet<>(gone)) {
            LocalDate last = tables.lastDay.get(t);
            if (last == null || last.equals(tables.newest) || !prices.hasMinutes(YearMonth.from(last), t)) continue;
            n++;
            if (prices.minutes(YearMonth.from(last), t).containsKey(last)) ok++;
        }
        say.accept("5. Vanished companies: " + ok + " of " + n + " have minutes up to their last day (at least " + LEAST_VANISHED + ").");
        checks.put("vanished", ok >= LEAST_VANISHED ? Verdict.PASS : Verdict.FAIL);
    }

    /** 6. Prices aren't changed for later splits. */
    private void splitsJump() {
        var ten = tables.splitsSeen.stream().limit(SPLITS).toList();
        Collection<String> wrong = ten.stream().filter(s -> !s.jumps()).map(s -> s.split().day() + " " + s.split().ticker()).toList();
        say.accept("");
        say.accept("6. Splits: " + (ten.size() - wrong.size()) + " of the " + ten.size() + " largest show the jump on the right morning (all " + SPLITS + ").");
        wrong.forEach(w -> say.accept("  not: " + w));
        checks.put("splits", ten.size() < SPLITS ? Verdict.NOT_YET : wrong.isEmpty() ? Verdict.PASS : Verdict.FAIL);
    }
}
