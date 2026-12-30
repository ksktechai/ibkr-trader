package nz.co.ksktech.crypto;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/** Counts a rule's round trips and works out what they should cost. Shows no price, profit or loss. */
public final class StepZero {

    private StepZero() {}

    public static List<String> of(Strategy strategy, List<Prices> coins) {
        var r = Simulator.run(coins, strategy.rule, Registered.JUDGED_SHARE, Registered.MAIN, Registered.START, Registered.END, Simulator.Variant.NORMAL);
        List<String> out = new ArrayList<>();
        out.add("# Step 0: how often would " + strategy + " trade?");
        out.add("");
        out.add("No price, profit or loss is shown here.");
        out.add("");
        out.add("| Year of the sale | " + String.join(" | ", coins.stream().map(p -> p.coin).toList()) + " | Together |");
        out.add("|---|" + "---:|".repeat(coins.size() + 1));
        TreeMap<Integer, int[]> years = new TreeMap<>();
        for (var t : r.roundTrips()) {
            int[] n = years.computeIfAbsent(t.sold().minusSeconds(1).atZone(ZoneOffset.UTC).getYear(), y -> new int[coins.size()]);
            for (int i = 0; i < coins.size(); i++) if (coins.get(i).coin.equals(t.coin())) n[i]++;
        }
        for (int y = Registered.START.getYear(); y <= Registered.END.getYear(); y++) {
            int[] n = years.getOrDefault(y, new int[coins.size()]);
            StringBuilder line = new StringBuilder("| " + y + " |");
            int sum = 0;
            for (int v : n) { line.append(" ").append(v).append(" |"); sum += v; }
            out.add(line + " " + sum + " |");
        }
        double perYear = r.roundTrips().size() / (r.days().size() / Stats.YEAR);
        out.add("");
        out.add(String.format("**%d round trips in all, %.1f a year** (both coins, the forced sale at the end included).", r.roundTrips().size(), perYear));
        out.add("Coin-days without a decision: " + r.noDecision() + ". Orders without a candle that day: " + r.noCandle() + ". Orders under USD 10: " + r.tooSmall() + ".");
        out.add("");
        out.add("Expected cost a year as a share of the account. **!** marks more than 3%, a warning only.");
        out.add("");
        out.add("| Costs per side | " + String.join(" | ", Registered.SHARES.stream().map(s -> Math.round(s * 100) + "% in coins").toList()) + " |");
        out.add("|---|" + "---:|".repeat(Registered.SHARES.size()));
        for (Costs c : Registered.SENSITIVITY) {
            StringBuilder line = new StringBuilder("| " + c.name() + " |");
            for (double s : Registered.SHARES) {
                double order = Registered.CAPITAL * s / 2;
                double cost = perYear * 2 * (c.feeOn(order) + order * c.gap()) / Registered.CAPITAL;
                line.append(String.format(" %.1f%%%s |", 100 * cost, cost > Registered.COST_WARNING ? " **!**" : ""));
            }
            out.add(line.toString());
        }
        return out;
    }
}
