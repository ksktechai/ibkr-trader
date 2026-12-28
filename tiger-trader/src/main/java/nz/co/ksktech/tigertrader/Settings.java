package nz.co.ksktech.tigertrader;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure: the settings really in force, for the log. Built from the objects the bot trades with, not from the environment,
 * so it shows what counts. No account number, key or token is passed in, so none can be printed.
 */
public record Settings(boolean paper, List<Rules> symbols, int maxOpen, double capital, double stress, boolean sameDayOn,
                       double sameDayCapital, String monthlyVersion, String sameDayVersion) {

    static final String FRESHNESS = "UNVERIFIED: a frozen chain is refused, prices that move but run late are not detected (blocks going live)";

    double drawdownPct() {
        return Scorecard.Gates.monthly().maxDrawdownPct();
    }

    public List<String> lines() {
        Rules r = symbols.getFirst();
        List<String> out = new ArrayList<>();
        out.add("account mode: " + (paper ? "PAPER (checked with Tiger)" : "NOT PAPER: the bot refuses to trade"));
        out.add(String.format("monthly spreads: %s; at most %d open", String.join(", ", symbols.stream()
                .map(x -> String.format("%s %.0f wide, credit >= %.2f", x.underlying(), x.width(), x.minCredit())).toList()), maxOpen));
        out.add(String.format("max loss USD %.0f a spread (before fees), weekly loss limit USD %.0f", r.maxLossUsd(), r.weeklyLossUsd()));
        out.add(String.format("scorecard: USD %.0f capital, drawdown at most %.0f%% = USD %.0f, extra cost USD %.2f per share per executed order, accounting 2",
                capital, drawdownPct(), capital * drawdownPct() / 100, stress));
        out.add("same-day strategy: " + (sameDayOn ? String.format("ON (paper only, own capital USD %.0f, rules %s)", sameDayCapital, sameDayVersion) : "off"));
        out.add("delta: worked out from live option prices; Tiger's own is a daily figure and is not used");
        out.add("rules: monthly " + monthlyVersion + " (" + RulesVersion.REVISION + ")");
        out.add("option quote age: " + FRESHNESS);
        return out;
    }

    /** Where this differs from the paper test the scorecard was registered for (docs/TIGER-TRADER.md). */
    public List<String> surprises() {
        List<String> out = new ArrayList<>();
        if (capital != 10000) out.add(String.format("scorecard capital USD %.0f, registered 10000", capital));
        if (maxOpen != 1) out.add("at most " + maxOpen + " open spreads, registered 1");
        if (stress != 0.03) out.add("extra cost " + stress + " per share, registered 0.03");
        for (Rules r : symbols) {
            if (r.width() != 3) out.add(String.format("%s %.0f wide, registered 3", r.underlying(), r.width()));
            if (r.minCredit() != 0.60) out.add(String.format("%s credit >= %.2f, registered 0.60", r.underlying(), r.minCredit()));
        }
        Rules r = symbols.getFirst();
        if (r.maxLossUsd() != 250) out.add(String.format("max loss USD %.0f, registered 250", r.maxLossUsd()));
        if (r.weeklyLossUsd() != 250) out.add(String.format("weekly loss limit USD %.0f, registered 250", r.weeklyLossUsd()));
        return out;
    }
}
