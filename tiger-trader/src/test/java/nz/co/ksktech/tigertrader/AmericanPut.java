package nz.co.ksktech.tigertrader;

/**
 * Test only: an independent price for American options with one cash dividend (Cox-Ross-Rubinstein tree, early exercise
 * at every step). It shares no code with {@link LiveDelta}, so it can catch a mistake that a round trip through the
 * bot's own formula would hide.
 */
final class AmericanPut {

    record Value(double price, double delta) {
    }

    /** @param dividendAt time of the dividend in years, or a negative number for none */
    static Value value(boolean put, double spot, double strike, double rate, double vol, double years, int steps,
                       double dividend, double dividendAt) {
        double dt = years / steps, u = Math.exp(vol * Math.sqrt(dt)), d = 1 / u;
        double disc = Math.exp(-rate * dt), p = (Math.exp(rate * dt) - d) / (u - d);
        int divStep = dividendAt < 0 || dividend == 0 ? -1 : (int) Math.round(dividendAt / dt);
        double[] v = new double[steps + 1];
        for (int j = 0; j <= steps; j++) v[j] = exercise(put, spot * Math.pow(u, 2 * j - steps), strike);
        for (int i = steps - 1; i >= 1; i--) {
            for (int j = 0; j <= i; j++) {
                v[j] = Math.max(disc * (p * v[j + 1] + (1 - p) * v[j]), exercise(put, spot * Math.pow(u, 2 * j - i), strike));
            }
            if (i == divStep) v = payDividend(put, v, i, spot, u, strike, dividend);
        }
        double delta = (v[1] - v[0]) / (spot * u - spot * d);
        return new Value(Math.max(disc * (p * v[1] + (1 - p) * v[0]), exercise(put, spot, strike)), delta);
    }

    /** Just before the dividend: the option is worth its value at the lower share price, or exercising now. */
    private static double[] payDividend(boolean put, double[] after, int i, double spot, double u, double strike, double dividend) {
        double[] before = after.clone();
        for (int j = 0; j <= i; j++) {
            double s = spot * Math.pow(u, 2 * j - i), x = s - dividend;
            double pos = Math.max(0, Math.min(i - 1e-9, (Math.log(x / spot) / Math.log(u) + i) / 2));
            int k = (int) pos;
            double lo = spot * Math.pow(u, 2 * k - i), hi = lo * u * u;
            before[j] = Math.max(after[k] + (after[k + 1] - after[k]) * (x - lo) / (hi - lo), exercise(put, s, strike));
        }
        return before;
    }

    private static double exercise(boolean put, double s, double strike) {
        return Math.max(put ? strike - s : s - strike, 0);
    }

    private AmericanPut() {
    }
}
