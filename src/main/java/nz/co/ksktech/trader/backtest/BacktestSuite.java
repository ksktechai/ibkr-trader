package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Instrument;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the backtest for every exit style, twice each:
 * <ul>
 *   <li>combined: all symbols together, one trade a day, as the bot would trade them;</li>
 *   <li>per symbol: each symbol on its own, so one symbol's signals do not hide another's.</li>
 * </ul>
 * Pure: no I/O, so tests and local analysis can call it directly.
 */
public final class BacktestSuite {

    public record Outcome(Map<Backtester.ExitStyle, BacktestResult> combined,
                          Map<Backtester.ExitStyle, Map<String, BacktestResult>> perSymbol,
                          Map<Backtester.ExitStyle, RandomBaseline.Result> baseline) {
    }

    /** Random-entry runs per exit style; enough for a stable percentile, still only seconds. */
    static final int BASELINE_RUNS = 200;

    private final TraderConfig cfg;
    private final Backtester.Costs costs;

    public BacktestSuite(TraderConfig cfg, Backtester.Costs costs) {
        this.cfg = cfg;
        this.costs = costs;
    }

    public Outcome run(Map<Instrument, List<Session>> data, BigDecimal startCash) {
        Map<Backtester.ExitStyle, BacktestResult> combined = new LinkedHashMap<>();
        Map<Backtester.ExitStyle, Map<String, BacktestResult>> perSymbol = new LinkedHashMap<>();
        Map<Backtester.ExitStyle, RandomBaseline.Result> baseline = new LinkedHashMap<>();
        for (Backtester.ExitStyle style : Backtester.ExitStyle.values()) {
            Backtester bt = new Backtester(cfg, costs, style);
            BacktestResult all = bt.run(data, startCash);
            combined.put(style, all);
            baseline.put(style, new RandomBaseline(cfg, costs, style).run(data, startCash, all.trades().size(),
                    all.totalPnl().doubleValue(), BASELINE_RUNS));
            Map<String, BacktestResult> bySymbol = new LinkedHashMap<>();
            data.forEach((i, sessions) -> {
                if (!sessions.isEmpty()) bySymbol.put(i.symbol(), bt.run(Map.of(i, sessions), startCash));
            });
            perSymbol.put(style, bySymbol);
        }
        return new Outcome(combined, perSymbol, baseline);
    }

    /** The text report: the combined run per exit style in full, then one line per symbol and style. */
    public static String report(Outcome o, List<String> liveSymbols) {
        StringBuilder sb = new StringBuilder();
        o.combined().forEach((style, r) -> sb.append("=== All symbols together, exits ").append(label(style))
                .append(" ===\n").append(r.report()).append('\n'));

        sb.append("=== By year (all symbols together) ===\n");
        o.combined().forEach((style, r) -> {
            java.util.Map<Integer, double[]> byYear = new java.util.TreeMap<>();
            for (SimTrade t : r.trades()) {
                double[] y = byYear.computeIfAbsent(t.date().getYear(), k -> new double[3]);
                y[0]++;
                y[1] += t.pnl().doubleValue();
                if (t.pnl().signum() > 0) y[2]++;
            }
            sb.append(String.format("%-10s", label(style)));
            byYear.forEach((year, y) -> sb.append(String.format(" | %d: %d trades, %.0f%% wins, %+.2f", year,
                    (int) y[0], 100 * y[2] / y[0], y[1])));
            sb.append('\n');
        });
        sb.append("A strategy worth trading makes money in most years, not just one.\n\n");
        sb.append("=== Skill or luck? Same number of trades at random days, symbols and times ===\n");
        o.baseline().forEach((style, b) -> sb.append(String.format(
                "%-10s strategy %9.2f | random runs (%d): median %9.2f, middle 90%% %.2f to %.2f | strategy beat %.0f%%%n",
                label(style), b.strategyTotal(), b.runs(), b.median(), b.percentileValue(0.05),
                b.percentileValue(0.95), b.strategyBeatsPct())));
        sb.append("""
                Beating about 95% of random runs suggests the entry rules add something. Around 50% means the
                result came from the market's direction, the exits or luck, not from the signal.

                """);
        sb.append("=== Each symbol on its own (1 trade a day, same risk rules) ===\n");
        sb.append(String.format("%-6s %-5s %-10s %6s %6s %10s %10s %9s %8s%n", "symbol", "live", "exits",
                "trades", "win%", "per trade", "total", "max DD", "fees"));
        List<String> symbols = new ArrayList<>();
        o.perSymbol().values().forEach(m -> m.keySet().forEach(s -> {
            if (!symbols.contains(s)) symbols.add(s);
        }));
        for (String sym : symbols) {
            for (Map.Entry<Backtester.ExitStyle, Map<String, BacktestResult>> e : o.perSymbol().entrySet()) {
                BacktestResult r = e.getValue().get(sym);
                if (r == null) continue;
                sb.append(String.format("%-6s %-5s %-10s %6d %6s %10s %10s %9s %8s%n", sym,
                        liveSymbols.contains(sym) ? "yes" : "no", label(e.getKey()), r.trades().size(),
                        r.winRatePct(), r.expectancy(), r.totalPnl(), r.maxDrawdown(), r.totalFees()));
            }
        }
        sb.append("""

                How to read this: "per trade" is the average result after fees. A symbol needs a clearly positive
                number over many trades (30+) before it is worth paper trading. A handful of trades proves nothing.
                Positive results should then be confirmed on a different period before any rule changes.
                """);
        return sb.toString();
    }

    /** One line per exit style for Telegram. */
    public static String summary(Outcome o) {
        StringBuilder sb = new StringBuilder();
        o.combined().forEach((style, r) -> sb.append(label(style)).append(": ").append(r.trades().size())
                .append(" trades, ").append(r.winRatePct()).append("% wins, ").append(r.expectancy())
                .append(" USD/trade, total ").append(r.totalPnl()).append(" USD, max drawdown ")
                .append(r.maxDrawdown())
                .append(o.baseline().containsKey(style) ? String.format(", beat %.0f%% of random runs",
                        o.baseline().get(style).strategyBeatsPct()) : "")
                .append('\n'));
        return sb.toString();
    }

    /**
     * "Down-day mode": the same opening-range rules, bracket exits, with the market's trend deciding what may trade.
     * A day is "down" when QQQ closed below its 20-day average the day before ({@code trend} from MarketTrend).
     * Inverse ETFs (SOXS, SQQQ) rise when their index falls, so buying their breakout is a bet on a falling market
     * that still only buys.
     */
    public Map<String, BacktestResult> byMarketTrend(Map<Instrument, List<Session>> data, BigDecimal startCash,
                                                     Map<LocalDate, String> trend, java.util.Set<String> inverseKeys) {
        java.util.function.Predicate<LocalDate> down = d -> "down".equals(trend.get(d));
        java.util.function.Predicate<Instrument> inverse = i -> inverseKeys.contains(i.key());
        Map<String, BacktestResult> out = new LinkedHashMap<>();
        out.put("Normal stocks, every day (today's setup)",
                bt().withDayFilter((i, d) -> !inverse.test(i)).run(data, startCash));
        out.put("Normal stocks, sit out down days",
                bt().withDayFilter((i, d) -> !inverse.test(i) && !down.test(d)).run(data, startCash));
        out.put("DOWN-DAY MODE: normal on up days, inverse ETFs on down days",
                bt().withDayFilter((i, d) -> inverse.test(i) == down.test(d)).run(data, startCash));
        out.put("Inverse ETFs on down days only",
                bt().withDayFilter((i, d) -> inverse.test(i) && down.test(d)).run(data, startCash));
        out.put("Inverse ETFs every day",
                bt().withDayFilter((i, d) -> inverse.test(i)).run(data, startCash));
        return out;
    }

    private Backtester bt() {
        return new Backtester(cfg, costs, Backtester.ExitStyle.FIXED);
    }

    /** The market-trend section of the report: one line per variant, then each variant by year. */
    public static String marketTrendReport(Map<String, BacktestResult> variants, Map<LocalDate, String> trend) {
        long downDays = trend.values().stream().filter("down"::equals).count();
        StringBuilder sb = new StringBuilder("=== Up and down markets (bracket exits) ===\n");
        sb.append("Down day = QQQ closed below its 20-day average the day before: %d of %d days.%n"
                .formatted(downDays, trend.size()));
        sb.append(String.format("%-62s %6s %6s %10s %10s %9s%n", "variant", "trades", "win%", "per trade",
                "total", "max DD"));
        variants.forEach((name, r) -> sb.append(String.format("%-62s %6d %6s %10s %10s %9s%n", name,
                r.trades().size(), r.winRatePct(), r.expectancy(), r.totalPnl(), r.maxDrawdown())));
        sb.append("\nBy year:\n");
        variants.forEach((name, r) -> {
            Map<Integer, Double> byYear = new java.util.TreeMap<>();
            r.trades().forEach(t -> byYear.merge(t.date().getYear(), t.pnl().doubleValue(), Double::sum));
            sb.append(String.format("%-62s", name));
            byYear.forEach((y, p) -> sb.append(String.format(" | %d: %+.2f", y, p)));
            sb.append('\n');
        });
        sb.append("""
                Down-day mode only helps if its total AND most of its years beat "every day". Few inverse trades
                (under 30) prove nothing; and the 20-day rule was chosen before looking, not tuned on this data.
                """);
        return sb.toString();
    }

    static String label(Backtester.ExitStyle s) {
        return s == Backtester.ExitStyle.FIXED ? "bracket" : "scale-out";
    }
}
