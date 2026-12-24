package nz.co.ksktech.tigertrader;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure: the paper-to-live pass/fail gates for one strategy, computed from its trades.csv (docs/TIGER-TRADER.md,
 * "Scorecard"). Every number uses a <b>stressed</b> P&L: each closed spread pays an extra
 * {@code stressPerLegShare} on each of its four orders (2 legs in, 2 out), because paper fills are kinder than
 * real ones. Drawdown is measured on closed trades against the capital you would really trade, not the demo
 * account's USD 1M.
 * <p>
 * <b>Accounting 2</b> (24 Dec 2026, from an external review): only spreads that really opened and closed count towards
 * the minimum number, and the extra cost is charged per order that really traded. An abandoned entry (the long put was
 * bought and sold back, the short one never filled) is not a spread, but its loss, fees and extra cost stay in every
 * money figure. {@link Accounting#V1} is kept, and shown next to it whenever the two differ. The gates are the same.
 * <p>
 * Passing every gate does not switch anything on: going live always needs the owner, in chat.
 */
public final class Scorecard {

    /** The bar a strategy must clear. */
    public record Gates(String name, int minTrades, int minWeeks, int minSessions, double minProfitFactor,
                        double maxDrawdownPct) {

        /** 30-45 day spreads: at least 30 closed spreads over 12 weeks, PF >= 1.35, drawdown <= 8%. */
        public static Gates monthly() {
            return new Gates("Monthly spreads (30-45 days)", 30, 12, 0, 1.35, 8.0);
        }

        /** Same-day spreads: at least 60 spreads on 60 different days, PF >= 1.30, drawdown <= 6%. */
        public static Gates sameDay() {
            return new Gates("Same-day spreads", 60, 0, 60, 1.30, 6.0);
        }
    }

    public enum Verdict { NOT_ENOUGH_DATA, HOLD_OR_RETIRE, ALL_GATES_PASSED }

    public record Result(Verdict verdict, int trades, int sessions, long weeks, double netPnl, double stressedPnl,
                         double profitFactor, double expectancy /* NaN without a completed spread */, double maxDrawdownUsd, double maxDrawdownPct,
                         List<String> failed, int olderRules, LocalDate firstClose, MonteCarlo.Result mc,
                         Entries entries, String text) {
        Result withText(String t) {
            return new Result(verdict, trades, sessions, weeks, netPnl, stressedPnl, profitFactor, expectancy, maxDrawdownUsd,
                    maxDrawdownPct, failed, olderRules, firstClose, mc, entries, t);
        }
    }

    /** How rows of trades.csv are counted. */
    public enum Accounting {
        /** Until 24 Dec 2026: every row is a spread and pays the extra cost on four orders. */ V1,
        /** Only completed spreads count; the extra cost is per executed order. */ V2
    }

    /** Entries under these rules, from entries.csv. {@code tried} is 0 when nothing was recorded. */
    public record Entries(int tried, int opened, int completed, int abandoned, double abandonedNet, double abandonedStressed) {
        /** Share of tried entries that became an open spread, in percent. */
        public double openedPct() {
            return tried == 0 ? 0 : 100.0 * opened / tried;
        }

        String text() {
            return (tried == 0 ? "entries: tries not recorded" : String.format("entries: %d tried, %d opened (%.0f%%)", tried, opened, openedPct()))
                    + String.format(", %d completed, %d abandoned", completed, abandoned)
                    + (abandoned == 0 ? "" : String.format(" (cost %s, stressed %s: included in every figure below)",
                    Trader.money(Prices.round(abandonedNet)), Trader.money(Prices.round(abandonedStressed))));
        }
    }

    private Scorecard() {
    }

    /** Orders that really traded in a trades.csv row: a put left to expire was never sold, so it has no closing order. */
    static int executedOrders(String[] f) {
        int n = 1;                                    // the long put bought
        if (!f[7].isBlank()) n++;                     // the short put sold
        if (!f[8].isBlank()) n++;                     // and bought back
        if (!f[9].isBlank() && Double.parseDouble(f[9]) > 0) n++;   // the long put sold
        return n;
    }

    /** The short put was never sold: an entry given up, not a spread. */
    static boolean abandoned(String[] f) {
        return f[7].isBlank();
    }

    /** Accounting 2, without entry records. */
    public static Result compute(Gates g, List<String> rows, LocalDate today, double capitalUsd,
                                 double stressPerLegShare, String rulesVersion) {
        return compute(g, rows, List.of(), today, capitalUsd, stressPerLegShare, rulesVersion);
    }

    /** Accounting 2, and a line with accounting 1 when that would say something else. */
    public static Result compute(Gates g, List<String> rows, List<String> entryRows, LocalDate today, double capitalUsd,
                                 double stressPerLegShare, String rulesVersion) {
        Result now = compute(g, rows, entryRows, today, capitalUsd, stressPerLegShare, rulesVersion, Accounting.V2);
        Result old = compute(g, rows, entryRows, today, capitalUsd, stressPerLegShare, rulesVersion, Accounting.V1);
        if (old.trades() == now.trades() && Math.abs(old.stressedPnl() - now.stressedPnl()) < 0.005) return now;
        String line = String.format("%n  old accounting (before 24 Dec 2026), for comparison: %d spreads, stressed %s, %s", old.trades(),
                Trader.money(old.stressedPnl()), old.verdict().name().toLowerCase().replace('_', ' '));
        return now.withText(now.text() + line);
    }

    /**
     * @param entryRows         entries.csv lines (header allowed); only for the entries line, never for a gate
     * @param rows              trades.csv lines (header allowed): closed_on is column 0, qty column 5, pnl column 12
     * @param capitalUsd        the money you would trade this strategy with for real
     * @param stressPerLegShare extra cost per option share per order (0.03 = USD 3 per contract per order)
     * @param rulesVersion      only trades made under these rules count ({@link RulesVersion}); null counts all
     */
    static Result compute(Gates g, List<String> rows, List<String> entryRows, LocalDate today, double capitalUsd,
                          double stressPerLegShare, String rulesVersion, Accounting accounting) {
        boolean v2 = accounting == Accounting.V2;
        List<Double> pnls = new ArrayList<>();
        List<MonteCarlo.Trade> dated = new ArrayList<>();
        Set<LocalDate> days = new HashSet<>();
        LocalDate first = null;
        double net = 0;
        int older = 0, completed = 0, given = 0;
        double givenNet = 0, givenStressed = 0;
        java.util.Map<String, double[]> byExit = new java.util.TreeMap<>();   // reason -> count, net
        List<String> inOrder = rows.stream().filter(l -> !l.startsWith("closed_on") && l.split(",", -1).length >= 13)
                .sorted(java.util.Comparator.comparing((String l) -> l.substring(0, 10))).toList();   // a spread can be booked days later
        for (String line : inOrder) {
            String[] f = line.split(",", -1);
            if (f.length < 13 || f[0].equals("closed_on")) continue;
            if (rulesVersion != null && !(f.length > 14 && f[14].equals(rulesVersion))) {
                older++;
                continue;
            }
            LocalDate d = LocalDate.parse(f[0]);
            int qty = Integer.parseInt(f[5]);
            double pnl = Double.parseDouble(f[12]);
            net += pnl;
            double[] e = byExit.computeIfAbsent(f.length > 13 && !f[13].isBlank() ? f[13] : "no reason", k -> new double[2]);
            e[0]++;
            e[1] += pnl;
            double stressed = pnl - (v2 ? executedOrders(f) : 4) * stressPerLegShare * 100 * qty;
            pnls.add(stressed);
            dated.add(new MonteCarlo.Trade(d, stressed));
            if (abandoned(f)) {
                given++;
                givenNet += pnl;
                givenStressed += stressed;
                if (v2) continue;   // its money is in; it is not a spread, a day or the start of the clock
            } else {
                completed++;
            }
            days.add(d);
            if (first == null || d.isBefore(first)) first = d;
        }
        int n = v2 ? completed : pnls.size();
        int tried = 0, opened = 0;
        for (String line : entryRows) {
            String[] f = line.split(",", -1);
            if (f.length < 8 || f[0].equals("day") || (rulesVersion != null && !f[7].equals(rulesVersion))) continue;
            if (f[2].equals(StateStore.TRIED)) tried++;
            if (f[2].equals(StateStore.OPENED)) opened++;
        }
        Entries entries = new Entries(tried, opened, completed, given, givenNet, givenStressed);
        long weeks = first == null ? 0 : ChronoUnit.WEEKS.between(first, today);
        double wins = 0, losses = 0, sum = 0, equity = 0, peak = 0, dd = 0;
        for (double p : pnls) {
            sum += p;
            if (p > 0) wins += p; else losses -= p;
            equity += p;
            peak = Math.max(peak, equity);
            dd = Math.max(dd, peak - equity);
        }
        double pf = losses == 0 ? (wins > 0 ? Double.POSITIVE_INFINITY : 0) : wins / losses;
        double expectancy = n == 0 ? Double.NaN : sum / n;   // costs of abandoned entries are carried by the completed spreads
        double ddPct = capitalUsd <= 0 ? 0 : dd / capitalUsd * 100;

        List<String> missing = new ArrayList<>();
        if (n < g.minTrades()) missing.add(n + "/" + g.minTrades() + " spreads");
        if (weeks < g.minWeeks()) missing.add(weeks + "/" + g.minWeeks() + " weeks");
        if (days.size() < g.minSessions()) missing.add(days.size() + "/" + g.minSessions() + " days");

        List<String> failed = new ArrayList<>();
        if (n > 0 && expectancy <= 0) failed.add("expectancy not above 0");
        if (!pnls.isEmpty() && pf < g.minProfitFactor()) failed.add(String.format("profit factor below %.2f", g.minProfitFactor()));
        if (ddPct > g.maxDrawdownPct()) failed.add(String.format("drawdown above %.0f%%", g.maxDrawdownPct()));

        // Monte Carlo on the stressed P&L (weeks resampled): the cautious end must be above zero too
        MonteCarlo.Result mc = MonteCarlo.run(dated, 2000, 20261223L);
        if (n >= 10 && missing.isEmpty() && !mc.cautiousEdgePositive()) {
            failed.add("cautious (Monte Carlo 5%) average not above 0");
        }
        Verdict v = !missing.isEmpty() ? Verdict.NOT_ENOUGH_DATA
                : failed.isEmpty() ? Verdict.ALL_GATES_PASSED : Verdict.HOLD_OR_RETIRE;
        StringBuilder sb = new StringBuilder(g.name()).append(rulesVersion == null ? "" : " (rules " + rulesVersion + ")").append(v2 ? " [accounting 2]" : "")
                .append(": ");
        sb.append(switch (v) {
            case NOT_ENOUGH_DATA -> "NOT ENOUGH DATA (" + String.join(", ", missing) + ")";
            case HOLD_OR_RETIRE -> "HOLD IN PAPER / RETIRE (" + String.join(", ", failed) + ")";
            case ALL_GATES_PASSED -> "ALL GATES PASSED (live still needs your OK, at minimum size)";
        });
        if (tried > 0 || given > 0) sb.append("\n  ").append(entries.text());
        if (!pnls.isEmpty()) {
            sb.append(String.format("%n  %d spreads, net %s, stressed %s; expectancy per completed spread %s (> 0 needed)",
                    n, Trader.money(Prices.round(net)), Trader.money(Prices.round(sum)),
                    n == 0 ? "N/A" : Trader.money(Prices.round(expectancy))));
            sb.append(String.format("%n  profit factor %s (>= %.2f needed); worst drop USD %.0f = %.1f%% of USD %.0f (<= %.0f%%)",
                    Double.isInfinite(pf) ? "n/a (no losses yet)" : String.format("%.2f", pf), g.minProfitFactor(),
                    dd, ddPct, capitalUsd, g.maxDrawdownPct()));
            sb.append("\n  by exit (net): ").append(String.join(", ", byExit.entrySet().stream()
                    .map(x -> x.getKey() + " " + (int) x.getValue()[0] + " (" + Trader.money(Prices.round(x.getValue()[1])) + ")").toList()));
            if (n >= 10) sb.append("\n  ").append(mc.describe("USD "))
                    .append(String.format(". It averages over all %d journal rows, abandoned entries included; the expectancy above divides by "
                            + "the %d completed spreads", pnls.size(), n));
            if (v == Verdict.NOT_ENOUGH_DATA && !failed.isEmpty()) {
                sb.append("\n  failing so far: ").append(String.join(", ", failed));
            }
        }
        if (older > 0) sb.append(String.format("%n  %d earlier trade%s under other rules not counted", older, older == 1 ? "" : "s"));
        return new Result(v, n, days.size(), weeks, Prices.round(net), Prices.round(sum), pf, n == 0 ? Double.NaN : Prices.round(expectancy),
                Prices.round(dd), Prices.round(ddPct), failed, older, first, mc, entries, sb.toString());
    }

    /**
     * "Would just holding SPY have done better?" over the same days: SPY's closes from the first counted trade to
     * now, against the stressed P&L on the capital. Empty when there is nothing to compare yet.
     */
    public static String holdSpyLine(Result r, double capitalUsd, List<Double> spyCloses) {
        if (r.trades() == 0 || r.firstClose() == null || spyCloses.size() < 2 || capitalUsd <= 0) return "";
        double hold = (spyCloses.getLast() / spyCloses.getFirst() - 1) * 100;
        double strat = r.stressedPnl() / capitalUsd * 100;
        return String.format("  Just holding SPY since %s: about %+.1f%%; this strategy (stressed): %+.1f%% (%s)",
                r.firstClose(), hold, strat, strat > hold ? "beat holding" : "did NOT beat holding");
    }
}
