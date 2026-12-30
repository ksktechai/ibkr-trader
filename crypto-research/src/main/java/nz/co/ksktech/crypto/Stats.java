package nz.co.ksktech.crypto;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.SplittableRandom;

/** Figures from daily account values. A crypto year has 365 days. */
public final class Stats {

    public static final double YEAR = 365.25;

    private Stats() {}

    public record Fall(double depth, LocalDate top, LocalDate bottom, LocalDate back) {}

    /** Daily changes, the first one against the starting money. */
    public static double[] changes(double[] equity) {
        double[] r = new double[equity.length];
        double last = Registered.CAPITAL;
        for (int i = 0; i < r.length; i++) { r[i] = equity[i] / last - 1; last = equity[i]; }
        return r;
    }

    public static double growth(double[] changes, int from, int to) {
        double v = 1;
        for (int i = from; i < to; i++) v *= 1 + changes[i];
        return v - 1;
    }

    public static double yearly(double growth, int days) { return Math.pow(1 + growth, YEAR / days) - 1; }

    public static double swing(double[] r, int from, int to) {
        double m = 0;
        for (int i = from; i < to; i++) m += r[i];
        m /= to - from;
        double s = 0;
        for (int i = from; i < to; i++) s += (r[i] - m) * (r[i] - m);
        return Math.sqrt(s / (to - from - 1) * YEAR);
    }

    public static double sharpe(double[] r, int from, int to) {
        double m = 0;
        for (int i = from; i < to; i++) m += r[i];
        double s = swing(r, from, to);
        return s == 0 ? 0 : m / (to - from) * YEAR / s;
    }

    /** Worst fall from the highest value so far (the starting money included), on daily closes. */
    public static Fall worstFall(double[] changes, LocalDate firstDay, int from, int to) {
        double v = 1, top = 1, worst = 0;
        LocalDate topDay = firstDay.plusDays(from - 1), t = topDay, b = null;
        for (int i = from; i < to; i++) {
            v *= 1 + changes[i];
            if (v > top) { top = v; topDay = firstDay.plusDays(i); }
            if (1 - v / top > worst) { worst = 1 - v / top; t = topDay; b = firstDay.plusDays(i); }
        }
        if (b == null) return new Fall(0, null, null, null);
        double value = 1, need = Double.NaN;
        LocalDate back = null;
        for (int i = from; i < to && back == null; i++) {
            value *= 1 + changes[i];
            LocalDate d = firstDay.plusDays(i);
            if (d.equals(t)) need = value;
            if (d.isAfter(b) && value >= (Double.isNaN(need) ? 1 : need)) back = d;
        }
        return new Fall(worst, t, b, back);
    }

    /** Yearly advantage from resampled whole blocks of days: sorted, one figure per draw. */
    public static double[] resample(double[] logDifference, int block, int draws, long seed) {
        int n = logDifference.length, blocks = (n + block - 1) / block;
        double[] sum = new double[2 * n + 1];
        for (int i = 0; i < 2 * n; i++) sum[i + 1] = sum[i] + logDifference[i % n];
        SplittableRandom random = new SplittableRandom(seed);
        double[] out = new double[draws];
        for (int d = 0; d < draws; d++) {
            double s = 0;
            for (int b = 0; b < blocks; b++) {
                int start = random.nextInt(n), len = Math.min(block, n - b * block);
                s += sum[start + len] - sum[start];
            }
            out[d] = s / n * YEAR;
        }
        Arrays.sort(out);
        return out;
    }

    /** Worst falls of resampled runs, sorted: how lucky or unlucky the one real order of events was. */
    public static double[] resampleFalls(double[] changes, int block, int draws, long seed) {
        int n = changes.length;
        SplittableRandom random = new SplittableRandom(seed);
        double[] out = new double[draws];
        for (int d = 0; d < draws; d++) {
            double v = 1, top = 1, worst = 0;
            for (int i = 0, at = 0; i < n; i++) {
                if (i % block == 0) at = random.nextInt(n);
                v *= 1 + changes[(at + i % block) % n];
                if (v > top) top = v;
                else worst = Math.max(worst, 1 - v / top);
            }
            out[d] = worst;
        }
        Arrays.sort(out);
        return out;
    }

    /** The value that a share p of the sorted figures lies below. */
    public static double at(double[] sorted, double p) { return sorted[(int) Math.floor(p * sorted.length)]; }

    public static double[] logDifference(double[] a, double[] b) {
        double[] d = new double[a.length];
        for (int i = 0; i < d.length; i++) d[i] = Math.log1p(a[i]) - Math.log1p(b[i]);
        return d;
    }
}
