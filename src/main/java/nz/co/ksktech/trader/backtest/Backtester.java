package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.DailyContext;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.risk.CommissionModel;
import nz.co.ksktech.trader.risk.PositionSizer;
import nz.co.ksktech.trader.risk.RiskDecision;
import nz.co.ksktech.trader.risk.RiskGuard;
import nz.co.ksktech.trader.strategy.OpeningRangeBreakout;
import nz.co.ksktech.trader.strategy.Signal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Replays history through the same strategy, sizer, fee model and risk guard the live bot uses.
 *
 * <p>Fill rules, chosen to be cautious rather than flattering:
 * <ul>
 *   <li>In the bar where the entry fills, a target touch only counts if the fill was at that bar's open.</li>
 *   <li>Entry is a buy limit sent when the signal bar completes. It fills on a later bar that trades at or below
 *       the limit (at the open if the bar opens below it), and expires unfilled at the end of the entry window.</li>
 *   <li>Stop: fills at the stop, or at the open if the bar gaps below it, minus slippage.</li>
 *   <li>Target: fills at the target, or at the open if the bar gaps above it.</li>
 *   <li>If one bar touches both stop and target, the stop is assumed to come first.</li>
 *   <li>Anything still held is sold at the close of the bar ending 10 minutes before the session's last bar ends
 *       (15:50 normally, 12:50 on half days), minus slippage.</li>
 *   <li>One trade per day, equity carried forward (a cash account), and the weekly loss limit pauses the rest
 *       of the week.</li>
 * </ul>
 *
 * <p>Split-adjusted history: IBKR adjusts old prices for later splits. After reverse splits (SOXS) old prices look
 * huge, e.g. 4,900 USD, and the 600 USD position limit could not buy a single share. For instruments marked
 * {@code rescale-split-history: true}, when a day's price is above a quarter of the position limit, that day and
 * its look-back are divided by a power of ten, which brings it back to a tradeable range. Percent moves and
 * relative volume are unchanged; only share counts and the minimum commission's weight shift slightly. Such days
 * are counted in the report. Ordinary stocks are never rescaled: a 400 USD share really is 400 USD.
 *
 * <p>Exit styles:
 * <ul>
 *   <li>{@link ExitStyle#FIXED}: the live bot's bracket, one stop and one target at 2R.</li>
 *   <li>{@link ExitStyle#SCALE_OUT}: the Humbled Trader blog's exits, backtest only. Sell a third at 0.75R, move
 *       the stop to break-even once 1R is reached, then raise it to each confirmed 5-minute swing low (a bar whose
 *       low is below the bars either side). No fixed target; the rest is sold by the trail or before the close.
 *       Positions of one share skip the partial. Each sell is a separate order and pays its own commission.</li>
 * </ul>
 */
public final class Backtester {

    /** Slippage as a fraction of price, e.g. 0.0005 = 0.05%. */
    public record Costs(BigDecimal stopSlippage, BigDecimal closeSlippage) {
        public static Costs standard() {
            return new Costs(new BigDecimal("0.0005"), new BigDecimal("0.0002"));
        }
    }

    public enum ExitStyle { FIXED, SCALE_OUT }

    private static final BigDecimal PARTIAL_R = new BigDecimal("0.75");
    private static final BigDecimal BREAKEVEN_R = BigDecimal.ONE;
    private static final int MIN_HISTORY = 5;
    private int rescaledDays;
    private static final LocalTime OPEN = LocalTime.of(9, 30);

    private final TraderConfig cfg;
    private final Costs costs;
    private final ZoneId zone;
    private final OpeningRangeBreakout strategy;
    private final PositionSizer sizer;
    private final RiskGuard guard;
    private final CommissionModel fees;
    private final ExitStyle exitStyle;
    private final java.util.Set<String> rescaleKeys;

    ExitStyle exitStyle() {
        return exitStyle;
    }

    public Backtester(TraderConfig cfg, Costs costs) {
        this(cfg, costs, ExitStyle.FIXED);
    }

    public Backtester(TraderConfig cfg, Costs costs, ExitStyle exitStyle) {
        this.cfg = cfg;
        this.costs = costs;
        this.exitStyle = exitStyle;
        this.rescaleKeys = cfg.instruments().stream().filter(TraderConfig.InstrumentConfig::rescaleSplitHistory)
                .map(Instrument::from).map(Instrument::key).collect(java.util.stream.Collectors.toSet());
        this.zone = ZoneId.of(cfg.schedule().timeZone());
        this.fees = new CommissionModel(cfg.commission());
        this.strategy = new OpeningRangeBreakout(cfg.strategy(), cfg.schedule());
        this.sizer = new PositionSizer(cfg.risk(), fees);
        this.guard = RiskGuard.forBacktest(cfg, fees);
    }

    /** @param data sessions per instrument, oldest first; instruments are tried in the map's order */
    public BacktestResult run(Map<Instrument, List<Session>> data, BigDecimal startCash) {
        TreeSet<LocalDate> dates = new TreeSet<>();
        data.values().forEach(list -> list.forEach(s -> dates.add(s.date())));

        List<SimTrade> trades = new ArrayList<>();
        BigDecimal equity = startCash;
        BigDecimal weekPnl = BigDecimal.ZERO;
        String currentWeek = "";
        String pausedWeek = "";
        int signals = 0, skipped = 0, unfilled = 0, pausedDays = 0, tested = 0;
        rescaledDays = 0;
        LocalDate first = null, last = null;

        for (LocalDate day : dates) {
            String week = day.get(IsoFields.WEEK_BASED_YEAR) + "-" + day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            if (!week.equals(currentWeek)) {
                currentWeek = week;
                weekPnl = BigDecimal.ZERO;
            }
            if (!enoughHistory(data, day)) continue;
            tested++;
            if (first == null) first = day;
            last = day;
            if (week.equals(pausedWeek)) {
                pausedDays++;
                continue;
            }

            DayOutcome outcome = tradeDay(data, day, equity, weekPnl);
            signals += outcome.signals;
            skipped += outcome.skipped;
            if (outcome.unfilled) unfilled++;
            if (outcome.trade != null) {
                trades.add(outcome.trade);
                equity = equity.add(outcome.trade.pnl());
                weekPnl = weekPnl.add(outcome.trade.pnl());
                if (weekPnl.negate().compareTo(cfg.risk().weeklyLossLimitUsd()) >= 0) {
                    pausedWeek = week;
                }
            }
        }
        return new BacktestResult(trades, startCash, tested, signals, skipped, unfilled, pausedDays, rescaledDays,
                first, last);
    }

    private record DayOutcome(SimTrade trade, int signals, int skipped, boolean unfilled) {
    }

    /**
     * One day replayed: the order the bot would have sent (null if none), when, and the round trip it would have
     * made (null if no order or not filled).
     */
    public record DayReplay(BracketOrder order, Instant sentAt, SimTrade trade, int signals, int skipped) {
    }

    /**
     * Replays one day for the paper-vs-backtest comparison, with the contexts the live bot loaded that morning.
     * Same rules as {@link #run}; nothing is rescaled.
     */
    public DayReplay replayDay(LocalDate day, Map<Instrument, Session> todays, Map<Instrument, DailyContext> contexts,
                               BigDecimal equity, BigDecimal weekPnl) {
        return replay(day, new java.util.LinkedHashMap<>(todays), contexts, equity, weekPnl);
    }

    /**
     * Which instruments may trade on which day (e.g. only inverse ETFs on falling-market days). Context and
     * history still come from every session, so filtering a day out never changes another day's levels.
     */
    private java.util.function.BiPredicate<Instrument, LocalDate> dayFilter = (i, d) -> true;

    public Backtester withDayFilter(java.util.function.BiPredicate<Instrument, LocalDate> filter) {
        this.dayFilter = filter;
        return this;
    }

    private DayOutcome tradeDay(Map<Instrument, List<Session>> data, LocalDate day, BigDecimal equity,
                                BigDecimal weekPnl) {

        // Per instrument: today's bars and context, rescaled if split adjustment made prices untradeable.
        Map<Instrument, Session> todays = new java.util.LinkedHashMap<>();
        Map<Instrument, DailyContext> contexts = new java.util.HashMap<>();
        data.forEach((i, sessions) -> {
            if (!dayFilter.test(i, day)) return;
            Optional<Session> t = session(sessions, day);
            Optional<DailyContext> c = context(sessions, day);
            if (t.isEmpty() || c.isEmpty()) return;
            BigDecimal factor = rescaleKeys.contains(i.key())
                    ? scaleFactor(t.get().bars().getFirst().open()) : BigDecimal.ONE;
            if (factor.compareTo(BigDecimal.ONE) != 0) {
                rescaledDays++;
                todays.put(i, new Session(day, t.get().bars().stream().map(b -> scale(b, factor)).toList()));
                DailyContext x = c.get();
                contexts.put(i, new DailyContext(div(x.prevHigh(), factor), div(x.prevLow(), factor),
                        div(x.prevClose(), factor), x.avgOpeningRangeVolume()));
            } else {
                todays.put(i, t.get());
                contexts.put(i, c.get());
            }
        });

        DayReplay r = replay(day, todays, contexts, equity, weekPnl);
        return new DayOutcome(r.trade(), r.signals(), r.skipped(), r.order() != null && r.trade() == null);
    }

    private DayReplay replay(LocalDate day, Map<Instrument, Session> todays, Map<Instrument, DailyContext> contexts,
                             BigDecimal equity, BigDecimal weekPnl) {
        int signals = 0, skipped = 0;
        TreeSet<Instant> barStarts = new TreeSet<>();
        todays.values().forEach(s -> s.bars().forEach(b -> barStarts.add(b.start())));
        for (Instant start : barStarts) {
            Instant now = start.plusSeconds(300 + 10);  // the live bot ticks 10 s after a 5-minute bar completes
            for (Map.Entry<Instrument, Session> e : todays.entrySet()) {
                Optional<Session> today = Optional.of(e.getValue());
                Optional<DailyContext> ctx = Optional.ofNullable(contexts.get(e.getKey()));
                if (ctx.isEmpty()) continue;
                List<Candle> soFar = today.get().bars().stream().filter(b -> !b.start().isAfter(start)).toList();
                Optional<Signal> sig = strategy.evaluate(e.getKey(), ctx.get(), soFar, now);
                if (sig.isEmpty()) continue;
                signals++;
                Signal s = sig.get();
                AccountState cash = new AccountState(equity, equity);
                long qty = sizer.size(s, cash.settledCash());
                if (qty <= 0) {
                    skipped++;
                    continue;
                }
                BracketOrder order = new BracketOrder(s.instrument(), qty, s.entryLimit(), s.stop(), s.target());
                RiskDecision d = guard.check(order, cash, 0, weekPnl, 0, false, now);
                if (!d.approved()) {
                    skipped++;
                    continue;
                }
                // The order is sent: that uses up the day's trade, filled or not.
                SimTrade t = exitStyle == ExitStyle.SCALE_OUT
                        ? simulateScaleOut(order, today.get(), start.plusSeconds(300))
                        : simulate(order, today.get(), start.plusSeconds(300));
                return new DayReplay(order, start.plusSeconds(300), t, signals, skipped);
            }
        }
        return new DayReplay(null, null, null, signals, skipped);
    }

    private record Fill(int index, BigDecimal price, boolean atOpen) {
    }

    /** The buy limit fills on the first bar after {@code sentAt} that trades at or below it, before the expiry. */
    private Optional<Fill> fill(BracketOrder o, Session s, Instant sentAt) {
        return fill(o, s, sentAt, s.date().atTime(cfg.schedule().entryEnd()).atZone(zone).toInstant());
    }

    private Optional<Fill> fill(BracketOrder o, Session s, Instant sentAt, Instant expiry) {
        List<Candle> bars = s.bars();
        for (int k = 0; k < bars.size(); k++) {
            Candle b = bars.get(k);
            if (b.start().isBefore(sentAt)) continue;
            if (!b.start().isBefore(expiry)) break;
            if (b.open().compareTo(o.entryLimit()) <= 0) return Optional.of(new Fill(k, b.open(), true));
            if (b.low().compareTo(o.entryLimit()) <= 0) return Optional.of(new Fill(k, o.entryLimit(), false));
        }
        return Optional.empty();
    }

    /** Plays the bracket forward from {@code sentAt}. Returns null if the entry never fills. */
    SimTrade simulate(BracketOrder o, Session s, Instant sentAt) {
        return simulate(o, s, sentAt, s.date().atTime(cfg.schedule().entryEnd()).atZone(zone).toInstant());
    }

    /**
     * Plays a bracket forward on any bar size (the small-cap replay uses 1-minute bars). The entry may fill until
     * {@code expiry}. {@code s} must hold regular-hours bars only, so the last bar marks the close.
     */
    public SimTrade simulate(BracketOrder o, Session s, Instant sentAt, Instant expiry) {
        List<Candle> bars = s.bars();
        // The bar that ends 10 minutes before the close: last start - 10 min works for 5- and 1-minute bars alike.
        Instant flattenBarStart = bars.getLast().start().minusSeconds(600);
        Optional<Fill> f = fill(o, s, sentAt, expiry);
        if (f.isEmpty()) return null;
        int fillIndex = f.get().index();
        BigDecimal entry = f.get().price();
        boolean filledAtOpen = f.get().atOpen();

        Instant entryTime = bars.get(fillIndex).start();
        for (int k = fillIndex; k < bars.size(); k++) {
            Candle b = bars.get(k);
            boolean fillBar = k == fillIndex;
            boolean stopHit = b.low().compareTo(o.stop()) <= 0;
            // In the fill bar the high may have printed before a limit fill, so only count it after an open fill.
            boolean targetHit = b.high().compareTo(o.target()) >= 0 && (!fillBar || filledAtOpen);
            if (stopHit) {
                BigDecimal raw = !fillBar && b.open().compareTo(o.stop()) < 0 ? b.open() : o.stop();
                return trade(o, s, entryTime, entry, b.start(), slip(raw, costs.stopSlippage()), "stop");
            }
            if (targetHit) {
                BigDecimal px = !fillBar && b.open().compareTo(o.target()) > 0 ? b.open() : o.target();
                return trade(o, s, entryTime, entry, b.start(), px, "target");
            }
            if (!b.start().isBefore(flattenBarStart)) {
                return trade(o, s, entryTime, entry, b.start(), slip(b.close(), costs.closeSlippage()), "close");
            }
        }
        Candle lastBar = bars.getLast();
        return trade(o, s, entryTime, entry, lastBar.start(), slip(lastBar.close(), costs.closeSlippage()), "close");
    }

    /** The blog-style exits (see the class comment). Returns null if the entry never fills. */
    SimTrade simulateScaleOut(BracketOrder o, Session s, Instant sentAt) {
        List<Candle> bars = s.bars();
        Instant flattenBarStart = bars.getLast().start().minusSeconds(600);
        Optional<Fill> f = fill(o, s, sentAt);
        if (f.isEmpty()) return null;
        int fillIndex = f.get().index();
        BigDecimal entry = f.get().price();
        boolean filledAtOpen = f.get().atOpen();

        long q = o.quantity();
        BigDecimal r = entry.subtract(o.stop());
        BigDecimal partialPx = entry.add(r.multiply(PARTIAL_R)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal breakevenPx = entry.add(r.multiply(BREAKEVEN_R)).setScale(2, RoundingMode.HALF_UP);
        long partialQty = q >= 2 ? Math.max(1, q / 3) : 0;

        BigDecimal stop = o.stop();
        boolean partialDone = false, breakeven = false;
        BigDecimal pnl = BigDecimal.ZERO, fee = fees.perOrder(q, entry), proceeds = BigDecimal.ZERO;
        long remaining = q;
        Instant exitTime = bars.getLast().start();
        String finalReason = "close";

        for (int k = fillIndex; k < bars.size(); k++) {
            Candle b = bars.get(k);
            boolean fillBar = k == fillIndex;
            exitTime = b.start();
            // The stop is checked first: if a bar touches both, assume the worse order of events.
            if (b.low().compareTo(stop) <= 0) {
                BigDecimal raw = !fillBar && b.open().compareTo(stop) < 0 ? b.open() : stop;
                BigDecimal px = slip(raw, costs.stopSlippage());
                finalReason = !breakeven ? "stop" : stop.compareTo(entry) > 0 ? "trail" : "breakeven";
                pnl = pnl.add(px.subtract(entry).multiply(BigDecimal.valueOf(remaining)));
                proceeds = proceeds.add(px.multiply(BigDecimal.valueOf(remaining)));
                fee = fee.add(fees.perOrder(remaining, px));
                remaining = 0;
                break;
            }
            // In the fill bar the high may have printed before a limit fill, so only count it after an open fill.
            if (!fillBar || filledAtOpen) {
                if (!partialDone && partialQty > 0 && b.high().compareTo(partialPx) >= 0) {
                    BigDecimal px = !fillBar && b.open().compareTo(partialPx) > 0 ? b.open() : partialPx;
                    pnl = pnl.add(px.subtract(entry).multiply(BigDecimal.valueOf(partialQty)));
                    proceeds = proceeds.add(px.multiply(BigDecimal.valueOf(partialQty)));
                    fee = fee.add(fees.perOrder(partialQty, px));
                    remaining -= partialQty;
                    partialDone = true;
                }
                if (!breakeven && b.high().compareTo(breakevenPx) >= 0) {
                    breakeven = true;
                    stop = stop.max(entry);   // takes effect from the next bar
                }
            }
            if (!b.start().isBefore(flattenBarStart)) {
                BigDecimal px = slip(b.close(), costs.closeSlippage());
                pnl = pnl.add(px.subtract(entry).multiply(BigDecimal.valueOf(remaining)));
                proceeds = proceeds.add(px.multiply(BigDecimal.valueOf(remaining)));
                fee = fee.add(fees.perOrder(remaining, px));
                remaining = 0;
                finalReason = "close";
                break;
            }
            // Trail: bar k-1 is a confirmed swing low once bar k has closed above its low. Uses finished bars only.
            if (breakeven && k - 2 >= fillIndex) {
                Candle mid = bars.get(k - 1);
                if (mid.low().compareTo(bars.get(k - 2).low()) < 0 && mid.low().compareTo(b.low()) < 0) {
                    stop = stop.max(mid.low());
                }
            }
        }
        if (remaining > 0) {   // ran out of bars: sell at the last close
            BigDecimal px = slip(bars.getLast().close(), costs.closeSlippage());
            pnl = pnl.add(px.subtract(entry).multiply(BigDecimal.valueOf(remaining)));
            proceeds = proceeds.add(px.multiply(BigDecimal.valueOf(remaining)));
            fee = fee.add(fees.perOrder(remaining, px));
        }
        BigDecimal avgExit = proceeds.divide(BigDecimal.valueOf(q), 2, RoundingMode.HALF_UP);
        String reason = partialDone ? "partial+" + finalReason : finalReason;
        BigDecimal net = pnl.subtract(fee).setScale(2, RoundingMode.HALF_UP);
        return new SimTrade(s.date(), o.instrument().symbol(), q, bars.get(fillIndex).start(), entry, exitTime,
                avgExit, reason, fee, net);
    }

    private SimTrade trade(BracketOrder o, Session s, Instant entryTime, BigDecimal entry, Instant exitTime,
                           BigDecimal exit, String reason) {
        long q = o.quantity();
        BigDecimal fee = fees.roundTrip(q, entry, exit);
        BigDecimal pnl = exit.subtract(entry).multiply(BigDecimal.valueOf(q)).subtract(fee).setScale(2, RoundingMode.HALF_UP);
        return new SimTrade(s.date(), o.instrument().symbol(), q, entryTime, entry, exitTime, exit, reason, fee, pnl);
    }

    /** 1, or the power of ten that brings an inflated split-adjusted price under a quarter of the position limit. */
    BigDecimal scaleFactor(BigDecimal price) {
        BigDecimal ceiling = cfg.risk().maxPositionUsd().divide(BigDecimal.valueOf(4), 2, RoundingMode.HALF_UP);
        BigDecimal f = BigDecimal.ONE;
        while (price.divide(f, 4, RoundingMode.HALF_UP).compareTo(ceiling) > 0) f = f.multiply(BigDecimal.TEN);
        return f;
    }

    private static Candle scale(Candle b, BigDecimal f) {
        return new Candle(b.start(), div(b.open(), f), div(b.high(), f), div(b.low(), f), div(b.close(), f), b.volume());
    }

    private static BigDecimal div(BigDecimal v, BigDecimal f) {
        return f.compareTo(BigDecimal.ONE) == 0 ? v : v.divide(f, 4, RoundingMode.HALF_UP);
    }

    private static BigDecimal slip(BigDecimal price, BigDecimal fraction) {
        return price.multiply(BigDecimal.ONE.subtract(fraction)).setScale(2, RoundingMode.DOWN);
    }

    private boolean enoughHistory(Map<Instrument, List<Session>> data, LocalDate day) {
        return data.values().stream().anyMatch(list -> list.stream().filter(s -> s.date().isBefore(day)).count() >= MIN_HISTORY
                && list.stream().anyMatch(s -> s.date().equals(day)));
    }

    private static Optional<Session> session(List<Session> sessions, LocalDate day) {
        return sessions.stream().filter(s -> s.date().equals(day) && !s.bars().isEmpty()).findFirst();
    }

    /** Yesterday's levels and the average opening-range volume, from earlier sessions only (no look-ahead). */
    Optional<DailyContext> context(List<Session> sessions, LocalDate day) {
        List<Session> before = sessions.stream().filter(s -> s.date().isBefore(day) && !s.bars().isEmpty()).toList();
        if (before.size() < MIN_HISTORY) return Optional.empty();
        Session prev = before.getLast();
        BigDecimal high = prev.bars().stream().map(Candle::high).reduce(BigDecimal::max).orElseThrow();
        BigDecimal low = prev.bars().stream().map(Candle::low).reduce(BigDecimal::min).orElseThrow();
        BigDecimal close = prev.bars().getLast().close();

        int lookback = cfg.strategy().volumeLookbackDays();
        long total = 0;
        int counted = 0;
        for (Session s : before.subList(Math.max(0, before.size() - lookback), before.size())) {
            Instant open = s.date().atTime(OPEN).atZone(zone).toInstant();
            Instant end = open.plusSeconds(60L * cfg.strategy().openingRangeMinutes());
            long v = s.bars().stream().filter(b -> !b.start().isBefore(open) && b.start().isBefore(end))
                    .mapToLong(Candle::volume).sum();
            if (v > 0) {
                total += v;
                counted++;
            }
        }
        return counted == 0 ? Optional.empty() : Optional.of(new DailyContext(high, low, close, total / counted));
    }
}
