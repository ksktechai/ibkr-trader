package nz.co.ksktech.crypto;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.ToDoubleFunction;

/** Invented prices: every hour of a day has the day's price as its opening and closing price. */
final class Made {
    static Prices prices(String coin, LocalDate from, LocalDate to, ToDoubleFunction<LocalDate> close) {
        List<Prices.Candle> d = new ArrayList<>(), h = new ArrayList<>();
        for (LocalDate x = from; !x.isAfter(to); x = x.plusDays(1)) {
            double p = close.applyAsDouble(x);
            if (Double.isNaN(p)) continue;
            long t = x.toEpochDay() * 86_400;
            d.add(new Prices.Candle(t, p, p, p, p, 1));
            for (int i = 0; i < 24; i++) h.add(new Prices.Candle(t + i * 3600L, p, p, p, p, 1));
        }
        return new Prices(coin, d, h);
    }

    static Prices walk(String coin, long seed, double drift, double swing) {
        Random r = new Random(seed);
        double[] p = {100};
        return prices(coin, Registered.DATA_START, Registered.END, x -> p[0] *= Math.exp(drift + swing * r.nextGaussian()));
    }
}
