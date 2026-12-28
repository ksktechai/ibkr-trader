package nz.co.ksktech.trader.smallcap;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.strategy.MarketTrend;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class MarketTrendTest {

    private static List<Candle> closes(int first, int step, int count) {
        List<Candle> out = new ArrayList<>();
        for (int k = 0; k < count; k++) {
            String px = Integer.toString(first + step * k);
            out.add(bar(at(DAY.minusDays(count - k), 9, 30), px, px, px, px, 1));
        }
        return out;
    }

    @Test
    void aboveOrBelowTheTwentyDayAverage() {
        assertThat(MarketTrend.label(closes(400, 2, 25), DAY, ET)).isEqualTo("up");
        assertThat(MarketTrend.label(closes(500, -2, 25), DAY, ET)).isEqualTo("down");
        assertThat(MarketTrend.label(closes(400, 2, 10), DAY, ET)).isEqualTo("unknown");
    }

    @Test
    void todaysBarIsNotUsed() {
        List<Candle> bars = closes(500, -2, 25);
        bars.add(bar(at(DAY, 9, 30), "900", "900", "900", "900", 1));   // today's, still forming
        assertThat(MarketTrend.label(bars, DAY, ET)).isEqualTo("down");
    }
}
