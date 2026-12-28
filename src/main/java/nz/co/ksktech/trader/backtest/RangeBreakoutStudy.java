package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.core.Candle;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Pure: a research test of the "15-minute opening range, both directions" idea (r/Daytrading, Dec 2026: IWM 0DTE
 * options, one trade a day, no entry after noon). Measured on the share price, in R (multiples of the distance from
 * entry to stop), so the result doesn't depend on position size. Nothing here trades.
 * <p>
 * The rules and variants were fixed before any result was seen (docs/STRATEGY.md, "Range-breakout study"):
 * <ul>
 *   <li>Range: high and low of the first {@code rangeMinutes} of the session.</li>
 *   <li>Signal: the first 5-minute bar after the range that closes above the high (long) or, when allowed, below
 *       the low (short). The bar must start before 12:00 New York.</li>
 *   <li>Entry: the next bar's open (no peeking at the signal bar's close).</li>
 *   <li>Stop: the other side of the range. R = entry to stop. Skipped if the entry is already past the stop.</li>
 *   <li>Target: {@code targetR} x R from entry (0 = none). If a bar touches both stop and target, the stop counts.</li>
 *   <li>Chart exit (optional): out at the close of the first bar that closes back inside the range.</li>
 *   <li>Close-out: the close of the 15:45 bar (15:50) if still open.</li>
 *   <li>Costs: {@code costPerShare} on entry and on exit, converted to R.</li>
 * </ul>
 */
public final class RangeBreakoutStudy {

    /** One way of trading the range. */
    public record Variant(String name, int rangeMinutes, boolean allowShort, double targetR, boolean chartExit) {

        /** The four variants decided before the first run. */
        public static List<Variant> preRegistered() {
            return List.of(
                    new Variant("his rules: 15-min range, both ways, target 0.67R", 15, true, 0.67, false),
                    new Variant("5-min range, both ways, target 0.67R", 5, true, 0.67, false),
                    new Variant("15-min range, up only, target 0.67R", 15, false, 0.67, false),
                    new Variant("15-min range, both ways, chart exit, no target", 15, true, 0, true));
        }
    }

    /** One simulated trade. {@code direction} is +1 long, -1 short; {@code r} is after costs. */
    public record Trade(String symbol, LocalDate date, String variant, int direction, Instant entryAt, double entry,
                        double stop, double target, Instant exitAt, double exit, String reason, double r) {

        public static String csvHeader() {
            return "date,symbol,variant,direction,entry_time,entry,stop,target,exit_time,exit,reason,r";
        }

        public String csv() {
            return String.join(",", date.toString(), symbol, "\"" + variant + "\"", direction > 0 ? "long" : "short",
                    entryAt.toString(), fmt(entry), fmt(stop), target == 0 ? "" : fmt(target), exitAt.toString(),
                    fmt(exit), reason, fmt(r));
        }
    }

    private static final LocalTime OPEN = LocalTime.of(9, 30);
    private static final LocalTime LAST_SIGNAL_BAR = LocalTime.of(12, 0);
    private static final LocalTime CLOSE_OUT_BAR = LocalTime.of(15, 45);

    private RangeBreakoutStudy() {
    }

    /** At most one trade for this variant on this day. */
    public static Optional<Trade> simulate(Variant v, String symbol, Session s, ZoneId zone, double costPerShare) {
        List<Candle> bars = s.bars();
        LocalTime rangeEnd = OPEN.plusMinutes(v.rangeMinutes());
        double hi = Double.NEGATIVE_INFINITY, lo = Double.POSITIVE_INFINITY;
        int firstAfter = -1;
        for (int i = 0; i < bars.size(); i++) {
            LocalTime t = time(bars.get(i), zone);
            if (t.isBefore(OPEN)) continue;
            if (t.isBefore(rangeEnd)) {
                hi = Math.max(hi, bars.get(i).high().doubleValue());
                lo = Math.min(lo, bars.get(i).low().doubleValue());
            } else {
                firstAfter = i;
                break;
            }
        }
        if (firstAfter < 0 || hi == Double.NEGATIVE_INFINITY || hi <= lo) return Optional.empty();

        for (int i = firstAfter; i < bars.size() - 1; i++) {
            Candle b = bars.get(i);
            if (!time(b, zone).isBefore(LAST_SIGNAL_BAR)) break;
            double close = b.close().doubleValue();
            int dir = close > hi ? 1 : close < lo && v.allowShort() ? -1 : 0;
            if (dir == 0) continue;
            Candle entryBar = bars.get(i + 1);
            double entry = entryBar.open().doubleValue();
            double stop = dir > 0 ? lo : hi;
            double risk = (entry - stop) * dir;
            if (risk <= 0) return Optional.empty();   // opened past the stop: no trade today
            double target = v.targetR() > 0 ? entry + dir * v.targetR() * risk : 0;
            return Optional.of(manage(v, symbol, s.date(), bars, i + 1, zone, dir, entry, stop, target, hi, lo, risk,
                    costPerShare));
        }
        return Optional.empty();
    }

    private static Trade manage(Variant v, String symbol, LocalDate day, List<Candle> bars, int from, ZoneId zone,
                                int dir, double entry, double stop, double target, double hi, double lo, double risk,
                                double costPerShare) {
        Instant entryAt = bars.get(from).start();
        for (int k = from; k < bars.size(); k++) {
            Candle b = bars.get(k);
            double high = b.high().doubleValue(), low = b.low().doubleValue(), close = b.close().doubleValue();
            boolean stopHit = dir > 0 ? low <= stop : high >= stop;
            boolean targetHit = target != 0 && (dir > 0 ? high >= target : low <= target);
            if (stopHit) {
                // a bar that opens beyond the stop fills at its open, not at the stop
                double open = b.open().doubleValue();
                double fill = dir > 0 ? Math.min(stop, open) : Math.max(stop, open);
                return trade(v, symbol, day, dir, entryAt, entry, stop, target, b.start(), fill, "stop", risk, costPerShare);
            }
            if (targetHit) return trade(v, symbol, day, dir, entryAt, entry, stop, target, b.start(), target, "target",
                    risk, costPerShare);
            if (v.chartExit() && (dir > 0 ? close < hi : close > lo)) {
                return trade(v, symbol, day, dir, entryAt, entry, stop, target, b.start(), close, "back in range", risk,
                        costPerShare);
            }
            if (!time(b, zone).isBefore(CLOSE_OUT_BAR)) {
                return trade(v, symbol, day, dir, entryAt, entry, stop, target, b.start(), close, "close-out", risk,
                        costPerShare);
            }
        }
        Candle last = bars.getLast();
        return trade(v, symbol, day, dir, entryAt, entry, stop, target, last.start(), last.close().doubleValue(),
                "close-out", risk, costPerShare);
    }

    private static Trade trade(Variant v, String symbol, LocalDate day, int dir, Instant entryAt, double entry,
                               double stop, double target, Instant exitAt, double exit, String reason, double risk,
                               double costPerShare) {
        double r = ((exit - entry) * dir - 2 * costPerShare) / risk;
        return new Trade(symbol, day, v.name(), dir, entryAt, entry, stop, target, exitAt, exit, reason,
                Math.round(r * 1000) / 1000.0);
    }

    /** All trades of one variant over the given sessions. */
    public static List<Trade> run(Variant v, String symbol, List<Session> sessions, ZoneId zone, double costPerShare) {
        List<Trade> out = new ArrayList<>();
        for (Session s : sessions) simulate(v, symbol, s, zone, costPerShare).ifPresent(out::add);
        return out;
    }

    private static LocalTime time(Candle c, ZoneId zone) {
        return c.start().atZone(zone).toLocalTime();
    }

    private static String fmt(double d) {
        return String.format("%.3f", d);
    }
}
