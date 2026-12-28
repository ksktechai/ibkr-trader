package nz.co.ksktech.trader.smallcap;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;

import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;

/**
 * A made-up gapper: closed at 5.00 yesterday, ran to a 6.50 premarket high on 600k shares,
 * opened just under it, then broke it on the 09:31 bar (close 6.60, 80k shares).
 */
final class SmallCapFixture {

    static final Instrument GAPR = new Instrument("GAPR", "SMART", "NASDAQ", "USD");

    static List<Candle> premarket() {
        List<Candle> bars = new ArrayList<>();
        bars.add(bar(at(DAY, 7, 0), "5.60", "6.00", "5.50", "5.90", 200_000));
        bars.add(bar(at(DAY, 8, 0), "5.90", "6.50", "5.80", "6.30", 300_000));
        bars.add(bar(at(DAY, 9, 29), "6.30", "6.45", "6.20", "6.40", 100_000));
        return bars;
    }

    /** Premarket plus 09:30 (under the high) and 09:31 (the break). */
    static List<Candle> breakout() {
        List<Candle> bars = premarket();
        bars.add(bar(at(DAY, 9, 30), "6.40", "6.48", "6.30", "6.45", 50_000));
        bars.add(bar(at(DAY, 9, 31), "6.45", "6.62", "6.40", "6.60", 80_000));
        return bars;
    }

    /** The night session (21:00 to 04:00, since 6 Dec 2026): higher and busier than the whole premarket. */
    static List<Candle> withNight(List<Candle> day) {
        List<Candle> bars = new ArrayList<>();
        bars.add(bar(at(DAY.minusDays(1), 21, 0), "5.00", "9.50", "4.90", "9.00", 700_000));
        bars.add(bar(at(DAY, 0, 0), "9.00", "9.00", "7.00", "8.00", 700_000));
        bars.add(bar(at(DAY, 3, 59), "8.00", "8.50", "5.50", "5.60", 700_000));
        bars.addAll(day);
        return bars;
    }

    private SmallCapFixture() {
    }
}
