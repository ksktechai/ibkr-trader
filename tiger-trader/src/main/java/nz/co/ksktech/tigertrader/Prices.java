package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/** Option prices in cents (SPY, QQQ and IWM options trade in pennies at every strike). */
public final class Prices {

    private Prices() {
    }

    public static double round(double p) {
        return BigDecimal.valueOf(p).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    /**
     * Limit prices to try, patiently: start at the mid and step towards the far side of the market (the ask when
     * buying, the bid when selling), ending at the far side. Each price is never worse than {@code limit}
     * (a highest price when buying, a lowest when selling); prices past it are dropped.
     */
    public static List<Double> ladder(double bid, double ask, boolean buying, int steps, Double limit) {
        List<Double> out = new ArrayList<>();
        double mid = (bid + ask) / 2;
        double far = buying ? ask : bid;
        for (int i = 0; i <= steps; i++) {
            double p = round(mid + (far - mid) * i / steps);
            if (limit != null && (buying ? p > limit + 1e-9 : p < limit - 1e-9)) break;
            if (p <= 0) p = 0.01;
            if (out.isEmpty() || out.getLast() != p) out.add(p);
        }
        return out;
    }
}
