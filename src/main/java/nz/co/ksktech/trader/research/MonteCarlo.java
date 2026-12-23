package nz.co.ksktech.trader.research;

import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Pure: how good or bad a list of trades could plausibly have been. A backtest is one sequence of trades; this
 * resamples whole calendar weeks of trades (with replacement, so a bad week can appear twice) many times and reports
 * the cautious end of the results. Weeks rather than single trades, because trades cluster: a bad week for a
 * strategy usually holds several losers, and shuffling trades one by one would hide that.
 * <p>
 * Fixed seed, so the same trades always give the same numbers.
 */
public final class MonteCarlo {

    /** One trade's result (in USD, R or any unit) on the day it closed. */
    public record Trade(LocalDate date, double value) {
    }

    /**
     * @param runs                 resampled histories
     * @param p5MeanPerTrade       the mean per trade that 95% of the runs beat: the cautious estimate of the edge
     * @param p50MeanPerTrade      the middle run
     * @param p95MaxDrawdown       a drawdown (peak to trough, positive number) that only 5% of the runs exceed
     * @param backtestMaxDrawdown  the drawdown of the actual order of trades, for comparison
     * @param weeks                calendar weeks with at least one trade
     */
    public record Result(int runs, double p5MeanPerTrade, double p50MeanPerTrade, double p95MaxDrawdown,
                         double backtestMaxDrawdown, int weeks) {

        /** True when even the cautious estimate of the mean per trade is above zero. */
        public boolean cautiousEdgePositive() {
            return p5MeanPerTrade > 0;
        }

        public String describe(String unit) {
            return String.format("Monte Carlo (%d runs, %d weeks resampled): mean per trade %s%.2f in the middle run, "
                            + "%s%.2f at the cautious 5%% end%s; worst drop %s%.2f in the backtest, %s%.2f at the bad 95%% end",
                    runs, weeks, unit, p50MeanPerTrade, unit, p5MeanPerTrade,
                    cautiousEdgePositive() ? " (above zero)" : " (NOT above zero: the edge may be luck)",
                    unit, backtestMaxDrawdown, unit, p95MaxDrawdown);
        }
    }

    private MonteCarlo() {
    }

    public static Result run(List<Trade> trades, int runs, long seed) {
        if (trades.isEmpty()) return new Result(0, 0, 0, 0, 0, 0);
        Map<String, List<Double>> byWeek = new LinkedHashMap<>();
        for (Trade t : trades) {
            String week = t.date().get(IsoFields.WEEK_BASED_YEAR) + "-" + t.date().get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            byWeek.computeIfAbsent(week, k -> new ArrayList<>()).add(t.value());
        }
        List<List<Double>> weeks = new ArrayList<>(byWeek.values());
        double[] means = new double[runs];
        double[] drawdowns = new double[runs];
        SplittableRandom rnd = new SplittableRandom(seed);
        for (int r = 0; r < runs; r++) {
            double sum = 0, equity = 0, peak = 0, dd = 0;
            int n = 0;
            for (int w = 0; w < weeks.size(); w++) {
                for (double v : weeks.get(rnd.nextInt(weeks.size()))) {
                    sum += v;
                    n++;
                    equity += v;
                    peak = Math.max(peak, equity);
                    dd = Math.max(dd, peak - equity);
                }
            }
            means[r] = n == 0 ? 0 : sum / n;
            drawdowns[r] = dd;
        }
        Arrays.sort(means);
        Arrays.sort(drawdowns);
        return new Result(runs, round(percentile(means, 0.05)), round(percentile(means, 0.50)),
                round(percentile(drawdowns, 0.95)), round(maxDrawdown(trades.stream().map(Trade::value).toList())),
                weeks.size());
    }

    public static double maxDrawdown(List<Double> values) {
        double equity = 0, peak = 0, dd = 0;
        for (double v : values) {
            equity += v;
            peak = Math.max(peak, equity);
            dd = Math.max(dd, peak - equity);
        }
        return dd;
    }

    static double percentile(double[] sorted, double p) {
        int i = (int) Math.floor(p * (sorted.length - 1));
        return sorted[Math.max(0, Math.min(sorted.length - 1, i))];
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
