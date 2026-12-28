package nz.co.ksktech.trader.smallcap;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.strategy.CandidateLabels;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class CandidateLabelsTest {

    @Test
    void averageDailyVolumeUsesCompletedDaysOnly() {
        List<Candle> daily = List.of(
                bar(at(DAY.minusDays(3), 9, 30), "1", "1", "1", "1", 100_000),
                bar(at(DAY.minusDays(2), 9, 30), "1", "1", "1", "1", 200_000),
                bar(at(DAY.minusDays(1), 9, 30), "1", "1", "1", "1", 300_000),
                bar(at(DAY, 9, 30), "1", "1", "1", "1", 9_000_000));   // today: ignored
        assertThat(CandidateLabels.averageDailyVolume(daily, DAY, ET, 5)).isEqualTo(200_000);
        assertThat(CandidateLabels.averageDailyVolume(daily, DAY, ET, 2)).isEqualTo(250_000);
        assertThat(CandidateLabels.averageDailyVolume(List.of(), DAY, ET, 5)).isZero();
    }

    @Test
    void volumeSoFarAgainstAnAverageDay() {
        var bars = SmallCapFixture.breakout();   // 600k premarket + 50k + 80k
        assertThat(CandidateLabels.volumeVsAverageDay(bars, 365_000, at(DAY, 9, 32))).isEqualByComparingTo("2.00");
        assertThat(CandidateLabels.volumeVsAverageDay(bars, 0, at(DAY, 9, 32))).isNull();
    }

    @Test
    void fiveMinutesWithoutTradesAfterTheOpenCountsAsALikelyHalt() {
        List<Candle> bars = new ArrayList<>(SmallCapFixture.premarket());        // premarket gaps don't count
        bars.add(bar(at(DAY, 9, 30), "6", "6", "6", "6", 50_000));
        bars.add(bar(at(DAY, 9, 31), "6", "6", "6", "6", 50_000));
        bars.add(bar(at(DAY, 9, 37), "6", "6", "6", "6", 50_000));              // 09:32-09:36 missing: halt
        bars.add(bar(at(DAY, 9, 38), "6", "6", "6", "6", 50_000));
        bars.add(bar(at(DAY, 9, 42), "6", "6", "6", "6", 50_000));              // 3 missing: not a halt
        var h = CandidateLabels.likelyHalts(bars, at(DAY, 9, 45), ET);
        assertThat(h.count()).isEqualTo(1);
        assertThat(h.last()).isEqualTo(java.time.LocalTime.of(9, 32));
        assertThat(CandidateLabels.likelyHalts(SmallCapFixture.breakout(), at(DAY, 9, 32), ET).count()).isZero();
    }
}
