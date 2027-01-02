package nz.co.ksktech.trader.engine;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import nz.co.ksktech.trader.broker.BrokerGateway;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.DailyContext;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.core.Position;
import nz.co.ksktech.trader.journal.ExitDecision;
import nz.co.ksktech.trader.journal.FillRecovery;
import nz.co.ksktech.trader.journal.OpenEntries;
import nz.co.ksktech.trader.journal.JournalEvent;
import nz.co.ksktech.trader.journal.TradeJournal;
import nz.co.ksktech.trader.notify.Notifier;
import nz.co.ksktech.trader.risk.CommissionModel;
import nz.co.ksktech.trader.risk.PositionSizer;
import nz.co.ksktech.trader.risk.RiskDecision;
import nz.co.ksktech.trader.risk.RiskGuard;
import nz.co.ksktech.trader.safety.KillSwitch;
import nz.co.ksktech.trader.safety.ModeGuard;
import nz.co.ksktech.trader.strategy.OpeningRangeBreakout;
import nz.co.ksktech.trader.strategy.Signal;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import nz.co.ksktech.trader.broker.OrderUpdate;

/**
 * Runs the trading day: load context before the open, look for one breakout in the entry window,
 * flatten before the close, report after it. The scheduler calls in; all decisions happen here.
 */
@ApplicationScoped
public class TradingEngine {

    private static final Logger LOG = Logger.getLogger(TradingEngine.class);

    private final TraderConfig cfg;
    private final BrokerGateway broker;
    private final Notifier notifier;
    private final Clock clock;
    private final ZoneId zone;
    private final List<Instrument> instruments;
    private final OpeningRangeBreakout strategy;
    private final boolean smallCapMode;
    private final nz.co.ksktech.trader.strategy.SmallCapMomentum smallCap;
    private final Path smallCapLogDir;
    private final nz.co.ksktech.trader.history.ScanLog scanLog;
    private final nz.co.ksktech.trader.history.BarHistory barHistory;
    private final nz.co.ksktech.trader.history.VirtualLog virtualLog;
    private final nz.co.ksktech.trader.backtest.ForwardRecord forwardRecord;
    /** Pause between history downloads, to stay well inside IBKR's pacing limits. Tests set it to 0. */
    private long historyPaceMillis = 2000;
    /** How many days back the history capture looks for stocks whose bars are still missing. */
    static final int HISTORY_CATCH_UP_DAYS = 7;
    /** Small-cap mode: today's scanner picks (most recent scan first) and their previous closes. */
    private volatile List<Instrument> watched = List.of();
    private final Map<String, BigDecimal> prevCloses = new ConcurrentHashMap<>();
    private volatile Instant lastScan;
    private final PositionSizer sizer;
    private final RiskGuard riskGuard;
    private final TradeJournal journal;
    private final KillSwitch killSwitch;
    private final CommissionModel commissions;
    private final Executor events;

    /** Reports of the broker that have arrived but aren't in the journal yet. */
    private final java.util.concurrent.atomic.AtomicInteger updatesWaiting = new java.util.concurrent.atomic.AtomicInteger();

    /** Held while a fill is compared with the journal and written, so the same fill can't be booked twice. */
    private final Object booking = new Object();
    /**
     * True once the broker's executions have been compared with the journal since the last (re)connect. No new entry
     * before that: the journal's trade count, loss and holdings may be out of date (docs/RECOVERY.md).
     */
    private volatile boolean recovered;
    private volatile boolean connectionLostAlerted;
    /** The owner was told that the gateway has lost IBKR (and not yet that it is back). */
    private volatile boolean linkLostAlerted;
    /** The broker's count of such breaks when it was last looked at. */
    private volatile int linkBreaksSeen;
    /** Short breaks are normal; only one that lasts gets a message. Buying stops at once either way. */
    private static final int LINK_ALERT_SECONDS = 60;
    /** Today's close (New York time); null = market closed all day. Loaded with the day's context. */
    private volatile java.time.LocalTime closeToday = java.time.LocalTime.of(16, 0);
    private volatile LocalDate closeKnownFor;
    private volatile LocalDate flattenedFor;
    /** False in check and backtest runs: that process must never trade, even if its scheduler fires. */
    private volatile boolean tradingEnabled = true;

    private final Map<String, DailyContext> contexts = new ConcurrentHashMap<>();
    private final Set<String> notifiedErrorsToday = new HashSet<>();
    private volatile LocalDate preparedFor;

    @Inject
    public TradingEngine(TraderConfig cfg, Instance<BrokerGateway> brokers, Notifier notifier, Clock clock) {
        // Order updates arrive on the broker's reader thread; handle them on our own thread so a slow
        // Telegram call can never stall the IBKR connection.
        this(cfg, brokers.get(), notifier, clock, Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "order-events");
            t.setDaemon(true);
            return t;
        }));
    }

    /** Direct wiring for tests: order updates are handled on the calling thread. */
    public TradingEngine(TraderConfig cfg, BrokerGateway broker, Notifier notifier, Clock clock) {
        this(cfg, broker, notifier, clock, Runnable::run);
    }

    public TradingEngine(TraderConfig cfg, BrokerGateway broker, Notifier notifier, Clock clock, Executor events) {
        this.cfg = cfg;
        this.events = events;
        this.broker = broker;
        this.notifier = notifier;
        this.clock = clock;
        this.zone = ZoneId.of(cfg.schedule().timeZone());
        // Only symbols marked live: true; backtest-only symbols are never evaluated or traded here.
        this.instruments = cfg.instruments().stream().filter(TraderConfig.InstrumentConfig::live)
                .map(Instrument::from).toList();
        this.commissions = new CommissionModel(cfg.commission());
        this.strategy = new OpeningRangeBreakout(cfg.strategy(), cfg.schedule());
        this.sizer = new PositionSizer(cfg.risk(), commissions);
        this.riskGuard = new RiskGuard(cfg, commissions);
        this.smallCapMode = "smallcap".equals(cfg.strategy().kind());
        this.smallCap = new nz.co.ksktech.trader.strategy.SmallCapMomentum(cfg.smallcap(), zone);
        Path data = Path.of(cfg.dataDir());
        this.smallCapLogDir = data.resolve("smallcap");
        this.scanLog = new nz.co.ksktech.trader.history.ScanLog(data.resolve("scans"), zone);
        this.barHistory = new nz.co.ksktech.trader.history.BarHistory(data.resolve("history"), zone);
        this.virtualLog = new nz.co.ksktech.trader.history.VirtualLog(data.resolve("virtual"), zone);
        this.forwardRecord = new nz.co.ksktech.trader.backtest.ForwardRecord(
                data.resolve("forward").resolve("spy-chart-exit.csv"), zone);
        this.journal = new TradeJournal(data.resolve("journal.jsonl"), zone);
        this.killSwitch = new KillSwitch(data.resolve("PAUSED"));
        broker.setOrderListener(u -> {
            updatesWaiting.incrementAndGet();
            this.events.execute(() -> {
                try {
                    onOrderUpdate(u);
                } finally {
                    updatesWaiting.decrementAndGet();
                }
            });
        });
    }

    void onStart(@Observes StartupEvent ev) {
        ModeGuard.verify(cfg, System.getenv());
        journal.verifyWritable();
        var config = org.eclipse.microprofile.config.ConfigProvider.getConfig();
        if (config.getOptionalValue("check.only", Boolean.class).orElse(false)
                || config.getOptionalValue("backtest.run", Boolean.class).orElse(false)
                || config.getOptionalValue("research.run", Boolean.class).orElse(false)) {
            tradingEnabled = false;
            return;  // ConnectionCheck, BacktestRunner or ResearchRunner runs instead
        }
        connectQuietly();
        notifier.send("taihoro-trader started: mode %s, broker %s, %s".formatted(cfg.mode(), cfg.broker(),
                killSwitch.isPaused() ? "PAUSED (" + killSwitch.reason().orElse("") + ")" : "active"));
    }

    /** Before the open: load yesterday's levels and the average opening-range volume. */
    public synchronized void prepareDay() {
        if (!tradingEnabled) return;
        LocalDate today = today();
        notifiedErrorsToday.clear();
        contexts.clear();
        if (!ensureConnected()) return;
        loadSessionClose(today);
        if (closeToday == null) {
            preparedFor = today;
            notifier.send("Market closed today (" + today + "): no trading.");
            return;
        }
        tidyUpAfterOutage(today);
        watched = List.of();
        isinBySymbol.clear();
        avgDayVolume.clear();
        prevCloses.clear();
        lastScan = null;
        for (Instrument i : smallCapMode ? List.<Instrument>of() : instruments) {
            try {
                contexts.put(i.key(), loadContext(i));
            } catch (RuntimeException e) {
                error("prepare " + i.symbol(), e);
            }
        }
        preparedFor = today;
        LOG.infof("prepared %s: %s", today, contexts);
        notifier.send(readyMessage(today));
    }

    /** The 09:20 heads-up: levels loaded, USD cash, and anything that would stop a trade today. */
    String readyMessage(LocalDate day) {
        if (smallCapMode) {
            var sc = cfg.smallcap();
            StringBuilder m = new StringBuilder("Ready for ").append(day).append(": SMALL-CAP scanner mode. Scans ")
                    .append(sc.scanCode()).append(" from ").append(sc.entryStart()).append(", entries until ")
                    .append(sc.entryEnd()).append(" NY. Long only, stocks ").append(sc.minPrice()).append("-")
                    .append(sc.maxPrice()).append(" USD up ").append(sc.minGapPct().movePointRight(2).stripTrailingZeros()
                            .toPlainString()).append("%+, risk up to ").append(cfg.risk().maxLossPerTradeUsd())
                    .append(" USD a trade.");
            if (closeToday != null && closeToday.isBefore(java.time.LocalTime.of(16, 0))) {
                m.append("\nHALF DAY: market closes ").append(closeToday).append(" NY");
            }
            m.append("\n").append(cash());
            if (killSwitch.isPaused()) {
                m.append("\nPAUSED: ").append(killSwitch.reason().orElse("")).append(" (send /resume to trade)");
            }
            return m.toString();
        }
        StringBuilder m = new StringBuilder("Ready for ").append(day).append(" (entries ")
                .append(cfg.schedule().entryStart()).append("-").append(cfg.schedule().entryEnd()).append(" NY)");
        if (closeToday != null && closeToday.isBefore(java.time.LocalTime.of(16, 0))) {
            m.append("\nHALF DAY: market closes ").append(closeToday).append(" NY, anything open is sold at ")
                    .append(flattenTime()).append(" NY");
        }
        for (Instrument i : instruments) {
            DailyContext c = contexts.get(i.key());
            m.append("\n").append(i.symbol()).append(": ");
            if (c == null) {
                m.append("NO DATA, will not trade");
            } else {
                m.append("prev high ").append(c.prevHigh()).append(", close ").append(c.prevClose())
                        .append(", avg opening volume ").append(c.avgOpeningRangeVolume());
            }
        }
        m.append("\n").append(cash());
        if (killSwitch.isPaused()) {
            m.append("\nPAUSED: ").append(killSwitch.reason().orElse("")).append(" (send /resume to trade)");
        }
        return m.toString();
    }

    /** USD cash and whether it is enough for a trade. Used by /cash and the morning message. */
    public String cash() {
        reconnectIfNeeded();
        if (!broker.isConnected()) {
            return "USD cash: ? (broker disconnected)";
        }
        try {
            AccountState a = broker.account();
            rememberCash(a);
            BigDecimal usable = a.settledCash().min(cfg.risk().maxPositionUsd());
            String verdict = a.settledCash().compareTo(new BigDecimal("50")) < 0
                    ? "WARNING: not enough USD to trade. Convert NZD to USD in the account."
                    : "OK: up to " + usable + " USD per trade (limit " + cfg.risk().maxPositionUsd() + ")";
            String others = a.cashByCurrency().entrySet().stream()
                    .filter(e -> !"USD".equals(e.getKey()) && e.getValue().signum() != 0)
                    .map(e -> e.getKey() + " " + e.getValue().setScale(2, java.math.RoundingMode.HALF_UP))
                    .collect(java.util.stream.Collectors.joining(", "));
            return "USD cash: " + a.settledCash() + " | " + verdict + (others.isEmpty() ? "" : " | other cash: " + others)
                    + (broker.linkLostSince().isPresent() ? " | IBKR is unreachable: this may be old" : "");
        } catch (RuntimeException e) {
            return "USD cash: ? (" + e.getMessage() + ")";
        }
    }

    /** Called every minute in the morning. Sends at most one bracket per day. */
    public synchronized void tick() {
        if (!tradingEnabled || smallCapMode) return;
        Instant now = clock.instant();
        LocalDate today = today();
        java.time.LocalTime t = now.atZone(zone).toLocalTime();
        if (t.isBefore(cfg.schedule().entryStart()) || t.isAfter(cfg.schedule().entryEnd())) return;
        if (killSwitch.isPaused() || journal.entriesOn(today) >= cfg.risk().maxTradesPerDay()) return;
        if (!ensureConnected() || !linkUp() || !recoveredOrBlocked(today)) return;
        if (journal.entriesOn(today) >= cfg.risk().maxTradesPerDay()) return;
        if (!today.equals(preparedFor)) prepareDay();
        if (closeToday == null) return;

        for (Instrument i : instruments) {
            DailyContext ctx = contexts.get(i.key());
            if (ctx == null) continue;
            try {
                List<Candle> bars = broker.intradayBars(i, today);
                // 5-minute bars: the newest completed one ends at most a few minutes ago with real-time data.
                if (!bars.isEmpty()) {
                    long behind = java.time.Duration.between(bars.getLast().start().plusSeconds(300), now).toMinutes();
                    if (behind > 7) {
                        warnDelayedData("%s 5-minute bars are %d minutes behind".formatted(i.symbol(), behind));
                        continue;
                    }
                }
                Optional<Signal> signal = strategy.evaluate(i, ctx, bars, now);
                if (signal.isPresent() && act(signal.get(), now, entryEndToday())) return;
            } catch (RuntimeException e) {
                error("tick " + i.symbol(), e);
            }
        }
    }

    private Instant entryEndToday() {
        return today().atTime(cfg.schedule().entryEnd()).atZone(zone).toInstant();
    }

    /**
     * Small-cap mode, every minute from the open: rescan for gappers every 5 minutes until rescan-until, then check
     * each watched stock's 1-minute bars (premarket included) for the first break of its premarket high.
     * Every check is written to data/smallcap/DATE.csv, so the paper test can be judged on all candidates,
     * not only the trades taken.
     */
    public synchronized void smallCapTick() {
        if (!tradingEnabled || !smallCapMode) return;
        var sc = cfg.smallcap();
        Instant now = clock.instant();
        LocalDate today = today();
        java.time.LocalTime t = now.atZone(zone).toLocalTime();
        if (t.isBefore(sc.entryStart()) || t.isAfter(sc.entryEnd())) return;
        if (killSwitch.isPaused()) return;
        String stop = smallCapStopReason(today);
        if (stop != null) {
            notifyOnce("stop|" + today, "No more small-cap trades today: " + stop + ".");
            return;
        }
        if (entryMayStillBuy()) {                  // one at a time
            askAboutEntry(today, now);
            return;
        }
        if (!ensureConnected() || !linkUp() || !recoveredOrBlocked(today)) return;
        if (smallCapStopReason(today) != null || entryMayStillBuy()) return;  // again: reconnecting may have found something; said next minute
        if (!today.equals(preparedFor)) prepareDay();
        if (closeToday == null) return;
        if (!broker.positions().isEmpty()) return;  // one position at a time

        if (!today.equals(trendFor)) {
            trendFor = today;
            marketTrend = marketTrend(today);
        }
        if (!t.isAfter(sc.rescanUntil()) && (lastScan == null || !now.isBefore(lastScan.plusSeconds(290)))) {
            rescan(now);
        }
        // One order per stock per day, filled or not: a second try would be chasing.
        java.util.Set<String> orderedToday = new java.util.HashSet<>();
        nz.co.ksktech.trader.reconcile.PaperDay.from(journal.readAll(), today, zone).trades()
                .forEach(tr -> orderedToday.add(tr.symbol()));
        for (Instrument i : watched) {
            if (orderedToday.contains(i.symbol())) continue;
            try {
                BigDecimal prev = prevCloses.computeIfAbsent(i.key(), k -> previousClose(i, today));
                List<Candle> bars = broker.intradayBarsExtended(i, today);
                var ev = smallCap.evaluate(i, prev, bars, now);
                logCandidate(now, i, ev, bars);
                if (ev.decision().contains("minutes behind")) warnDelayedData(ev.decision());
                if (ev.signal().isPresent()
                        && riskGuard.approveScannerPick(i, now)
                        && act(ev.signal().get(), now, now.plusSeconds(60L * sc.entryExpiryMinutes()))) {
                    return;
                }
            } catch (RuntimeException e) {
                error("small-cap " + i.symbol(), e);
            }
        }
    }

    private void rescan(Instant now) {
        var sc = cfg.smallcap();
        boolean firstScan = lastScan == null;
        lastScan = now;
        try {
            List<nz.co.ksktech.trader.broker.ScanHit> hits = broker.scan(sc.scanCode(), sc.scanLocation(),
                    sc.scanRows(), sc.minPrice().doubleValue(), sc.maxPrice().doubleValue(),
                    (int) Math.min(Integer.MAX_VALUE, sc.minPremarketVolume()), (double) sc.maxMarketCapUsd());
            List<Instrument> next = new ArrayList<>();
            List<String> notShares = new ArrayList<>();
            List<nz.co.ksktech.trader.history.ScanLog.Row> logged = new ArrayList<>();
            for (var h : hits.stream().sorted(java.util.Comparator.comparingInt(
                    nz.co.ksktech.trader.broker.ScanHit::rank)).toList()) {
                Instrument i = h.instrument();
                String decision;
                String typeName = "";
                if (!"USD".equals(i.currency()) || !RiskGuard.SCANNER_EXCHANGES.contains(i.primaryExchange())) {
                    decision = "dropped: not a US listing in USD";
                } else if (next.stream().anyMatch(x -> x.key().equals(i.key()))) {
                    decision = "dropped: duplicate row";
                } else if (next.size() >= sc.maxWatched()) {
                    // Not looked up further: saves IBKR requests. Still recorded, and its bars are saved tonight.
                    decision = "not watched: already watching " + sc.maxWatched();
                } else {
                    // ETFs (2x leveraged funds especially) gap with their underlying: not the setup. Unknown type: kept.
                    java.util.Optional<String> type = stockType(i);
                    typeName = type.orElse("");
                    if (type.isPresent() && !sc.allowedStockTypes().contains(type.get().toUpperCase())) {
                        notShares.add(i.symbol() + " (" + type.get() + ")");
                        decision = "dropped: not ordinary shares";
                    } else {
                        next.add(i);
                        isin(i);
                        decision = "watched";
                    }
                }
                logged.add(new nz.co.ksktech.trader.history.ScanLog.Row(h.rank(), i.symbol(), i.primaryExchange(),
                        i.currency(), typeName, decision));
            }
            try {
                scanLog.append(now, "trading", logged);
            } catch (RuntimeException e) {
                error("scan log", e);
            }
            List<String> before = watched.stream().map(Instrument::symbol).toList();
            List<String> after = next.stream().map(Instrument::symbol).toList();
            List<String> shown = next.stream().map(x -> {
                String code = isinBySymbol.getOrDefault(x.symbol(), "");
                return code.length() >= 2 ? x.symbol() + " (" + code.substring(0, 2) + ")" : x.symbol();
            }).toList();
            watched = List.copyOf(next);
            if (firstScan || !before.equals(after)) {
                notifier.send("Scanner " + now.atZone(zone).toLocalTime().withSecond(0).withNano(0) + " NY: watching "
                        + (after.isEmpty() ? "nothing (no stock passed the filters)" : String.join(", ", shown))
                        + (notShares.isEmpty() ? "" : " | skipped, not ordinary shares: " + String.join(", ", notShares)));
            }
        } catch (RuntimeException e) {
            error("scanner", e);
        }
    }

    /** Trades counted against the daily limit: filled ones for small caps, orders sent for the opening range. */
    private int tradesToday(LocalDate day) {
        return smallCapMode ? journal.filledEntriesOn(day) : journal.entriesOn(day);
    }

    /** Why small-cap trading is over for the day, or null. */
    private String smallCapStopReason(LocalDate day) {
        var sc = cfg.smallcap();
        if (journal.filledEntriesOn(day) >= sc.maxTradesPerDay()) {
            return "daily limit of " + sc.maxTradesPerDay() + " trades reached";
        }
        if (journal.entriesOn(day) >= sc.maxOrdersPerDay()) {
            return "daily limit of " + sc.maxOrdersPerDay() + " orders reached";
        }
        BigDecimal realised = journal.realisedOn(day);
        if (nz.co.ksktech.trader.risk.DailyLossStop.reached(realised, sc.dailyLossLimitUsd(),
                cfg.risk().maxLossPerTradeUsd())) {
            return "daily loss stop (" + realised + " USD, limit -" + sc.dailyLossLimitUsd() + ")";
        }
        return null;
    }

    /**
     * True while a buy order of any day can still buy, or nobody knows that it can't. Only its own end opens the way for the
     * next one: not that its time is over, not a new day or a restart, and not what became of its target or stop.
     */
    private boolean entryMayStillBuy() {
        return !openEntries().isEmpty() || broker.entriesNotEnded() > 0;
    }

    private List<OpenEntries.OpenEntry> openEntries() {
        return OpenEntries.find(journal.readAll(), zone);
    }

    /** Its time is over and its end isn't known: look for the end, cancel it, and say that nothing is bought meanwhile. */
    private void askAboutEntry(LocalDate today, Instant now) {
        List<OpenEntries.OpenEntry> open = openEntries();
        long wait = 60L * (cfg.smallcap().entryExpiryMinutes() + 1);
        if (open.stream().anyMatch(o -> now.isBefore(o.sentAt().plusSeconds(wait)))) return;      // it may still wait for its price
        if (ensureConnected() && linkUp() && accountProblem() == null) {
            recover();
            if (!entryMayStillBuy()) return;                 // found: the next minute goes on
            if (!contradiction()) cancelStaleEntries();
        }
        if (killSwitch.isPaused() && !open.isEmpty() && open.stream().allMatch(OpenEntries.OpenEntry::asked)) return;   // asked
        String which = open.isEmpty() ? "an earlier stock" : open.getLast().symbol();
        notifyOnce("entry-open|" + today + "|" + which, "NO NEW TRADES: nobody knows whether the buy order of " + which
                + " can still buy. Its time is over, but IBKR hasn't confirmed its end. The bot cancels it and buys nothing until that is "
                + "clear. Look at the order and at your shares in the IBKR app.");
    }

    private final Set<String> notifiedOnce = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private void notifyOnce(String key, String message) {
        if (notifiedOnce.add(key)) notifier.send(message);
    }

    /** How long an entry may wait, in words: a fixed time for the opening range, minutes for small caps. */
    private String entryDeadline() {
        return smallCapMode ? "within %d minutes".formatted(cfg.smallcap().entryExpiryMinutes())
                : "by %s NY".formatted(cfg.schedule().entryEnd());
    }

    private LocalDate delayWarnedOn;

    /** Once a day: the bot will not trade on delayed prices, and says so. */
    private void warnDelayedData(String detail) {
        if (today().equals(delayWarnedOn)) return;
        delayWarnedOn = today();
        LOG.warnf("delayed market data: %s", detail);
        notifier.send("NO TRADES: market data is delayed (" + detail + "). The bot only trades on real-time prices. "
                + "Subscribe to real-time US stock data in IBKR and share it with the paper account (docs/MARKETDATA.md).");
    }

    private java.util.Optional<String> stockType(Instrument i) {
        try {
            return broker.stockType(i);
        } catch (RuntimeException e) {
            LOG.warnf("stock type of %s unknown: %s", i.symbol(), e.getMessage());
            return java.util.Optional.empty();
        }
    }

    // Labels for the candidate log only (never trading rules): QQQ's trend and each pick's ISIN / country.
    private static final Instrument QQQ = new Instrument("QQQ", "SMART", "NASDAQ", "USD");
    private volatile String marketTrend = "unknown";
    private volatile LocalDate trendFor;
    private final Map<String, String> isinBySymbol = new ConcurrentHashMap<>();

    private String marketTrend(LocalDate day) {
        try {
            return nz.co.ksktech.trader.strategy.MarketTrend.label(
                    broker.dailyBars(QQQ, nz.co.ksktech.trader.strategy.MarketTrend.DAYS + 5), day, zone);
        } catch (RuntimeException e) {
            LOG.warnf("QQQ trend unknown: %s", e.getMessage());
            return "unknown";
        }
    }

    private String isin(Instrument i) {
        return isinBySymbol.computeIfAbsent(i.symbol(), k -> {
            try {
                return broker.isin(i).orElse("");
            } catch (RuntimeException e) {
                return "";
            }
        });
    }

    /** Yesterday's close, from the daily bars; today's still-forming daily bar is ignored. */
    private BigDecimal previousClose(Instrument i, LocalDate today) {
        List<Candle> daily = broker.dailyBars(i, 7);
        avgDayVolume.put(i.key(), nz.co.ksktech.trader.strategy.CandidateLabels.averageDailyVolume(daily, today, zone, 5));
        return daily.stream()
                .filter(d -> d.start().atZone(zone).toLocalDate().isBefore(today))
                .reduce((a, b) -> b).map(Candle::close)
                .orElseThrow(() -> new IllegalStateException("no previous close for " + i.symbol()));
    }

    /** Average full-day volume of the last 5 days, per watched stock (label only), filled with the previous close. */
    private final Map<String, Long> avgDayVolume = new ConcurrentHashMap<>();

    private void logCandidate(Instant now, Instrument i, nz.co.ksktech.trader.strategy.SmallCapMomentum.Evaluation ev,
                              List<Candle> bars) {
        try {
            java.nio.file.Files.createDirectories(smallCapLogDir);
            Path f = smallCapLogDir.resolve(today() + ".csv");
            boolean fresh = !java.nio.file.Files.exists(f);
            String isin = isinBySymbol.getOrDefault(i.symbol(), "");
            BigDecimal relVol = nz.co.ksktech.trader.strategy.CandidateLabels.volumeVsAverageDay(
                    nz.co.ksktech.trader.strategy.SmallCapMomentum.withoutNight(bars, today(), zone),
                    avgDayVolume.getOrDefault(i.key(), 0L), now);
            var halts = nz.co.ksktech.trader.strategy.CandidateLabels.likelyHalts(bars, now, zone);
            String line = String.join(",", now.atZone(zone).toLocalTime().withNano(0).toString(), i.symbol(),
                    i.primaryExchange(), str(ev.last()), ev.gapPct() == null ? "" : ev.gapPct()
                            .movePointRight(2).setScale(1, java.math.RoundingMode.HALF_UP).toPlainString(),
                    Long.toString(ev.premarketVolume()), str(ev.premarketHigh()),
                    ev.premarketHighAt() == null ? "" : ev.premarketHighAt().toString(),
                    isin, isin.length() >= 2 ? isin.substring(0, 2) : "", marketTrend,
                    relVol == null ? "" : relVol.toPlainString(), Integer.toString(halts.count()),
                    halts.last() == null ? "" : halts.last().toString(),
                    "\"" + ev.decision().replace("\"", "'") + "\"") + "\n";
            java.nio.file.Files.writeString(f, (fresh ? "time_ny,symbol,exchange,last,gap_pct,premarket_volume,"
                            + "premarket_high,premarket_high_at,isin,country,qqq_trend,vol_vs_avg_day,likely_halts,"
                            + "last_halt_at,decision\n" : "") + line,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (java.io.IOException e) {
            LOG.warnf("could not write the small-cap candidate log: %s", e.getMessage());
        }
    }

    private static String str(BigDecimal v) {
        return v == null ? "" : v.toPlainString();
    }

    /** Small-cap mode: the stocks the scanner is watching now. */
    public List<Instrument> watched() {
        return watched;
    }

    private boolean act(Signal s, Instant now, Instant expiry) {
        String corr = UUID.randomUUID().toString().substring(0, 8);
        LOG.infof(">>> [%s] signal %s", corr, s.reason());
        AccountState account = broker.account();
        rememberCash(account);
        long qty = sizer.size(s, account.settledCash());
        if (qty <= 0) {
            reject(s, now, corr, List.of("no position size fits the risk and cash limits"));
            return false;
        }
        String accountIssue = accountProblem();
        if (accountIssue != null) {
            reject(s, now, corr, List.of(accountIssue));
            return false;
        }
        BracketOrder order = new BracketOrder(s.instrument(), qty, s.entryLimit(), s.stop(), s.target());
        List<Position> open = broker.positions();
        RiskDecision d = riskGuard.check(order, account, tradesToday(today()),
                journal.weekRealised(now), open.size(), killSwitch.isPaused(), now);
        if (!d.approved()) {
            reject(s, now, corr, d.rejections());
            return false;
        }
        // Last look before the order. The gateway would keep an order it can't deliver and send it when the line is
        // back, at a moment nobody chose.
        if (broker.linkLostSince().isPresent()) {
            reject(s, now, corr, List.of("the gateway has lost its line to IBKR"));
            return false;
        }
        if (entryMayStillBuy()) {
            reject(s, now, corr, List.of("an earlier buy order may still buy"));
            return false;
        }
        // Journal first, with the order's number: if the journal cannot be written, no order is sent. The reverse order could
        // let a restart forget a live trade and place a second one.
        String id = broker.nextEntryId();
        journal.record(new JournalEvent(now, JournalEvent.Type.ENTRY_SUBMITTED, s.instrument().symbol(), qty,
                s.entryLimit(), s.stop(), s.target(), null,
                OpenEntries.withNumber("corr " + corr + " | " + s.reason(), id)));
        try {
            broker.placeBracket(order, expiry, id);
        } catch (nz.co.ksktech.trader.broker.OrderGateway.NotSent e) {
            journal.record(new JournalEvent(now, JournalEvent.Type.ORDER_REJECTED, s.instrument().symbol(), 0L, null, null, null, null,
                    "ENTRY order " + id + " not sent: " + e.getMessage()));
            notifier.send("NOT SENT: the buy order for %s (%s).".formatted(s.instrument().symbol(), e.getMessage()));
            return true;                // used up for this stock today, as any other order
        }
        LOG.infof("<<< [%s] bracket sent id=%s qty=%d", corr, id, qty);
        notifier.send("BUY %d %s limit %s | stop %s | target %s | worst case -$%s"
                .formatted(qty, s.instrument().symbol(), s.entryLimit(), s.stop(), s.target(),
                        sizer.worstCaseLoss(qty, s)));
        return true;
    }

    private void reject(Signal s, Instant now, String corr, List<String> reasons) {
        journal.record(new JournalEvent(now, JournalEvent.Type.ENTRY_REJECTED, s.instrument().symbol(), null,
                s.entryLimit(), s.stop(), s.target(), null, String.join("; ", reasons)));
        LOG.infof("<<< [%s] rejected %s: %s", corr, s.instrument().symbol(), reasons);
        notifier.send("Skipped %s breakout: %s".formatted(s.instrument().symbol(), String.join("; ", reasons)));
    }

    /** Backup for the broker-side expiry: cancel any entry still unfilled after the entry window. */
    public synchronized void cancelStaleEntries() {
        if (!tradingEnabled) return;
        if (!ensureConnected()) return;
        try {
            List<String> cancelled = broker.cancelUnfilledEntries();
            if (!cancelled.isEmpty()) LOG.infof("cancelled unfilled entries %s", cancelled);
        } catch (RuntimeException e) {
            error("cancel stale entries", e);
        }
    }

    /** Fills, exits, expiries and rejections reported by the broker. */
    void onOrderUpdate(OrderUpdate u) {
        try {
            String message;
            synchronized (booking) {
                message = book(u, clock.instant());
            }
            if (message != null) notifier.send(message);
        } catch (RuntimeException e) {
            error("order update " + u.orderId(), e);
        }
    }

    /** Writes one order's end to the journal, once, and returns the message about it; null if there is nothing new. */
    private String book(OrderUpdate u, Instant time) {
        boolean entry = u.role() == OrderUpdate.Role.ENTRY;
        if (u.status() == OrderUpdate.Status.REJECTED) {
            journal.record(new JournalEvent(time, JournalEvent.Type.ORDER_REJECTED, u.symbol(),
                    u.filledQuantity(), null, null, null, null,
                    u.role() + " order " + u.orderId() + ": " + u.message()));
            return "REJECTED by IBKR: %s %s order %s: %s".formatted(u.symbol(), roleName(u.role()), u.orderId(),
                    u.message());
        }
        boolean cancelled = u.status() == OrderUpdate.Status.CANCELLED;
        String message = null;
        if (u.filledQuantity() > 0) {
            List<JournalEvent> known = journal.readAll();
            // Reported before (by the broker, or found by recover()): only what is new counts.
            long quantity = u.filledQuantity() - FillRecovery.booked(known, u, time, zone);
            if (quantity > 0) {
                message = entry ? bookEntry(u, quantity, time, cancelled, known) : bookExit(u, quantity, time, cancelled, known);
            } else {
                LOG.infof("order %s %s: already in the journal", u.orderId(), u.symbol());
                // The part was found in the records before; that the rest won't come is new.
                if (entry && cancelled) entryOver(u.symbol(), u.orderId(), time);
            }
        } else if (cancelled && entry) {
            journal.record(new JournalEvent(time, JournalEvent.Type.ENTRY_EXPIRED, u.symbol(), null, null,
                    null, null, null, "order " + u.orderId() + " " + u.message()));
            boolean limitReached = !smallCapMode && journal.entriesOn(today()) >= cfg.risk().maxTradesPerDay();
            message = "No fill: the %s entry was not filled %s and has been cancelled.%s"
                    .formatted(u.symbol(), entryDeadline(), limitReached
                            ? " No more trades today (daily limit " + cfg.risk().maxTradesPerDay() + ")."
                            : smallCapMode ? " Unfilled entries don't count toward the daily limit." : "");
        }
        // Siblings of a filled stop/target are cancelled by IBKR automatically: nothing to report.
        if (cancelled && u.role() == OrderUpdate.Role.CLOSE) {
            // a close that ended without (fully) selling: its shares count as the bot's again
            journal.record(new JournalEvent(time, JournalEvent.Type.ORDER_REJECTED, u.symbol(),
                    u.filledQuantity(), null, null, null, null,
                    "CLOSE order " + u.orderId() + " cancelled " + u.message()));
        }
        return message;
    }

    private void entryOver(String symbol, String orderId, Instant time) {
        if (openEntries().stream().noneMatch(o -> o.symbol().equals(symbol))) return;
        journal.record(new JournalEvent(time, JournalEvent.Type.ENTRY_EXPIRED, symbol, null, null, null, null, null,
                "order " + orderId + " has ended, the rest was not bought"));
    }

    private String bookEntry(OrderUpdate u, long quantity, Instant time, boolean partial, List<JournalEvent> known) {
        BigDecimal price = FillRecovery.priceOfTheRest(known, u, quantity).orElse(null);
        boolean certain = price != null;
        if (!certain) price = u.averagePrice();     // the shares are real and must count; their price is only a stand-in
        journal.record(new JournalEvent(time, JournalEvent.Type.ENTRY_FILLED, u.symbol(), quantity,
                price, null, null, null, "order " + u.orderId() + (partial ? ", partial, rest cancelled" : "") + (certain ? "" : FillRecovery.UNCERTAIN)));
        if (!certain) askAboutPrice(u, quantity, time);
        String earlier = bookEarlierSales(u.symbol(), time);
        // Partly filled when the window closed: the shares bought should keep their stop and target (checkStops).
        return (partial ? "Partly filled: bought %d %s at %s; the rest was cancelled %s."
                .formatted(quantity, u.symbol(), shown(price), entryDeadline())
                : "Filled: bought %d %s at %s".formatted(quantity, u.symbol(), shown(price))) + earlier;
    }

    /**
     * An order can be bought in parts, and its stop can sell those before the buy is over. Such a sale is booked
     * without a result, because the buying price is only reported at the end of the buy. Adds the result then, as a
     * line for 0 shares, so the loss counts for the day's limit. Returns what to add to the message.
     */
    private String bookEarlierSales(String symbol, Instant time) {
        List<JournalEvent> since = sinceLastOrder(journal.readAll(), symbol);
        BigDecimal entryPrice = FillRecovery.entryPrice(since, symbol);
        StringBuilder message = new StringBuilder();
        if (entryPrice == null) return "";
        Map<String, List<JournalEvent>> orders = new java.util.LinkedHashMap<>();   // one order, one minimum fee
        for (JournalEvent sale : since) {
            if (sale.type() != JournalEvent.Type.EXITED || sale.pnl() != null || sale.price() == null
                    || sale.quantity() == null || sale.quantity() <= 0) continue;
            String detail = sale.detail() + ", result";
            if (since.stream().anyMatch(e -> detail.equals(e.detail()))) continue;   // added before
            String number = sale.orderNumber();
            orders.computeIfAbsent(number == null ? "row " + orders.size() : number, k -> new java.util.ArrayList<>()).add(sale);
        }
        for (List<JournalEvent> parts : orders.values()) {
            long quantity = parts.stream().mapToLong(JournalEvent::quantity).sum();
            BigDecimal price = FillRecovery.value(parts).divide(BigDecimal.valueOf(quantity), 6, java.math.RoundingMode.HALF_UP);
            BigDecimal pnl = result(entryPrice, price, quantity);
            journal.record(new JournalEvent(time, JournalEvent.Type.EXITED, symbol, 0L, price.stripTrailingZeros(), null, null, pnl,
                    parts.getLast().detail() + ", result"));
            message.append(" The earlier sale of %d at %s made about %s$%s after fees.".formatted(quantity,
                    shown(price), pnl.signum() < 0 ? "-" : "+", pnl.abs()));
        }
        return message.toString();
    }

    /** This stock's journal lines from the bot's last buy order on, so an older trade's price is never used. */
    private static List<JournalEvent> sinceLastOrder(List<JournalEvent> journal, String symbol) {
        List<JournalEvent> mine = journal.stream().filter(e -> symbol.equals(e.symbol())).toList();
        int sent = 0;   // no buy order in the journal: all of it
        for (int k = 0; k < mine.size(); k++) if (mine.get(k).type() == JournalEvent.Type.ENTRY_SUBMITTED) sent = k;
        return mine.subList(sent, mine.size());
    }

    private BigDecimal result(BigDecimal entryPrice, BigDecimal exitPrice, long quantity) {
        return exitPrice.subtract(entryPrice).multiply(BigDecimal.valueOf(quantity))
                .subtract(commissions.roundTrip(quantity, entryPrice, exitPrice))
                .setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private String bookExit(OrderUpdate u, long quantity, Instant time, boolean partial, List<JournalEvent> known) {
        List<JournalEvent> trade = sinceLastOrder(known, u.symbol());
        BigDecimal entryPrice = FillRecovery.entryPrice(trade, u.symbol());
        BigDecimal price = FillRecovery.priceOfTheRest(known, u, quantity).orElse(null);
        boolean certain = price != null;
        if (!certain) price = u.averagePrice();
        // A buy whose price isn't certain makes the result of its sale uncertain too.
        boolean marked = !certain || trade.stream().anyMatch(FillRecovery::uncertain);
        BigDecimal pnl = entryPrice == null ? null : resultOfTheRest(u, quantity, price, entryPrice, known);
        journal.record(new JournalEvent(time, JournalEvent.Type.EXITED, u.symbol(), quantity,
                price, null, null, pnl, roleName(u.role()) + " order " + u.orderId()
                + (partial ? ", partial, rest cancelled" : "") + (marked ? FillRecovery.UNCERTAIN : "")));
        if (!certain) askAboutPrice(u, quantity, time);
        String result = pnl == null ? "" : ", about %s$%s after fees%s".formatted(pnl.signum() < 0 ? "-" : "+", pnl.abs(),
                marked ? " (NOT CERTAIN)" : "");
        String what = switch (u.role()) {
            case TAKE_PROFIT -> "Target hit";
            case STOP_LOSS -> "Stopped out";
            default -> "Closed at market";
        };
        return "%s%s: sold %d %s at %s%s".formatted(what, partial ? " (partly)" : "", quantity, u.symbol(),
                shown(price), result);
    }

    /**
     * The result of the part of a sale that wasn't booked yet: the whole order's result, fees counted once, minus what
     * was booked for it. So an order reported in parts ends at the same total as one reported once.
     */
    private BigDecimal resultOfTheRest(OrderUpdate u, long quantity, BigDecimal price, BigDecimal entryPrice, List<JournalEvent> known) {
        List<JournalEvent> before = FillRecovery.sameOrder(known, u);
        if (before.isEmpty() || before.stream().allMatch(e -> e.pnl() == null)) return result(entryPrice, price, quantity);
        BigDecimal booked = before.stream().map(JournalEvent::pnl).filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long total = quantity + before.stream().mapToLong(JournalEvent::quantity).sum();
        BigDecimal average = FillRecovery.value(before).add(price.multiply(BigDecimal.valueOf(quantity)))
                .divide(BigDecimal.valueOf(total), 6, java.math.RoundingMode.HALF_UP);
        return result(entryPrice, average, total).subtract(booked);
    }

    /** The broker's prices for one order contradict each other. Only a person can settle that, so nothing is bought until then. */
    private void askAboutPrice(OrderUpdate u, long quantity, Instant time) {
        LocalDate day = time.atZone(zone).toLocalDate();
        String reason = "the price of order %s (%s) on %s isn't certain".formatted(u.orderId(), u.symbol(), day);
        if (pausedBefore(reason)) return;
        notifier.send(("CHECK %s in the IBKR app: IBKR's prices for order %s don't fit together. The number of shares (%d) is booked, but "
                + "the price and the result of this trade can't be trusted. Compare them with IBKR's trades of %s before you use them.")
                .formatted(u.symbol(), u.orderId(), quantity, day));
        pauseOnce(reason);
    }

    private static String shown(BigDecimal price) {
        BigDecimal p = price.setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros();
        return (p.scale() < 2 ? p.setScale(2) : p).toPlainString();
    }

    /**
     * After every (re)connect, before the close-out and with every heartbeat: asks the broker what the bot's orders
     * really did and books what the journal doesn't have, so a fill missed during a restart or a lost connection
     * still counts for the limits, the result and the sale before the close (docs/RECOVERY.md). Reads only; never
     * places or cancels an order. Returns false if the broker couldn't answer: then no new entry is allowed.
     */
    private boolean recover() {
        if (!tradingEnabled) return false;
        if (accountProblem() != null) return true;   // nothing is traded or sold on a wrong account anyway
        boolean first = !recovered;
        try {
            tellBrokerWhatIsOpen();
            List<nz.co.ksktech.trader.broker.Fill> fills = readRecords();
            Instant now = clock.instant();
            List<String> news = new java.util.ArrayList<>();
            synchronized (booking) {
                for (FillRecovery.Found f : FillRecovery.finishedOrders(journal.readAll(), fills, zone)) {
                    String m = book(f.update(), f.time() == null || f.time().isAfter(now) ? now : f.time());
                    if (m != null) news.add(m);
                }
            }
            news.forEach(m -> notifier.send("Found in IBKR's records: " + m));
            endProvenEntries(now);
            askAboutEarlierEntries();
            releaseUnsentCloses(fills, now);   // every time: a close can be too fresh to judge right after a restart
            if (first) checkHoldings(now);
            recovered = true;
            recordsFit(now);                 // only here: after everything was read, compared and booked
            return true;
        } catch (RuntimeException e) {
            noteContradiction(e);
            error("reading IBKR's records", e);
            return false;
        } finally {
            noteNumberConflicts();
        }
    }

    /** After a restart the broker has to ask for exactly the orders that were written down without an end, and to know them by size. */
    private void tellBrokerWhatIsOpen() {
        knownConflicts().forEach(broker::expectConflict);
        openEntries().forEach(o -> {
            if (o.orderId() != null) broker.expectEntry(o.symbol(), o.orderId(), o.quantity(), o.sentAt());
        });
        openCloses(today()).forEach((sym, c) -> {
            if (c.orderId() != null) broker.expectClose(sym, c.orderId(), c.sent(), c.sentAt());
        });
    }

    /**
     * A buy order of an earlier day without a known end, and IBKR doesn't settle it. That day may also have a result that leaves
     * something out. Only the owner can look that up, so the bot pauses; his /resume is the answer ({@link OpenEntries}).
     */
    private void askAboutEarlierEntries() {
        if (updatesWaiting.get() > 0) return;             // a report on its way may answer it
        // Settled by his word, and IBKR lists it after all: that counts more, and it is written down.
        Set<String> listed = broker.listedEntries();
        for (OpenEntries.OpenEntry o : OpenEntries.endedByOwner(journal.readAll(), zone)) {
            if (o.orderId() != null && listed.contains(o.orderId())) {
                journal.record(JournalEvent.of(clock.instant(), JournalEvent.Type.ERROR, OpenEntries.openAgain(o, zone)));
            }
        }
        for (OpenEntries.OpenEntry o : openEntries()) {
            LocalDate day = o.sentAt().atZone(zone).toLocalDate();
            String question = OpenEntries.question(o, zone);
            if (!day.isBefore(today()) || o.asked()) continue;
            notifier.send(("CHECK %s in the IBKR app: nobody knows how the buy order%s of %s ended. It was for %d, and the bot knows of %d bought. "
                    + "Look at three things: that the order isn't open any more, whether you hold %s, and whether the trades of that day "
                    + "and their result are the same as the bot's. Send /resume only when that is settled: it means that this order has ended.")
                    .formatted(o.symbol(), o.orderId() == null ? "" : " " + o.orderId(), day, o.quantity(), o.bought(), o.symbol()));
            pause(question);
        }
    }

    /** Buy orders that IBKR's records prove to be over, and that nobody reported: the bot was off, or the report got lost. */
    private void endProvenEntries(Instant now) {
        for (OpenEntries.OpenEntry o : openEntries()) {
            if (o.orderId() == null || !broker.hasEnded(o.orderId()) || updatesWaiting.get() > 0) continue;   // a report on its way says it better
            synchronized (booking) {
                entryOver(o.symbol(), o.orderId(), now);
            }
            notifier.send("The buy order of %s has ended, IBKR confirms it: bought %d of %d.".formatted(o.symbol(), o.bought(), o.quantity()));
        }
    }

    private static final String CONFLICT = "ORDER NUMBER CONFLICT ";

    /** Order numbers that two orders had, from the journal of the last days: a restart doesn't make the bot forget them. */
    private Set<String> knownConflicts() {
        LocalDate from = today().minusDays(OWNERSHIP_DAYS);
        Set<String> open = openEntries().stream().map(OpenEntries.OpenEntry::orderId).filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Set<String> out = new java.util.TreeSet<>();
        for (JournalEvent e : journal.readAll()) {
            if (e.type() != JournalEvent.Type.ERROR || e.detail() == null || !e.detail().startsWith(CONFLICT)) continue;
            String id = e.detail().substring(CONFLICT.length()).split(":")[0];
            if (!e.time().atZone(zone).toLocalDate().isBefore(from) || open.contains(id)) out.add(id);
        }
        return out;
    }

    private void noteNumberConflicts() {
        Map<String, String> now = broker.numberConflicts();
        if (now.isEmpty()) return;
        Set<String> known = knownConflicts();
        now.forEach((id, what) -> {
            if (known.contains(id)) return;
            journalQuietly(JournalEvent.Type.ERROR, CONFLICT + id + ": " + what);
            broker.expectConflict(id);
            notifier.send("ALERT: two orders at IBKR have the number " + id + " (" + what + "). The bot can't tell them apart by it, so it "
                    + "cancels neither, and sells nothing in place of its own until its end is proven. Look at the orders in the IBKR app.");
        });
    }

    /**
     * IBKR's records could be read but didn't fit together. Worse than none: nothing is bought, cancelled or sold, not even
     * before the close, until they were read completely and fit. No answer at all doesn't make the bot forget it, and a
     * restart doesn't either: it is in the journal. Null = the journal hasn't been asked yet.
     */
    private volatile Boolean contradiction;
    private static final String DONT_FIT = "IBKR'S RECORDS DON'T FIT: ";
    private static final String FIT_AGAIN = "IBKR'S RECORDS FIT AGAIN";

    private boolean contradiction() {
        if (contradiction == null) {
            contradiction = journal.readAll().stream().filter(e -> e.type() == JournalEvent.Type.ERROR && e.symbol() == null && e.detail() != null
                    && (e.detail().startsWith(DONT_FIT) || e.detail().equals(FIT_AGAIN))).reduce((a, b) -> b)
                    .map(e -> e.detail().startsWith(DONT_FIT)).orElse(false);
        }
        return contradiction;
    }

    /** Every reading of the executions goes through here. */
    private List<nz.co.ksktech.trader.broker.Fill> readRecords() {
        try {
            List<nz.co.ksktech.trader.broker.Fill> fills = nz.co.ksktech.trader.broker.Executions.current(broker.executions());
            synchronized (booking) {
                FillRecovery.refuseUnclear(journal.readAll(), fills, broker::mayBeAnothers, clock.instant(), zone);
            }
            return fills;
        } catch (RuntimeException e) {
            noteContradiction(e);
            throw e;
        }
    }

    private void noteContradiction(RuntimeException e) {
        if (!(e instanceof nz.co.ksktech.trader.broker.Executions.Contradiction)) return;
        recovered = false;                   // nothing is bought on what was read before
        if (contradiction()) return;
        contradiction = true;
        journalQuietly(JournalEvent.Type.ERROR, DONT_FIT + e.getMessage());
    }

    private void recordsFit(Instant now) {
        if (!contradiction()) return;
        journal.record(JournalEvent.of(now, JournalEvent.Type.ERROR, FIT_AGAIN));
        contradiction = false;
        notifier.send("IBKR's records fit together again. The bot goes on as usual.");
    }

    /** How long a close order may be on its way before the bot looks for its end, or says that it can't find one. */
    private static final int CLOSE_SETTLE_SECONDS = 120;

    /**
     * A sale that was written down and ended without selling everything. Until its end is known the shares count as sold,
     * so they can't be sold twice. They only become the bot's again on proof: the broker knows that exactly this order has
     * ended (its own final status; never because it is listed nowhere, and never because time has passed), IBKR's records
     * of today have the purchase but not the sale, and the shares are still there. Anything less stays open (see
     * {@link #openCloses}), and the bot says so. A sale that was certainly not sent is taken back at once, in sellStep.
     */
    private void releaseUnsentCloses(List<nz.co.ksktech.trader.broker.Fill> fills, Instant now) {
        LocalDate today = today();
        for (FillRecovery.OpenClose c : FillRecovery.closesWithoutEnd(journal.readAll())) {
            if (c.orderId() == null || !broker.hasEnded(c.orderId())
                    || now.isBefore(c.sentAt().plusSeconds(CLOSE_SETTLE_SECONDS))
                    || !c.sentAt().atZone(zone).toLocalDate().equals(today)   // the gateway only has today's records
                    || fills.stream().noneMatch(f -> f.buy() && f.symbol().equals(c.symbol()))
                    || broker.linkLostSince().isPresent() || busyOrders(c.symbol()) > 0) continue;
            // Read again now that no order is working: the sale may have happened after the first answer.
            if (sold(readRecords(), c.symbol()) != sold(fills, c.symbol())) continue;   // booked next time
            long unsold = c.sent() - c.sold();
            if (heldNow(c.symbol()) < unsold) continue;
            synchronized (booking) {
                if (!FillRecovery.closesWithoutEnd(journal.readAll()).contains(c)) continue;   // its report came just now
                journal.record(new JournalEvent(now, JournalEvent.Type.ORDER_REJECTED, c.symbol(), c.sold(), null, null,
                        null, null, "CLOSE order " + c.orderId() + " ended: IBKR has no sale of " + unsold + " shares"));
            }
            notifier.send(("The sale of %d %s ended without selling them, IBKR confirms it. The bot tries again "
                    + "if there is time before the close.").formatted(unsold, c.symbol()));
        }
    }

    private static long sold(List<nz.co.ksktech.trader.broker.Fill> fills, String symbol) {
        return fills.stream().filter(f -> !f.buy() && f.symbol().equals(symbol))
                .mapToLong(nz.co.ksktech.trader.broker.Fill::quantity).sum();
    }

    private long heldNow(String symbol) {
        return broker.positions().stream().filter(p -> p.instrument().symbol().equals(symbol))
                .mapToLong(Position::quantity).sum();
    }

    /** Sales before the close, of the last days, whose end the bot doesn't know, per stock. */
    private Map<String, FillRecovery.OpenClose> openCloses(LocalDate from) {
        Map<String, FillRecovery.OpenClose> open = new java.util.LinkedHashMap<>();
        for (FillRecovery.OpenClose c : FillRecovery.closesWithoutEnd(journal.readAll())) {
            if (!c.sentAt().atZone(zone).toLocalDate().isBefore(from)) open.put(c.symbol(), c);
        }
        return open;
    }

    /** Once per connection: does the account hold what the journal says the bot holds? Reports; sells nothing. */
    private void checkHoldings(Instant now) {
        Map<String, Long> held = new java.util.HashMap<>();
        for (Position p : broker.positions()) held.merge(p.instrument().symbol(), p.quantity(), Long::sum);
        LocalDate today = today();
        LocalDate from = today.minusDays(OWNERSHIP_DAYS);
        java.util.Set<String> unread = checkUnreadDays(from, today, held);
        // An earlier day's sale without a known end, and there are shares: nobody can tell the bot any more.
        openCloses(from).forEach((sym, c) -> {
            LocalDate day = c.sentAt().atZone(zone).toLocalDate();
            String reason = "whether %s was sold on %s isn't known".formatted(sym, day);
            if (!day.isBefore(today) || unread.contains(sym) || held.getOrDefault(sym, 0L) <= 0 || pausedBefore(reason)) return;
            notifier.send(("CHECK %s in the IBKR app: the bot doesn't know whether its sale of %d on %s happened, and IBKR shows %d "
                    + "shares now. They may have no stop. The bot doesn't sell them: sell them by hand if they are the bot's.")
                    .formatted(sym, c.sent() - c.sold(), day, held.get(sym)));
            pauseOnce(reason);
        });
        Map<String, Long> earlier = botShares(from, today.minusDays(1));
        botShares(from, today).forEach((sym, mine) -> {
            if (unread.contains(sym)) return;   // said already
            long have = held.getOrDefault(sym, 0L);
            if (have < mine && broker.workingOrders(sym) == 0) {
                notifier.send(("CHECK %s: the bot's journal says it holds %d, IBKR shows %d and no sale by the bot. Sold by "
                        + "hand? The bot sells no more than IBKR shows, but its result for today leaves this sale out.")
                        .formatted(sym, mine, have));
                // Bought before today: the sale may be from an earlier day too, and then nobody can tell the bot any more.
                if (earlier.getOrDefault(sym, 0L) > have) {
                    pauseOnce("where %d %s from an earlier day went isn't known".formatted(mine - have, sym));
                }
            }
        });
    }

    /**
     * IB Gateway gives the executions of the current day only. So if the bot was off when a day with orders ended,
     * what it missed then can't be read any more. It says what it doesn't know and buys nothing until the owner has
     * looked. If every order of that day has a known end, only the day's result is written, for the weekly limit.
     * Returns the stocks it reported.
     */
    private java.util.Set<String> checkUnreadDays(LocalDate from, LocalDate today, Map<String, Long> held) {
        java.util.Set<String> reported = new java.util.TreeSet<>();
        Map<String, Long> known = botShares(from, today);
        for (var d : nz.co.ksktech.trader.journal.UnreadDays.find(journal.readAll(), from, today, zone)) {
            if (d.open().isEmpty()) {
                BigDecimal pnl = journal.realisedOn(d.date());
                journal.record(new JournalEvent(d.date().atTime(16, 10).atZone(zone).toInstant(),
                        JournalEvent.Type.DAY_SUMMARY, null, null, null, null, null, pnl,
                        "entries " + journal.entriesOn(d.date()) + " (the bot's own figure, written later: it was off)"));
                notifier.send("The bot was off when %s ended. Its own result for that day, %s USD, now counts for the weekly limit."
                        .formatted(d.date(), pnl));
                continue;
            }
            reported.addAll(d.open());
            String reason = "what happened on " + d.date() + " isn't fully known";
            if (pausedBefore(reason)) continue;
            String stocks = d.open().stream().map(s -> "%s: IBKR shows %d shares now, the bot knows of %d, its orders still working: %d"
                    .formatted(s, held.getOrDefault(s, 0L), known.getOrDefault(s, 0L), broker.workingOrders(s)))
                    .collect(java.util.stream.Collectors.joining("; "));
            notifier.send(("CHECK %s in the IBKR app: the bot was off when that day ended, and IBKR's gateway only tells it about "
                    + "trades of the same day. %s. Shares the bot doesn't know of are not sold before the close: sell them by hand. "
                    + "That day's result is missing from the weekly limit.").formatted(d.date(), stocks));
            pauseOnce(reason);
        }
        return reported;
    }

    /** Pauses for something only the owner can settle. After /resume the same thing doesn't pause the bot again. */
    private void pauseOnce(String reason) {
        if (!pausedBefore(reason)) pause(reason);
    }

    private boolean pausedBefore(String reason) {
        return journal.readAll().stream().anyMatch(e -> e.type() == JournalEvent.Type.PAUSED && reason.equals(e.detail()));
    }

    /** The gate for new entries. */
    private boolean recoveredOrBlocked(LocalDate today) {
        if (recovered || recover()) return !killSwitch.isPaused();   // reading them can find something to check first
        notifyOnce("not-recovered|" + today, "NO NEW TRADES yet: IBKR's records of the bot's orders can't be read, so its "
                + "trade count and losses may be out of date. Trying again every minute.");
        return false;
    }

    private static String roleName(OrderUpdate.Role r) {
        return switch (r) {
            case ENTRY -> "entry";
            case TAKE_PROFIT -> "take-profit";
            case STOP_LOSS -> "stop-loss";
            case CLOSE -> "closing";
        };
    }

    /** Every 5 minutes on trading days: make sure the IBKR link is up, and say so when it drops or recovers. */
    public synchronized void heartbeat() {
        if (!tradingEnabled) return;
        if (ensureConnected() && linkUp() && recover()) checkStops();   // recover also finds a fill whose report got lost
        if (smallCapMode && entryMayStillBuy()) askAboutEntry(today(), clock.instant());   // also when no more is bought today
    }

    /**
     * Are the bot's shares covered by a stop for exactly that many shares? IBKR sizes the stop to what was bought, but
     * what it does when the rest of a part-filled order expires hasn't been seen yet. Reports only: it places,
     * changes and cancels nothing, and the close-out sells the shares as always.
     */
    private void checkStops() {
        LocalDate today = today();
        if (!clock.instant().atZone(zone).toLocalTime().isBefore(flattenTime())) return;
        try {
            for (var e : botShares(today.minusDays(OWNERSHIP_DAYS), today).entrySet()) {
                String sym = e.getKey();
                if (e.getValue() <= 0) continue;
                if (today.equals(closingFor) && sellingSince(sym, 180)) continue;   // the bot is just selling them itself
                long stop = broker.stopQuantity(sym);   // before the holdings: a stop filling now leaves none
                long held = broker.positions().stream().filter(p -> p.instrument().symbol().equals(sym))
                        .mapToLong(Position::quantity).sum();
                long mine = Math.min(held, e.getValue());
                if (mine <= 0 || stop == mine) continue;
                if (stop < mine) {
                    notifyOnce("no-stop|" + today + "|" + sym, ("ALERT NO STOP: the bot holds %d %s, but IBKR has a stop-loss "
                            + "for %d. The rest is not protected until the bot sells before the close. Check it in IBKR.")
                            .formatted(mine, sym, stop));
                } else {
                    notifyOnce("big-stop|" + today + "|" + sym, ("ALERT WRONG STOP: the bot holds %d %s, but its stop-loss "
                            + "would sell %d. Check it in IBKR.").formatted(mine, sym, stop));
                }
            }
        } catch (RuntimeException e) {
            error("checking stops", e);
        }
    }

    /** Called every minute in the afternoon: closes everything 10 minutes before today's close, once. */
    /**
     * From the flatten time (15:50, or 10 minutes before an early close), every minute until done: sell what the
     * bot bought today. Only marked done once IBKR shows none of the bot's shares and none of its orders left.
     * Retries through disconnects and rejected closes; never sells shares the bot didn't buy today, never more
     * than are held, and only after IBKR has confirmed the stop and target are cancelled (so a stop filling at the
     * same moment can't turn into a short sale). Alerts once if something is still held after the close.
     */
    public synchronized void flattenIfDue() {
        if (!tradingEnabled) return;
        LocalDate today = today();
        if (today.equals(flattenedFor)) {
            lookForReappeared(today);
            return;
        }
        if (!today.equals(closeKnownFor) && broker.isConnected()) loadSessionClose(today);
        if (closeToday == null) return;
        if (clock.instant().atZone(zone).toLocalTime().isBefore(flattenTime())) return;
        flattenForClose();
    }

    /**
     * The bot has sold and all its orders had ended, or so it seemed. Until the close it goes on asking IBKR: an order that
     * is open after all would sell shares that aren't there. Only for what it sold today: other orders are left alone.
     */
    private void lookForReappeared(LocalDate today) {
        try {
            List<String> sold = soldToday(today);
            if (sold.isEmpty()) return;
            if (!ensureConnected() || accountProblem() != null) return;
            recover();                                      // reads the open orders too
            for (String sym : sold) if (broker.workingOrders(sym) > 0) reappeared(sym, today);
        } catch (RuntimeException e) {
            error("looking for orders after the sale", e);
        }
    }

    /** Stocks the bot sold completely today and hasn't bought again since; no sale of them is still without a known end. */
    private List<String> soldToday(LocalDate today) {
        LocalDate from = today.minusDays(OWNERSHIP_DAYS);
        Map<String, Boolean> sold = new java.util.LinkedHashMap<>();
        for (JournalEvent e : journal.readAll()) {
            if (e.symbol() == null) continue;
            if (e.type() == JournalEvent.Type.ENTRY_SUBMITTED) sold.put(e.symbol(), false);
            boolean sale = e.type() == JournalEvent.Type.EXITED || e.type() == JournalEvent.Type.FLATTENED;
            if (sale && e.time().atZone(zone).toLocalDate().equals(today)) sold.put(e.symbol(), true);
        }
        Map<String, Long> mine = botShares(from, today);
        java.util.Set<String> open = openCloses(from).keySet();
        return sold.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey)
                .filter(sym -> mine.getOrDefault(sym, 0L) == 0 && !open.contains(sym)).toList();
    }

    private void reappeared(String sym, LocalDate today) {
        // While the records contradict themselves nobody knows whose shares are there: then only if there are none.
        boolean cancel = !contradiction() || heldNow(sym) <= 0;
        if (cancel) broker.cancelBotOrders(sym);
        notifyOnce("reappeared|" + today + "|" + sym, ("ALERT: an order of %s is open again although the bot had sold and IBKR listed none. "
                + (cancel ? "The bot cancels it." : "IBKR's records contradict themselves, so the bot leaves it.") + " IBKR shows %d %s now. Check in the IBKR app that it is gone, and that the number is right: below 0 "
                + "means that too many were sold.").formatted(sym, heldNow(sym), sym));
    }

    /** One step of the close-out (also used by tests). Returns true when nothing of the bot's is left. */
    public synchronized boolean flattenForClose() {
        LocalDate today = today();
        Instant now = clock.instant();
        if (!today.equals(closingFor)) {
            closing.clear();
            closingFor = today;
        }
        if (!ensureConnected()) {
            notifyOnce("flatten-down|" + today, "WARNING: cannot reach IBKR to sell before the close. Retrying every "
                    + "minute. Check positions in IBKR.");
            return false;
        }
        // Only a warning: if the gateway is wrong about it, the sale must not be the thing that suffers.
        broker.linkLostSince().ifPresent(since -> notifyOnce("flatten-link|" + today, "WARNING: it is time to sell "
                + "before the close, but IBKR is UNREACHABLE since " + newYork(since) + " New York. The bot keeps trying. "
                + "Check your positions in the IBKR app and sell there if needed."));
        String problem = accountProblem();
        if (problem != null) {
            notifyOnce("flatten-account|" + today, "WARNING: not selling before the close: " + problem
                    + ". Check positions in IBKR.");
            return false;
        }
        try {
            // Once a day, before the first sale: a fill the bot never heard of must be sold too. If IBKR can't answer,
            // carry on with the journal: getting out matters more.
            // And every minute while the end of a sale isn't known.
            LocalDate from = today.minusDays(OWNERSHIP_DAYS);
            if (!today.equals(closeCheckedFor)) {
                if (recover()) closeCheckedFor = today;
            } else if (!openCloses(from).isEmpty() || !closing.isEmpty()) {
                recover();
            }
            Map<String, FillRecovery.OpenClose> open = openCloses(from);
            Map<String, Long> bot = botShares(from, today);
            Map<String, Position> held = new java.util.HashMap<>();
            for (Position p : broker.positions()) held.put(p.instrument().symbol(), p);
            held.forEach((sym, p) -> {
                if (p.quantity() > 0 && bot.getOrDefault(sym, 0L) == 0 && !open.containsKey(sym)) {
                    notifyOnce("foreign|" + today + "|" + sym, "Not selling %d %s: the bot didn't buy it. "
                            .formatted(p.quantity(), sym) + "Check it in IBKR if it shouldn't be there.");
                }
            });
            boolean done = true;
            for (var e : bot.entrySet()) {
                CloseStep earlier = closing.get(e.getKey());
                if (earlier != null && earlier.stopFailed) {   // begun by watchStops(): carried on here, with three tries again
                    earlier.stopFailed = false;
                    earlier.attempts = 0;
                }
                if (!sellStep(e.getKey(), e.getValue(), held.get(e.getKey()), open.get(e.getKey()), now, today, BELL)) done = false;
            }
            if (!done && closeToday != null && !now.atZone(zone).toLocalTime().isBefore(closeToday)) {
                notifyOnce("after-close|" + today, "ALERT: the bot still holds shares after the close. "
                        + "Check positions in IBKR and sell them by hand.");
            }
            if (done) {
                flattenedFor = today;
                List<String> sold = soldBeforeTheBell(today);
                if (!sold.isEmpty()) {
                    notifyOnce("closed|" + today, "Closed before the bell: " + sold
                            + ". IBKR shows nothing of the bot's left.");
                }
            }
            return done;
        } catch (RuntimeException e) {
            error("flatten", e);
            notifyOnce("flatten-error|" + today, "WARNING: selling before the close hit an error; retrying every minute. "
                    + "Check positions in IBKR.");
            return false;
        }
    }

    /** Written in the journal with a sale: why the bot sells by itself. */
    private static final String BELL = "sent before the bell";
    private static final String STOP_FAILED = "sent because the stop didn't sell";

    /**
     * One step of selling the bot's shares of one stock, a minute apart: cancel its stop and target, wait until IBKR
     * confirms that, sell once, wait for the end. Used before the close and when the stop doesn't work, with the same
     * memory, so that the two can never both sell. Returns true when nothing of the bot's is left.
     */
    private boolean sellStep(String sym, long mine, Position p, FillRecovery.OpenClose unknown, Instant now, LocalDate today,
                             String why) {
        long have = p == null ? 0 : Math.max(0, p.quantity());
        long sell = Math.min(have, mine);   // never more than the bot bought, never more than held
        if (p != null && mine > 0 && p.quantity() > mine) {
            notifyOnce("extra|" + today + "|" + sym, "Selling only the bot's %d %s; the other %d aren't the bot's."
                    .formatted(mine, sym, p.quantity() - mine));
        }
        JournalEvent purchase = lastOf(sym, JournalEvent.Type.ENTRY_FILLED);
        if (mine > 0 && purchase != null && purchase.orderNumber() != null) broker.expectExits(sym, purchase.orderNumber(), purchase.time());
        var orders = broker.orders(sym);
        if (orders.unresolved() > 0) {              // reading IBKR's records can settle what became of them
            recover();
            orders = broker.orders(sym);
        }
        int busy = orders.busy();
        if (unknown != null && have > 0) {          // sent, but did it sell? Never a second sale on a guess
            if (!now.isBefore(unknown.sentAt().plusSeconds(CLOSE_SETTLE_SECONDS + 60))) {
                notifyOnce("close-unknown|" + today + "|" + sym, (orders.working() > 0
                        ? "ALERT: the sale of %d %s is at IBKR but hasn't finished (trading halted?). IBKR shows %d shares. "
                                + "Look in the IBKR app. If you sell by hand, cancel the bot's order first."
                        : "ALERT: the bot doesn't know whether its sale of %d %s happened. IBKR shows %d shares. It doesn't sell "
                                + "again without proof. Look in the IBKR app and sell by hand if needed.")
                        .formatted(unknown.sold() > unknown.sent() ? unknown.sent() : unknown.sent() - unknown.sold(), sym, have));
            }
            return false;
        }
        if (have > 0 && contradiction()) return false;      // nothing is cancelled or sold until the records fit
        if (sell <= 0) {
            if (orders.working() > 0) {             // e.g. a target left over after the stop filled
                broker.cancelBotOrders(sym);
                return false;
            }
            // No longer listed, and there is nothing left to protect or to sell: cancelled once, to be sure.
            if (orders.unresolved() > 0 && notifiedOnce.add("unresolved|" + today + "|" + sym)) broker.cancelBotOrders(sym);
            return true;
        }
        CloseStep st = closing.computeIfAbsent(sym, k -> new CloseStep());
        if (st.closeSentAt != null) {
            if (busy > 0) return false;
            if (st.attempts >= 3) {                 // the close ended (filled, cancelled or rejected)
                notifyOnce("close-stuck|" + why + today + "|" + sym, "ALERT: could not sell %d %s after 3 tries. "
                        .formatted(have, sym) + "Sell it in IBKR now.");
            } else {
                st.closeSentAt = null;              // next minute: fresh positions, try again
                st.cancelSentAt = null;
            }
            return false;
        }
        // Written down before anything is cancelled: a restart knows what was going on, and whose shares are whose.
        ExitDecision decision = ExitDecision.latest(journal.readAll(), sym);
        if (decision == null) {
            decision = decide(sym, today, now, why);
            if (decision == null) return false;
            journal.record(decision.event());
        }
        if (busy > 0) {
            if (st.cancelSentAt == null) {
                broker.cancelBotOrders(sym);
                st.cancelSentAt = now;
                st.waitingSince = now;
            } else if (!now.isBefore(st.waitingSince.plusSeconds(120))) {
                notifyOnce("cancel-stuck|" + today + "|" + sym, "WARNING: IBKR hasn't confirmed cancelling "
                        + "the stop and target for " + sym + ", or doesn't say what became of them. Not selling yet. The shares may have "
                        + "no stop. Check IBKR, and sell them by hand if needed.");
                if (!now.isBefore(st.cancelSentAt.plusSeconds(120))) {
                    broker.cancelBotOrders(sym);    // the first one may have been refused
                    st.cancelSentAt = now;
                }
            }
            return false;   // sell only once IBKR confirms the protective orders are gone
        }
        // All have ended. From here on nothing about them may change until the sale is sent: the broker checks that.
        sell = provenLeft(decision, st, sym, today, now, why);
        if (sell == 0) return true;
        if (sell < 0 || !broker.orders(sym).equals(orders)) return false;   // unclear, or an order is open after all
        // Journal first, as for entries, and with its number: after a restart the bot can ask what became of exactly this order.
        String id = broker.nextCloseId();
        journal.record(new JournalEvent(now, JournalEvent.Type.FLATTENED, sym, sell, null, null, null,
                null, "close order " + id + " " + why));
        try {
            broker.closePosition(p.instrument(), sell, orders.version(), id);
        } catch (nz.co.ksktech.trader.broker.OrderGateway.NotSent e) {
            // Certainly not sent, so the shares are the bot's again. It starts over in the next minute.
            LOG.warnf("%s: sale not sent: %s", sym, e.getMessage());
            journal.record(new JournalEvent(now, JournalEvent.Type.ORDER_REJECTED, sym, 0L, null, null, null, null,
                    "CLOSE order " + id + " not sent: " + e.getMessage()));
            return false;
        }
        st.closeSentAt = now;
        st.attempts++;
        return false;
    }

    /** The bot's orders for this stock that can still trade, or of which nobody knows yet that they can't. */
    private int busyOrders(String sym) {
        return broker.orders(sym).busy();
    }

    private boolean sellingSince(String sym, int seconds) {
        CloseStep st = closing.get(sym);
        Instant last = st == null ? null : st.closeSentAt != null ? st.closeSentAt : st.waitingSince;
        return last != null && clock.instant().isBefore(last.plusSeconds(seconds));
    }

    /** {@code mine}: the bot's shares by the journal and IBKR's records together. {@code records}: could those be read? */
    private record Shares(long mine, long held, boolean records) {
    }

    /**
     * Whose shares are there now? Null while a report is still on its way into the journal. Every report that was sent
     * before IBKR's answers here has arrived by then (one thread reads them all), so none can be overlooked.
     */
    private Shares sharesNow(String sym, LocalDate today, Instant now) {
        boolean records = recover();
        List<nz.co.ksktech.trader.broker.Fill> fills = List.of();
        if (records) {
            try {
                fills = readRecords();              // an order that still works may have sold a part: not in the journal yet
            } catch (RuntimeException e) {
                error("reading IBKR's records", e);
                records = false;
            }
        }
        long held = heldNow(sym);
        if (updatesWaiting.get() > 0 || contradiction()) return null;
        try {
            synchronized (booking) {
                long mine = botShares(today.minusDays(OWNERSHIP_DAYS), today).getOrDefault(sym, 0L)
                        - FillRecovery.soldButNotBooked(journal.readAll(), fills, sym, now, zone);
                return new Shares(Math.max(0, mine), held, records);
            }
        } catch (nz.co.ksktech.trader.broker.Executions.Contradiction e) {
            noteContradiction(e);
            return null;
        }
    }

    /**
     * How many shares are the bot's and how many aren't, before its orders are cancelled. Null if that isn't clear: then
     * nothing is cancelled, and the stop stays where it is.
     */
    private ExitDecision decide(String sym, LocalDate today, Instant now, String why) {
        Shares s = sharesNow(sym, today, now);
        if (s == null || s.mine() <= 0 || s.held() <= 0) return null;
        // Every difference must be explained. Fewer than the bot's: some were sold, and nobody reported it (yet). More: some
        // aren't the bot's, and then the stop must still be there for exactly the bot's number. Otherwise a sale that
        // nobody reported could be hidden behind shares bought by hand.
        boolean unexplained = s.held() < s.mine() || s.held() > s.mine() && broker.stopQuantity(sym) != s.mine();
        // Without the records only the close-out goes on, and only if all the shares are the bot's.
        if (unexplained || !s.records() && (STOP_FAILED.equals(why) || s.held() != s.mine())) {
            notifyOnce("whose|" + today + "|" + sym, ("CHECK %s in the IBKR app: IBKR shows %d shares, the bot knows of %d, and it can't "
                    + "find out whose they are. It cancels and sells nothing until that is clear. If you sold some by hand, its stop may be too big: "
                    + "cancel it in the app. Sell the bot's shares by hand if needed.")
                    .formatted(sym, s.held(), s.mine()));
            return null;
        }
        return new ExitDecision(sym, s.mine(), s.held(), STOP_FAILED.equals(why), now);
    }

    /**
     * After the bot's orders have ended: the shares that are certainly still the bot's. 0 = none left. -1 = not clear:
     * since the decision the account has lost another number of shares than the bot's orders sold.
     */
    private long provenLeft(ExitDecision d, CloseStep st, String sym, LocalDate today, Instant now, String why) {
        Shares s = sharesNow(sym, today, now);
        if (s == null) return -1;
        if (s.held() <= 0 || s.mine() <= 0) return 0;
        boolean sameNumber = d.held() - s.held() == d.mine() - s.mine();
        boolean readable = s.records() || BELL.equals(why) && d.others() == 0 && s.held() == d.held();
        if (sameNumber && readable) return Math.min(s.mine(), Math.max(0, s.held() - d.others()));
        if (st.unclearSince == null) st.unclearSince = now;
        if (!now.isBefore(st.unclearSince.plusSeconds(120))) {
            notifyOnce("unclear|" + today + "|" + sym, ("CHECK %s in the IBKR app: its shares went from %d to %d, and the bot knows of %d sold"
                    + "%s. It sells nothing until that fits. The bot's shares may have no stop: sell them by hand if needed.")
                    .formatted(sym, d.held(), s.held(), d.mine() - s.mine(), s.records() ? "" : " (IBKR's records can't be read)"));
        }
        return -1;
    }

    /**
     * Every minute while the bot holds shares (docs/RECOVERY.md, "The stop is there but doesn't sell"): on 31 Dec 2026
     * IBKR listed a stop as waiting all day, far above the price, and never sold. If the price shows that the stop
     * should have sold and the shares are still there, the bot says so and sells them itself. Never buys anything, and
     * leaves everything to the close-out from its time on. Also passes on that IBKR has put an order on hold.
     */
    public synchronized void watchStops() {
        if (!tradingEnabled) return;
        Instant now = clock.instant();
        LocalDate today = today();
        LocalDate from = today.minusDays(OWNERSHIP_DAYS);
        try {
            java.util.Set<String> symbols = new java.util.TreeSet<>();
            botShares(from, today).forEach((sym, n) -> {
                if (n > 0) symbols.add(sym);
            });
            symbols.addAll(openCloses(today).keySet());             // one of an earlier day only blocks: see watchStop
            List<String> soldByTheBot = journal.readAll().stream().filter(e -> e.type() == JournalEvent.Type.FLATTENED
                            && e.time().atZone(zone).toLocalDate().equals(today)).map(JournalEvent::symbol).distinct()
                    .filter(sym -> !symbols.contains(sym)).toList();
            if (symbols.isEmpty() && soldByTheBot.isEmpty()) return;    // nothing held or sold: IBKR isn't even asked
            if (!ensureConnected() || !linkUp() || accountProblem() != null) return;
            if (!soldByTheBot.isEmpty()) {
                recover();                                          // reads the open orders too
                for (String sym : soldByTheBot) if (broker.workingOrders(sym) > 0) reappeared(sym, today);
            }
            if (!today.equals(closeKnownFor)) loadSessionClose(today);
            java.time.LocalTime t = now.atZone(zone).toLocalTime();
            if (closeToday == null || t.isBefore(java.time.LocalTime.of(9, 30)) || !t.isBefore(flattenTime())) return;
            if (!today.equals(closingFor)) {
                closing.clear();
                closingFor = today;
            }
            for (String sym : symbols) watchStop(sym, from, today, now);
        } catch (RuntimeException e) {
            error("watching the stop", e);
        }
    }

    private void watchStop(String sym, LocalDate from, LocalDate today, Instant now) {
        broker.orderOnHold(sym).ifPresent(what -> notifyOnce("hold|" + today + "|" + sym + "|" + what,
                "WARNING: IBKR has put an order for " + sym + " on hold (" + what + "). It may not sell when its price is reached. "
                        + "The bot checks the stop itself every minute and sells before the close. Look at the order in the IBKR app."));
        ExitDecision decision = ExitDecision.latest(journal.readAll(), sym);
        boolean begun = decision != null && decision.stopFailed() || closing.containsKey(sym) || openCloses(today).containsKey(sym);
        if (!begun) {
            if (openCloses(from).containsKey(sym)) return;          // a sale of an earlier day without a known end
            Position p = positionOf(sym);
            JournalEvent bought = lastOf(sym, JournalEvent.Type.ENTRY_FILLED);
            JournalEvent order = lastOf(sym, JournalEvent.Type.ENTRY_SUBMITTED);
            if (p == null || p.quantity() <= 0 || bought == null || order == null || order.stop() == null) return;
            List<Candle> bars = broker.intradayBarsExtended(listing(p.instrument()), today);
            Optional<Candle> missed = nz.co.ksktech.trader.risk.StopCheck.missed(bars, order.stop(), bought.time(), zone);
            if (missed.isEmpty()) return;
            if (!recover()) return;                                 // a sale the bot hasn't heard of must be known first
            if (botShares(from, today).getOrDefault(sym, 0L) <= 0 || heldNow(sym) <= 0) return;   // the stop did sell
            String what = "%s was at %s at the end of the minute %s New York, its stop is %s, and IBKR still hasn't sold"
                    .formatted(sym, shown(missed.get().close()), missed.get().start().atZone(zone).toLocalTime(), shown(order.stop()));
            if (!nz.co.ksktech.trader.risk.StopCheck.fresh(bars, now)) {
                notifyOnce("stop-failed-old|" + today + "|" + sym, "WARNING: " + what + ". But there are no prices of the last minutes "
                        + "(halted, or no data), so the bot leaves the stop in place and keeps checking. Look in the IBKR app.");
                return;
            }
            if (notifiedOnce.add("stop-failed|" + today + "|" + sym)) {
                journalQuietly(JournalEvent.Type.ERROR, "STOP NOT WORKING: " + what);
                notifier.send("ALERT STOP NOT WORKING: " + what + ". The bot cancels the stop and the target and, once IBKR "
                        + "confirms that, sells at the market price, once. Please don't sell by hand at the same time.");
            }
        } else {
            recover();                                              // how far did it get? A sale needs more proof than this
        }
        Long mine = botShares(from, today).getOrDefault(sym, 0L);
        boolean gone = sellStep(sym, mine, positionOf(sym), openCloses(from).get(sym), now, today, STOP_FAILED);
        CloseStep st = closing.get(sym);
        if (gone) closing.remove(sym);
        else if (st != null) st.stopFailed = true;
    }

    private Position positionOf(String symbol) {
        return broker.positions().stream().filter(p -> p.instrument().symbol().equals(symbol)).findFirst().orElse(null);
    }

    /** With its exchange if the bot knows it: IBKR's list of holdings leaves it out. */
    private Instrument listing(Instrument held) {
        return java.util.stream.Stream.concat(watched.stream(), instruments.stream())
                .filter(i -> i.symbol().equals(held.symbol())).findFirst().orElse(held);
    }

    private JournalEvent lastOf(String symbol, JournalEvent.Type type) {
        return journal.readAll().stream().filter(e -> e.type() == type && symbol.equals(e.symbol())).reduce((a, b) -> b).orElse(null);
    }

    /** What today's close-out sold, per stock: the sales sent, without what came back unsold. */
    private List<String> soldBeforeTheBell(LocalDate today) {
        Map<String, Long> total = new java.util.LinkedHashMap<>();
        Map<String, Long> last = new java.util.HashMap<>();
        for (JournalEvent e : journal.readAll()) {
            if (e.symbol() == null || e.quantity() == null || !e.time().atZone(zone).toLocalDate().equals(today)) continue;
            if (e.type() == JournalEvent.Type.FLATTENED) {
                if (e.detail() != null && e.detail().endsWith(STOP_FAILED)) continue;   // sold earlier in the day
                total.merge(e.symbol(), e.quantity(), Long::sum);
                last.put(e.symbol(), e.quantity());
            } else if (e.type() == JournalEvent.Type.ORDER_REJECTED && e.detail() != null && e.detail().startsWith("CLOSE")
                    && last.containsKey(e.symbol())) {
                total.merge(e.symbol(), -Math.max(0, last.remove(e.symbol()) - e.quantity()), Long::sum);
            }
        }
        return total.entrySet().stream().filter(e -> e.getValue() > 0).map(e -> e.getValue() + " " + e.getKey()).toList();
    }

    /** One symbol's close-out progress today. */
    private static final class CloseStep {
        Instant cancelSentAt;
        Instant closeSentAt;
        /** Since when it waits for the end of the stop and the target, and since when the shares don't add up. */
        Instant waitingSince;
        Instant unclearSince;
        int attempts;
        boolean stopFailed;
    }

    private final Map<String, CloseStep> closing = new java.util.HashMap<>();
    private LocalDate closingFor;
    private LocalDate closeCheckedFor;

    /**
     * Morning check (09:20), for days after an outage: a position the bot still holds from an earlier day gets an
     * alert (its good-till-cancelled stop and target are still at IBKR, and today's close-out sells it); a bot order
     * left working for a stock that is no longer held is cancelled, so an old stop can't sell shares that aren't
     * there. Holdings that aren't the bot's are only reported, never touched.
     */
    private void tidyUpAfterOutage(LocalDate today) {
        try {
            Map<String, Long> bot = botShares(today.minusDays(OWNERSHIP_DAYS), today.minusDays(1));
            Map<String, Long> held = new java.util.HashMap<>();
            for (Position p : broker.positions()) held.merge(p.instrument().symbol(), p.quantity(), Long::sum);
            for (var e : held.entrySet()) {
                if (e.getValue() <= 0) continue;
                long mine = Math.min(e.getValue(), bot.getOrDefault(e.getKey(), 0L));
                if (mine > 0) {
                    notifier.send("CARRIED OVERNIGHT: the bot still holds %d %s from an earlier day (the close-out "
                            .formatted(mine, e.getKey()) + "didn't run). Its stop and target are still at IBKR; "
                            + "today's close-out sells it. Check it in IBKR.");
                }
            }
            for (String sym : broker.workingOrderSymbols()) {
                if (held.getOrDefault(sym, 0L) > 0) continue;
                int n = broker.cancelBotOrders(sym);
                if (n > 0) {
                    notifier.send("Cancelled %d leftover bot order(s) for %s: no %s shares are held any more."
                            .formatted(n, sym, sym));
                }
            }
        } catch (RuntimeException e) {
            error("morning tidy-up", e);
        }
    }

    /** How far back the journal counts as proof that unsold shares are the bot's (covers a long weekend). */
    private static final int OWNERSHIP_DAYS = 7;

    /**
     * Shares the bot bought (from {@code from} to {@code to}) and may still hold, per symbol, from the journal. A close order counts as sold
     * the moment it is sent, and only comes back if IBKR reports it rejected or cancelled (minus any part that
     * filled). So a lost fill report can never make the bot sell shares that aren't its own.
     */
    private Map<String, Long> botShares(LocalDate from, LocalDate to) {
        Map<String, Long> net = new java.util.LinkedHashMap<>();
        Map<String, Long> lastClose = new java.util.HashMap<>();
        for (JournalEvent e : journal.readAll()) {
            if (e.symbol() == null) continue;
            LocalDate d = e.time().atZone(zone).toLocalDate();
            if (d.isBefore(from) || d.isAfter(to)) continue;
            long q = e.quantity() == null ? 0 : e.quantity();
            String detail = e.detail() == null ? "" : e.detail();
            switch (e.type()) {
                case ENTRY_FILLED -> net.merge(e.symbol(), q, Long::sum);
                case EXITED -> {
                    // A stop or target. Or a close that was given up as unsold and turns up after all.
                    if (!detail.startsWith("closing") || !lastClose.containsKey(e.symbol())) net.merge(e.symbol(), -q, Long::sum);
                }
                case FLATTENED -> {
                    net.merge(e.symbol(), -q, Long::sum);
                    lastClose.put(e.symbol(), q);
                }
                case ORDER_REJECTED -> {
                    if (detail.startsWith("CLOSE") && lastClose.containsKey(e.symbol())) {
                        net.merge(e.symbol(), Math.max(0, lastClose.remove(e.symbol()) - q), Long::sum);
                    }
                }
                default -> { }
            }
        }
        net.replaceAll((k, v) -> Math.max(0, v));
        return net;
    }

    /**
     * Null when IBKR's account matches the mode and the allow-list (and the broker is told to use it); else why not.
     * Checked before every order and every close-out: a gateway can be logged in to a different account.
     */
    private String accountProblem() {
        var r = nz.co.ksktech.trader.safety.AccountCheck.check(cfg.mode(), broker.accounts(),
                cfg.gateway().allowedAccounts());
        if (!r.ok()) {
            notifyOnce("account|" + today() + "|" + r.problem(), "NO TRADES: " + r.problem() + ".");
            return r.problem();
        }
        if (!r.account().equals(verifiedAccount)) {
            broker.useAccount(r.account());
            verifiedAccount = r.account();
        }
        return null;
    }

    private volatile String verifiedAccount;

    /** The configured flatten time (15:50), or 10 minutes before an early close, whichever is earlier. */
    java.time.LocalTime flattenTime() {
        java.time.LocalTime early = closeToday == null ? cfg.schedule().flattenAt() : closeToday.minusMinutes(10);
        return early.isBefore(cfg.schedule().flattenAt()) ? early : cfg.schedule().flattenAt();
    }

    private void loadSessionClose(LocalDate day) {
        try {
            closeToday = broker.sessionClose(instruments.getFirst(), day).orElse(null);
            closeKnownFor = day;
        } catch (RuntimeException e) {
            // Unknown hours: assume a half day (13:00), so a real half day can't leave a position open overnight.
            // Not marked known, so the next check asks IBKR again.
            closeToday = java.time.LocalTime.of(13, 0);
            error("trading hours (assuming a 13:00 close until IBKR answers)", e);
        }
    }

    /** After the close: record the day's P&amp;L and pause if the weekly limit is hit. */
    public synchronized void dailySummary() {
        if (!tradingEnabled) return;
        if (!ensureConnected()) return;
        Instant now = clock.instant();
        int entries = journal.entriesOn(today());
        BigDecimal pnl;
        String source = "";
        try {
            pnl = broker.realisedPnlToday();
        } catch (RuntimeException e) {
            // The loss must still count towards the weekly limit.
            LOG.warnf("IBKR's result for the day is unavailable (%s): using the bot's own figure", e.getMessage());
            pnl = journal.realisedOn(today());
            source = " (the bot's own figure: IBKR gave none)";
        }
        if (entries > 0 || pnl.signum() != 0) {
            journal.record(new JournalEvent(now, JournalEvent.Type.DAY_SUMMARY, null, null, null, null, null, pnl,
                    "entries " + entries + source));
        }
        BigDecimal week = journal.weekRealised(now);
        List<String> unclear = journal.readAll().stream()
                .filter(e -> FillRecovery.uncertain(e) && e.time().atZone(zone).toLocalDate().equals(today()))
                .map(JournalEvent::symbol).distinct().toList();
        notifier.send("Day summary %s: trades %d, realised %s USD%s, week %s USD%s"
                .formatted(today(), entries, pnl, source, week, unclear.isEmpty() ? ""
                        : ". NOT CERTAIN: the bot's own result of " + String.join(", ", unclear) + ". Compare it with IBKR"));
        if (week.negate().compareTo(cfg.risk().weeklyLossLimitUsd()) >= 0 && !killSwitch.isPaused()) {
            pause("weekly loss limit reached (" + week + " USD)");
        }
    }

    /**
     * After the close (16:30 New York) and again next morning as a catch-up: save 1-minute bars, premarket included,
     * for every US stock the scanner showed on each of the last {@value #HISTORY_CATCH_UP_DAYS} days whose bars are
     * still missing (data/history/DATE/SYMBOL.csv). Builds our own small-cap history for a future backtest.
     * Market data only, never orders.
     */
    public synchronized String captureHistory() {
        if (!tradingEnabled) return "";
        LocalDate today = today();
        List<LocalDate> days = new ArrayList<>();
        for (int k = HISTORY_CATCH_UP_DAYS - 1; k >= 0; k--) {
            LocalDate d = today.minusDays(k);
            if (java.nio.file.Files.exists(scanLog.file(d))) days.add(d);
        }
        if (days.isEmpty()) return "";
        if (!ensureConnected()) return "History capture skipped: broker not connected.";
        int saved = 0, empty = 0, failed = 0;
        List<String> savedDays = new ArrayList<>();
        List<LocalDate> virtualDays = new ArrayList<>();
        for (LocalDate d : days) {
            var exchanges = scanLog.exchanges(d);
            int before = saved;
            for (String sym : scanLog.symbolsToKeep(d, RiskGuard.SCANNER_EXCHANGES)) {
                if (barHistory.has(d, sym)) continue;
                try {
                    List<Candle> bars = broker.intradayBarsExtended(
                            new Instrument(sym, "SMART", exchanges.getOrDefault(sym, "NASDAQ"), "USD"), d);
                    if (bars.isEmpty()) {
                        empty++;
                    } else {
                        barHistory.save(d, sym, bars);
                        saved++;
                    }
                } catch (RuntimeException e) {
                    failed++;
                    LOG.warnf("history %s %s: %s", d, sym, e.getMessage());
                }
                pace();
            }
            if (saved > before) savedDays.add(d + " (" + (saved - before) + ")");
            if (saved > before || !virtualLog.has(d)) virtualDays.add(d);
        }
        String msg = "";
        if (saved > 0 || empty > 0 || failed > 0) {
            msg = "History: saved 1-min bars for " + saved + " stock" + (saved == 1 ? "" : "s")
                    + (savedDays.isEmpty() ? "" : " " + String.join(", ", savedDays))
                    + (empty + failed == 0 ? "" : "; " + (empty + failed) + " missing, retried at the next run");
            notifier.send(msg);
        }
        for (LocalDate d : virtualDays) {
            String v = virtualTrades(d);
            if (!v.isEmpty()) msg = msg.isEmpty() ? v : msg + "\n" + v;
        }
        return msg;
    }

    /**
     * Virtual trades for one finished day (data/virtual/DATE.csv): every stock the scanner offered, on its own,
     * with the small-cap rules and none of the bot's daily limits, from the saved minute bars. Read-only.
     */
    private String virtualTrades(LocalDate d) {
        var candidates = scanLog.candidates(d);
        if (candidates.isEmpty()) return "";
        try {
            Instrument ref = instruments.isEmpty() ? null : instruments.getFirst();
            List<nz.co.ksktech.trader.reconcile.SmallCapReplay.Watched> list = new ArrayList<>();
            java.util.Set<String> watchedKeys = new java.util.HashSet<>();
            Map<String, List<Candle>> bars = new java.util.HashMap<>();
            Map<String, BigDecimal> prev = new java.util.HashMap<>();
            for (var c : candidates) {
                Instrument i = new Instrument(c.symbol(), "SMART", c.exchange(), "USD");
                if (ref == null) ref = i;
                List<Candle> b = barHistory.load(d, c.symbol());
                if (b.isEmpty()) continue;
                list.add(new nz.co.ksktech.trader.reconcile.SmallCapReplay.Watched(i, c.firstSeen()));
                if (c.watched()) watchedKeys.add(i.key());
                bars.put(i.key(), b);
                try {
                    prev.put(i.key(), previousClose(i, d));
                } catch (RuntimeException e) {
                    LOG.warnf("virtual trades %s %s: no previous close (%s)", d, c.symbol(), e.getMessage());
                }
                pace();
            }
            if (list.isEmpty()) return "";
            java.time.LocalTime close = broker.sessionClose(ref, d).orElse(null);
            if (close == null) return "";  // market closed that day, or hours unknown: tried again next run
            var trades = new nz.co.ksktech.trader.reconcile.SmallCapReplay(cfg).virtualTrades(d, list, watchedKeys,
                    bars, prev, cfg.risk().maxPositionUsd(), close);
            virtualLog.save(d, trades);
            String msg = nz.co.ksktech.trader.history.VirtualLog.message(d,
                    nz.co.ksktech.trader.history.VirtualLog.stats(trades));
            notifier.send(msg);
            return msg;
        } catch (RuntimeException e) {
            error("virtual trades " + d, e);
            return "";
        }
    }

    private void pace() {
        if (historyPaceMillis <= 0) return;
        try {
            Thread.sleep(historyPaceMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Tests: no pause between history downloads. */
    public void historyPaceMillis(long millis) {
        this.historyPaceMillis = millis;
    }

    /**
     * The week so far (Friday 16:40 New York, or /week): orders, fills, P&L, fill slippage, paper vs backtest and
     * scanner activity. Saved to data/weekly/MONDAY.txt and sent to Telegram. Reads files only.
     */
    public synchronized String weeklySummary() {
        try {
            LocalDate today = today();
            LocalDate mon = nz.co.ksktech.trader.history.WeeklyReport.monday(today);
            java.util.Set<String> seen = new java.util.LinkedHashSet<>();
            java.util.Set<String> watchedSyms = new java.util.LinkedHashSet<>();
            int barsSaved = 0;
            for (LocalDate d = mon; !d.isAfter(mon.plusDays(4)); d = d.plusDays(1)) {
                for (String sym : scanLog.symbolsToKeep(d, RiskGuard.SCANNER_EXCHANGES)) {
                    seen.add(sym);
                    if (barHistory.has(d, sym)) barsSaved++;
                }
                watchedSyms.addAll(scanLog.watched(d));
            }
            Path data = Path.of(cfg.dataDir());
            var report = nz.co.ksktech.trader.history.WeeklyReport.build(today, journal.readAll(), journal.corrections(),
                    data.resolve("reconcile").resolve("reconcile.csv"), smallCapMode ? "smallcap" : "orb",
                    new nz.co.ksktech.trader.history.WeeklyReport.ScanStats(seen.size(), watchedSyms.size(), barsSaved),
                    virtualLog.stats(mon, mon.plusDays(4)), cfg.risk().weeklyLossLimitUsd(), zone);
            Path dir = data.resolve("weekly");
            java.nio.file.Files.createDirectories(dir);
            String text = report.text() + "\n" + forwardRecord.stats().line();
            java.nio.file.Files.writeString(dir.resolve(mon + ".txt"), text + "\n");
            notifier.send(text);
            worseFills(dir.resolve(mon + "-worse-fills.txt"));
            realSize(dir.resolve(mon + "-real-size.txt"), today);
            afterOrder(dir.resolve(mon + "-after-order.txt"));
            correctedWeeks(dir, mon);
            return text;
        } catch (java.io.IOException | RuntimeException e) {
            notifier.send("Weekly summary failed: " + e.getMessage());
            return "";
        }
    }

    /** The same small-cap orders, filled only with prices from after the order: a second series beside the replay's. */
    private void afterOrder(Path file) {
        if (!smallCapMode) return;
        try {
            String text = nz.co.ksktech.trader.history.AfterOrder.report(virtualLog.rows(), journal.readAll(), barHistory,
                    new nz.co.ksktech.trader.backtest.LaterFills(cfg, nz.co.ksktech.trader.backtest.Backtester.Costs.standard(), nz.co.ksktech.trader.backtest.LaterFills.Source.EVERY_MINUTE),
                    java.time.Duration.ofMinutes(cfg.smallcap().entryExpiryMinutes()), zone);
            java.nio.file.Files.writeString(file, text + "\n");
            notifier.send(text);
        } catch (java.io.IOException | RuntimeException e) {
            notifier.send("After-the-order report failed (the weekly summary is not affected): " + e.getMessage());
        }
    }

    /** The same small-cap trades in a small cash account of their own. Off unless its amounts are set. */
    private void realSize(Path file, LocalDate today) {
        if (!smallCapMode || cfg.realSize().startUsd().isEmpty() || cfg.realSize().riskPct().isEmpty()) return;
        try {
            String text = nz.co.ksktech.trader.history.RealSize.report(journal.readAll(), journal.corrections(),
                    new nz.co.ksktech.trader.history.RealSize.Settings(cfg.realSize().startDay(), cfg.realSize().startUsd().get(), cfg.realSize().riskPct().get(),
                            nz.co.ksktech.trader.history.RealSize.Settings.data(cfg.realSize().dataUsdByMonth().orElse(null))), new CommissionModel(cfg.commission()), barHistory, today, zone);
            java.nio.file.Files.writeString(file, text + "\n");
            notifier.send(text);
        } catch (java.io.IOException | RuntimeException e) {
            notifier.send("Real-size report failed (the weekly summary is not affected): " + e.getMessage());
        }
    }

    /** An earlier week whose result was corrected is written again, once, beside the old text: data/weekly/MONDAY-corrected.txt. The old file stays. */
    private void correctedWeeks(Path dir, LocalDate thisMonday) throws java.io.IOException {
        var corrections = journal.corrections();
        for (var line : corrections.results()) {
            LocalDate mon = nz.co.ksktech.trader.history.WeeklyReport.monday(line.day());
            Path f = dir.resolve(mon + "-corrected.txt");
            if (!mon.isBefore(thisMonday) || java.nio.file.Files.exists(f)) continue;
            var report = nz.co.ksktech.trader.history.WeeklyReport.build(line.day(), journal.readAll(), corrections,
                    Path.of(cfg.dataDir()).resolve("reconcile").resolve("reconcile.csv"), smallCapMode ? "smallcap" : "orb", null,
                    virtualLog.stats(mon, mon.plusDays(4)), cfg.risk().weeklyLossLimitUsd(), zone);
            java.nio.file.Files.writeString(f, report.text() + "\n");
        }
    }

    /** Small caps with stops selling 2 and 5 cents lower (docs/WORSE-FILLS.md): a message of its own. Reads files only. */
    private void worseFills(Path file) {
        if (!smallCapMode) return;
        try {
            String text = nz.co.ksktech.trader.history.WorseFills.text(
                    nz.co.ksktech.trader.history.WorseFills.paper(journal.readAll(), barHistory, zone),
                    nz.co.ksktech.trader.history.WorseFills.virtual(virtualLog.rows(), barHistory, zone),
                    nz.co.ksktech.trader.history.WorseFills.notVerified(journal.readAll(), journal.corrections(), barHistory, zone));
            java.nio.file.Files.writeString(file, text + "\n");
            notifier.send(text);
        } catch (java.io.IOException | RuntimeException e) {
            notifier.send("Worse-fills report failed (the weekly summary is not affected): " + e.getMessage());
        }
    }

    /**
     * After the close: replay the day with the backtest's rules and compare it with what the paper account did.
     * Reads market data only; never touches orders. Saved to data/reconcile/reconcile.csv and sent to Telegram.
     */
    /**
     * After the close (16:15 New York), small-cap mode only: the day's biggest gainers from IBKR's scanner, with
     * looser filters than the trading scan, and whether the bot watched each one. Saved to data/review/DATE.csv;
     * a short summary goes to Telegram. Read-only: market data and the candidate log, never orders.
     */
    public synchronized String moversReview() {
        if (!tradingEnabled || !smallCapMode) return "";
        if (!ensureConnected()) return "Movers review skipped: broker not connected.";
        LocalDate today = today();
        if (closeToday == null || !today.equals(preparedFor)) loadSessionClose(today);
        if (closeToday == null) return "";
        try {
            var sc = cfg.smallcap();
            List<nz.co.ksktech.trader.broker.ScanHit> hits = broker.scan(sc.scanCode(), sc.scanLocation(), REVIEW_ROWS,
                    1.00, 100.00, 100_000, 10_000_000_000d);
            Map<String, String> lastDecision = new java.util.LinkedHashMap<>();
            Path candidates = smallCapLogDir.resolve(today + ".csv");
            if (java.nio.file.Files.exists(candidates)) {
                for (String line : java.nio.file.Files.readAllLines(candidates)) {
                    if (line.startsWith("time_ny") || line.isBlank()) continue;
                    String[] c = line.split(",", 3);
                    int q = line.indexOf('"');
                    lastDecision.put(c[1], q >= 0 ? line.substring(q + 1, line.length() - 1) : "");
                }
            }
            List<String> rows = new ArrayList<>();
            List<String> missed = new ArrayList<>();
            List<nz.co.ksktech.trader.history.ScanLog.Row> logged = new ArrayList<>();
            for (var h : hits) {
                Instrument i = h.instrument();
                boolean us = "USD".equals(i.currency()) && RiskGuard.SCANNER_EXCHANGES.contains(i.primaryExchange());
                logged.add(new nz.co.ksktech.trader.history.ScanLog.Row(h.rank(), i.symbol(), i.primaryExchange(),
                        i.currency(), "", us ? "top gainer after the close" : "dropped: not a US listing in USD"));
            }
            try {
                scanLog.append(clock.instant(), "movers", logged);
            } catch (RuntimeException e) {
                error("scan log", e);
            }
            int watchedCount = 0;
            for (var h : hits.stream().sorted(java.util.Comparator.comparingInt(
                    nz.co.ksktech.trader.broker.ScanHit::rank)).toList()) {
                Instrument i = h.instrument();
                if (!"USD".equals(i.currency()) || !RiskGuard.SCANNER_EXCHANGES.contains(i.primaryExchange())) continue;
                List<Candle> daily;
                try {
                    daily = broker.dailyBars(i, 3);
                } catch (RuntimeException e) {
                    continue;
                }
                Candle day = daily.stream().filter(d -> d.start().atZone(zone).toLocalDate().equals(today))
                        .reduce((a, b) -> b).orElse(null);
                Candle prev = daily.stream().filter(d -> d.start().atZone(zone).toLocalDate().isBefore(today))
                        .reduce((a, b) -> b).orElse(null);
                if (day == null || prev == null || prev.close().signum() <= 0) continue;
                BigDecimal change = day.close().divide(prev.close(), 6, java.math.RoundingMode.HALF_UP)
                        .subtract(BigDecimal.ONE).movePointRight(2).setScale(1, java.math.RoundingMode.HALF_UP);
                boolean watched = lastDecision.containsKey(i.symbol());
                String why;
                if (watched) {
                    watchedCount++;
                    why = "watched; last check: " + lastDecision.get(i.symbol());
                } else if (prev.close().compareTo(sc.minPrice()) < 0 || prev.close().compareTo(sc.maxPrice()) > 0) {
                    why = "not watched: price outside " + sc.minPrice() + "-" + sc.maxPrice();
                } else {
                    why = "not watched: not in the morning scan's top " + sc.maxWatched()
                            + " (moved later, or others ranked higher)";
                }
                if (!watched && missed.size() < 3) missed.add(i.symbol() + " +" + change + "% (" + why.substring(13) + ")");
                rows.add(String.join(",", Integer.toString(rows.size() + 1), i.symbol(), i.primaryExchange(),
                        change.toPlainString(), day.close().toPlainString(), day.high().toPlainString(),
                        Long.toString(day.volume()), watched ? "yes" : "no", "\"" + why.replace("\"", "'") + "\""));
            }
            Path dir = Path.of(cfg.dataDir()).resolve("review");
            java.nio.file.Files.createDirectories(dir);
            List<String> out = new ArrayList<>();
            out.add("rank,symbol,exchange,change_pct,close,high,volume,watched,note");
            out.addAll(rows);
            java.nio.file.Files.write(dir.resolve(today + ".csv"), out);
            String msg = "Top movers %s: the bot watched %d of today's %d biggest gainers.".formatted(today,
                    watchedCount, rows.size())
                    + (missed.isEmpty() ? "" : "\nBiggest not watched: " + String.join("; ", missed));
            notifier.send(msg);
            return msg;
        } catch (java.io.IOException e) {
            error("movers review", new java.io.UncheckedIOException(e));
            return "Movers review failed: " + e.getMessage();
        } catch (RuntimeException e) {
            error("movers review", e);
            return "Movers review failed: " + e.getMessage();
        }
    }

    private static final int REVIEW_ROWS = 25;

    /** The scheduled run: only when the bot is trading (not in a check, backtest or research run). */
    public void reconcileDayIfTrading() {
        if (tradingEnabled) reconcileDay();
    }

    public synchronized String reconcileDay() {
        if (!ensureConnected()) return "Comparison skipped: broker not connected.";
        LocalDate today = today();
        if (closeToday == null || !today.equals(preparedFor)) loadSessionClose(today);
        if (closeToday == null) return "Comparison skipped: market closed today.";
        try {
            String strategyName = smallCapMode ? "smallcap" : "orb";
            BigDecimal equity = equityForReplay(today);
            List<nz.co.ksktech.trader.backtest.Backtester.DayReplay> bt = smallCapMode
                    ? replaySmallCap(today, equity) : List.of(replayOpeningRange(today, equity));
            var paper = nz.co.ksktech.trader.reconcile.PaperDay.from(journal.corrected(), today, zone);
            var reconciler = new nz.co.ksktech.trader.reconcile.Reconciler(zone);
            var result = reconciler.compare(strategyName, bt, paper);
            var log = new nz.co.ksktech.trader.reconcile.ReconcileLog(
                    Path.of(cfg.dataDir()).resolve("reconcile").resolve("reconcile.csv"), zone);
            log.save(result);
            String msg = reconciler.message(result, log.totals(strategyName, journal.corrections()));
            notifier.send(msg);
            return msg;
        } catch (RuntimeException e) {
            error("paper-vs-backtest comparison", e);
            return "Comparison failed: " + e.getMessage();
        }
    }

    /**
     * Cash for sizing the replay: IBKR's figure if it answers, else the last one the bot saw today, else the
     * per-trade position cap (which limits the size anyway). The comparison never fails for want of a balance.
     */
    private BigDecimal equityForReplay(LocalDate today) {
        try {
            AccountState a = broker.account();
            rememberCash(a);
            return a.settledCash();
        } catch (RuntimeException e) {
            LOG.warnf("comparison: account balance unavailable (%s), using %s", e.getMessage(),
                    today.equals(lastCashDay) ? "this morning's cash" : "the position cap");
            return today.equals(lastCashDay) && lastCash != null ? lastCash : cfg.risk().maxPositionUsd();
        }
    }

    private volatile BigDecimal lastCash;
    private volatile LocalDate lastCashDay;

    private void rememberCash(AccountState a) {
        lastCash = a.settledCash();
        lastCashDay = today();
    }

    private nz.co.ksktech.trader.backtest.Backtester.DayReplay replayOpeningRange(LocalDate today, BigDecimal equity) {
        Map<Instrument, nz.co.ksktech.trader.backtest.Session> todays = new java.util.LinkedHashMap<>();
        Map<Instrument, DailyContext> ctx = new java.util.HashMap<>();
        for (Instrument i : instruments) {
            try {
                List<Candle> bars = broker.intradayBars(i, today);
                DailyContext c = contexts.get(i.key());
                if (c == null) c = loadContext(i);
                if (bars.isEmpty()) continue;
                todays.put(i, new nz.co.ksktech.trader.backtest.Session(today, bars));
                ctx.put(i, c);
            } catch (RuntimeException e) {
                error("compare " + i.symbol(), e);
            }
        }
        return new nz.co.ksktech.trader.backtest.Backtester(cfg, nz.co.ksktech.trader.backtest.Backtester.Costs.standard())
                .replayDay(today, todays, ctx, equity, BigDecimal.ZERO);
    }

    private List<nz.co.ksktech.trader.backtest.Backtester.DayReplay> replaySmallCap(LocalDate today, BigDecimal equity) {
        var watchedToday = nz.co.ksktech.trader.reconcile.ReconcileLog.watched(smallCapLogDir, today);
        Map<String, List<Candle>> bars = new java.util.HashMap<>();
        Map<String, BigDecimal> prev = new java.util.HashMap<>();
        for (var w : watchedToday) {
            Instrument i = w.instrument();
            try {
                bars.put(i.key(), broker.intradayBarsExtended(i, today));
                prev.put(i.key(), prevCloses.computeIfAbsent(i.key(), k -> previousClose(i, today)));
            } catch (RuntimeException e) {
                error("compare " + i.symbol(), e);
            }
        }
        return new nz.co.ksktech.trader.reconcile.SmallCapReplay(cfg)
                .replay(today, watchedToday, bars, prev, equity, closeToday);
    }

    public void pause(String reason) {
        killSwitch.pause(reason);
        journal.record(JournalEvent.of(clock.instant(), JournalEvent.Type.PAUSED, reason));
        notifier.send("PAUSED: " + reason + ". Open positions keep their stops. Send /resume to restart.");
    }

    public void resume() {
        List<OpenEntries.OpenEntry> before = openEntries();
        for (OpenEntries.OpenEntry o : before) {
            if (!o.asked() || o.orderId() == null || broker.isConnected() && broker.certainlyNotListed(o.orderId())) continue;
            notifier.send(("NOT RESUMED: IBKR still lists the buy order %s of %s, or can't be asked right now. Cancel the order in the IBKR app if "
                    + "it is there, and send /resume again when it is gone.").formatted(o.orderId(), o.symbol()));
            return;
        }
        journal.record(JournalEvent.of(clock.instant(), JournalEvent.Type.RESUMED, "resumed"));
        killSwitch.resume();
        List<OpenEntries.OpenEntry> settled = new java.util.ArrayList<>(before);
        settled.removeAll(openEntries());
        settled.forEach(o -> {
            if (o.orderId() != null) broker.ownerSaysEnded(o.orderId());
        });
        notifier.send("Resumed." + settled.stream().map(o -> " By your word the buy order%s of %s of %s has ended."
                .formatted(o.orderId() == null ? "" : " " + o.orderId(), o.symbol(), o.sentAt().atZone(zone).toLocalDate()))
                .collect(java.util.stream.Collectors.joining()));
    }

    public String status() {
        Instant now = clock.instant();
        String positions;
        reconnectIfNeeded();
        if (!broker.isConnected()) {
            positions = "? (broker disconnected)";
        } else {
            try {
                positions = broker.positions().stream()
                        .map(p -> p.quantity() + " " + p.instrument().symbol()).toList().toString();
            } catch (RuntimeException e) {
                positions = "? (" + e.getMessage() + ")";
            }
        }
        return "mode %s | broker %s %s | %s | trades today %d | week %s USD | positions %s".formatted(
                cfg.mode(), cfg.broker(), linkState(),
                killSwitch.isPaused() ? "PAUSED: " + killSwitch.reason().orElse("") : "active",
                journal.entriesOn(today()), journal.weekRealised(now), positions);
    }

    public boolean brokerConnected() {
        return broker.isConnected() && broker.linkLostSince().isEmpty();
    }

    private String linkState() {
        if (!broker.isConnected()) return "DISCONNECTED";
        return broker.linkLostSince().map(since -> "gateway up, but IBKR UNREACHABLE since " + newYork(since)
                + " New York (no buying; positions may be old)").orElse("connected");
    }

    private String newYork(Instant t) {
        return t.atZone(zone).toLocalTime().truncatedTo(java.time.temporal.ChronoUnit.MINUTES).toString();
    }

    DailyContext loadContext(Instrument i) {
        int lookback = cfg.strategy().volumeLookbackDays();
        List<Candle> days = broker.dailyBars(i, lookback + 1);
        if (days.isEmpty()) throw new IllegalStateException("no daily bars for " + i.symbol());
        LocalDate today = today();
        List<Candle> completed = days.stream().filter(d -> d.start().atZone(zone).toLocalDate().isBefore(today)).toList();
        if (completed.isEmpty()) throw new IllegalStateException("no completed daily bar for " + i.symbol());
        Candle prev = completed.getLast();

        long total = 0;
        int counted = 0;
        for (Candle d : completed.subList(Math.max(0, completed.size() - lookback), completed.size())) {
            LocalDate session = d.start().atZone(zone).toLocalDate();
            long rangeVol = openingRangeVolume(broker.intradayBars(i, session), session);
            if (rangeVol > 0) {
                total += rangeVol;
                counted++;
            }
        }
        long avg = counted == 0 ? 0 : total / counted;
        return new DailyContext(prev.high(), prev.low(), prev.close(), avg);
    }

    private long openingRangeVolume(List<Candle> bars, LocalDate session) {
        Instant open = session.atTime(9, 30).atZone(zone).toInstant();
        Instant end = open.plusSeconds(60L * cfg.strategy().openingRangeMinutes());
        return bars.stream().filter(b -> !b.start().isBefore(open) && b.start().isBefore(end))
                .mapToLong(Candle::volume).sum();
    }

    private boolean ensureConnected() {
        if (!broker.isConnected()) {
            connectQuietly();
        }
        boolean up = broker.isConnected();
        if (!up && !connectionLostAlerted) {
            connectionLostAlerted = true;
            journalQuietly(JournalEvent.Type.CONNECTION_LOST, "IB Gateway unreachable");
            notifier.send("WARNING: IBKR connection LOST and reconnect failed. The bot cannot trade until it is back. "
                    + "Open positions keep their stop and target at IBKR. Check: docker compose ps / logs ib-gateway");
        } else if (up && connectionLostAlerted) {
            connectionLostAlerted = false;
            linkLostAlerted = false;   // a new connection starts with a clean slate: one message is enough
            journalQuietly(JournalEvent.Type.CONNECTION_RESTORED, "reconnected");
            notifier.send("IBKR connection restored.");
        }
        return up;
    }

    /**
     * Has the gateway still got its own line to IBKR? Asked before buying and with the heartbeat, not before selling.
     * After a break, seen or not, IBKR's records are read again before the next buy.
     */
    private boolean linkUp() {
        int breaks = broker.linkBreaks();
        if (breaks != linkBreaksSeen) {
            linkBreaksSeen = breaks;
            recovered = false;
        }
        Optional<Instant> lost = broker.linkLostSince();
        if (lost.isEmpty()) {
            if (linkLostAlerted) {
                linkLostAlerted = false;
                journalQuietly(JournalEvent.Type.CONNECTION_RESTORED, "the gateway has its line to IBKR back");
                notifier.send("IBKR reachable again. The bot reads IBKR's records first, then it can buy again.");
            }
            return true;
        }
        if (!linkLostAlerted && !clock.instant().isBefore(lost.get().plusSeconds(LINK_ALERT_SECONDS))) {
            linkLostAlerted = true;
            String since = newYork(lost.get());
            journalQuietly(JournalEvent.Type.CONNECTION_LOST, "the gateway has no line to IBKR since " + since);
            notifier.send("WARNING: IBKR UNREACHABLE since " + since + " New York. The gateway is running but has lost its "
                    + "line to IBKR. The bot buys nothing until it is back. Open positions keep their stop at IBKR. It "
                    + "usually comes back by itself. If the IBKR app works but this lasts longer than 15 minutes: docker "
                    + "compose restart ib-gateway");
        }
        return false;
    }

    /**
     * For /cash and /status: one reconnect attempt if the gateway is down, e.g. because the bot started before the
     * gateway had finished logging in. Sends no "lost" alert (the user is asking, so the reply says it).
     */
    private void reconnectIfNeeded() {
        if (broker.isConnected()) return;
        connectQuietly();
        if (broker.isConnected() && connectionLostAlerted) {
            connectionLostAlerted = false;
            journalQuietly(JournalEvent.Type.CONNECTION_RESTORED, "reconnected");
            notifier.send("IBKR connection restored.");
        }
    }

    private void journalQuietly(JournalEvent.Type type, String detail) {
        try {
            journal.record(JournalEvent.of(clock.instant(), type, detail));
        } catch (RuntimeException e) {
            LOG.errorf(e, "could not journal %s", type);
        }
    }

    private void connectQuietly() {
        recovered = false;
        try {
            tellBrokerWhatIsOpen();         // before the broker lists its orders
            broker.connect();
        } catch (RuntimeException e) {
            error("connect", e);
            return;
        }
        recover();
    }

    private void error(String where, RuntimeException e) {
        String msg = where + ": " + e.getMessage();
        LOG.errorf(e, "error in %s", where);
        try {
            journal.record(JournalEvent.of(clock.instant(), JournalEvent.Type.ERROR, msg));
        } catch (RuntimeException journalFailure) {
            LOG.errorf(journalFailure, "could not journal error in %s", where);
        }
        if (notifiedErrorsToday.add(msg)) {
            notifier.send("ERROR " + msg);
        }
    }

    /**
     * Forward record (docs/STRATEGY.md): runs finished SPY sessions of the last 7 days through the unchanged
     * range-study chart-exit rules and writes one row per day to data/forward/. Reads bars only; places no orders.
     * Days already recorded are skipped, so a missed evening is filled in by the next run. Days the market was closed
     * are skipped too: today by IBKR's hours, an earlier day (IBKR no longer lists its hours) by the bars' own dates.
     * Returns false if the broker was unreachable or a day failed.
     */
    public synchronized boolean recordForward() {
        if (!ensureConnected()) return false;
        return recordForward(broker);   // the record itself only ever sees the read-only half
    }

    private boolean recordForward(nz.co.ksktech.trader.broker.MarketData broker) {
        var now = clock.instant().atZone(zone);
        LocalDate last = now.toLocalTime().isBefore(java.time.LocalTime.of(16, 5)) ? now.toLocalDate().minusDays(1)
                : now.toLocalDate();
        Instrument spy = nz.co.ksktech.trader.backtest.BacktestRunner.etf(nz.co.ksktech.trader.backtest.ForwardRecord.SYMBOL);
        boolean ok = true;
        for (LocalDate d = last.minusDays(6); !d.isAfter(last); d = d.plusDays(1)) {
            if (d.getDayOfWeek().getValue() >= 6 || forwardRecord.has(d)) continue;
            try {
                boolean open = false;   // known to be a trading day
                if (d.equals(now.toLocalDate())) {
                    try {
                        if (broker.sessionClose(spy, d).isEmpty()) {
                            LOG.infof("forward record %s: market closed, no row", d);
                            continue;
                        }
                        open = true;
                    } catch (RuntimeException e) {
                        LOG.warnf("forward record %s: trading hours unknown (%s), the bars' dates decide", d, e.getMessage());
                    }
                }
                var session = new nz.co.ksktech.trader.backtest.Session(d, broker.intradayBars(spy, d));
                if (!nz.co.ksktech.trader.backtest.ForwardRecord.ownBars(session, zone)) {
                    boolean some = session.bars().stream().anyMatch(b -> b.start().atZone(zone).toLocalDate().equals(session.date()));
                    if (open || some) throw new IllegalStateException("IBKR sent bars of another day, nothing recorded");
                    LOG.infof("forward record %s: IBKR only has another day's bars (market closed?), no row", d);
                    continue;
                }
                forwardRecord.record(session)
                        .ifPresent(r -> LOG.infof("forward record %s: %s %s r=%.3f", r.date(),
                                r.direction() == 0 ? "no trade" : r.direction() > 0 ? "long" : "short", r.reason(), r.r()));
            } catch (RuntimeException e) {
                ok = false;
                error("forward record " + d, e);
            }
        }
        return ok;
    }

    public String forwardRecordLine() {
        return forwardRecord.stats().line();
    }

    private LocalDate today() {
        return clock.instant().atZone(zone).toLocalDate();
    }
}
