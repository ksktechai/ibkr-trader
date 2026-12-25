package nz.co.ksktech.trader.reconcile;

import nz.co.ksktech.trader.backtest.Backtester;
import nz.co.ksktech.trader.backtest.Session;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.risk.CommissionModel;
import nz.co.ksktech.trader.risk.PositionSizer;
import nz.co.ksktech.trader.risk.RiskDecision;
import nz.co.ksktech.trader.risk.RiskGuard;
import nz.co.ksktech.trader.strategy.Signal;
import nz.co.ksktech.trader.strategy.SmallCapMomentum;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * Replays the small-cap rules over a finished day, minute by minute, on the stocks the scanner actually showed
 * the bot (from the candidate log). A stock is only considered from the minute it was first logged, as live.
 * Fills and exits use the backtester's cautious rules on 1-minute bars. Pure: no I/O.
 */
public final class SmallCapReplay {

    /** A scanner pick and the first time the live bot checked it. */
    public record Watched(Instrument instrument, LocalTime firstSeen) {
    }

    private final TraderConfig cfg;
    private final ZoneId zone;
    private final SmallCapMomentum rules;
    private final PositionSizer sizer;
    private final CommissionModel fees;
    private final Backtester backtester;

    public SmallCapReplay(TraderConfig cfg) {
        this.cfg = cfg;
        this.zone = ZoneId.of(cfg.schedule().timeZone());
        this.rules = new SmallCapMomentum(cfg.smallcap(), zone);
        this.fees = new CommissionModel(cfg.commission());
        this.sizer = new PositionSizer(cfg.risk(), fees);
        this.backtester = new Backtester(cfg, Backtester.Costs.standard());
    }

    /**
     * Replays the whole morning like the live bot: one position at a time, a new order only after the previous one
     * filled and exited or expired, the same daily trade, order and loss limits. Returns every order, in order
     * (empty if none); a replay with no order carries the signal count.
     *
     * @param bars       each stock's 1-minute bars for the day, premarket included
     * @param prevCloses each stock's previous close
     * @param close      the session's close (16:00, or 13:00 on half days)
     */
    public List<Backtester.DayReplay> replay(LocalDate day, List<Watched> watched, Map<String, List<Candle>> bars,
                                             Map<String, BigDecimal> prevCloses, BigDecimal equity, LocalTime close) {
        var sc = cfg.smallcap();
        RiskGuard guard = new RiskGuard(cfg, fees);
        List<Backtester.DayReplay> out = new java.util.ArrayList<>();
        java.util.Set<String> ordered = new java.util.HashSet<>();
        int signals = 0, skipped = 0, filled = 0;
        BigDecimal realised = BigDecimal.ZERO;
        BigDecimal cash = equity;          // settled cash: a sale's proceeds only settle the next day
        Instant busyUntil = Instant.MIN;   // the previous order's exit or expiry
        Instant open = day.atTime(9, 30).atZone(zone).toInstant();
        Instant end = day.atTime(close).atZone(zone).toInstant();

        for (LocalTime t = sc.entryStart(); !t.isAfter(sc.entryEnd()); t = t.plusMinutes(1)) {
            Instant now = day.atTime(t).atZone(zone).toInstant().plusSeconds(15);  // the live tick runs at :15
            if (now.isBefore(busyUntil)) continue;
            if (filled >= sc.maxTradesPerDay() || out.size() >= sc.maxOrdersPerDay()
                    || nz.co.ksktech.trader.risk.DailyLossStop.reached(realised, sc.dailyLossLimitUsd(),
                            cfg.risk().maxLossPerTradeUsd())) {
                break;
            }
            for (Watched w : watched) {
                if (t.isBefore(w.firstSeen().withSecond(0))) continue;
                Instrument i = w.instrument();
                if (ordered.contains(i.key())) continue;  // live, the next check says "already broke": no chasing
                List<Candle> all = bars.getOrDefault(i.key(), List.of());
                BigDecimal prev = prevCloses.get(i.key());
                if (all.isEmpty() || prev == null) continue;
                var ev = rules.evaluate(i, prev, all, now);
                if (ev.signal().isEmpty()) continue;
                signals++;
                Signal s = ev.signal().get();
                long qty = sizer.size(s, cash);
                if (qty <= 0 || !guard.approveScannerPick(i, now)) {
                    skipped++;
                    continue;
                }
                BracketOrder order = new BracketOrder(i, qty, s.entryLimit(), s.stop(), s.target());
                RiskDecision d = guard.check(order, new AccountState(cash, cash), filled, BigDecimal.ZERO, 0, false, now);
                if (!d.approved()) {
                    skipped++;
                    continue;
                }
                Instant sentAt = now.minusSeconds(15);  // the signal bar's end; the fill may come from the next bar
                Instant expiry = now.plusSeconds(60L * sc.entryExpiryMinutes());
                List<Candle> regular = all.stream()
                        .filter(b -> !b.start().isBefore(open) && b.start().isBefore(end)).toList();
                var trade = regular.isEmpty() ? null
                        : backtester.simulate(order, new Session(day, regular), sentAt, expiry);
                out.add(new Backtester.DayReplay(order, now, trade, signals, skipped));
                ordered.add(i.key());
                if (trade != null) {
                    filled++;
                    realised = realised.add(trade.pnl());
                    cash = cash.subtract(trade.entryPrice().multiply(BigDecimal.valueOf(trade.quantity())))
                            .subtract(trade.fees());
                    busyUntil = trade.exitTime().plusSeconds(60);
                } else {
                    busyUntil = expiry.plusSeconds(60);
                }
                break;
            }
        }
        if (out.isEmpty()) out.add(new Backtester.DayReplay(null, null, null, signals, skipped));
        return out;
    }

    /**
     * One stock's virtual trade: the first signal the rules gave it, and what the bracket would have done.
     * {@code order} and {@code trade} are null when there was no signal; {@code trade} alone is null when the
     * entry never filled.
     */
    public record Virtual(Instrument instrument, LocalTime firstSeen, boolean watched, Instant signalAt,
                          BracketOrder order, nz.co.ksktech.trader.backtest.SimTrade trade) {

        /** The result in units of the risk taken (stop distance x shares); null without a fill. */
        public BigDecimal rMultiple() {
            if (trade == null || order == null) return null;
            BigDecimal risk = order.entryLimit().subtract(order.stop()).multiply(BigDecimal.valueOf(order.quantity()));
            return risk.signum() <= 0 ? null : trade.pnl().divide(risk, 2, java.math.RoundingMode.HALF_UP);
        }
    }

    /**
     * "Virtual trades": every candidate stock on its own, with none of the bot's limits (one position at a time,
     * daily trade and order caps, settled cash, the watch-list size). Each stock's first signal from its first scan
     * to the end of the entry window, sized as the live bot would size one trade with {@code perTradeCash},
     * filled and exited with the backtester's cautious rules. It measures the signal, not the account.
     */
    public List<Virtual> virtualTrades(LocalDate day, List<Watched> candidates, java.util.Set<String> watchedKeys,
                                       Map<String, List<Candle>> bars, Map<String, BigDecimal> prevCloses,
                                       BigDecimal perTradeCash, LocalTime close) {
        var sc = cfg.smallcap();
        Instant open = day.atTime(9, 30).atZone(zone).toInstant();
        Instant end = day.atTime(close).atZone(zone).toInstant();
        List<Virtual> out = new java.util.ArrayList<>();
        for (Watched w : candidates) {
            Instrument i = w.instrument();
            boolean watched = watchedKeys.contains(i.key());
            List<Candle> all = bars.getOrDefault(i.key(), List.of());
            BigDecimal prev = prevCloses.get(i.key());
            Virtual v = new Virtual(i, w.firstSeen(), watched, null, null, null);
            if (!all.isEmpty() && prev != null) {
                LocalTime from = w.firstSeen().withSecond(0).isAfter(sc.entryStart()) ? w.firstSeen().withSecond(0)
                        : sc.entryStart();
                for (LocalTime t = from; !t.isAfter(sc.entryEnd()); t = t.plusMinutes(1)) {
                    Instant now = day.atTime(t).atZone(zone).toInstant().plusSeconds(15);
                    var ev = rules.evaluate(i, prev, all, now);
                    if (ev.signal().isEmpty()) continue;
                    Signal s = ev.signal().get();
                    long qty = sizer.size(s, perTradeCash);
                    if (qty <= 0) break;
                    BracketOrder order = new BracketOrder(i, qty, s.entryLimit(), s.stop(), s.target());
                    List<Candle> regular = all.stream()
                            .filter(b -> !b.start().isBefore(open) && b.start().isBefore(end)).toList();
                    var trade = regular.isEmpty() ? null : backtester.simulate(order, new Session(day, regular),
                            now.minusSeconds(15), now.plusSeconds(60L * sc.entryExpiryMinutes()));
                    v = new Virtual(i, w.firstSeen(), watched, now, order, trade);
                    break;
                }
            }
            out.add(v);
        }
        return out;
    }
}
