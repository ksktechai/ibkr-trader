package nz.co.ksktech.trader.research;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Daily-bar strategies and their simulation. Every decision is made at a day's close using bars up to that day,
 * and orders fill at the next day's open. Stops are checked against each day's low.
 */
public final class DailyStrategies {

    private DailyStrategies() {
    }

    /** Trading costs: slippage per side plus IBKR's per-share fee with a minimum, on a slot of this many USD. */
    public record Costs(double slippage, double feePerShare, double minFee, double slotUsd) {
        /** Cost of one side as a fraction of the trade, or NaN if the slot cannot buy a single share. */
        double side(double price) {
            long shares = (long) Math.floor(slotUsd / price);
            if (shares < 1) return Double.NaN;
            double fee = Math.max(minFee, feePerShare * shares);
            return slippage + fee / (shares * price);
        }
    }

    public enum Kind { DIP, BREAKOUT }

    /**
     * A short-term "sleeve" rule.
     * <ul>
     *   <li>DIP: buy when RSI(2) is under {@code rsiMax} while above the 200-day average; sell when the close is back
     *       above the {@code exitSma}-day average or after {@code maxDays}; {@code stopPct} stop.</li>
     *   <li>BREAKOUT: buy on a new {@code highN}-day closing high while above the 200-day average; sell on a
     *       {@code lowN}-day closing low or a close below the 200-day average.</li>
     * </ul>
     */
    public record SleeveRule(String symbol, Kind kind, int rsiMax, int exitSma, int maxDays, double stopPct,
                             int highN, int lowN) {

        public static SleeveRule dip(String symbol, int rsiMax, int exitSma) {
            return new SleeveRule(symbol, Kind.DIP, rsiMax, exitSma, 10, 0.08, 0, 0);
        }

        public static SleeveRule breakout(String symbol, int highN) {
            return new SleeveRule(symbol, Kind.BREAKOUT, 0, 0, 0, 0, highN, 20);
        }

        public String name() {
            return kind == Kind.DIP
                    ? "%s dip-buy (RSI2<%d, exit > %d-day avg, 10 days, 8%% stop)".formatted(symbol, rsiMax, exitSma)
                    : "%s breakout (%d-day high, exit %d-day low or < 200-day)".formatted(symbol, highN, lowN);
        }

        /** The same rule with each setting moved one step: if those lose, the original was probably luck. */
        public List<SleeveRule> neighbours() {
            return kind == Kind.DIP
                    ? List.of(dip(symbol, Math.max(2, rsiMax - 5), exitSma), dip(symbol, rsiMax + 5, exitSma),
                    dip(symbol, rsiMax, Math.max(2, exitSma - 2)), dip(symbol, rsiMax, exitSma * 2))
                    : List.of(breakout(symbol, Math.max(10, highN / 2)), breakout(symbol, highN * 2));
        }

        boolean entry(DailySeries s, double[] rsi2, int i) {
            double trend = s.sma(200, i);
            if (Double.isNaN(trend) || s.close()[i] <= trend) return false;
            return kind == Kind.DIP
                    ? rsi2[i] < rsiMax
                    : s.close()[i] >= s.highestClose(highN, i);
        }

        boolean exit(DailySeries s, int i, int daysHeld) {
            if (kind == Kind.DIP) return s.close()[i] > s.sma(exitSma, i) || daysHeld >= maxDays;
            return s.close()[i] <= s.lowestClose(lowN, i) || s.close()[i] < s.sma(200, i);
        }
    }

    /** Daily equity (start 1.0) for each day from..to, and the return of every finished trade after costs. */
    public record Run(List<LocalDate> dates, double[] equity, List<Double> tradeReturns, List<LocalDate> entryDates) {
        public Metrics metrics() {
            return Metrics.of(equity, tradeReturns);
        }

        Map<LocalDate, Double> dailyReturns() {
            Map<LocalDate, Double> m = new HashMap<>();
            for (int k = 1; k < equity.length; k++) m.put(dates.get(k), equity[k] / equity[k - 1] - 1);
            return m;
        }
    }

    /** Plays a sleeve rule over [from, to] (inclusive indices). Anything still open is sold at the last close. */
    public static Run sleeve(DailySeries s, SleeveRule rule, int from, int to, Costs costs) {
        double[] rsi2 = s.rsi(2);
        int n = to - from + 1;
        double[] eq = new double[n];
        List<Double> trades = new ArrayList<>();
        List<LocalDate> entries = new ArrayList<>();
        double cash = 1, base = 0, entryPx = 0, stop = 0;
        boolean in = false, buyNext = false, sellNext = false;
        int entryIdx = 0;
        for (int d = from; d <= to; d++) {
            if (sellNext && in) {
                double px = s.open()[d];
                cash = base * px / entryPx * (1 - costs.side(px));
                trades.add(cash / entryEquity(base, entryPx, costs) - 1);
                in = false;
            } else if (buyNext && !in) {
                double px = s.open()[d];
                double c = costs.side(px);
                if (!Double.isNaN(c)) {
                    entryPx = px;
                    base = cash * (1 - c);
                    in = true;
                    entryIdx = d;
                    stop = rule.stopPct() > 0 ? px * (1 - rule.stopPct()) : 0;
                    entries.add(s.dates().get(d));
                }
            }
            buyNext = sellNext = false;
            if (in && stop > 0 && s.low()[d] <= stop) {
                double px = Math.min(s.open()[d], stop);   // a gap below the stop fills at the open
                cash = base * px / entryPx * (1 - costs.side(px));
                trades.add(cash / entryEquity(base, entryPx, costs) - 1);
                in = false;
            }
            if (in && d == to) {   // window ends: sell at the close
                double px = s.close()[d];
                cash = base * px / entryPx * (1 - costs.side(px));
                trades.add(cash / entryEquity(base, entryPx, costs) - 1);
                in = false;
            }
            eq[d - from] = in ? base * s.close()[d] / entryPx : cash;
            if (d < to) {
                if (in) sellNext = rule.exit(s, d, d - entryIdx + 1);
                else buyNext = rule.entry(s, rsi2, d);
            }
        }
        return new Run(s.dates().subList(from, to + 1), eq, trades, entries);
    }

    /** Equity just before the entry cost: lets a trade's return include both sides' costs. */
    private static double entryEquity(double base, double entryPx, Costs costs) {
        return base / (1 - costs.side(entryPx));
    }

    /**
     * The "core": hold {@code engine} while its close is above its {@code n}-day average, otherwise hold
     * {@code safe} (null = cash, which earns nothing here). Switches happen at the next open.
     */
    public static Run trendSwitch(DailySeries engine, DailySeries safe, int n, int from, int to, Costs costs) {
        Map<LocalDate, Integer> safeIdx = new HashMap<>();
        if (safe != null) for (int k = 0; k < safe.size(); k++) safeIdx.put(safe.dates().get(k), k);
        int len = to - from + 1;
        double[] eq = new double[len];
        List<Double> trades = new ArrayList<>();
        List<LocalDate> entries = new ArrayList<>();
        double e = 1, segmentStart = 1;
        Boolean holdEngine = null;   // decided at the previous close
        for (int d = from; d <= to; d++) {
            boolean wantEngine = d > 0 && engine.close()[d - 1] > engine.sma(n, d - 1);
            if (holdEngine == null) {   // first day: buy at the open
                holdEngine = wantEngine;
                e *= 1 - side(holdEngine ? engine : safe, holdEngine ? d : idx(safeIdx, engine, d), costs, true);
                segmentStart = e;
                entries.add(engine.dates().get(d));
                e *= intraday(holdEngine ? engine : safe, holdEngine ? d : idx(safeIdx, engine, d));
            } else if (wantEngine != holdEngine) {   // switch at the open
                DailySeries out = holdEngine ? engine : safe, in = wantEngine ? engine : safe;
                int oi = holdEngine ? d : idx(safeIdx, engine, d), ii = wantEngine ? d : idx(safeIdx, engine, d);
                e *= overnight(out, oi);
                e *= 1 - side(out, oi, costs, true);
                trades.add(e / segmentStart - 1);
                e *= 1 - side(in, ii, costs, true);
                segmentStart = e;
                entries.add(engine.dates().get(d));
                e *= intraday(in, ii);
                holdEngine = wantEngine;
            } else {
                DailySeries h = holdEngine ? engine : safe;
                int hi = holdEngine ? d : idx(safeIdx, engine, d);
                e *= overnight(h, hi) * intraday(h, hi);
            }
            eq[d - from] = e;
        }
        DailySeries last = Boolean.TRUE.equals(holdEngine) ? engine : safe;
        e *= 1 - side(last, Boolean.TRUE.equals(holdEngine) ? to : idx(safeIdx, engine, to), costs, true);
        trades.add(e / segmentStart - 1);
        eq[len - 1] = e;
        return new Run(engine.dates().subList(from, to + 1), eq, trades, entries);
    }

    private static int idx(Map<LocalDate, Integer> safeIdx, DailySeries engine, int d) {
        return safeIdx.getOrDefault(engine.dates().get(d), -1);
    }

    /** Close of the previous day to today's open; 1 for cash or a missing day. */
    private static double overnight(DailySeries s, int i) {
        return s == null || i <= 0 ? 1 : s.open()[i] / s.close()[i - 1];
    }

    private static double intraday(DailySeries s, int i) {
        return s == null || i < 0 ? 1 : s.close()[i] / s.open()[i];
    }

    private static double side(DailySeries s, int i, Costs costs, boolean atOpen) {
        if (s == null || i < 0) return 0;
        double c = costs.side(atOpen ? s.open()[i] : s.close()[i]);
        return Double.isNaN(c) ? costs.slippage() : c;
    }
}
