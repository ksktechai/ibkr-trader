package nz.co.ksktech.tigertrader;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.math.BigDecimal;
import java.util.OptionalDouble;

/**
 * Pure: put deltas worked out from the option prices in the chain itself. Tiger's own delta does not move during the
 * day (found 2026-12-24: identical at 10:30, 11:00, 13:00 and 15:00 for every option, while prices moved), so strikes
 * picked with it can be far from the intended delta, worst for options expiring the same day.
 *
 * <p>Two steps, both from live bid/ask mids of one expiry:
 * <ol>
 * <li>the share price the options imply (put-call parity, at the strikes where call and put cost nearly the same);
 *     Tiger's delayed stock quote is not used;</li>
 * <li>for each put, the volatility over the remaining life that reproduces its price (Black-76), and its delta.
 *     Only volatility x sqrt(time) matters, so no clock or calendar is needed. Interest over the remaining weeks is
 *     ignored (under half a percent of the option's price).</li>
 * </ol>
 * An option without a two-sided market, or priced below its exercise value, gets no delta and so is never picked.
 */
public final class LiveDelta {

    private static final int PARITY_STRIKES = 3;
    private static final double MAX_TOTAL_VOL = 3.0;

    private LiveDelta() {
    }

    /** The same quotes (one expiry) with every put's delta recalculated; calls and unpriceable puts get none. */
    public static List<OptionQuote> apply(List<OptionQuote> chain) {
        OptionalDouble forward = impliedForward(chain);
        List<OptionQuote> out = new ArrayList<>(chain.size());
        for (OptionQuote q : chain) {
            Double delta = null;
            if (forward.isPresent() && "PUT".equals(q.right()) && q.strike() != null && q.hasMarket()) {
                OptionalDouble d = putDelta(forward.getAsDouble(), q.strike().doubleValue(), (q.bid() + q.ask()) / 2);
                if (d.isPresent()) delta = d.getAsDouble();
            }
            out.add(new OptionQuote(q.expiry(), q.strike(), q.right(), q.bid(), q.ask(), delta));
        }
        return out;
    }

    /** Median of strike + call - put over the strikes where the two are closest; empty without such pairs. */
    static OptionalDouble impliedForward(List<OptionQuote> chain) {
        Map<BigDecimal, Double> calls = new HashMap<>();
        for (OptionQuote q : chain) {
            if ("CALL".equals(q.right()) && q.strike() != null && q.hasMarket()) {
                calls.put(q.strike().stripTrailingZeros(), (q.bid() + q.ask()) / 2);
            }
        }
        List<double[]> pairs = new ArrayList<>();   // |call - put|, implied price
        for (OptionQuote q : chain) {
            if (!"PUT".equals(q.right()) || q.strike() == null || !q.hasMarket()) continue;
            Double call = calls.get(q.strike().stripTrailingZeros());
            if (call == null) continue;
            double diff = call - (q.bid() + q.ask()) / 2;
            pairs.add(new double[]{Math.abs(diff), q.strike().doubleValue() + diff});
        }
        if (pairs.size() < PARITY_STRIKES) return OptionalDouble.empty();
        pairs.sort(Comparator.comparingDouble(p -> p[0]));
        double[] nearest = pairs.subList(0, PARITY_STRIKES).stream().mapToDouble(p -> p[1]).sorted().toArray();
        return OptionalDouble.of(nearest[PARITY_STRIKES / 2]);
    }

    /** Delta (negative) of a put at this price, empty when no volatility gives that price. */
    static OptionalDouble putDelta(double forward, double strike, double price) {
        double intrinsic = Math.max(strike - forward, 0);
        if (price <= intrinsic || price >= strike) return OptionalDouble.empty();
        double lo = 1e-6, hi = MAX_TOTAL_VOL;
        if (putPrice(forward, strike, hi) < price) return OptionalDouble.empty();
        for (int i = 0; i < 100; i++) {
            double mid = (lo + hi) / 2;
            if (putPrice(forward, strike, mid) > price) hi = mid;
            else lo = mid;
        }
        return OptionalDouble.of(-cdf(-d1(forward, strike, (lo + hi) / 2)));
    }

    /** Black-76 put without discounting; {@code totalVol} = volatility x sqrt(time to expiry). */
    static double putPrice(double forward, double strike, double totalVol) {
        double d1 = d1(forward, strike, totalVol);
        return strike * cdf(totalVol - d1) - forward * cdf(-d1);
    }

    private static double d1(double forward, double strike, double totalVol) {
        return Math.log(forward / strike) / totalVol + totalVol / 2;
    }

    /** Standard normal distribution, Abramowitz-Stegun 26.2.17 (error below 1e-7). */
    static double cdf(double x) {
        double t = 1 / (1 + 0.2316419 * Math.abs(x));
        double tail = Math.exp(-x * x / 2) / Math.sqrt(2 * Math.PI) * t * (0.319381530 + t * (-0.356563782
                + t * (1.781477937 + t * (-1.821255978 + t * 1.330274429))));
        return x >= 0 ? 1 - tail : tail;
    }
}
