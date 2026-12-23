package nz.co.ksktech.trader.backtest;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import nz.co.ksktech.trader.broker.BrokerGateway;
import nz.co.ksktech.trader.broker.MarketData;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.notify.Notifier;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * BACKTEST=true: fetch history from IBKR (read-only, cached in data/backtest-cache), replay it through the live
 * rules, write data/backtest/report-*.txt and trades-*.csv, send a summary to Telegram, then exit.
 * Never places an order. Run it alongside the live bot with its own client id (see README).
 */
@ApplicationScoped
public class BacktestRunner {

    private final boolean enabled;
    private final int days;
    private final long paceMillis;
    private final BigDecimal startCash;
    private final TraderConfig cfg;
    private final Instance<BrokerGateway> brokers;
    private final Notifier notifier;
    private final Clock clock;

    public BacktestRunner(@ConfigProperty(name = "backtest.run", defaultValue = "false") boolean enabled,
                          @ConfigProperty(name = "backtest.days", defaultValue = "250") int days,
                          @ConfigProperty(name = "backtest.pace-millis", defaultValue = "3000") long paceMillis,
                          @ConfigProperty(name = "backtest.start-cash", defaultValue = "1000") BigDecimal startCash,
                          TraderConfig cfg, Instance<BrokerGateway> brokers, Notifier notifier, Clock clock) {
        this.enabled = enabled;
        this.days = days;
        this.paceMillis = paceMillis;
        this.startCash = startCash;
        this.cfg = cfg;
        this.brokers = brokers;
        this.notifier = notifier;
        this.clock = clock;
    }

    void onStart(@Observes @Priority(2) StartupEvent ev) {
        if (!enabled) return;
        Thread t = new Thread(this::runAndExit, "backtest");
        t.start();
    }

    private void runAndExit() {
        int exit = 0;
        try {
            run();
        } catch (Exception e) {
            out("FAILED: " + e.getMessage());
            notifier.send("Backtest failed: " + e.getMessage());
            exit = 1;
        }
        Quarkus.asyncExit(exit);
    }

    void run() throws IOException, InterruptedException {
        run(brokers.get());
    }

    BacktestResult run(MarketData broker) throws IOException, InterruptedException {
        broker.connect();
        ZoneId zone = ZoneId.of(cfg.schedule().timeZone());
        LocalDate today = clock.instant().atZone(zone).toLocalDate();
        Path data = Path.of(cfg.dataDir());
        BarCache cache = new BarCache(data.resolve("backtest-cache"));
        int lookback = cfg.strategy().volumeLookbackDays();

        List<String> problems = new ArrayList<>();
        if ("range".equalsIgnoreCase(study.trim())) {
            runStudy(broker, zone, today, cache, data, problems);
            return null;
        }
        Map<Instrument, List<Session>> sessions = download(broker,
                cfg.instruments().stream().map(Instrument::from).toList(), days, lookback, zone, today, cache, problems,
                "Backtest");

        BacktestSuite suite = new BacktestSuite(cfg, Backtester.Costs.standard());
        BacktestSuite.Outcome outcome = suite.run(sessions, startCash);
        List<String> live = cfg.instruments().stream().filter(TraderConfig.InstrumentConfig::live)
                .map(TraderConfig.InstrumentConfig::symbol).toList();
        String trendSection = "";
        Map<LocalDate, String> trend = qqqTrend(broker, sessions, zone, problems);
        if (!trend.isEmpty()) {
            java.util.Set<String> inverseKeys = new java.util.HashSet<>();
            cfg.instruments().stream().filter(TraderConfig.InstrumentConfig::inverse)
                    .forEach(ic -> inverseKeys.add(Instrument.from(ic).key()));
            trendSection = "\n" + BacktestSuite.marketTrendReport(
                    suite.byMarketTrend(sessions, startCash, trend, inverseKeys), trend);
        }
        String report = BacktestSuite.report(outcome, live) + trendSection
                + honestyChecks(broker, outcome.combined().get(Backtester.ExitStyle.FIXED), zone, today)
                + (problems.isEmpty() ? "" : "\nProblems during download:\n  " + String.join("\n  ", problems) + "\n");

        String stamp = clock.instant().atZone(zone).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
        Path outDir = data.resolve("backtest");
        Files.createDirectories(outDir);
        Files.writeString(outDir.resolve("report-" + stamp + ".txt"), report, StandardCharsets.UTF_8);
        for (Map.Entry<Backtester.ExitStyle, BacktestResult> e : outcome.combined().entrySet()) {
            StringBuilder csv = new StringBuilder(SimTrade.csvHeader()).append('\n');
            e.getValue().trades().forEach(t -> csv.append(t.csv()).append('\n'));
            Files.writeString(outDir.resolve("trades-" + BacktestSuite.label(e.getKey()) + "-" + stamp + ".csv"),
                    csv.toString(), StandardCharsets.UTF_8);
        }

        report.lines().forEach(BacktestRunner::out);
        out("files: " + outDir.resolve("report-" + stamp + ".txt") + " and trades-*-" + stamp + ".csv");
        notifier.send("Backtest finished (" + sessions.size() + " symbols)\n" + BacktestSuite.summary(outcome)
                + (problems.isEmpty() ? "" : problems.size() + " download problem(s), see the report")
                + "\nFull per-symbol table: data/backtest/report-" + stamp + ".txt");
        return outcome.combined().get(Backtester.ExitStyle.FIXED);
    }


    /**
     * Daily dates from IBKR, then every missing session's 5-minute bars into the cache (chunked, paced, retried),
     * then all sessions from the cache. Shared by the backtest and the range study.
     */
    private Map<Instrument, List<Session>> download(MarketData broker, List<Instrument> instruments, int days,
                                                    int lookback, ZoneId zone, LocalDate today, BarCache cache,
                                                    List<String> problems, String label) throws InterruptedException {
            Map<Instrument, List<LocalDate>> dates = new LinkedHashMap<>();
                    int toFetch = 0;
            for (Instrument i : instruments) {
                List<LocalDate> ds;
                try {
                    ds = broker.dailyBars(i, days + lookback).stream()
                            .map(b -> b.start().atZone(zone).toLocalDate()).filter(d -> d.isBefore(today)).toList();
                } catch (RuntimeException ex) {
                    // e.g. IBKR does not know the symbol on that exchange: skip it, keep the others
                    problems.add(i.symbol() + " skipped: " + ex.getMessage());
                    out("SKIPPED " + i.symbol() + ": " + ex.getMessage());
                    continue;
                }
                dates.put(i, ds);
                for (LocalDate d : ds) if (cache.read(i.symbol(), d).isEmpty()) toFetch++;
            }
            long minutes = Math.round(Math.ceil(toFetch / (double) Math.max(1, chunkDays)) * (paceMillis + 2000) / 60000.0);
            String startMsg = label + " started: %d days per symbol, %d sessions to download from IBKR (about %d min), rest cached."
                    .formatted(days, toFetch, minutes);
            out(startMsg);
            notifier.send(startMsg);

            int fetched = 0;
            Map<String, Integer> noData = new LinkedHashMap<>();
            consecutiveFailures = 0;
            boolean stopped = false;
            for (Map.Entry<Instrument, List<LocalDate>> e : dates.entrySet()) {
                Instrument inst = e.getKey();
                List<LocalDate> all = e.getValue();
                List<LocalDate> missing = all.stream().filter(d -> cache.read(inst.symbol(), d).isEmpty()).toList();
                for (int k = 0; k < missing.size() && !stopped; k += Math.max(1, chunkDays)) {
                    List<LocalDate> chunk = missing.subList(k, Math.min(missing.size(), k + Math.max(1, chunkDays)));
                    Map<LocalDate, List<Candle>> got = fetchChunk(broker, inst, all, chunk);
                    for (LocalDate d : chunk) {
                        List<Candle> bars = got.getOrDefault(d, List.of());
                        if (bars.isEmpty()) {   // not in the chunk answer: ask for this day alone
                            bars = fetchWithRetry(broker, inst, d, problems);
                            if (bars == null) {   // no data at IBKR: remember it so later runs skip the day
                                cache.write(inst.symbol(), d, List.of());
                                noData.merge(inst.symbol(), 1, Integer::sum);
                                if (++fetched % 20 == 0) out("downloaded %d of %d sessions".formatted(fetched, toFetch));
                                continue;
                            }
                            if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                                stopped = true;
                                String msg = "Download stopped: " + MAX_CONSECUTIVE_FAILURES + " days in a row failed (IBKR "
                                        + "unreachable, e.g. its nightly reset). Results below use cached days only. Re-run "
                                        + "the backtest later: finished days stay cached and only the missing ones are fetched.";
                                problems.addFirst(msg);
                                out(msg);
                                notifier.send("Backtest: " + msg);
                                break;
                            }
                        }
                        if (!bars.isEmpty()) cache.write(inst.symbol(), d, bars);
                        if (++fetched % 20 == 0) out("downloaded %d of %d sessions".formatted(fetched, toFetch));
                    }
                }
            }

            noData.forEach((sym, n) -> problems.add(sym + ": " + n
                    + " day(s) with no IBKR intraday data (e.g. not listed or not trading yet), left out"));

            Map<Instrument, List<Session>> sessions = new LinkedHashMap<>();
            for (Map.Entry<Instrument, List<LocalDate>> e : dates.entrySet()) {
                List<Session> list = new ArrayList<>();
                for (LocalDate d : e.getValue()) {
                    cache.read(e.getKey().symbol(), d).filter(b -> !b.isEmpty()).ifPresent(b -> list.add(new Session(d, b)));
                }
                sessions.put(e.getKey(), list);
            }
        return sessions;
    }

    /**
     * One history request, paced. IBKR throttles bursts, so a failure waits and tries once more. A day that still
     * fails is left out (and not cached, so the next run tries it again).
     */
    private List<Candle> fetchWithRetry(MarketData broker, Instrument i, LocalDate d, List<String> problems)
            throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            Thread.sleep(attempt == 1 ? paceMillis : Math.max(paceMillis, retryWaitMillis));
            if (!broker.isConnected()) {   // e.g. after IBKR's nightly reset or a gateway restart
                out("not connected to IB Gateway: reconnecting");
                try {
                    broker.connect();
                } catch (RuntimeException ex) {
                    out("reconnect failed: " + ex.getMessage());
                }
            }
            try {
                List<Candle> bars = broker.intradayBars(i, d);
                consecutiveFailures = 0;
                return bars;
            } catch (RuntimeException ex) {
                if (isNoData(ex)) {   // IBKR answered: nothing traded that day (e.g. before listing). Not a failure.
                    consecutiveFailures = 0;
                    return null;
                }
                if (attempt >= 2) {
                    consecutiveFailures++;
                    problems.add(i.symbol() + " " + d + ": " + ex.getMessage());
                    out("gave up on " + i.symbol() + " " + d + ": " + ex.getMessage());
                    return List.of();
                }
                out("retrying " + i.symbol() + " " + d + " in 30 s: " + ex.getMessage());
            }
        }
    }

    /** IBKR error 162 "HMDS query returned no data": the request worked, there is simply nothing for that day. */
    static boolean isNoData(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains("returned no data")) return true;
        }
        return false;
    }

    /**
     * One request for several sessions. The span runs from the chunk's first to last date in the full trading-day
     * list, so gaps (already cached days) are covered too. Any failure returns an empty map, and the caller fetches
     * those days one by one with retries and reconnects.
     */
    private Map<LocalDate, List<Candle>> fetchChunk(MarketData broker, Instrument i, List<LocalDate> all,
                                                    List<LocalDate> chunk) throws InterruptedException {
        if (chunk.size() < 2) return Map.of();
        int span = all.indexOf(chunk.getLast()) - all.indexOf(chunk.getFirst()) + 1;
        Thread.sleep(paceMillis);
        try {
            if (!broker.isConnected()) broker.connect();
            Map<LocalDate, List<Candle>> got = broker.intradayBarsRange(i, chunk.getLast(), span);
            if (!got.isEmpty()) consecutiveFailures = 0;
            return got;
        } catch (RuntimeException ex) {
            out("multi-day request for " + i.symbol() + " failed, fetching day by day: " + ex.getMessage());
            return Map.of();
        }
    }

    /**
     * The two honesty checks for the fixed-exit results: Monte Carlo (weeks of trades resampled) and "would just
     * holding SPY have done better?". Read-only; left out with a note if SPY's bars can't be fetched.
     */
    private String honestyChecks(MarketData broker, BacktestResult fixed, ZoneId zone, LocalDate today) {
        if (fixed == null || fixed.trades().isEmpty()) return "";
        List<nz.co.ksktech.trader.research.MonteCarlo.Trade> mc = fixed.trades().stream()
                .map(t -> new nz.co.ksktech.trader.research.MonteCarlo.Trade(t.date(), t.pnl().doubleValue())).toList();
        StringBuilder sb = new StringBuilder("\n=== Honesty checks (exits fixed) ===\n");
        sb.append(nz.co.ksktech.trader.research.MonteCarlo.run(mc, 2000, 20261223L).describe("USD ")).append('\n');
        LocalDate from = fixed.trades().stream().map(SimTrade::date).min(LocalDate::compareTo).orElseThrow();
        LocalDate to = fixed.trades().stream().map(SimTrade::date).max(LocalDate::compareTo).orElseThrow();
        double profit = fixed.trades().stream().mapToDouble(t -> t.pnl().doubleValue()).sum();
        try {
            int span = (int) java.time.temporal.ChronoUnit.DAYS.between(from, today) + 10;
            List<Candle> spy = broker.dailyBars(etf("SPY"), (int) Math.ceil(span * 252 / 365.0) + 10);
            nz.co.ksktech.trader.research.Benchmark.compare(spy, zone, from, to, profit, startCash.doubleValue())
                    .ifPresentOrElse(b -> sb.append(b.describe()).append('\n'),
                            () -> sb.append("Hold-SPY comparison: no SPY bars for the period\n"));
        } catch (RuntimeException ex) {
            sb.append("Hold-SPY comparison unavailable: ").append(ex.getMessage()).append('\n');
        }
        return sb.toString();
    }

    /** BACKTEST_STUDY=range runs the range-breakout study instead of the backtest (docs/STRATEGY.md). */
    @jakarta.inject.Inject
    @ConfigProperty(name = "backtest.study", defaultValue = "none")
    String study = "none";

    /** Symbols for the range study (backtest-only: never traded). */
    @jakarta.inject.Inject
    @ConfigProperty(name = "backtest.study-symbols", defaultValue = "IWM,SPY,QQQ")
    String studySymbols = "IWM,SPY,QQQ";

    /** Cost per share each way (commission + slippage) for the range study. */
    @jakarta.inject.Inject
    @ConfigProperty(name = "backtest.study-cost-per-share", defaultValue = "0.01")
    double studyCostPerShare = 0.01;

    /**
     * The range-breakout study: downloads 5-minute bars for the study symbols (same cache as the backtest), runs the
     * pre-registered variants, writes data/backtest/range-study-*.txt and range-trades-*.csv. Read-only.
     */
    private void runStudy(MarketData broker, ZoneId zone, LocalDate today, BarCache cache, Path data,
                          List<String> problems) throws IOException, InterruptedException {
        List<Instrument> instruments = java.util.Arrays.stream(studySymbols.split(",")).map(String::trim)
                .filter(x -> !x.isEmpty()).map(BacktestRunner::etf).toList();
        Map<Instrument, List<Session>> sessions = download(broker, instruments, days, 0, zone, today, cache, problems,
                "Range study");
        List<RangeStudyReport.Row> rows = new ArrayList<>();
        StringBuilder csv = new StringBuilder(RangeBreakoutStudy.Trade.csvHeader()).append('\n');
        LocalDate first = null, last = null;
        for (Map.Entry<Instrument, List<Session>> e : sessions.entrySet()) {
            for (Session s : e.getValue()) {
                if (first == null || s.date().isBefore(first)) first = s.date();
                if (last == null || s.date().isAfter(last)) last = s.date();
            }
            for (RangeBreakoutStudy.Variant v : RangeBreakoutStudy.Variant.preRegistered()) {
                List<RangeBreakoutStudy.Trade> trades = RangeBreakoutStudy.run(v, e.getKey().symbol(), e.getValue(), zone,
                        studyCostPerShare);
                trades.forEach(t -> csv.append(t.csv()).append('\n'));
                rows.add(RangeStudyReport.row(e.getKey().symbol(), v, trades));
            }
        }
        if (first == null) throw new IllegalStateException("no sessions downloaded for " + studySymbols);
        List<Candle> spy = List.of();
        try {
            int span = (int) java.time.temporal.ChronoUnit.DAYS.between(first, today) + 10;
            spy = broker.dailyBars(etf("SPY"), (int) Math.ceil(span * 252 / 365.0) + 10);
        } catch (RuntimeException ex) {
            problems.add("SPY daily bars unavailable, hold-SPY comparison left out: " + ex.getMessage());
        }
        String report = RangeStudyReport.report(rows, spy, zone, first, last, studyCostPerShare, problems);
        String stamp = clock.instant().atZone(zone).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
        Path outDir = data.resolve("backtest");
        Files.createDirectories(outDir);
        Files.writeString(outDir.resolve("range-study-" + stamp + ".txt"), report, StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("range-trades-" + stamp + ".csv"), csv.toString(), StandardCharsets.UTF_8);
        report.lines().forEach(BacktestRunner::out);
        long passes = rows.stream().filter(r -> r.verdict().equals("PASS")).count();
        notifier.send("Range study finished (" + String.join(", ", sessions.keySet().stream().map(Instrument::symbol)
                .toList()) + ", " + first + " to " + last + "): " + passes + " of " + rows.size()
                + " variant/symbol pairs passed. Report: data/backtest/range-study-" + stamp + ".txt");
    }

    /** A US ETF by symbol, with its primary listing (ARCA unless known otherwise). */
    public static Instrument etf(String symbol) {
        String primary = switch (symbol) {
            case "QQQ", "TQQQ", "SQQQ" -> "NASDAQ";
            default -> "ARCA";
        };
        return new Instrument(symbol, "SMART", primary, "USD");
    }

    /** Sessions per history request. Larger is faster; if IBKR refuses, the days are fetched one by one. */
    @jakarta.inject.Inject
    @ConfigProperty(name = "backtest.chunk-days", defaultValue = "10")
    int chunkDays = 10;

    /** After this many failed days in a row the download stops instead of grinding through every remaining day. */
    static final int MAX_CONSECUTIVE_FAILURES = 5;
    private int consecutiveFailures;
    /** Pause before the second attempt at a day. Package-private so tests need not wait. */
    long retryWaitMillis = 30_000;

    /** QQQ above/below its 20-day average for every backtested day (MarketTrend), from one daily-bar request. */
    private Map<LocalDate, String> qqqTrend(MarketData broker, Map<Instrument, List<Session>> sessions, ZoneId zone,
                                            List<String> problems) {
        try {
            java.util.TreeSet<LocalDate> days = new java.util.TreeSet<>();
            sessions.values().forEach(l -> l.forEach(s -> days.add(s.date())));
            if (days.isEmpty()) return Map.of();
            int span = (int) java.time.temporal.ChronoUnit.DAYS.between(days.first(), days.last()) + 60;
            List<Candle> qqq = broker.dailyBars(new Instrument("QQQ", "SMART", "NASDAQ", "USD"), span);
            Map<LocalDate, String> out = new java.util.TreeMap<>();
            for (LocalDate d : days) out.put(d, nz.co.ksktech.trader.strategy.MarketTrend.label(qqq, d, zone));
            return out;
        } catch (RuntimeException e) {
            problems.add("QQQ trend unavailable, up/down market section left out: " + e.getMessage());
            return Map.of();
        }
    }

    private static void out(String s) {
        System.out.println("[backtest] " + s);
    }
}
