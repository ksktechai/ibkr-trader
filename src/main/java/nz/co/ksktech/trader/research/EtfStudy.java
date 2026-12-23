package nz.co.ksktech.trader.research;

import nz.co.ksktech.trader.research.DailyStrategies.Costs;
import nz.co.ksktech.trader.research.DailyStrategies.SleeveRule;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;

/**
 * Research A (sector momentum rotation) and B (liquid ETF mean reversion), exactly as pre-registered in
 * docs/STRATEGY-RESEARCH.md (commit e0aa23d, before any of this code existed). Pure: no I/O, no clock.
 * Judged on 2001-2021 (never examined in this project); 2022 onwards is shown as "already examined".
 */
public final class EtfStudy {

    public static final List<String> SECTORS = List.of("XLB", "XLE", "XLF", "XLI", "XLK", "XLP", "XLU", "XLV", "XLY");
    public static final List<String> MEAN_REVERSION = List.of("SPY", "QQQ", "IWM", "DIA");
    public static final LocalDate JUDGE_FROM = LocalDate.of(2001, 1, 1);
    public static final LocalDate JUDGE_TO = LocalDate.of(2021, 12, 31);
    public static final LocalDate EXAMINED_FROM = LocalDate.of(2022, 1, 1);
    public static final double START_USD = 1000;
    public static final long SEED = 20261223L;

    /** Costs as registered: slippage per side, fee per share with a minimum per order. */
    public record Fees(double slippage, double perShare, double minPerOrder) {
        public static final Fees REGISTERED = new Fees(0.0005, 0.0065, 0.40);

        double fee(double shares) {
            return shares <= 0 ? 0 : Math.max(minPerOrder, perShare * shares);
        }
    }

    /** One rotation variant. {@code trendFilter}: hold cash while SPY is below its 210-day average. */
    public record Variant(String id, String name, int lookback, boolean trendFilter) {
        public static final Variant A1 = new Variant("A1", "12-month momentum, top 3 (primary)", 252, false);
        public static final Variant A2 = new Variant("A2", "A1 + SPY 210-day trend filter", 252, true);
        public static final Variant A3 = new Variant("A3", "6-month momentum, top 3", 126, false);
        public static final List<Variant> ALL = List.of(A1, A2, A3);
    }

    /** Daily account value in USD over a window, plus the money paid in fees and the number of orders. */
    public record Curve(String name, List<LocalDate> dates, double[] usd, double fees, int orders) {
        public double end() {
            return usd.length == 0 ? START_USD : usd[usd.length - 1];
        }

        public double cagr() {
            if (usd.length < 2) return 0;
            double years = (dates.get(dates.size() - 1).toEpochDay() - dates.get(0).toEpochDay()) / 365.25;
            return Math.pow(end() / START_USD, 1 / Math.max(years, 1e-9)) - 1;
        }

        public double maxDrawdown() {
            double peak = 0, dd = 0;
            for (double v : usd) {
                peak = Math.max(peak, v);
                dd = Math.max(dd, 1 - v / peak);
            }
            return dd;
        }

        /** Value at the last date on or before d (START_USD before the first date). */
        double at(LocalDate d) {
            double v = START_USD;
            for (int i = 0; i < dates.size() && !dates.get(i).isAfter(d); i++) v = usd[i];
            return v;
        }

        /** Month-end values, keyed by year-month. */
        Map<String, Double> monthEnds() {
            Map<String, Double> m = new LinkedHashMap<>();
            for (int i = 0; i < dates.size(); i++) m.put(dates.get(i).toString().substring(0, 7), usd[i]);
            return m;
        }

        public String line() {
            return String.format("%-44s end %,9.2f USD (%+7.1f%%), %+5.1f%%/yr, max drawdown %4.1f%%, fees %,7.2f USD, %4d orders",
                    name, end(), 100 * (end() / START_USD - 1), 100 * cagr(), 100 * maxDrawdown(), fees, orders);
        }
    }

    private EtfStudy() {
    }

    // ------------------------------------------------------------------ A: sector momentum rotation

    /** Dates on which every given series has a bar, ascending. */
    static List<LocalDate> commonDates(Map<String, DailySeries> data, List<String> symbols) {
        TreeSet<LocalDate> common = null;
        for (String s : symbols) {
            TreeSet<LocalDate> d = new TreeSet<>(data.get(s).dates());
            if (common == null) common = d;
            else common.retainAll(d);
        }
        return common == null ? List.of() : new ArrayList<>(common);
    }

    private static Map<LocalDate, Integer> index(DailySeries s) {
        Map<LocalDate, Integer> m = new HashMap<>();
        for (int i = 0; i < s.size(); i++) m.put(s.dates().get(i), i);
        return m;
    }

    /**
     * Plays a rotation variant from the first trading day on or after {@code from} to the last on or before
     * {@code to}, starting with USD 1,000 in cash. Signals use closes up to the month's last trading day only; trades
     * happen at the next day's open. Sold: names that left the top 3. Bought: new names, with the freed cash split
     * equally. Held names are not resized. Fractional shares.
     */
    public static Curve rotation(Map<String, DailySeries> data, Variant v, LocalDate from, LocalDate to, Fees fees) {
        List<String> needed = new ArrayList<>(SECTORS);
        needed.add("SPY");
        List<LocalDate> days = commonDates(data, needed);
        Map<String, Map<LocalDate, Integer>> idx = new HashMap<>();
        for (String s : needed) idx.put(s, index(data.get(s)));

        double cash = START_USD, paid = 0;
        int orders = 0;
        Map<String, Double> shares = new LinkedHashMap<>();
        List<String> pendingTarget = null;
        List<LocalDate> outDates = new ArrayList<>();
        List<Double> outUsd = new ArrayList<>();
        for (int k = 0; k < days.size(); k++) {
            LocalDate d = days.get(k);
            if (d.isAfter(to)) break;
            boolean inWindow = !d.isBefore(from);
            if (inWindow && pendingTarget != null) {   // trade at today's open
                List<String> target = pendingTarget;
                pendingTarget = null;
                for (String s : new ArrayList<>(shares.keySet())) {
                    if (target.contains(s)) continue;
                    double px = open(data, idx, s, d) * (1 - fees.slippage());
                    double q = shares.remove(s);
                    double fee = fees.fee(q);
                    cash += q * px - fee;
                    paid += fee;
                    orders++;
                }
                List<String> buys = target.stream().filter(s -> !shares.containsKey(s)).toList();
                if (!buys.isEmpty() && cash > 0) {
                    double each = cash / buys.size();
                    for (String s : buys) {
                        double px = open(data, idx, s, d) * (1 + fees.slippage());
                        double fee = fees.fee(each / px);
                        double q = Math.max(0, (each - fee) / px);
                        if (q <= 0) continue;
                        shares.put(s, q);
                        cash -= q * px + fee;
                        paid += fee;
                        orders++;
                    }
                }
            }
            if (inWindow) {
                double value = cash;
                for (Map.Entry<String, Double> e : shares.entrySet()) value += e.getValue() * close(data, idx, e.getKey(), d);
                outDates.add(d);
                outUsd.add(value);
            }
            boolean monthEnd = k + 1 < days.size() && days.get(k + 1).getMonthValue() != d.getMonthValue();
            boolean signalCounts = monthEnd && !days.get(k + 1).isBefore(from) && !days.get(k + 1).isAfter(to);
            if (signalCounts) pendingTarget = target(data, idx, days, k, v);
        }
        return new Curve(v.id() + " " + v.name(), outDates, outUsd.stream().mapToDouble(Double::doubleValue).toArray(),
                paid, orders);
    }

    /** The registered top 3 on signal day {@code k} (index into the common dates), or empty for cash. */
    static List<String> target(Map<String, DailySeries> data, Map<String, Map<LocalDate, Integer>> idx,
                               List<LocalDate> days, int k, Variant v) {
        LocalDate d = days.get(k);
        if (v.trendFilter()) {
            DailySeries spy = data.get("SPY");
            int i = idx.get("SPY").get(d);
            double avg = spy.sma(210, i);
            if (Double.isNaN(avg) || spy.close()[i] < avg) return List.of();
        }
        if (k < v.lookback()) return List.of();   // not enough history yet: stay in cash
        LocalDate past = days.get(k - v.lookback());
        Map<String, Double> score = new HashMap<>();
        for (String s : SECTORS) score.put(s, close(data, idx, s, d) / close(data, idx, s, past) - 1);
        return SECTORS.stream().sorted(Comparator.comparingDouble((String s) -> -score.get(s)).thenComparing(s -> s))
                .limit(3).toList();
    }

    /** SPY bought at the first open of the window with USD 1,000 and held. */
    public static Curve buyHold(Map<String, DailySeries> data, String symbol, LocalDate from, LocalDate to, Fees fees) {
        DailySeries s = data.get(symbol);
        int a = s.indexOnOrAfter(from), b = s.indexOnOrBefore(to);
        double px = s.open()[a] * (1 + fees.slippage());
        double fee = fees.fee(START_USD / px);
        double q = (START_USD - fee) / px;
        double[] usd = new double[b - a + 1];
        for (int i = a; i <= b; i++) usd[i - a] = q * s.close()[i];
        return new Curve(symbol + " buy and hold", s.dates().subList(a, b + 1), usd, fee, 1);
    }

    /**
     * The nine sectors equally weighted, rebalanced at the open after every month end, trading only the
     * differences (one order per sector that changes), same costs. As registered; at USD 1,000 the minimum fee per
     * order makes this expensive, so the report also shows it without costs.
     */
    public static Curve equalWeight(Map<String, DailySeries> data, LocalDate from, LocalDate to, Fees fees) {
        List<String> needed = new ArrayList<>(SECTORS);
        needed.add("SPY");
        List<LocalDate> days = commonDates(data, needed);
        Map<String, Map<LocalDate, Integer>> idx = new HashMap<>();
        for (String s : needed) idx.put(s, index(data.get(s)));
        double cash = START_USD, paid = 0;
        int orders = 0;
        Map<String, Double> shares = new LinkedHashMap<>();
        boolean rebalance = true;   // the first day of the window buys all nine
        List<LocalDate> outDates = new ArrayList<>();
        List<Double> outUsd = new ArrayList<>();
        for (int k = 0; k < days.size(); k++) {
            LocalDate d = days.get(k);
            if (d.isAfter(to)) break;
            if (d.isBefore(from)) continue;
            if (rebalance) {
                rebalance = false;
                double value = cash;
                for (Map.Entry<String, Double> e : shares.entrySet()) value += e.getValue() * open(data, idx, e.getKey(), d);
                double goal = value / SECTORS.size();
                for (String s : SECTORS) {   // sells first, so buys have the cash
                    double px = open(data, idx, s, d);
                    double diff = goal - shares.getOrDefault(s, 0.0) * px;
                    if (diff >= 0) continue;
                    double q = -diff / px, fee = fees.fee(q);
                    shares.merge(s, -q, Double::sum);
                    cash += q * px * (1 - fees.slippage()) - fee;
                    paid += fee;
                    orders++;
                }
                for (String s : SECTORS) {
                    double px = open(data, idx, s, d);
                    double diff = goal - shares.getOrDefault(s, 0.0) * px;
                    if (diff <= 0) continue;
                    double spend = Math.min(diff, cash);
                    double fee = fees.fee(spend / px);
                    double q = Math.max(0, (spend - fee) / (px * (1 + fees.slippage())));
                    if (q <= 0) continue;
                    shares.merge(s, q, Double::sum);
                    cash -= q * px * (1 + fees.slippage()) + fee;
                    paid += fee;
                    orders++;
                }
            }
            double value = cash;
            for (Map.Entry<String, Double> e : shares.entrySet()) value += e.getValue() * close(data, idx, e.getKey(), d);
            outDates.add(d);
            outUsd.add(value);
            if (k + 1 < days.size() && days.get(k + 1).getMonthValue() != d.getMonthValue()) rebalance = true;
        }
        return new Curve(fees.perShare() == 0 && fees.slippage() == 0 ? "9 sectors equal weight, no costs (info)"
                : "9 sectors equal weight, monthly, with costs", outDates,
                outUsd.stream().mapToDouble(Double::doubleValue).toArray(), paid, orders);
    }

    private static double open(Map<String, DailySeries> data, Map<String, Map<LocalDate, Integer>> idx, String s, LocalDate d) {
        return data.get(s).open()[idx.get(s).get(d)];
    }

    private static double close(Map<String, DailySeries> data, Map<String, Map<LocalDate, Integer>> idx, String s, LocalDate d) {
        return data.get(s).close()[idx.get(s).get(d)];
    }

    /** The seven registered three-year blocks of the judged period. */
    public static List<LocalDate[]> blocks() {
        List<LocalDate[]> b = new ArrayList<>();
        for (int y = 2001; y <= 2019; y += 3) b.add(new LocalDate[]{LocalDate.of(y, 1, 1), LocalDate.of(y + 2, 12, 31)});
        return b;
    }

    /** Return of a curve over a block: value at the block end over value just before it starts. */
    static double blockReturn(Curve c, LocalDate[] block) {
        double start = c.at(block[0].minusDays(1));
        return c.at(block[1]) / start - 1;
    }

    /**
     * Monthly excess return over SPY, resampled in 12-month blocks (2,000 runs, fixed seed): the 5th percentile of
     * the average yearly excess.
     */
    static double cautiousYearlyExcess(Curve strategy, Curve spy, int runs, long seed) {
        Map<String, Double> a = strategy.monthEnds(), b = spy.monthEnds();
        List<Double> excess = new ArrayList<>();
        Double pa = START_USD, pb = START_USD;
        for (String m : a.keySet()) {
            if (!b.containsKey(m)) continue;
            excess.add((a.get(m) / pa - 1) - (b.get(m) / pb - 1));
            pa = a.get(m);
            pb = b.get(m);
        }
        int n = excess.size();
        if (n < 12) return Double.NaN;
        Random rnd = new Random(seed);
        double[] means = new double[runs];
        for (int r = 0; r < runs; r++) {
            double sum = 0;
            int count = 0;
            while (count < n) {
                int start = rnd.nextInt(n - 11);
                for (int j = 0; j < 12 && count < n; j++, count++) sum += excess.get(start + j);
            }
            means[r] = 12 * sum / n;
        }
        java.util.Arrays.sort(means);
        return means[(int) Math.floor(0.05 * (runs - 1))];
    }

    /** Verdict for A1 against the four registered tests. */
    public record RotationVerdict(boolean beatsSpy, boolean beatsEqualWeight, double cautiousExcess, int blocksAhead,
                                  boolean drawdownOk) {
        public boolean pass() {
            return beatsSpy && beatsEqualWeight && cautiousExcess > 0 && blocksAhead >= 4 && drawdownOk;
        }
    }

    public static RotationVerdict judgeRotation(Curve a1, Curve spy, Curve equalWeight) {
        int ahead = 0;
        for (LocalDate[] blk : blocks()) if (blockReturn(a1, blk) > blockReturn(spy, blk)) ahead++;
        return new RotationVerdict(a1.cagr() > spy.cagr(), a1.cagr() > equalWeight.cagr(),
                cautiousYearlyExcess(a1, spy, 2000, SEED), ahead, a1.maxDrawdown() <= spy.maxDrawdown() + 0.05);
    }

    // ------------------------------------------------------------------ B: ETF mean reversion

    /** The registered dip rule (unchanged from the existing research). */
    public static SleeveRule dipRule(String symbol) {
        return SleeveRule.dip(symbol, 10, 5);
    }

    /** Result of the dip rule on one ETF over one window, in USD from 1,000. */
    public record DipResult(String symbol, Curve curve, List<Double> tradeReturns, List<LocalDate> entries,
                            Metrics metrics, Metrics buyHold, MonteCarlo.Result mc, int blocksPositive) {
        public double averageTrade() {
            return tradeReturns.isEmpty() ? 0 : tradeReturns.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        }

        public boolean pass() {
            return tradeReturns.size() >= 100 && averageTrade() > 0 && mc.p5MeanPerTrade() > 0
                    && metrics.mar() >= buyHold.mar() && blocksPositive >= 4;
        }
    }

    public static DipResult dip(DailySeries s, LocalDate from, LocalDate to, Fees fees, boolean judgedWindow) {
        int a = s.indexOnOrAfter(from), b = s.indexOnOrBefore(to);
        Costs costs = new Costs(fees.slippage(), fees.perShare(), fees.minPerOrder(), START_USD);
        DailyStrategies.Run run = DailyStrategies.sleeve(s, dipRule(s.symbol()), a, b, costs);
        double[] usd = new double[run.equity().length];
        for (int i = 0; i < usd.length; i++) usd[i] = START_USD * run.equity()[i];
        Curve c = new Curve(s.symbol() + " dip-buy", run.dates(), usd, Double.NaN, run.tradeReturns().size() * 2);
        List<MonteCarlo.Trade> mt = new ArrayList<>();
        for (int i = 0; i < run.tradeReturns().size() && i < run.entryDates().size(); i++) {
            mt.add(new MonteCarlo.Trade(run.entryDates().get(i), 100 * run.tradeReturns().get(i)));
        }
        int positive = 0;
        if (judgedWindow) for (LocalDate[] blk : blocks()) if (blockReturn(c, blk) > 0) positive++;
        return new DipResult(s.symbol(), c, run.tradeReturns(), run.entryDates(), run.metrics(),
                DailyResearch.buyHold(s, a, b), MonteCarlo.run(mt, 2000, SEED), positive);
    }

    /** B passes when SPY passes all four tests and at least 3 of the 4 ETFs have a positive average trade. */
    public static boolean judgeMeanReversion(List<DipResult> judged) {
        boolean spy = judged.stream().anyMatch(r -> r.symbol().equals("SPY") && r.pass());
        long positive = judged.stream().filter(r -> r.averageTrade() > 0).count();
        return spy && positive >= 3;
    }

    // ------------------------------------------------------------------ report

    /** True when the series has bars both near the start and at the end of [from, to]. */
    static boolean covers(DailySeries s, LocalDate from, LocalDate to) {
        return s != null && s.size() > 0 && !s.dates().get(0).isAfter(from)
                && !s.dates().get(s.size() - 1).isBefore(to.minusDays(10));
    }

    /** The whole report. {@code examinedTo} is the last date of the data. */
    public static String report(Map<String, DailySeries> data, LocalDate examinedTo, List<String> problems) {
        Fees f = Fees.REGISTERED;
        Fees free = new Fees(0, 0, 0);
        StringBuilder r = new StringBuilder();
        r.append("ETF research A + B (pre-registered 2026-12-23, commit e0aa23d; docs/STRATEGY-RESEARCH.md)\n");
        r.append("USD 1,000 start, signals on the close, trades at the next open, slippage 0.05%/side, 0.0065 USD/share\n");
        r.append("(min 0.40 per order), cash earns nothing. JUDGED on 2001-2021 (never examined); 2022+ is shown but was\n");
        r.append("examined before and is not evidence either way.\n");
        for (String s : data.keySet()) {
            DailySeries ser = data.get(s);
            r.append(String.format("  data %-4s %s .. %s (%d days)%n", s, ser.dates().get(0), ser.dates().get(ser.size() - 1), ser.size()));
        }

        boolean haveA = data.keySet().containsAll(SECTORS) && data.containsKey("SPY")
                && SECTORS.stream().allMatch(s -> covers(data.get(s), JUDGE_FROM.minusYears(1), JUDGE_TO))
                && covers(data.get("SPY"), JUDGE_FROM.minusYears(1), JUDGE_TO);
        String aVerdict = "NOT RUN (data missing)";
        if (haveA) {
            r.append("\n=== A. Sector momentum rotation (judged 2001-2021) ===\n");
            Curve spy = buyHold(data, "SPY", JUDGE_FROM, JUDGE_TO, f);
            Curve ew = equalWeight(data, JUDGE_FROM, JUDGE_TO, f);
            Curve ewFree = equalWeight(data, JUDGE_FROM, JUDGE_TO, free);
            Map<String, Curve> vs = new LinkedHashMap<>();
            for (Variant v : Variant.ALL) vs.put(v.id(), rotation(data, v, JUDGE_FROM, JUDGE_TO, f));
            for (Curve c : vs.values()) r.append("  ").append(c.line()).append('\n');
            r.append("  ").append(spy.line()).append('\n');
            r.append("  ").append(ew.line()).append('\n');
            r.append("  ").append(ewFree.line()).append('\n');
            r.append("\n  Three-year blocks (return of each; A1 vs SPY decides test 3):\n");
            r.append(String.format("  %-11s %8s %8s %8s %8s %8s%n", "block", "A1", "A2", "A3", "SPY", "EqualWt"));
            for (LocalDate[] blk : blocks()) {
                r.append(String.format("  %d-%d   %+7.1f%% %+7.1f%% %+7.1f%% %+7.1f%% %+7.1f%%%n", blk[0].getYear(), blk[1].getYear(),
                        100 * blockReturn(vs.get("A1"), blk), 100 * blockReturn(vs.get("A2"), blk),
                        100 * blockReturn(vs.get("A3"), blk), 100 * blockReturn(spy, blk), 100 * blockReturn(ew, blk)));
            }
            // Amendment 1 (docs/STRATEGY-RESEARCH.md): compared with the equal weight WITHOUT costs (stricter).
            RotationVerdict v = judgeRotation(vs.get("A1"), spy, ewFree);
            r.append("\n  A1 tests: (1) CAGR above SPY: ").append(yes(v.beatsSpy())).append(", above equal weight (no costs, amendment 1): ")
                    .append(yes(v.beatsEqualWeight()))
                    .append(String.format("%n            (2) Monte Carlo cautious yearly excess over SPY: %+.2f%% %s",
                            100 * v.cautiousExcess(), v.cautiousExcess() > 0 ? "(above zero)" : "(NOT above zero)"))
                    .append(String.format("%n            (3) ahead of SPY in %d of 7 blocks (needs 4)", v.blocksAhead()))
                    .append("\n            (4) max drawdown within 5 points of SPY's: ").append(yes(v.drawdownOk())).append('\n');
            aVerdict = v.pass() ? "PASS" : "FAIL";
            r.append("  A VERDICT: ").append(aVerdict).append(" (A2 and A3 are information only)\n");
            if (examinedTo.isAfter(EXAMINED_FROM.plusMonths(2))) {
                r.append("\n  Already-examined years 2022+ (not evidence):\n");
                for (Variant var : Variant.ALL) r.append("  ").append(rotation(data, var, EXAMINED_FROM, examinedTo, f).line()).append('\n');
                r.append("  ").append(buyHold(data, "SPY", EXAMINED_FROM, examinedTo, f).line()).append('\n');
            }
        }

        r.append("\n=== B. ETF mean reversion: RSI(2) < 10 above the 200-day average, exit above the 5-day average ===\n");
        List<DipResult> judged = new ArrayList<>();
        for (String s : MEAN_REVERSION) {
            if (!covers(data.get(s), JUDGE_FROM.minusMonths(11), JUDGE_TO)) {
                r.append(String.format("  %-4s NOT RUN: data does not cover 2001-2021%n", s));
                continue;
            }
            DipResult d = dip(data.get(s), JUDGE_FROM, JUDGE_TO, f, true);
            judged.add(d);
            r.append(String.format("  %-4s %4d trades, avg %+.2f%%/trade, end %,8.2f USD, %+5.1f%%/yr, max DD %4.1f%%, "
                            + "return/DD %.2f vs buy-hold %.2f, positive blocks %d/7, MC cautious %+.2f%%/trade -> %s%n",
                    s, d.tradeReturns().size(), 100 * d.averageTrade(), d.curve().end(), 100 * d.metrics().cagr(),
                    100 * d.metrics().maxDrawdown(), d.metrics().mar(), d.buyHold().mar(), d.blocksPositive(),
                    d.mc().p5MeanPerTrade(), d.pass() ? "passes" : "fails"));
        }
        String bVerdict = judged.stream().noneMatch(d -> d.symbol().equals("SPY")) ? "NOT RUN (data missing)" : judged.isEmpty() ? "NOT RUN (data missing)" : judgeMeanReversion(judged) ? "PASS" : "FAIL";
        r.append("  B VERDICT: ").append(bVerdict).append(" (SPY must pass all four tests; 3 of 4 ETFs need a positive average trade)\n");
        if (examinedTo.isAfter(EXAMINED_FROM)) {
            r.append("\n  Already-examined years 2022+ (not evidence):\n");
            for (String s : MEAN_REVERSION) {
                if (!covers(data.get(s), EXAMINED_FROM, examinedTo)) continue;
                DipResult d = dip(data.get(s), EXAMINED_FROM, examinedTo, f, false);
                r.append(String.format("  %-4s %4d trades, avg %+.2f%%/trade, end %,8.2f USD%n", s, d.tradeReturns().size(),
                        100 * d.averageTrade(), d.curve().end()));
            }
        }
        r.append("\nVerdicts: A ").append(aVerdict).append(", B ").append(bVerdict)
                .append(". About 80 configurations were looked at before this (experiment ledger), so a pass is evidence, not proof.\n");
        if (!problems.isEmpty()) r.append("\nProblems:\n  ").append(String.join("\n  ", problems)).append('\n');
        return r.toString();
    }

    private static String yes(boolean b) {
        return b ? "yes" : "NO";
    }
}
