package nz.co.ksktech.trader.reconcile;

import nz.co.ksktech.trader.TestSupport;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.reconcile.ReplayFixture.GAPR;
import static org.assertj.core.api.Assertions.assertThat;

class SmallCapReplayTest {

    private final SmallCapReplay replay = new SmallCapReplay(TestSupport.config("trader.strategy.kind", "smallcap"));

    private nz.co.ksktech.trader.backtest.Backtester.DayReplay run(LocalTime firstSeen) {
        return replay.replay(DAY, List.of(new SmallCapReplay.Watched(GAPR, firstSeen)),
                Map.of(GAPR.key(), ReplayFixture.day()), Map.of(GAPR.key(), new BigDecimal("5.00")),
                new BigDecimal("1000"), LocalTime.of(16, 0)).getFirst();
    }

    @Test
    void replaysTheBreakoutFillAndTarget() {
        var r = run(LocalTime.of(9, 31, 15));
        assertThat(r.order()).isNotNull();
        assertThat(r.order().entryLimit()).isEqualByComparingTo("6.64");
        assertThat(r.sentAt()).isEqualTo(at(DAY, 9, 32).plusSeconds(15));
        assertThat(r.trade()).isNotNull();
        assertThat(r.trade().entryPrice()).isEqualByComparingTo("6.62");  // the 09:32 bar opened under the limit
        assertThat(r.trade().exitReason()).isEqualTo("target");
        assertThat(r.trade().exitPrice()).isEqualByComparingTo("7.32");
        assertThat(r.trade().pnl()).isPositive();
    }

    /** The daily comparison and every later replay of saved prices use the same premarket: 04:00 to 09:30. */
    @Test
    void nightMinutesChangeNoReplay() {
        var bars = new java.util.ArrayList<>(List.of(bar(at(DAY, 0, 0), "9.00", "9.50", "7.00", "8.00", 700_000)));
        bars.addAll(ReplayFixture.day());
        var seen = List.of(new SmallCapReplay.Watched(GAPR, LocalTime.of(9, 31, 15)));
        var prev = Map.of(GAPR.key(), new BigDecimal("5.00"));
        var cash = new BigDecimal("1000");
        assertThat(replay.replay(DAY, seen, Map.of(GAPR.key(), bars), prev, cash, LocalTime.of(16, 0)))
                .isEqualTo(replay.replay(DAY, seen, Map.of(GAPR.key(), ReplayFixture.day()), prev, cash, LocalTime.of(16, 0)));
        assertThat(replay.virtualTrades(DAY, seen, java.util.Set.of(), Map.of(GAPR.key(), bars), prev, cash, LocalTime.of(16, 0)))
                .isEqualTo(replay.virtualTrades(DAY, seen, java.util.Set.of(), Map.of(GAPR.key(), ReplayFixture.day()), prev, cash, LocalTime.of(16, 0)));
    }

    @Test
    void aStockIsOnlyReplayedFromWhenTheBotFirstSawIt() {
        // Seen first at 09:40: by then the high was broken long ago, so no chasing, as live.
        var r = run(LocalTime.of(9, 40, 15));
        assertThat(r.order()).isNull();
    }

    @Test
    void nothingWatchedMeansNoTrade() {
        var r = replay.replay(DAY, List.of(), Map.of(), Map.of(), new BigDecimal("1000"), LocalTime.of(16, 0)).getFirst();
        assertThat(r.order()).isNull();
        assertThat(r.signals()).isZero();
    }

    /** A second gapper that breaks its 3.20 premarket high at 09:40, after GAPR's trade has exited at 09:33. */
    private static List<nz.co.ksktech.trader.core.Candle> second(String afterBreakLow) {
        List<nz.co.ksktech.trader.core.Candle> bars = new java.util.ArrayList<>();
        bars.add(bar(at(DAY, 8, 0), "2.60", "3.20", "2.55", "3.00", 700_000));
        for (java.time.Instant t = at(DAY, 9, 30); t.isBefore(at(DAY, 9, 40)); t = t.plusSeconds(60)) {
            bars.add(bar(t, "3.05", "3.15", "3.00", "3.10", 50_000));
        }
        bars.add(bar(at(DAY, 9, 40), "3.10", "3.30", "3.08", "3.28", 90_000));   // the break
        bars.add(bar(at(DAY, 9, 41), "3.28", "3.30", afterBreakLow, "3.10", 60_000));
        for (java.time.Instant t = at(DAY, 9, 42); t.isBefore(at(DAY, 16, 0)); t = t.plusSeconds(60)) {
            bars.add(bar(t, "3.00", "3.02", "2.90", "2.95", 10_000));
        }
        return bars;
    }

    @Test
    void severalTradesADayOnePositionAtATime() {
        var other = new nz.co.ksktech.trader.core.Instrument("NEXT", "SMART", "NASDAQ", "USD");
        var all = replay.replay(DAY, List.of(new SmallCapReplay.Watched(GAPR, LocalTime.of(9, 31)),
                        new SmallCapReplay.Watched(other, LocalTime.of(9, 31))),
                Map.of(GAPR.key(), ReplayFixture.day(), other.key(), second("2.80")),
                Map.of(GAPR.key(), new BigDecimal("5.00"), other.key(), new BigDecimal("2.40")),
                new BigDecimal("6000"), LocalTime.of(16, 0));
        assertThat(all).extracting(r -> r.order().instrument().symbol()).containsExactly("GAPR", "NEXT");
        assertThat(all.get(0).trade().exitReason()).isEqualTo("target");
        assertThat(all.get(1).trade().exitReason()).isEqualTo("stop");
        assertThat(all.get(1).sentAt()).isAfter(all.get(0).trade().exitTime());
    }

    @Test
    void dailyLossStopEndsTheReplay() {
        var cfg = TestSupport.config("trader.strategy.kind", "smallcap", "trader.smallcap.daily-loss-limit-usd", "1");
        var other = new nz.co.ksktech.trader.core.Instrument("NEXT", "SMART", "NASDAQ", "USD");
        var third = new nz.co.ksktech.trader.core.Instrument("THRD", "SMART", "NYSE", "USD");
        // NEXT loses first (09:40); THRD's break comes later but the stop has been reached.
        var all = new SmallCapReplay(cfg).replay(DAY, List.of(new SmallCapReplay.Watched(other, LocalTime.of(9, 31)),
                        new SmallCapReplay.Watched(third, LocalTime.of(9, 31))),
                Map.of(other.key(), second("2.80"), third.key(), shifted(second("2.80"), 20)),
                Map.of(other.key(), new BigDecimal("2.40"), third.key(), new BigDecimal("2.40")),
                new BigDecimal("6000"), LocalTime.of(16, 0));
        assertThat(all).hasSize(1);
        assertThat(all.getFirst().trade().pnl()).isNegative();
    }

    private static List<nz.co.ksktech.trader.core.Candle> shifted(List<nz.co.ksktech.trader.core.Candle> bars, int minutes) {
        // Keeps premarket bars, moves regular-hours action later by padding quiet bars at the open.
        List<nz.co.ksktech.trader.core.Candle> out = new java.util.ArrayList<>();
        out.add(bars.getFirst());
        for (int k = 0; k < minutes; k++) {
            out.add(bar(at(DAY, 9, 30).plusSeconds(60L * k), "3.05", "3.15", "3.00", "3.10", 50_000));
        }
        for (var b : bars.subList(1, bars.size())) {
            var t = b.start().plusSeconds(60L * minutes);
            if (t.isBefore(at(DAY, 16, 0))) out.add(new nz.co.ksktech.trader.core.Candle(t, b.open(), b.high(), b.low(),
                    b.close(), b.volume()));
        }
        return out;
    }

    @Test
    void virtualTradesTakeEverySignalTheLiveLimitsWouldSkip() {
        var twin = new nz.co.ksktech.trader.core.Instrument("GAPZ", "SMART", "NYSE", "USD");
        var late = new nz.co.ksktech.trader.core.Instrument("LATE", "SMART", "NASDAQ", "USD");
        var bars = Map.of(GAPR.key(), ReplayFixture.day(), twin.key(), ReplayFixture.day(), late.key(), ReplayFixture.day());
        var prev = Map.of(GAPR.key(), new BigDecimal("5.00"), twin.key(), new BigDecimal("5.00"),
                late.key(), new BigDecimal("5.00"));
        var seen = List.of(new SmallCapReplay.Watched(GAPR, LocalTime.of(9, 31, 15)),
                new SmallCapReplay.Watched(twin, LocalTime.of(9, 31, 15)),
                new SmallCapReplay.Watched(late, LocalTime.of(9, 40, 15)));

        // Live rules: one position at a time, so the twin breaking in the same minute is never ordered.
        var live = replay.replay(DAY, seen, bars, prev, new BigDecimal("1000"), LocalTime.of(16, 0));
        assertThat(live).hasSize(1);

        var virtual = replay.virtualTrades(DAY, seen, java.util.Set.of(GAPR.key()), bars, prev,
                new BigDecimal("1000"), LocalTime.of(16, 0));
        assertThat(virtual).hasSize(3);
        assertThat(virtual.get(0).trade().exitReason()).isEqualTo("target");
        assertThat(virtual.get(0).watched()).isTrue();
        assertThat(virtual.get(1).instrument()).isEqualTo(twin);
        assertThat(virtual.get(1).watched()).isFalse();
        assertThat(virtual.get(1).trade().pnl()).isEqualByComparingTo(virtual.get(0).trade().pnl());
        assertThat(virtual.get(1).rMultiple()).isGreaterThan(BigDecimal.ONE);
        // Seen only after the break: no chasing, exactly as live.
        assertThat(virtual.get(2).order()).isNull();
        assertThat(virtual.get(2).rMultiple()).isNull();
    }
}
