package nz.co.ksktech.trader.reconcile;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.core.Candle;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.reconcile.ReplayFixture.GAPR;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * From the independent review of 29 December 2026: the replay fills an order sent at 09:32:15 at the price of 09:32:00. The old series is kept on purpose, so this test holds
 * it still, with its fault. The second series without it is AfterOrder (AfterOrderTest has the same prices).
 */
class ReplayTimingTest {
    final SmallCapReplay replay = new SmallCapReplay(TestSupport.config("trader.strategy.kind", "smallcap"));

    /** 6.62 is only there at 09:32:00. From then on the stock is above the limit of 6.64. */
    static List<Candle> gone() {
        List<Candle> bars = new ArrayList<>(ReplayFixture.day());
        bars.removeIf(b -> !b.start().isBefore(at(DAY, 9, 32)));
        bars.add(bar(at(DAY, 9, 32), "6.62", "6.90", "6.62", "6.85", 90_000));
        for (var t = at(DAY, 9, 33); t.isBefore(at(DAY, 16, 0)); t = t.plusSeconds(60)) bars.add(bar(t, "7.00", "7.40", "6.95", "7.00", 10_000));
        return bars;
    }

    @Test void theOldSeriesStillUsesAPriceFromBeforeTheOrder() {
        for (LocalTime seen : List.of(LocalTime.of(9, 31, 15), LocalTime.of(9, 32, 45))) {
            var args = List.of(new SmallCapReplay.Watched(GAPR, seen));
            var day = replay.replay(DAY, args, Map.of(GAPR.key(), gone()), Map.of(GAPR.key(), new BigDecimal("5.00")), new BigDecimal("1000"), LocalTime.of(16, 0)).getFirst();
            var virtual = replay.virtualTrades(DAY, args, java.util.Set.of(), Map.of(GAPR.key(), gone()), Map.of(GAPR.key(), new BigDecimal("5.00")), new BigDecimal("1000"), LocalTime.of(16, 0)).getFirst();
            assertThat(day.order()).isNotNull();
            assertThat(day.trade()).as("daily replay, seen at " + seen).satisfies(t -> { assertThat(t.entryPrice()).isEqualByComparingTo("6.62"); assertThat(t.entryTime()).isBefore(day.sentAt()); });
            assertThat(virtual.trade()).as("virtual trade, seen at " + seen).isEqualTo(day.trade());
        }
    }
}
