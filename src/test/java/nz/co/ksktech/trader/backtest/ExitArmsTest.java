package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.core.Candle;
import org.junit.jupiter.api.Test;

import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.backtest.ExitArms.Arm.*;
import static org.assertj.core.api.Assertions.assertThat;

/** With invented prices only. */
class ExitArmsTest {
    final LaterFillsTest f = new LaterFillsTest();
    final ExitArms arms = new ExitArms(new LaterFills(TestSupport.config("trader.strategy.kind", "smallcap"), Backtester.Costs.standard(), LaterFills.Source.EVERY_MINUTE));

    ExitArms.Result play(List<Candle> bars) { return arms.play(f.order, DAY, bars, at(DAY, 9, 35).plusSeconds(15), at(DAY, 9, 40).plusSeconds(15), LaterFillsTest.FULL); }

    /** Limit 4.85, stop 4.55: 2R is 5.45, 3R is 5.75. */
    @Test void theSamePurchaseAndOnlyTheTargetDiffers() {
        var r = play(LaterFillsTest.day(16, 0, "5.00 5.05 4.95 5.00", "4.90 4.95 4.80 4.90", "5.00 5.80 4.95 5.70"));
        assertThat(r.counts()).isTrue();
        assertThat(r.arms().get(R2).trade().exitPrice()).isEqualByComparingTo("5.45");
        assertThat(r.arms().get(R3).trade().exitPrice()).isEqualByComparingTo("5.75");
        assertThat(r.arms().get(NONE).trade().exitReason()).isEqualTo("close");
        assertThat(r.arms().values()).extracting(x -> x.trade().entryPrice()).allMatch(p -> p.compareTo(LaterFillsTest.n("4.85")) == 0);
    }

    @Test void aGapBelowTheStopIsTheSameLossForAll() {
        var r = play(LaterFillsTest.day(16, 0, "5.00 5.05 4.95 5.00", "4.20 4.30 4.10 4.15"));
        assertThat(r.arms().values()).extracting(x -> x.trade().exitPrice()).allMatch(p -> p.compareTo(LaterFillsTest.n("4.19")) == 0);
    }

    /** 2R was reached, but the stock then stood still until the close: without a target there is no price to sell at, so the order counts nowhere. */
    @Test void anOrderCountsInAllThreeOrInNone() {
        List<Candle> bars = LaterFillsTest.day(16, 0, "5.00 5.05 4.95 5.00", "4.90 4.95 4.80 4.90", "5.00 5.50 4.95 5.40").stream()
                .map(b -> b.start().isAfter(at(DAY, 9, 40)) ? new Candle(b.start(), b.close(), b.close(), b.close(), b.close(), 0) : b).toList();
        var r = play(bars);
        assertThat(r.arms().get(R2).outcome()).isEqualTo(LaterFills.Outcome.FILLED);
        assertThat(r.arms().get(NONE).outcome()).isEqualTo(LaterFills.Outcome.INCOMPLETE);
        assertThat(r.counts()).isFalse();
    }
}
