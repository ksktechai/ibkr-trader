package nz.co.ksktech.crypto;

import java.time.LocalDate;
import java.util.List;

/** The things a rule is compared with. All return the daily value of an account, one figure per day of the run. */
public final class Holding {

    private Holding() {}

    /** Daily change of a coin's close; a missing day counts as no change, and the next one catches up. */
    static double[] changes(Prices p, LocalDate start, LocalDate end) {
        int n = (int) (end.toEpochDay() - start.toEpochDay()) + 1;
        double[] r = new double[n];
        double last = Simulator.lastClose(p, start.minusDays(1));
        for (int i = 0; i < n; i++) {
            double c = p.close(start.plusDays(i));
            if (Double.isNaN(c)) continue;
            r[i] = c / last - 1;
            last = c;
        }
        return r;
    }

    /** The rule's own average real share per coin, held steadily every day, at no cost. */
    public static double[] matched(Simulator.Result rule, List<Prices> coins) {
        LocalDate start = rule.days().getFirst().date(), end = rule.days().getLast().date();
        double[] equity = new double[rule.days().size()];
        double[][] r = new double[coins.size()][];
        double[] w = shares(rule);
        for (int c = 0; c < coins.size(); c++) r[c] = changes(coins.get(c), start, end);
        double v = Registered.CAPITAL;
        for (int i = 0; i < equity.length; i++) {
            double change = 0;
            for (int c = 0; c < w.length; c++) change += w[c] * r[c][i];
            v *= 1 + change;
            equity[i] = v;
        }
        return equity;
    }

    public static double[] shares(Simulator.Result rule) {
        double[] w = new double[rule.days().getFirst().shares().length];
        for (int c = 0; c < w.length; c++) {
            int coin = c;
            w[c] = rule.days().stream().mapToDouble(d -> d.share(coin)).average().orElse(0);
        }
        return w;
    }

    /** Bought in the first hour the rule could have used, kept to the end, sold at the last close, with costs. */
    public static Simulator.Result buyAndHold(List<Prices> coins, String name, double share, Costs costs, LocalDate start, LocalDate end) {
        return Simulator.run(coins, (p, d, s) -> Rule.Decision.HOLD, share, costs, start, end, new Simulator.Variant(name, d -> true, 0));
    }
}
