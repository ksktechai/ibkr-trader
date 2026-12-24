package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure: put deltas worked out from the option prices in the chain itself. Tiger's own delta does not move during the
 * day (found 2026-12-24: identical at 10:30, 11:00, 13:00 and 15:00 for every option, while prices moved), so strikes
 * picked with it can be far from the intended delta, worst for options expiring the same day.
 *
 * <p>Two steps, both from the bid/ask mids of one expiry:
 * <ol>
 * <li>an <b>estimated forward</b>: strike + call - put at the strikes where the two cost nearly the same. It is an
 *     estimate from European put-call parity without interest, not a share price quote, and it says nothing about how
 *     old the quotes are ({@link ChainMoves} looks for a frozen chain);</li>
 * <li>for each put, the volatility over the remaining life that reproduces its price (Black-76), and its delta
 *     against that forward. Only volatility x sqrt(time) matters, so no clock or calendar is needed.</li>
 * </ol>
 * Interest, dividends and early exercise are ignored: against an American option model that moves the monthly delta by
 * about 0.002 and the same-day one by almost nothing (LiveDeltaReferenceTest).
 *
 * <p>Fails closed: a chain that can't be trusted gets a reason and no deltas, so nothing is picked from it. Bid and
 * ask are never changed, so looking after an open spread does not depend on any of this.
 */
public final class LiveDelta {

    /** Strikes that must agree before any delta is worked out. */
    static final int PARITY_STRIKES = 3;
    private static final double MAX_TOTAL_VOL = 3.0;

    private LiveDelta() {
    }

    /**
     * @param chain   the same quotes; puts of the asked expiry carry the calculated delta, everything else none
     * @param problem why this chain must not be used for a new spread, or null
     * @param forward the estimated forward (NaN with a problem)
     * @param low     lowest forward the contributing bid/ask quotes allow
     * @param high    highest one
     * @param anchors the strikes it came from
     * @param gap     how far those strikes disagree (negative: their bid/ask ranges overlap)
     */
    public record Check(List<OptionQuote> chain, String problem, double forward, double low, double high,
                        List<BigDecimal> anchors, double gap) {

        public boolean ok() {
            return problem == null;
        }

        /** For the log: how sure the short put's delta is, and whether its own quotes' limits would change the pick. */
        public String describe(OptionQuote shortPut, double targetDelta) {
            if (!ok()) return problem;
            OptionalDouble mild = mildest(shortPut), steep = steepest(shortPut);
            Set<String> picks = picks(targetDelta);
            return String.format("estimated forward %.2f (%.2f to %.2f, from strikes %s); short delta %s to %s; strike %s",
                    forward, low, high, String.join("/", anchors.stream().map(Position::plain).toList()),
                    text(mild), text(steep), picks.size() <= 1 ? "stable" : "close call between " + String.join(" and ", picks));
        }

        /** The put's delta if everything uncertain in the quotes goes one way... */
        OptionalDouble mildest(OptionQuote put) {
            return putDelta(high, put.strike().doubleValue(), put.bid());
        }

        /** ...or the other. */
        OptionalDouble steepest(OptionQuote put) {
            return putDelta(low, put.strike().doubleValue(), put.ask());
        }

        /** The strikes that would be nearest to the target across the possible forwards: one when the choice is firm. */
        Set<String> picks(double targetDelta) {
            Set<String> out = new TreeSet<>();
            for (double f : new double[]{low, forward, high}) nearest(f, targetDelta).ifPresent(k -> out.add(Position.plain(k)));
            return out;
        }

        private Optional<BigDecimal> nearest(double f, double target) {
            BigDecimal best = null;
            double gap = Double.MAX_VALUE;
            for (OptionQuote q : chain) {
                if (q.delta() == null) continue;
                OptionalDouble d = putDelta(f, q.strike().doubleValue(), rawMid(q));
                if (d.isPresent() && Math.abs(-d.getAsDouble() - target) < gap) {
                    gap = Math.abs(-d.getAsDouble() - target);
                    best = q.strike();
                }
            }
            return Optional.ofNullable(best);
        }

        private static String text(OptionalDouble d) {
            return d.isPresent() ? String.format("%.3f", d.getAsDouble()) : "?";
        }
    }

    /** One strike with a clean call and put: what it implies for the forward at mid, at worst and at best. */
    private record Pair(BigDecimal strike, double apart, double implied, double low, double high) {
    }

    /**
     * Works out the puts' deltas for one expiry. Any delta already on the quotes is thrown away.
     *
     * @param maxQuoteWidth the strategy's own limit on a leg's bid/ask width: wider quotes don't count towards the
     *                      forward, and strikes that disagree by more than this make the chain unusable
     */
    public static Check assess(List<OptionQuote> chain, LocalDate expiry, double maxQuoteWidth) {
        Map<BigDecimal, OptionQuote> calls = new HashMap<>();
        Map<BigDecimal, OptionQuote> puts = new HashMap<>();
        for (OptionQuote q : chain) {
            if (q.strike() == null || q.strike().signum() <= 0 || !expiry.equals(q.expiry())) continue;
            Map<BigDecimal, OptionQuote> side = "PUT".equals(q.right()) ? puts : "CALL".equals(q.right()) ? calls : null;
            if (side != null && side.put(q.strike().stripTrailingZeros(), q) != null) {
                return unusable(chain, "the chain lists the " + Position.plain(q.strike()) + " " + q.right().toLowerCase() + " twice");
            }
        }
        List<Pair> pairs = new ArrayList<>();
        puts.forEach((k, p) -> {
            OptionQuote c = calls.get(k);
            if (c == null || !clean(c, maxQuoteWidth) || !clean(p, maxQuoteWidth)) return;
            double strike = k.doubleValue();
            double diff = rawMid(c) - rawMid(p);
            pairs.add(new Pair(k, Math.abs(diff), strike + diff, strike + c.bid() - p.ask(), strike + c.ask() - p.bid()));
        });
        if (pairs.size() < PARITY_STRIKES) {
            return unusable(chain, "only " + pairs.size() + " strikes with a clean call and put for " + expiry
                    + " (" + PARITY_STRIKES + " needed)");
        }
        pairs.sort(Comparator.comparingDouble(Pair::apart).thenComparing(Pair::strike));
        List<Pair> anchors = pairs.subList(0, PARITY_STRIKES);
        double gap = anchors.stream().mapToDouble(Pair::low).max().orElseThrow()
                - anchors.stream().mapToDouble(Pair::high).min().orElseThrow();
        if (gap > maxQuoteWidth + 1e-9) {
            return unusable(chain, String.format("call and put prices disagree across strikes by %.2f (old quotes?)", gap), gap);
        }
        double forward = anchors.stream().mapToDouble(Pair::implied).sorted().toArray()[PARITY_STRIKES / 2];
        if (!Double.isFinite(forward) || forward <= 0) return unusable(chain, "no usable price from the options");
        List<OptionQuote> out = new ArrayList<>(chain.size());
        for (OptionQuote q : chain) {
            OptionalDouble d = "PUT".equals(q.right()) && expiry.equals(q.expiry()) && q.strike() != null && finite(q)
                    && q.hasMarket() ? putDelta(forward, q.strike().doubleValue(), rawMid(q)) : OptionalDouble.empty();
            out.add(q.withDelta(d.isPresent() ? d.getAsDouble() : null));
        }
        return new Check(out, null, forward, anchors.stream().mapToDouble(Pair::low).min().orElseThrow(),
                anchors.stream().mapToDouble(Pair::high).max().orElseThrow(), anchors.stream().map(Pair::strike).toList(), gap);
    }

    private static Check unusable(List<OptionQuote> chain, String why) {
        return unusable(chain, why, Double.NaN);
    }

    private static Check unusable(List<OptionQuote> chain, String why, double gap) {
        return new Check(chain.stream().map(q -> q.withDelta(null)).toList(), why, Double.NaN, Double.NaN, Double.NaN, List.of(), gap);
    }

    private static boolean finite(OptionQuote q) {
        return q.bid() != null && q.ask() != null && Double.isFinite(q.bid()) && Double.isFinite(q.ask());
    }

    private static boolean clean(OptionQuote q, double maxWidth) {
        return finite(q) && q.hasMarket() && q.width() <= maxWidth + 1e-9;
    }

    private static double rawMid(OptionQuote q) {
        return (q.bid() + q.ask()) / 2;
    }

    /** Delta (negative) of a put at this price, empty when no volatility gives that price. */
    static OptionalDouble putDelta(double forward, double strike, double price) {
        if (!Double.isFinite(forward) || !Double.isFinite(strike) || !Double.isFinite(price) || forward <= 0 || strike <= 0) {
            return OptionalDouble.empty();
        }
        double intrinsic = Math.max(strike - forward, 0);
        if (price <= intrinsic || price >= strike) return OptionalDouble.empty();
        double lo = 1e-6, hi = MAX_TOTAL_VOL;
        if (putPrice(forward, strike, hi) < price) return OptionalDouble.empty();
        for (int i = 0; i < 100; i++) {
            double mid = (lo + hi) / 2;
            if (putPrice(forward, strike, mid) > price) hi = mid;
            else lo = mid;
        }
        double delta = -cdf(-d1(forward, strike, (lo + hi) / 2));
        return Double.isFinite(delta) ? OptionalDouble.of(delta) : OptionalDouble.empty();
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
