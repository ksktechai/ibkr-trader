package nz.co.ksktech.crypto;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Is the price data complete and consistent enough? Prints dates and counts, no price. */
public final class Check {

    public record Outcome(boolean ok, List<String> lines) {}

    private Check() {}

    public static Outcome of(List<Prices> coins, LocalDate from, LocalDate to) {
        List<String> out = new ArrayList<>();
        boolean ok = true;
        for (Prices p : coins) {
            List<LocalDate> missing = new ArrayList<>(), differ = new ArrayList<>();
            List<String> jumps = new ArrayList<>();
            int hours = 0;
            double last = Double.NaN;
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                double close = p.close(d);
                long start = d.toEpochDay() * 86_400;
                var inDay = p.hours.subMap(start, start + 86_400);
                hours += inDay.size();
                if (Double.isNaN(close)) { missing.add(d); continue; }
                if (inDay.isEmpty() || Math.abs(inDay.lastEntry().getValue().close() / close - 1) > Registered.CLOSE_TOLERANCE) differ.add(d);
                if (!Double.isNaN(last) && Math.abs(close / last - 1) > Registered.JUMP) jumps.add(d.toString());
                last = close;
            }
            long total = to.toEpochDay() - from.toEpochDay() + 1;
            out.add(p.coin + ": first day in the file " + p.days.firstKey() + ", last " + p.days.lastKey());
            out.add(p.coin + ": " + from + " to " + to + ", " + (total - missing.size()) + " of " + total + " days, missing " + missing);
            out.add(p.coin + ": " + hours + " of " + total * 24 + " hours have trades");
            out.add(p.coin + ": daily and hourly close differ on " + differ.size() + " days " + (differ.size() > 20 ? differ.subList(0, 20) + " ..." : differ));
            out.add(p.coin + ": changes of more than 40% in a day: " + (jumps.isEmpty() ? "none" : jumps));
            if (missing.size() > Registered.MAX_MISSING_DAYS) { ok = false; out.add(p.coin + ": STOP, too many missing days"); }
            if (differ.size() > Registered.MAX_CLOSE_DIFFERENCES) { ok = false; out.add(p.coin + ": STOP, daily and hourly prices don't agree"); }
        }
        out.add(ok ? "PRICE CHECK OK" : "PRICE CHECK FAILED: the test must not run on these files");
        return new Outcome(ok, out);
    }

    /** How far another market's daily closes are from these. */
    public static List<String> against(List<Prices> a, List<Prices> b, LocalDate from, LocalDate to) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < a.size(); i++) {
            List<Double> diff = new ArrayList<>();
            int without = 0;
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                double x = a.get(i).close(d), y = b.get(i).close(d);
                if (Double.isNaN(x) || Double.isNaN(y)) without++;
                else diff.add(Math.abs(y / x - 1));
            }
            diff.sort(null);
            out.add(String.format("%s against %s: %d days compared, %d not; typical difference %.3f%%, largest %.2f%%, over 2%% on %d days",
                    a.get(i).coin, b.get(i).coin, diff.size(), without, 100 * diff.get(diff.size() / 2), 100 * diff.getLast(),
                    diff.stream().filter(v -> v > 0.02).count()));
        }
        return out;
    }
}
