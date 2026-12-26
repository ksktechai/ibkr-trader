package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.backtest.Backtester;
import nz.co.ksktech.trader.backtest.Session;
import nz.co.ksktech.trader.backtest.SimTrade;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.risk.CommissionModel;
import nz.co.ksktech.trader.risk.DailyLossStop;
import nz.co.ksktech.trader.risk.PositionSizer;
import nz.co.ksktech.trader.risk.RiskGuard;
import nz.co.ksktech.trader.strategy.SmallCapMomentum;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One old day, minute by minute, the way the live bot goes through it ({@code TradingEngine.smallCapTick}): rescan when it is time, then check the
 * watched stocks in order. Unlike the daily comparison's replay, the watch list may change with every scan. The rules, the sizing, the checks before an order
 * and the fills are the bot's own classes; only this walk is new, and the code check compares it with that replay.
 */
public final class PastDay {

    /** The watch list for a scan at {@code now}. */
    public interface Scan {
        List<Instrument> at(LocalTime minute, Instant now) throws IOException;
    }

    /** Prices of one stock on that day. */
    public interface Prices {
        /** From 04:00 on. */
        List<Candle> minutes(Instrument i) throws IOException;

        /** Yesterday's close in today's shares, or null. */
        BigDecimal previousClose(Instrument i) throws IOException;
    }

    /** One order and, if it filled, its round trip. */
    public record Order(Instant sentAt, BracketOrder order, SimTrade trade) {
    }

    private final TraderConfig cfg;
    private final ZoneId zone;
    private final SmallCapMomentum rules;
    private final CommissionModel fees;
    private final PositionSizer sizer;
    private final Backtester fills;

    public PastDay(TraderConfig cfg) {
        this.cfg = cfg;
        this.zone = ZoneId.of(cfg.schedule().timeZone());
        this.rules = new SmallCapMomentum(cfg.smallcap(), zone);
        this.fees = new CommissionModel(cfg.commission());
        this.sizer = new PositionSizer(cfg.risk(), fees);
        this.fills = new Backtester(cfg, Backtester.Costs.standard());
    }

    /** {@code weekSoFar}: the week's result up to yesterday, as live. {@code everyMinute}: ask for the list each minute instead of at the bot's scan times (a fixed list with first-seen times). */
    public List<Order> run(LocalDate day, Scan scan, boolean everyMinute, Prices prices, BigDecimal cash, BigDecimal weekSoFar, LocalTime close) throws IOException {
        var sc = cfg.smallcap();
        RiskGuard guard = new RiskGuard(cfg, fees);
        List<Order> orders = new ArrayList<>();
        Set<String> tried = new HashSet<>();
        List<Instrument> watched = List.of();
        Instant lastScan = null, busyUntil = null;
        BigDecimal today = BigDecimal.ZERO;
        int filled = 0;

        LocalTime minute = sc.entryStart();
        while (!minute.isAfter(sc.entryEnd())) {
            Instant now = day.atTime(minute).atZone(zone).toInstant().plusSeconds(15);
            LocalTime at = minute;
            minute = minute.plusMinutes(1);
            if (busyUntil != null && now.isBefore(busyUntil)) continue;
            if (filled >= sc.maxTradesPerDay() || orders.size() >= sc.maxOrdersPerDay()) return orders;
            if (DailyLossStop.reached(today, sc.dailyLossLimitUsd(), cfg.risk().maxLossPerTradeUsd())) return orders;

            if (everyMinute) {
                watched = scan.at(at, now);
            } else if (!now.atZone(zone).toLocalTime().isAfter(sc.rescanUntil()) && (lastScan == null || !now.isBefore(lastScan.plusSeconds(290)))) {
                lastScan = now;
                watched = scan.at(at, now);
            }
            for (Instrument i : watched) {
                if (tried.contains(i.symbol())) continue;
                Order o = check(day, i, now, prices, cash, weekSoFar, filled, guard, close);
                if (o == null) continue;
                orders.add(o);
                tried.add(i.symbol());
                if (o.trade() == null) {
                    busyUntil = now.plusSeconds(60L * sc.entryExpiryMinutes()).plusSeconds(60);
                } else {
                    filled++;
                    today = today.add(o.trade().pnl());
                    cash = cash.subtract(o.trade().entryPrice().multiply(BigDecimal.valueOf(o.trade().quantity()))).subtract(o.trade().fees());
                    busyUntil = o.trade().exitTime().plusSeconds(60);
                }
                break;
            }
        }
        return orders;
    }

    private Order check(LocalDate day, Instrument i, Instant now, Prices prices, BigDecimal cash, BigDecimal week, int filled, RiskGuard guard, LocalTime close)
            throws IOException {
        List<Candle> bars = prices.minutes(i);
        BigDecimal prev = prices.previousClose(i);
        if (bars.isEmpty() || prev == null) return null;
        var signal = rules.evaluate(i, prev, bars, now).signal().orElse(null);
        if (signal == null) return null;
        long shares = sizer.size(signal, cash);
        if (shares <= 0 || !guard.approveScannerPick(i, now)) return null;
        BracketOrder order = new BracketOrder(i, shares, signal.entryLimit(), signal.stop(), signal.target());
        if (!guard.check(order, new AccountState(cash, cash), filled, week, 0, false, now).approved()) return null;
        Instant open = day.atTime(9, 30).atZone(zone).toInstant(), end = day.atTime(close).atZone(zone).toInstant();
        List<Candle> session = bars.stream().filter(b -> !b.start().isBefore(open) && b.start().isBefore(end)).toList();
        Instant barEnd = now.minusSeconds(15);
        return new Order(now, order, session.isEmpty() ? null : fills.simulate(order, new Session(day, session), barEnd, now.plusSeconds(60L * cfg.smallcap().entryExpiryMinutes())));
    }
}
