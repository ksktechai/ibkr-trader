package nz.co.ksktech.trader.research;

import nz.co.ksktech.trader.core.Candle;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MonteCarloTest {

    private static final LocalDate MON = LocalDate.of(2025, 1, 6);

    @Test
    void steadyWinnerHasAPositiveCautiousEdge() {
        List<MonteCarlo.Trade> ts = new ArrayList<>();
        for (int i = 0; i < 200; i++) ts.add(new MonteCarlo.Trade(MON.plusDays(i), i % 3 == 0 ? -1 : 1.2));
        MonteCarlo.Result r = MonteCarlo.run(ts, 1000, 1);
        assertThat(r.p50MeanPerTrade()).isCloseTo(0.47, org.assertj.core.data.Offset.offset(0.1));
        assertThat(r.cautiousEdgePositive()).isTrue();
        assertThat(r.p95MaxDrawdown()).isGreaterThanOrEqualTo(r.backtestMaxDrawdown() * 0.5);
    }

    @Test
    void aFewLuckyWeeksDoNotCount() {
        // mostly small losers, one huge week: the average is positive, the cautious end is not
        List<MonteCarlo.Trade> ts = new ArrayList<>();
        for (int i = 0; i < 100; i++) ts.add(new MonteCarlo.Trade(MON.plusDays(i), -0.2));
        ts.add(new MonteCarlo.Trade(MON.plusDays(200), 40));
        MonteCarlo.Result r = MonteCarlo.run(ts, 2000, 1);
        assertThat(ts.stream().mapToDouble(MonteCarlo.Trade::value).average().orElse(0)).isPositive();
        assertThat(r.cautiousEdgePositive()).isFalse();
        assertThat(r.describe("")).contains("NOT above zero");
    }

    @Test
    void sameTradesSameNumbers() {
        List<MonteCarlo.Trade> ts = List.of(new MonteCarlo.Trade(MON, 1), new MonteCarlo.Trade(MON.plusDays(8), -2),
                new MonteCarlo.Trade(MON.plusDays(15), 3));
        assertThat(MonteCarlo.run(ts, 500, 7)).isEqualTo(MonteCarlo.run(ts, 500, 7));
        assertThat(MonteCarlo.run(List.of(), 500, 7).runs()).isZero();
        assertThat(MonteCarlo.maxDrawdown(List.of(1.0, -2.0, -1.0, 4.0))).isEqualTo(3.0);
    }

    @Test
    void benchmarkComparesWithHoldingSpy() {
        ZoneId z = ZoneOffset.UTC;
        List<Candle> spy = List.of(bar(MON, 500, 501), bar(MON.plusDays(1), 501, 520), bar(MON.plusDays(2), 520, 550));
        Benchmark.Result r = Benchmark.compare(spy, z, MON, MON.plusDays(2), 50, 1000).orElseThrow();
        assertThat(r.holdPct()).isEqualTo(10.0);     // 500 -> 550
        assertThat(r.strategyPct()).isEqualTo(5.0);  // 50 on 1000
        assertThat(r.beatHold()).isFalse();
        assertThat(r.describe()).contains("did NOT beat holding");
        assertThat(Benchmark.compare(List.of(), z, MON, MON, 1, 1000)).isEmpty();
    }

    private static Candle bar(LocalDate d, double open, double close) {
        return new Candle(d.atTime(14, 30).toInstant(ZoneOffset.UTC), BigDecimal.valueOf(open),
                BigDecimal.valueOf(Math.max(open, close)), BigDecimal.valueOf(Math.min(open, close)),
                BigDecimal.valueOf(close), 1000);
    }
}
