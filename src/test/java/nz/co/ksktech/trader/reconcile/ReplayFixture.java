package nz.co.ksktech.trader.reconcile;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;

/**
 * A whole small-cap day: GAPR (prev close 5.00) runs to a 6.50 premarket high on 600k shares, breaks it on the
 * 09:31 bar, fills at 6.62 at the 09:32 open and reaches the 7.32 target on the 09:33 bar. Flat at 7.00 after.
 */
final class ReplayFixture {

    static final Instrument GAPR = new Instrument("GAPR", "SMART", "NASDAQ", "USD");

    static List<Candle> day() {
        List<Candle> bars = new ArrayList<>();
        bars.add(bar(at(DAY, 7, 0), "5.60", "6.00", "5.50", "5.90", 200_000));
        bars.add(bar(at(DAY, 8, 0), "5.90", "6.50", "5.80", "6.30", 300_000));
        bars.add(bar(at(DAY, 9, 29), "6.30", "6.45", "6.20", "6.40", 100_000));
        bars.add(bar(at(DAY, 9, 30), "6.40", "6.48", "6.30", "6.45", 50_000));
        bars.add(bar(at(DAY, 9, 31), "6.45", "6.62", "6.40", "6.60", 80_000));
        bars.add(bar(at(DAY, 9, 32), "6.62", "6.90", "6.55", "6.85", 90_000));
        bars.add(bar(at(DAY, 9, 33), "6.85", "7.40", "6.80", "7.30", 120_000));
        for (Instant t = at(DAY, 9, 34); t.isBefore(at(DAY, 16, 0)); t = t.plusSeconds(60)) {
            bars.add(bar(t, "7.00", "7.05", "6.95", "7.00", 10_000));
        }
        return bars;
    }

    private ReplayFixture() {
    }
}
