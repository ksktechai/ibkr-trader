package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.research.Benchmark;
import nz.co.ksktech.trader.research.MonteCarlo;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure: the range-breakout study's report. Every variant is judged the same way, decided before the first run:
 * <ul>
 *   <li>Train = sessions before {@link #TEST_FROM}, test = from then on. The test years are looked at once.</li>
 *   <li>PASS needs: average R above zero in train AND test, at least {@link #MIN_TEST_TRADES} test trades, and the
 *       Monte Carlo cautious (5%) average R of the test trades above zero.</li>
 *   <li>For the SPY comparison, every trade risks 1% of capital (so R x 1% is the return).</li>
 * </ul>
 */
public final class RangeStudyReport {

    public static final LocalDate TEST_FROM = LocalDate.of(2025, 1, 1);
    public static final int MIN_TEST_TRADES = 50;
    public static final double RISK_PER_TRADE_PCT = 1.0;
    static final int MC_RUNS = 2000;
    static final long MC_SEED = 20261223L;

    /** Figures for one set of trades, in R. */
    public record Stats(int trades, double winPct, double avgR, double totalR, double profitFactor, double maxDrawdownR,
                        MonteCarlo.Result mc) {

        static Stats of(List<RangeBreakoutStudy.Trade> ts) {
            double wins = 0, losses = 0, total = 0;
            int w = 0;
            List<MonteCarlo.Trade> mcTrades = new ArrayList<>();
            List<Double> seq = new ArrayList<>();
            for (RangeBreakoutStudy.Trade t : ts) {
                total += t.r();
                if (t.r() > 0) {
                    wins += t.r();
                    w++;
                } else {
                    losses -= t.r();
                }
                seq.add(t.r());
                mcTrades.add(new MonteCarlo.Trade(t.date(), t.r()));
            }
            int n = ts.size();
            double pf = losses == 0 ? (wins > 0 ? Double.POSITIVE_INFINITY : 0) : wins / losses;
            return new Stats(n, n == 0 ? 0 : 100.0 * w / n, n == 0 ? 0 : total / n, total, pf,
                    MonteCarlo.maxDrawdown(seq), MonteCarlo.run(mcTrades, MC_RUNS, MC_SEED));
        }

        String line(String label) {
            if (trades == 0) return String.format("  %-6s no trades%n", label);
            return String.format("  %-6s %4d trades, %4.1f%% wins, avg %+.3fR, total %+7.1fR, PF %s, worst drop %.1fR,"
                            + " cautious avg %+.3fR%n", label, trades, winPct, avgR, totalR,
                    Double.isInfinite(profitFactor) ? "n/a" : String.format("%.2f", profitFactor), maxDrawdownR,
                    mc.p5MeanPerTrade());
        }
    }

    /** One variant on one symbol, split into train and test. */
    public record Row(String symbol, RangeBreakoutStudy.Variant variant, Stats train, Stats test, String verdict) {
    }

    private RangeStudyReport() {
    }

    public static Row row(String symbol, RangeBreakoutStudy.Variant v, List<RangeBreakoutStudy.Trade> trades) {
        List<RangeBreakoutStudy.Trade> train = trades.stream().filter(t -> t.date().isBefore(TEST_FROM)).toList();
        List<RangeBreakoutStudy.Trade> test = trades.stream().filter(t -> !t.date().isBefore(TEST_FROM)).toList();
        Stats tr = Stats.of(train), te = Stats.of(test);
        String verdict;
        if (te.trades() < MIN_TEST_TRADES) verdict = "NOT ENOUGH TEST TRADES (" + te.trades() + "/" + MIN_TEST_TRADES + ")";
        else if (tr.avgR() > 0 && te.avgR() > 0 && te.mc().cautiousEdgePositive()) verdict = "PASS";
        else if (tr.avgR() > 0 && te.avgR() > 0) verdict = "WEAK: positive, but the cautious estimate is not above zero";
        else verdict = "NO EDGE";
        return new Row(symbol, v, tr, te, verdict);
    }

    /**
     * @param spyDaily SPY daily bars over the whole period, for the hold-SPY comparison (may be empty)
     * @param firstDay first session in the data, {@code lastDay} the last
     */
    public static String report(List<Row> rows, List<Candle> spyDaily, ZoneId zone, LocalDate firstDay,
                                LocalDate lastDay, double costPerShare, List<String> problems) {
        StringBuilder sb = new StringBuilder();
        sb.append("Range-breakout study (opening range, research only, nothing trades)\n");
        sb.append(String.format("Data %s to %s; train before %s, test from then on. Costs %.3f USD a share each way."
                + "%nResults in R (1R = entry-to-stop distance), after costs. Rules and pass mark fixed before the run"
                + " (docs/STRATEGY.md).%n%n", firstDay, lastDay, TEST_FROM, costPerShare));
        Map<String, List<Row>> bySymbol = new LinkedHashMap<>();
        rows.forEach(r -> bySymbol.computeIfAbsent(r.symbol(), k -> new ArrayList<>()).add(r));
        bySymbol.forEach((sym, rs) -> {
            sb.append("=== ").append(sym).append(" ===\n");
            for (Row r : rs) {
                sb.append(r.variant().name()).append(": ").append(r.verdict()).append('\n');
                sb.append(r.train().line("train")).append(r.test().line("test"));
                if (r.test().trades() > 0) sb.append("  ").append(r.test().mc().describe("")).append('\n');
                double testPct = r.test().totalR() * RISK_PER_TRADE_PCT;
                Benchmark.compare(spyDaily, zone, TEST_FROM, lastDay, testPct, 100)
                        .ifPresent(b -> sb.append("  Test years at 1% risk a trade: ").append(b.describe()).append('\n'));
            }
            sb.append('\n');
        });
        long passes = rows.stream().filter(r -> r.verdict().equals("PASS")).count();
        sb.append(passes == 0 ? "Verdict: no variant passed. Drop the idea, or test a NEW pre-registered variant on"
                + " future data (not by tuning these on the same years).\n"
                : "Verdict: " + passes + " variant(s) passed. Next step, only with the owner: price it as options and"
                + " paper trade it with its own scorecard. A pass is evidence, not proof.\n");
        if (!problems.isEmpty()) sb.append("\nProblems during download:\n  ").append(String.join("\n  ", problems)).append('\n');
        return sb.toString();
    }
}
