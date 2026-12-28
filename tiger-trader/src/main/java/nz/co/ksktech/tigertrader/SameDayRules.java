package nz.co.ksktech.tigertrader;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The same-day (0DTE) strategy, agreed with the owner on 22 Dec 2026: on an up morning, at 10:30 New York, sell a
 * put credit spread that expires the same day; take profit at 50% of the credit, stop when the spread is worth 2x the
 * credit, close everything at 15:45 whatever happens; at most one trade per symbol per day and USD 150 of same-day
 * losses per day.
 *
 * @param underlyings   index ETFs with an expiry every trading day (SPY, QQQ, IWM)
 * @param widths        strike distance per symbol, in dollars
 * @param entryFrom     earliest New York time for an entry (10:30)
 * @param entryUntil    latest (a missed check still enters a little late, never after this)
 * @param targetDelta   the short put's delta, positive (0.175)
 * @param minDelta      smallest acceptable short delta (0.12)
 * @param maxDelta      largest acceptable short delta (0.25)
 * @param minCredit     smallest credit per share at mid; 0.55 keeps fees (about USD 13 a round trip) under 25%
 * @param maxLossUsd    (width - credit) x 100 may never exceed this
 * @param maxLegSpread  a leg with a wider bid/ask is not traded
 * @param takeProfit    close when it can be bought back for this share of the credit (0.5)
 * @param stopMultiple  close when the spread is worth this multiple of the credit (2.0: the loss equals the credit)
 * @param hardClose     close whatever is open from this New York time (15:45)
 * @param dailyLossUsd  no new same-day trade once today's same-day trades have lost this much
 * @param pauseFrom     first day of a pause in new trades (shared with the weekly strategy), or null
 * @param pauseUntil    last day of that pause, or null
 */
public record SameDayRules(List<String> underlyings, Map<String, Double> widths, LocalTime entryFrom,
                           LocalTime entryUntil, double targetDelta, double minDelta, double maxDelta, double minCredit,
                           double maxLossUsd, double maxLegSpread, double takeProfit, double stopMultiple,
                           LocalTime hardClose, double dailyLossUsd, LocalDate pauseFrom, LocalDate pauseUntil) {

    static final Map<String, Double> DEFAULT_WIDTHS = Map.of("SPY", 5.0, "QQQ", 5.0, "IWM", 2.0);

    public SameDayRules {
        if (underlyings.isEmpty()) throw new IllegalArgumentException("no same-day symbols");
        for (String u : underlyings) {
            if (!u.matches(Rules.ALLOWED)) throw new IllegalArgumentException("only SPY, QQQ or IWM: " + u);
            if (widths.get(u) == null || widths.get(u) <= minCredit) throw new IllegalArgumentException("bad width for " + u);
        }
        if (minDelta > targetDelta || targetDelta > maxDelta) throw new IllegalArgumentException("bad delta band");
        if (!hardClose.isBefore(LocalTime.of(16, 0))) throw new IllegalArgumentException("hard close must be before 16:00");
        if (dailyLossUsd <= 0 || maxLossUsd <= 0) throw new IllegalArgumentException("loss limits must be > 0");
    }

    public static SameDayRules defaults() {
        return new SameDayRules(List.of("SPY", "QQQ", "IWM"), DEFAULT_WIDTHS, LocalTime.of(10, 30), LocalTime.of(11, 0),
                0.175, 0.12, 0.25, 0.55, 500, 0.15, 0.50, 2.0, LocalTime.of(15, 45), 150, null, null);
    }

    /** TIGER_SAMEDAY_UNDERLYINGS, TIGER_SAMEDAY_DAILY_LOSS_USD; the pause is TIGER_TRADER_PAUSE_ENTRIES. */
    public static SameDayRules fromEnv(Map<String, String> env, Rules weekly) {
        SameDayRules d = defaults();
        List<String> syms = new ArrayList<>();
        String list = env.getOrDefault("TIGER_SAMEDAY_UNDERLYINGS", "").trim();
        for (String s : (list.isEmpty() ? String.join(",", d.underlyings) : list).split(",")) {
            String u = s.trim().toUpperCase();
            if (!u.isEmpty() && !syms.contains(u)) syms.add(u);
        }
        String loss = env.getOrDefault("TIGER_SAMEDAY_DAILY_LOSS_USD", "").trim();
        return new SameDayRules(syms, new HashMap<>(d.widths), d.entryFrom, d.entryUntil, d.targetDelta, d.minDelta,
                d.maxDelta, d.minCredit, d.maxLossUsd, d.maxLegSpread, d.takeProfit, d.stopMultiple, d.hardClose,
                loss.isEmpty() ? d.dailyLossUsd : Double.parseDouble(loss), weekly.pauseFrom(), weekly.pauseUntil());
    }

    public boolean paused(LocalDate day) {
        return pauseFrom != null && !day.isBefore(pauseFrom) && !day.isAfter(pauseUntil);
    }

    public String describe() {
        return describeRules()
                + (pauseFrom == null ? "" : String.format("; no new trades %s to %s", pauseFrom, pauseUntil));
    }

    /** The trading rules alone, without the travel pause: this is what {@link RulesVersion} fingerprints. */
    public String describeRules() {
        StringBuilder w = new StringBuilder();
        for (String u : underlyings) w.append(u).append(' ').append(Prices.round(widths.get(u))).append(" wide, ");
        return String.format("Same-day: %sentry %s-%s NY on up mornings, sell ~%.0f delta (%.0f-%.0f), credit >= %.2f, "
                        + "take profit %.0f%%, stop at %.1fx credit, close all at %s, one per symbol a day, daily loss "
                        + "limit USD %.0f", w, entryFrom, entryUntil, targetDelta * 100, minDelta * 100, maxDelta * 100,
                minCredit, takeProfit * 100, stopMultiple, hardClose, dailyLossUsd)
                + String.format(", max loss USD %.0f, max leg spread %.2f", maxLossUsd, maxLegSpread);
    }
}
