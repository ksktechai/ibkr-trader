package nz.co.ksktech.trader.smallcap;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.strategy.Signal;
import nz.co.ksktech.trader.strategy.SmallCapMomentum;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.smallcap.SmallCapFixture.GAPR;
import static org.assertj.core.api.Assertions.assertThat;

class SmallCapMomentumTest {

    private static final BigDecimal PREV = new BigDecimal("5.00");

    private SmallCapMomentum rules(String... overrides) {
        return new SmallCapMomentum(TestSupport.config(overrides).smallcap(), ET);
    }

    @Test
    void firstCloseAbovePremarketHighIsASignal() {
        var ev = rules().evaluate(GAPR, PREV, SmallCapFixture.breakout(), at(DAY, 9, 32));
        assertThat(ev.signal()).isPresent();
        Signal s = ev.signal().get();
        assertThat(s.entryLimit()).isEqualByComparingTo("6.64");  // 6.60 + 0.5%, rounded up
        assertThat(s.stop()).isEqualByComparingTo("6.30");        // lowest of the 1-minute lows since the open
        assertThat(s.target()).isEqualByComparingTo("7.32");      // 2 x the 0.34 risk
        assertThat(ev.premarketHigh()).isEqualByComparingTo("6.50");
        assertThat(ev.premarketVolume()).isEqualTo(600_000);
        assertThat(ev.gapPct()).isEqualByComparingTo("0.32");
        assertThat(ev.decision()).startsWith("SIGNAL");
    }

    @Test
    void stopIsNeverMoreThanSixPercentBelowTheEntry() {
        List<Candle> bars = SmallCapFixture.premarket();
        bars.add(bar(at(DAY, 9, 30), "6.40", "6.48", "5.80", "6.45", 50_000));  // deep wick
        bars.add(bar(at(DAY, 9, 31), "6.45", "6.62", "6.40", "6.60", 80_000));
        Signal s = rules().evaluate(GAPR, PREV, bars, at(DAY, 9, 32)).signal().orElseThrow();
        assertThat(s.stop()).isEqualByComparingTo("6.24");  // 6.64 x 0.94 = 6.2416, rounded down
    }

    @Test
    void noChasingOnceTheHighWasAlreadyBroken() {
        List<Candle> bars = SmallCapFixture.breakout();
        bars.add(bar(at(DAY, 9, 32), "6.60", "6.90", "6.55", "6.85", 120_000));
        var ev = rules().evaluate(GAPR, PREV, bars, at(DAY, 9, 33));
        assertThat(ev.signal()).isEmpty();
        assertThat(ev.decision()).contains("no chasing");
    }

    @Test
    void theStillFormingBarIsIgnored() {
        // At 09:31:30 the 09:31 bar is not finished yet: nothing to act on.
        var ev = rules().evaluate(GAPR, PREV, SmallCapFixture.breakout(), at(DAY, 9, 31).plusSeconds(30));
        assertThat(ev.signal()).isEmpty();
        assertThat(ev.decision()).startsWith("watching");
    }

    @Test
    void smallGapIsSkipped() {
        var ev = rules().evaluate(GAPR, new BigDecimal("6.00"), SmallCapFixture.breakout(), at(DAY, 9, 32));
        assertThat(ev.signal()).isEmpty();
        assertThat(ev.decision()).contains("up only 10.0%");
    }

    @Test
    void thinPremarketIsSkipped() {
        var ev = rules("trader.smallcap.min-premarket-volume", "1000000")
                .evaluate(GAPR, PREV, SmallCapFixture.breakout(), at(DAY, 9, 32));
        assertThat(ev.signal()).isEmpty();
        assertThat(ev.decision()).contains("premarket volume 600000");
    }

    @Test
    void priceOutsideTheBandIsSkipped() {
        var ev = rules("trader.smallcap.max-price", "6.00")
                .evaluate(GAPR, PREV, SmallCapFixture.breakout(), at(DAY, 9, 32));
        assertThat(ev.decision()).contains("outside");
        assertThat(ev.signal()).isEmpty();
    }

    @Test
    void breakoutOnWeakVolumeIsSkipped() {
        List<Candle> bars = SmallCapFixture.premarket();
        bars.add(bar(at(DAY, 9, 30), "6.40", "6.48", "6.30", "6.45", 50_000));
        bars.add(bar(at(DAY, 9, 31), "6.45", "6.62", "6.40", "6.60", 20_000));
        var ev = rules().evaluate(GAPR, PREV, bars, at(DAY, 9, 32));
        assertThat(ev.signal()).isEmpty();
        assertThat(ev.decision()).contains("weak volume");
    }

    @Test
    void noPremarketTradingMeansNoTrade() {
        List<Candle> bars = new ArrayList<>(SmallCapFixture.breakout().subList(3, 5));
        assertThat(rules().evaluate(GAPR, PREV, bars, at(DAY, 9, 32)).decision()).contains("no premarket");
    }

    @Test
    void outsideTheEntryWindowOnlyWatches() {
        var ev = rules("trader.smallcap.entry-end", "09:31")
                .evaluate(GAPR, PREV, SmallCapFixture.breakout(), at(DAY, 9, 32));
        assertThat(ev.signal()).isEmpty();
        assertThat(ev.decision()).startsWith("watching");
    }

    @Test
    void delayedDataIsNeverTraded() {
        // As on the first live morning: at 09:44 the newest bar IBKR returned started at 09:28.
        List<Candle> bars = SmallCapFixture.premarket();
        var ev = rules().evaluate(GAPR, PREV, bars, at(DAY, 9, 44).plusSeconds(15));
        assertThat(ev.signal()).isEmpty();
        assertThat(ev.decision()).contains("market data is 14 minutes behind");
        // real-time: the 09:31 bar completed a moment ago, so this is fine
        assertThat(rules().evaluate(GAPR, PREV, SmallCapFixture.breakout(), at(DAY, 9, 32).plusSeconds(15))
                .decision()).startsWith("SIGNAL");
    }

    /** Since 6 December 2026 shares also trade from 21:00 to 04:00, and IBKR sends those minutes too. */
    @Test
    void aNightPriceNeverSetsThePremarketHigh() {
        var ev = rules().evaluate(GAPR, PREV, SmallCapFixture.withNight(SmallCapFixture.breakout()), at(DAY, 9, 32));
        assertThat(ev.premarketHigh()).isEqualByComparingTo("6.50");
        assertThat(ev.premarketHighAt()).isEqualTo(java.time.LocalTime.of(8, 0));
        assertThat(ev).as("night minutes change nothing at all")
                .isEqualTo(rules().evaluate(GAPR, PREV, SmallCapFixture.breakout(), at(DAY, 9, 32)));
        assertThat(ev.signal()).isPresent();
    }

    @Test
    void nightVolumeNeverCountsTowardsTheMinimum() {
        var ev = rules("trader.smallcap.min-premarket-volume", "600001")
                .evaluate(GAPR, PREV, SmallCapFixture.withNight(SmallCapFixture.breakout()), at(DAY, 9, 32));
        assertThat(ev.premarketVolume()).isEqualTo(600_000);
        assertThat(ev.signal()).isEmpty();
        assertThat(ev.decision()).contains("premarket volume 600000 < 600001");
    }

    @Test
    void thePremarketStartsWithTheMinuteOfFourOClock() {
        List<Candle> bars = SmallCapFixture.breakout();
        bars.addFirst(bar(at(DAY, 4, 0), "5.50", "6.55", "5.40", "5.60", 50_000));
        var ev = rules().evaluate(GAPR, PREV, SmallCapFixture.withNight(bars), at(DAY, 9, 32));
        assertThat(ev.premarketHigh()).isEqualByComparingTo("6.55");
        assertThat(ev.premarketHighAt()).isEqualTo(java.time.LocalTime.of(4, 0));
        assertThat(ev.premarketVolume()).isEqualTo(650_000);
    }

    @Test
    void onlyNightTradingIsNoPremarketTrading() {
        List<Candle> open = new ArrayList<>(SmallCapFixture.breakout().subList(3, 5));
        assertThat(rules().evaluate(GAPR, PREV, SmallCapFixture.withNight(open), at(DAY, 9, 32)).decision()).contains("no premarket");
        assertThat(rules().evaluate(GAPR, PREV, SmallCapFixture.withNight(List.of()), at(DAY, 9, 32)).decision()).contains("no premarket");
    }

    /** Four o'clock in New York, summer and winter. */
    @Test
    void theClockIsNewYorksInSummerToo() {
        java.time.LocalDate july = java.time.LocalDate.of(2027, 7, 6);
        List<Candle> bars = List.of(bar(at(july, 3, 59), "5", "9", "5", "5", 900_000), bar(at(july, 4, 0), "5", "6.10", "5", "6", 600_000),
                bar(at(july, 9, 30), "6", "6.20", "6", "6.20", 80_000));
        var ev = rules().evaluate(GAPR, PREV, bars, at(july, 9, 31));
        assertThat(ev.premarketHigh()).isEqualByComparingTo("6.10");
        assertThat(ev.premarketVolume()).isEqualTo(600_000);
    }

    @Test
    void recordsWhenThePremarketHighWasSet() {
        var ev = rules().evaluate(GAPR, PREV, SmallCapFixture.breakout(), at(DAY, 9, 32));
        assertThat(ev.premarketHighAt()).isEqualTo(java.time.LocalTime.of(8, 0));
        var skipped = rules().evaluate(GAPR, new BigDecimal("6.00"), SmallCapFixture.breakout(), at(DAY, 9, 32));
        assertThat(skipped.premarketHighAt()).isEqualTo(java.time.LocalTime.of(8, 0));   // logged for skips too
    }
}
