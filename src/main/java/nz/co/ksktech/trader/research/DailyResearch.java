package nz.co.ksktech.trader.research;

import nz.co.ksktech.trader.research.DailyStrategies.Costs;
import nz.co.ksktech.trader.research.DailyStrategies.Run;
import nz.co.ksktech.trader.research.DailyStrategies.SleeveRule;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Daily-bar research with a locked test, following the process in docs/RESEARCH.md:
 * <ol>
 *   <li>Every choice (asset labels, the core, which sleeves pass) is made on the training years only.</li>
 *   <li>Ideas must pass gates on training: profit after costs, enough trades, profit factor, and profitable
 *       neighbouring settings (so a lucky setting is rejected).</li>
 *   <li>Only then are the chosen rules run once on the locked years, and the result is reported as it is.
 *       Nothing is re-tuned after looking at it.</li>
 * </ol>
 * Pure: give it the data and settings, get a report. Deterministic.
 */
public final class DailyResearch {

    public record Settings(LocalDate trainFrom, LocalDate trainTo, LocalDate testFrom, LocalDate testTo,
                           List<String> engines, List<String> safes, List<String> sleeveCandidates,
                           double coreWeight, double sleeveWeight, int maxSleeves, double accountUsd,
                           double slippage, double feePerShare, double minFee) {

        Costs costs(double weight) {
            return new Costs(slippage, feePerShare, minFee, accountUsd * weight);
        }
    }

    /** One sleeve idea and how it did at each gate. */
    public record Idea(SleeveRule rule, Metrics train, boolean neighboursOk, String failedGate, Metrics locked) {
    }

    public record Outcome(String report, Metrics coreTrain, Metrics coreLocked, Metrics accountTrain,
                          Metrics accountLocked, List<Idea> ideas, List<SleeveRule> chosen, String engine,
                          String safe) {
    }

    private static final int CORE_SMA = 200;
    private static final int MIN_TRADES_DIP = 15, MIN_TRADES_BREAKOUT = 6;
    private static final double MIN_PROFIT_FACTOR = 1.3;

    private final Settings cfg;

    public DailyResearch(Settings cfg) {
        this.cfg = cfg;
    }

    public Outcome run(Map<String, DailySeries> data) {
        StringBuilder r = new StringBuilder();
        r.append("Daily-bar research. Training %s to %s (all choices made here). Locked test %s to %s (run once).%n"
                .formatted(cfg.trainFrom(), cfg.trainTo(), cfg.testFrom(), cfg.testTo()));
        r.append("Costs: %.2f%% slippage per side plus IBKR fees (USD %.4f/share, min USD %.2f), account USD %.0f.%n%n"
                .formatted(100 * cfg.slippage(), cfg.feePerShare(), cfg.minFee(), cfg.accountUsd()));

        // ---- 1. The core: engine with the biggest trend gap, safe asset that did best on its downtrend days.
        String engine = null;
        double bestGap = Double.NEGATIVE_INFINITY;
        r.append("=== 1. Core: which fund to hold in uptrends (training years) ===\n");
        for (String e : cfg.engines()) {
            DailySeries s = data.get(e);
            if (s == null) continue;
            double gap = trendGap(s);
            r.append("  %-5s trend gap %+.3f%% per day (above vs below its 200-day average)%n".formatted(e, 100 * gap));
            if (gap > bestGap) {
                bestGap = gap;
                engine = e;
            }
        }
        if (engine == null) throw new IllegalStateException("no engine candidate has data");
        DailySeries eng = data.get(engine);
        String safe = null;
        double bestSafe = 0;   // cash earns 0 here: a safe asset must beat it
        r.append("Safe asset: average daily return on %s's downtrend days, and correlation with %s%n"
                .formatted(engine, engine));
        for (String c : cfg.safes()) {
            DailySeries s = data.get(c);
            if (s == null) continue;
            double[] st = downtrendStats(eng, s);
            boolean ok = st[1] < 0.5;
            r.append("  %-5s %+.3f%%/day, correlation %+.2f%s%n".formatted(c, 100 * st[0], st[1],
                    ok ? "" : " (moves with the engine: not eligible)"));
            if (ok && st[0] > bestSafe) {
                bestSafe = st[0];
                safe = c;
            }
        }
        r.append("Core rule: hold %s above its 200-day average, otherwise %s.%n".formatted(engine,
                safe == null ? "cash" : safe));
        DailySeries safeSeries = safe == null ? null : data.get(safe);
        int trFrom = eng.indexOnOrAfter(cfg.trainFrom()), trTo = eng.indexOnOrBefore(cfg.trainTo());
        int teFrom = eng.indexOnOrAfter(cfg.testFrom()), teTo = eng.indexOnOrBefore(cfg.testTo());
        Costs coreCosts = cfg.costs(cfg.coreWeight());
        Metrics coreTrain = DailyStrategies.trendSwitch(eng, safeSeries, CORE_SMA, trFrom, trTo, coreCosts).metrics();
        r.append("  training:   ").append(coreTrain.line()).append('\n');
        boolean coreNeighbours = true;
        for (int n : new int[]{100, 150, 250}) {
            Metrics m = DailyStrategies.trendSwitch(eng, safeSeries, n, trFrom, trTo, coreCosts).metrics();
            r.append("  neighbour %3d-day: %s%n".formatted(n, m.line()));
            coreNeighbours &= m.totalReturn() > 0;
        }
        r.append(coreNeighbours ? "  Neighbours all profitable: the 200-day choice is not a lucky spike.\n"
                : "  WARNING: a neighbouring setting lost money on training; the core may be fragile.\n");

        // ---- 2. Sleeves: label assets on training, test only ideas that fit, then the gates.
        r.append("\n=== 2. Sleeve ideas (training years only) ===\n");
        List<Idea> ideas = new ArrayList<>();
        Costs sleeveCosts = cfg.costs(cfg.sleeveWeight());
        for (String sym : cfg.sleeveCandidates()) {
            DailySeries s = data.get(sym);
            if (s == null) continue;
            int a = s.indexOnOrAfter(cfg.trainFrom()), b = s.indexOnOrBefore(cfg.trainTo());
            if (b - a < 200) continue;
            boolean snaps = label(s, a, b, true), runs = label(s, a, b, false);
            List<SleeveRule> rules = new ArrayList<>();
            if (snaps) rules.add(SleeveRule.dip(sym, 10, 5));
            if (runs) rules.add(SleeveRule.breakout(sym, 50));
            for (SleeveRule rule : rules) ideas.add(gate(rule, s, a, b, sleeveCosts));
        }
        long fit = ideas.size(), profitable = ideas.stream().filter(i -> i.train().totalReturn() > 0).count();
        long enough = ideas.stream().filter(i -> i.train().totalReturn() > 0 && (i.failedGate() == null
                || !i.failedGate().startsWith("too few"))).count();
        long passed = ideas.stream().filter(i -> i.failedGate() == null).count();
        r.append(("Ideas that fit their asset: %d | made money after costs: %d | also enough trades: %d | passed all "
                + "gates (incl. profit factor >= %.1f and neighbours): %d%n").formatted(fit, profitable, enough,
                MIN_PROFIT_FACTOR, passed));
        for (Idea i : ideas) {
            r.append("  %-62s %s%n      training: %s%n".formatted(i.rule().name(),
                    i.failedGate() == null ? "PASSED" : "failed: " + i.failedGate(), i.train().line()));
        }

        // ---- 3. Choose sleeves on training only: best return/drawdown, one per symbol.
        List<Idea> passers = new ArrayList<>(ideas.stream().filter(i -> i.failedGate() == null).toList());
        passers.sort(Comparator.comparingDouble((Idea i) -> i.train().mar()).reversed());
        List<SleeveRule> chosen = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Idea i : passers) {
            if (chosen.size() >= cfg.maxSleeves()) break;
            if (used.add(i.rule().symbol())) chosen.add(i.rule());
        }

        // ---- 4. The locked test, once. Report as it is.
        r.append("\n=== 3. Locked test (%s to %s): run once, nothing changed after ===%n".formatted(cfg.testFrom(),
                cfg.testTo()));
        Run coreLockedRun = DailyStrategies.trendSwitch(eng, safeSeries, CORE_SMA, teFrom, teTo, coreCosts);
        Metrics coreLocked = coreLockedRun.metrics();
        r.append("  Core alone:      ").append(coreLocked.line()).append('\n');
        List<Idea> withLocked = new ArrayList<>();
        Map<SleeveRule, Run> sleeveTrainRuns = new LinkedHashMap<>(), sleeveLockedRuns = new LinkedHashMap<>();
        for (Idea i : ideas) {
            DailySeries s = data.get(i.rule().symbol());
            Run lockedRun = DailyStrategies.sleeve(s, i.rule(), s.indexOnOrAfter(cfg.testFrom()),
                    s.indexOnOrBefore(cfg.testTo()), sleeveCosts);
            withLocked.add(new Idea(i.rule(), i.train(), i.neighboursOk(), i.failedGate(), lockedRun.metrics()));
            if (chosen.contains(i.rule())) {
                sleeveLockedRuns.put(i.rule(), lockedRun);
                sleeveTrainRuns.put(i.rule(), DailyStrategies.sleeve(s, i.rule(), s.indexOnOrAfter(cfg.trainFrom()),
                        s.indexOnOrBefore(cfg.trainTo()), sleeveCosts));
            }
        }
        for (SleeveRule c : chosen) {
            r.append("  Sleeve %-55s %s%n".formatted(c.name(), sleeveLockedRuns.get(c).metrics().line()));
        }
        if (chosen.isEmpty()) r.append("  No sleeve passed the training gates, so the account is the core alone.\n");

        Run coreTrainRun = DailyStrategies.trendSwitch(eng, safeSeries, CORE_SMA, trFrom, trTo, coreCosts);
        Metrics accountTrain = combine(coreTrainRun, new ArrayList<>(sleeveTrainRuns.values()));
        Metrics accountLocked = combine(coreLockedRun, new ArrayList<>(sleeveLockedRuns.values()));
        r.append("\n=== 4. The account: %.0f%% core + %d sleeve(s) at %.0f%% each, no borrowing ===%n".formatted(
                100 * cfg.coreWeight(), chosen.size(), 100 * cfg.sleeveWeight()));
        r.append("  training: ").append(accountTrain.line()).append('\n');
        r.append("  LOCKED:   ").append(accountLocked.line()).append('\n');
        r.append("\nBenchmarks, buy and hold:\n");
        for (String b : List.of("SPY", "QQQ")) {
            DailySeries s = data.get(b);
            if (s == null) continue;
            r.append("  %-4s training: %s%n       locked:   %s%n".formatted(b,
                    buyHold(s, s.indexOnOrAfter(cfg.trainFrom()), s.indexOnOrBefore(cfg.trainTo())).line(),
                    buyHold(s, s.indexOnOrAfter(cfg.testFrom()), s.indexOnOrBefore(cfg.testTo())).line()));
        }
        r.append("""

                How to read this: judge by "return/drawdown" in the LOCKED rows. The locked years were never used for any
                choice, so they are the closest thing to live trading a backtest can give. If the locked result is poor,
                the honest answer is "no": go back to new ideas, do not adjust these rules and re-run the locked test.
                Then paper trade for weeks before any real money.
                """);
        return new Outcome(r.toString(), coreTrain, coreLocked, accountTrain, accountLocked, withLocked, chosen,
                engine, safe == null ? "CASH" : safe);
    }

    private Idea gate(SleeveRule rule, DailySeries s, int a, int b, Costs costs) {
        Metrics m = DailyStrategies.sleeve(s, rule, a, b, costs).metrics();
        int minTrades = rule.kind() == DailyStrategies.Kind.DIP ? MIN_TRADES_DIP : MIN_TRADES_BREAKOUT;
        boolean neighbours = rule.neighbours().stream()
                .allMatch(n -> DailyStrategies.sleeve(s, n, a, b, costs).metrics().totalReturn() > 0);
        String failed = m.totalReturn() <= 0 ? "profit after costs"
                : m.trades() < minTrades ? "too few trades (%d < %d)".formatted(m.trades(), minTrades)
                : m.profitFactor() < MIN_PROFIT_FACTOR ? "profit factor %.2f < %.1f".formatted(m.profitFactor(),
                MIN_PROFIT_FACTOR)
                : !neighbours ? "neighbouring settings lose money (likely luck)" : null;
        return new Idea(rule, m, neighbours, failed, null);
    }

    /** Mean next-day return when above the 200-day average minus when below, on training days. */
    double trendGap(DailySeries s) {
        int a = Math.max(s.indexOnOrAfter(cfg.trainFrom()), 200), b = s.indexOnOrBefore(cfg.trainTo());
        double up = 0, down = 0;
        int nu = 0, nd = 0;
        for (int i = a; i < b; i++) {
            double ret = s.close()[i + 1] / s.close()[i] - 1;
            if (s.close()[i] > s.sma(200, i)) {
                up += ret;
                nu++;
            } else {
                down += ret;
                nd++;
            }
        }
        return (nu == 0 ? 0 : up / nu) - (nd == 0 ? 0 : down / nd);
    }

    /** {mean return of s on the engine's downtrend days, correlation of daily returns} over training. */
    double[] downtrendStats(DailySeries engine, DailySeries s) {
        Map<LocalDate, Integer> si = new LinkedHashMap<>();
        for (int k = 0; k < s.size(); k++) si.put(s.dates().get(k), k);
        int a = Math.max(engine.indexOnOrAfter(cfg.trainFrom()), 200), b = engine.indexOnOrBefore(cfg.trainTo());
        double sum = 0;
        int n = 0;
        List<double[]> pairs = new ArrayList<>();
        for (int i = a; i < b; i++) {
            Integer k = si.get(engine.dates().get(i + 1)), k0 = si.get(engine.dates().get(i));
            if (k == null || k0 == null) continue;
            double rs = s.close()[k] / s.close()[k0] - 1, re = engine.close()[i + 1] / engine.close()[i] - 1;
            pairs.add(new double[]{re, rs});
            if (engine.close()[i] <= engine.sma(200, i)) {
                sum += rs;
                n++;
            }
        }
        return new double[]{n == 0 ? 0 : sum / n, correlation(pairs)};
    }

    /**
     * Asset study on training days. snapBack: after RSI(2) < 10 above the 200-day average, are the next 5 days
     * better than a normal 5 days (at least 12 cases)? Otherwise "keeps going": after a 50-day closing high above
     * the 200-day average, are the next 20 days better than normal (at least 6 cases)?
     */
    boolean label(DailySeries s, int a, int b, boolean snapBack) {
        int fwd = snapBack ? 5 : 20, minEvents = snapBack ? 12 : 6;
        double[] rsi = s.rsi(2);
        double normal = 0, event = 0;
        int nn = 0, ne = 0;
        for (int i = Math.max(a, 200); i + fwd <= b; i++) {
            double ret = s.close()[i + fwd] / s.close()[i] - 1;
            normal += ret;
            nn++;
            boolean up = s.close()[i] > s.sma(200, i);
            boolean ev = snapBack ? up && rsi[i] < 10 : up && s.close()[i] >= s.highestClose(50, i);
            if (ev) {
                event += ret;
                ne++;
            }
        }
        return ne >= minEvents && nn > 0 && event / ne > normal / nn;
    }

    static double correlation(List<double[]> p) {
        int n = p.size();
        if (n < 3) return 0;
        double mx = 0, my = 0;
        for (double[] x : p) {
            mx += x[0];
            my += x[1];
        }
        mx /= n;
        my /= n;
        double sxy = 0, sxx = 0, syy = 0;
        for (double[] x : p) {
            sxy += (x[0] - mx) * (x[1] - my);
            sxx += (x[0] - mx) * (x[0] - mx);
            syy += (x[1] - my) * (x[1] - my);
        }
        return sxx == 0 || syy == 0 ? 0 : sxy / Math.sqrt(sxx * syy);
    }

    /** Fixed weights, rebalanced daily (an approximation): core plus each sleeve slot, idle slots earn nothing. */
    Metrics combine(Run core, List<Run> sleeves) {
        List<Map<LocalDate, Double>> sr = sleeves.stream().map(Run::dailyReturns).toList();
        int n = core.equity().length;
        double[] eq = new double[n];
        eq[0] = 1;
        List<Double> trades = new ArrayList<>(core.tradeReturns());
        for (Run s : sleeves) trades.addAll(s.tradeReturns());
        for (int k = 1; k < n; k++) {
            LocalDate d = core.dates().get(k);
            double ret = cfg.coreWeight() * (core.equity()[k] / core.equity()[k - 1] - 1);
            for (Map<LocalDate, Double> m : sr) ret += cfg.sleeveWeight() * m.getOrDefault(d, 0.0);
            eq[k] = eq[k - 1] * (1 + ret);
        }
        return Metrics.of(eq, trades);
    }

    static Metrics buyHold(DailySeries s, int a, int b) {
        double[] eq = new double[b - a + 1];
        for (int i = a; i <= b; i++) eq[i - a] = s.close()[i] / s.open()[a];
        return Metrics.of(eq, List.of(eq[eq.length - 1] - 1));
    }

    /**
     * Look-ahead guard: recompute the entry days of a rule on data cut off at random days. Entries up to each
     * cut-off must be identical, otherwise the rule used bars from the future. Returns the cut-offs that failed.
     */
    public static List<LocalDate> lookAheadFailures(DailySeries s, SleeveRule rule, int from, int to, int checks,
                                                    long seed, Costs costs) {
        List<LocalDate> full = DailyStrategies.sleeve(s, rule, from, to, costs).entryDates();
        Random rnd = new Random(seed);
        List<LocalDate> failures = new ArrayList<>();
        for (int c = 0; c < checks; c++) {
            int cut = from + 1 + rnd.nextInt(Math.max(1, to - from - 1));
            LocalDate cutDate = s.dates().get(cut);
            List<LocalDate> partial = DailyStrategies.sleeve(s.upTo(cut), rule, from, cut, costs).entryDates();
            List<LocalDate> expected = full.stream().filter(d -> !d.isAfter(cutDate)).toList();
            if (!partial.equals(expected)) failures.add(cutDate);
        }
        return failures;
    }
}
