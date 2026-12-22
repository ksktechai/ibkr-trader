package nz.co.ksktech.tigertrader;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;
import java.util.function.Function;

/**
 * The whole strategy and its limits in one place. Defaults are the plan agreed with the owner on 22 Dec 2026:
 * one put credit spread at a time per symbol (SPY, QQQ, IWM since 22 Dec), sell about a 30-delta put 30-45 days out, buy the put 5 dollars lower, only
 * when SPY is above its 20-day average; take profit at 50% of the credit, stop at a loss of 2x the credit, close
 * 21 days before expiry.
 *
 * @param underlying       the symbol these rules trade (pinned to SPY, QQQ or IWM; US options in USD)
 * @param minDays          shortest expiry allowed, in calendar days
 * @param maxDays          longest expiry allowed
 * @param targetDays       among allowed expiries, the one nearest to this is used
 * @param targetDelta      the short put's delta, as a positive number (0.30 = 30 delta)
 * @param width            strike distance between the short and the long put, in dollars
 * @param minCredit        smallest credit (per share) worth taking for the spread, at mid prices
 * @param maxLossUsd       hard cap: (width - credit) x 100 x contracts may never exceed this
 * @param contracts        spreads per trade; fixed at 1 for paper
 * @param maxLegSpread     a leg whose ask - bid is wider than this is not traded (bad quotes)
 * @param takeProfit       close when the spread can be bought back for this fraction of the credit or less (0.5)
 * @param stopMultiple     close when the loss reaches this multiple of the credit (2.0)
 * @param exitDays         close when this many calendar days or fewer remain to expiry (21)
 * @param smaDays          trend filter: SPY must be above its average close over this many days
 * @param weeklyLossUsd    no new spread once this week's closed trades have lost this much
 * @param entryFrom        earliest New York time for a new spread
 * @param entryUntil       latest New York time for a new spread
 * @param checkFrom        first New York time exits are checked
 * @param checkUntil       last New York time exits are checked (options trade until 16:00)
 * @param pauseFrom        first day of a pause in NEW spreads (e.g. travel), or null; exits keep working
 * @param pauseUntil       last day of that pause (inclusive), or null
 */
public record Rules(String underlying, int minDays, int maxDays, int targetDays, double targetDelta, double width,
                    double minCredit, double maxLossUsd, int contracts, double maxLegSpread, double takeProfit,
                    double stopMultiple, int exitDays, int smaDays, double weeklyLossUsd, LocalTime entryFrom,
                    LocalTime entryUntil, LocalTime checkFrom, LocalTime checkUntil, LocalDate pauseFrom,
                    LocalDate pauseUntil) {

    public Rules {
        if (contracts != 1) throw new IllegalArgumentException("contracts must be 1 on paper for now");
        if (width <= 0 || minCredit <= 0 || minCredit >= width) throw new IllegalArgumentException("bad width/credit");
        if (maxLossUsd <= 0 || weeklyLossUsd <= 0) throw new IllegalArgumentException("loss limits must be > 0");
        if (minDays <= exitDays) throw new IllegalArgumentException("minDays must be above exitDays");
        if (!underlying.matches(ALLOWED)) throw new IllegalArgumentException("only SPY, QQQ or IWM: " + underlying);
        if ((pauseFrom == null) != (pauseUntil == null) || (pauseFrom != null && pauseUntil.isBefore(pauseFrom))) {
            throw new IllegalArgumentException("pause needs a from and an until date, in order");
        }
    }

    /** Index ETFs only: no earnings dates, deep option markets. Single stocks need an earnings filter first. */
    public static final String ALLOWED = "SPY|QQQ|IWM";

    /** Default spread width per symbol, in dollars (IWM is cheaper, so narrower). */
    static final java.util.Map<String, Double> DEFAULT_WIDTHS = java.util.Map.of("SPY", 5.0, "QQQ", 5.0, "IWM", 3.0);

    /**
     * The same rules for another symbol: its own width, and the minimum credit scaled to keep the same share of the
     * width (1.00 on a 5-wide spread = 20%).
     */
    public Rules forSymbol(String symbol, double symbolWidth) {
        double credit = Prices.round(minCredit * symbolWidth / width);
        return new Rules(symbol, minDays, maxDays, targetDays, targetDelta, symbolWidth, credit, maxLossUsd, contracts,
                maxLegSpread, takeProfit, stopMultiple, exitDays, smaDays, weeklyLossUsd, entryFrom, entryUntil,
                checkFrom, checkUntil, pauseFrom, pauseUntil);
    }

    /**
     * One set of rules per traded symbol, from TIGER_TRADER_UNDERLYINGS (default SPY) and TIGER_TRADER_WIDTHS
     * (e.g. "SPY:5,QQQ:5,IWM:3"; defaults per symbol otherwise).
     */
    public static java.util.List<Rules> perSymbol(Map<String, String> env) {
        Rules base = fromEnv(env);
        java.util.Map<String, Double> widths = new java.util.HashMap<>(DEFAULT_WIDTHS);
        String w = env.getOrDefault("TIGER_TRADER_WIDTHS", "").trim();
        if (!w.isEmpty()) {
            for (String part : w.split(",")) {
                String[] kv = part.trim().split(":");
                if (kv.length != 2) throw new IllegalArgumentException("TIGER_TRADER_WIDTHS must look like SPY:5,QQQ:5,IWM:3");
                widths.put(kv[0].trim().toUpperCase(), Double.parseDouble(kv[1].trim()));
            }
        }
        String list = env.getOrDefault("TIGER_TRADER_UNDERLYINGS", "").trim();
        if (list.isEmpty()) list = base.underlying();
        java.util.List<Rules> out = new java.util.ArrayList<>();
        for (String sym : list.split(",")) {
            String u = sym.trim().toUpperCase();
            if (u.isEmpty() || out.stream().anyMatch(r -> r.underlying().equals(u))) continue;
            Double width = widths.get(u);
            if (width == null) throw new IllegalArgumentException("no spread width for " + u + " (TIGER_TRADER_WIDTHS)");
            out.add(base.forSymbol(u, width));
        }
        return out;
    }

    /** No new spread on this day (exits still run). */
    public boolean paused(LocalDate day) {
        return pauseFrom != null && !day.isBefore(pauseFrom) && !day.isAfter(pauseUntil);
    }

    public static Rules defaults() {
        return new Rules("SPY", 30, 45, 38, 0.30, 5.0, 1.00, 500, 1, 0.30, 0.50, 2.0, 21, 20, 500,
                LocalTime.of(10, 0), LocalTime.of(15, 0), LocalTime.of(9, 45), LocalTime.of(15, 50), null, null);
    }

    /** Defaults overridden by TIGER_TRADER_* environment variables (see docs/TIGER-TRADER.md). */
    public static Rules fromEnv(Map<String, String> env) {
        Rules d = defaults();
        Function<String, String> e = k -> env.getOrDefault("TIGER_TRADER_" + k, "").trim();
        return new Rules(
                or(e.apply("UNDERLYING"), d.underlying),
                intOr(e.apply("MIN_DAYS"), d.minDays), intOr(e.apply("MAX_DAYS"), d.maxDays),
                intOr(e.apply("TARGET_DAYS"), d.targetDays), dblOr(e.apply("TARGET_DELTA"), d.targetDelta),
                dblOr(e.apply("WIDTH"), d.width), dblOr(e.apply("MIN_CREDIT"), d.minCredit),
                dblOr(e.apply("MAX_LOSS_USD"), d.maxLossUsd), d.contracts, d.maxLegSpread,
                dblOr(e.apply("TAKE_PROFIT"), d.takeProfit), dblOr(e.apply("STOP_MULTIPLE"), d.stopMultiple),
                intOr(e.apply("EXIT_DAYS"), d.exitDays), d.smaDays,
                dblOr(e.apply("WEEKLY_LOSS_USD"), d.weeklyLossUsd),
                d.entryFrom, d.entryUntil, d.checkFrom, d.checkUntil,
                pause(e.apply("PAUSE_ENTRIES"), 0), pause(e.apply("PAUSE_ENTRIES"), 1));
    }

    /** "2027-01-02..2027-01-08" -> from / until; empty -> null. */
    private static LocalDate pause(String v, int part) {
        if (v.isEmpty()) return null;
        String[] f = v.split("\\.\\.");
        if (f.length != 2) throw new IllegalArgumentException("TIGER_TRADER_PAUSE_ENTRIES must look like 2027-01-02..2027-01-08");
        return LocalDate.parse(f[part].trim());
    }

    public String describe() {
        return describeRules()
                + (pauseFrom == null ? "" : String.format("; no new spreads %s to %s", pauseFrom, pauseUntil));
    }

    /** The trading rules alone, without the travel pause: this is what {@link RulesVersion} fingerprints. */
    public String describeRules() {
        return String.format("%s put credit spread: sell ~%.0f delta, %d-%d days, %.0f wide, credit >= %.2f, "
                        + "max loss USD %.0f, take profit %.0f%%, stop at %.1fx credit, exit at %d days, "
                        + "only above the %d-day average, weekly loss limit USD %.0f",
                underlying, targetDelta * 100, minDays, maxDays, width, minCredit, maxLossUsd, takeProfit * 100,
                stopMultiple, exitDays, smaDays, weeklyLossUsd)
                + String.format(", max leg spread %.2f, %d contract(s)", maxLegSpread, contracts);
    }

    private static String or(String v, String d) { return v.isEmpty() ? d : v.toUpperCase(); }
    private static int intOr(String v, int d) { return v.isEmpty() ? d : Integer.parseInt(v); }
    private static double dblOr(String v, double d) { return v.isEmpty() ? d : Double.parseDouble(v); }
}
