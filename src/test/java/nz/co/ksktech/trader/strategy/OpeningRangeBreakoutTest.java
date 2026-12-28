package nz.co.ksktech.trader.strategy;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.DailyContext;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class OpeningRangeBreakoutTest {

    private final TraderConfig cfg = TestSupport.config();
    private final OpeningRangeBreakout orb = new OpeningRangeBreakout(cfg.strategy(), cfg.schedule());
    // prev close 29.50, prev high 30.20; avg opening-range volume 150k (today's is 300k -> rel vol 2.0)
    private final DailyContext ctx = new DailyContext(new BigDecimal("30.20"), new BigDecimal("29.00"),
            new BigDecimal("29.50"), 150_000);

    private static final String[] BREAKOUT = {"30.85", "31.30", "30.80", "31.20", "120000"};

    @Test
    void breakoutAfterGapUpGivesSignal() {
        List<Candle> bars = session(DAY, "30.10", List.<String[]>of(BREAKOUT));
        Optional<Signal> s = orb.evaluate(SOXL, ctx, bars, at(DAY, 9, 50));

        assertThat(s).isPresent();
        assertThat(s.get().entryLimit()).isEqualByComparingTo("31.24");  // 31.20 + 0.1%, rounded up
        assertThat(s.get().stop()).isEqualByComparingTo("30.40");        // opening-range low
        assertThat(s.get().target()).isEqualByComparingTo("32.92");      // entry + 2 x 0.84
    }

    @Test
    void noGapNoTrade() {
        List<Candle> bars = session(DAY, "29.60", List.<String[]>of(BREAKOUT));  // gap 0.3% < 1%
        assertThat(orb.evaluate(SOXL, ctx, bars, at(DAY, 9, 50))).isEmpty();
    }

    @Test
    void lowRelativeVolumeNoTrade() {
        DailyContext busyAverage = new DailyContext(ctx.prevHigh(), ctx.prevLow(), ctx.prevClose(), 250_000);
        List<Candle> bars = session(DAY, "30.10", List.<String[]>of(BREAKOUT));
        assertThat(orb.evaluate(SOXL, busyAverage, bars, at(DAY, 9, 50))).isEmpty();  // 1.2 < 1.5
    }

    @Test
    void closeInsideRangeNoTrade() {
        List<Candle> bars = session(DAY, "30.10",
                List.<String[]>of(new String[]{"30.85", "30.99", "30.70", "30.90", "90000"}));
        assertThat(orb.evaluate(SOXL, ctx, bars, at(DAY, 9, 50))).isEmpty();
    }

    @Test
    void closeBelowPreviousHighNoTrade() {
        DailyContext highPrev = new DailyContext(new BigDecimal("31.50"), ctx.prevLow(), ctx.prevClose(), 150_000);
        List<Candle> bars = session(DAY, "30.10", List.<String[]>of(BREAKOUT));
        assertThat(orb.evaluate(SOXL, highPrev, bars, at(DAY, 9, 50))).isEmpty();
    }

    @Test
    void outsideEntryWindowNoTrade() {
        List<Candle> bars = session(DAY, "30.10", List.<String[]>of(BREAKOUT));
        assertThat(orb.evaluate(SOXL, ctx, bars, at(DAY, 9, 40))).isEmpty();
        assertThat(orb.evaluate(SOXL, ctx, bars, at(DAY, 11, 31))).isEmpty();
    }

    @Test
    void onlyTheFirstBreakoutBarCounts() {
        List<Candle> bars = session(DAY, "30.10", List.of(BREAKOUT,
                new String[]{"31.20", "31.60", "31.10", "31.50", "80000"}));
        assertThat(orb.evaluate(SOXL, ctx, bars, at(DAY, 9, 55))).isEmpty();
    }

    @Test
    void missingOpeningBarsNoTrade() {
        List<Candle> bars = session(DAY, "30.10", List.<String[]>of(BREAKOUT));
        assertThat(orb.evaluate(SOXL, ctx, bars.subList(1, bars.size()), at(DAY, 9, 50))).isEmpty();
    }
}
