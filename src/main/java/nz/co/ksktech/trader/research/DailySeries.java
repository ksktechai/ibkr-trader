package nz.co.ksktech.trader.research;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

/**
 * One symbol's daily bars, oldest first. Research code works in doubles: it is never in the order path.
 * Indicator values at index i use only bars 0..i, so a signal at i never sees the future.
 */
public record DailySeries(String symbol, List<LocalDate> dates, double[] open, double[] high, double[] low,
                          double[] close) {

    public int size() {
        return dates.size();
    }

    /** First index on or after the date, or size() if none. */
    public int indexOnOrAfter(LocalDate d) {
        for (int i = 0; i < size(); i++) if (!dates.get(i).isBefore(d)) return i;
        return size();
    }

    /** Last index on or before the date, or -1 if none. */
    public int indexOnOrBefore(LocalDate d) {
        for (int i = size() - 1; i >= 0; i--) if (!dates.get(i).isAfter(d)) return i;
        return -1;
    }

    /** The same series cut after index {@code last}: what the bot would have known on that day. */
    public DailySeries upTo(int last) {
        int n = last + 1;
        return new DailySeries(symbol, dates.subList(0, n), Arrays.copyOf(open, n), Arrays.copyOf(high, n),
                Arrays.copyOf(low, n), Arrays.copyOf(close, n));
    }

    public double sma(int n, int i) {
        if (i < n - 1) return Double.NaN;
        double s = 0;
        for (int k = i - n + 1; k <= i; k++) s += close[k];
        return s / n;
    }

    /** Highest close over the n days ending at i (inclusive). */
    public double highestClose(int n, int i) {
        if (i < n - 1) return Double.NaN;
        double m = Double.NEGATIVE_INFINITY;
        for (int k = i - n + 1; k <= i; k++) m = Math.max(m, close[k]);
        return m;
    }

    public double lowestClose(int n, int i) {
        if (i < n - 1) return Double.NaN;
        double m = Double.POSITIVE_INFINITY;
        for (int k = i - n + 1; k <= i; k++) m = Math.min(m, close[k]);
        return m;
    }

    /** Wilder RSI over {@code period} closes, as an array; NaN until there is enough history. */
    public double[] rsi(int period) {
        double[] r = new double[size()];
        Arrays.fill(r, Double.NaN);
        if (size() <= period) return r;
        double gain = 0, loss = 0;
        for (int k = 1; k <= period; k++) {
            double ch = close[k] - close[k - 1];
            gain += Math.max(ch, 0);
            loss += Math.max(-ch, 0);
        }
        gain /= period;
        loss /= period;
        r[period] = loss == 0 ? 100 : 100 - 100 / (1 + gain / loss);
        for (int k = period + 1; k < size(); k++) {
            double ch = close[k] - close[k - 1];
            gain = (gain * (period - 1) + Math.max(ch, 0)) / period;
            loss = (loss * (period - 1) + Math.max(-ch, 0)) / period;
            r[k] = loss == 0 ? 100 : 100 - 100 / (1 + gain / loss);
        }
        return r;
    }
}
