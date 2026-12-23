package nz.co.ksktech.trader.engine;

import nz.co.ksktech.trader.core.Candle;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The read-only check says whether IBKR's bars are real-time or about 15 minutes behind. */
class MarketDataFreshnessTest {

    static final ZoneId NY = ZoneId.of("America/New_York");
    static final Instant NOW = ZonedDateTime.of(2026, 12, 23, 8, 45, 20, 0, NY).toInstant();

    /** 1-minute bars from 04:00 New York up to (not including) {@code lastStartMinutesAgo} before NOW. */
    static List<Candle> barsUntil(int lastStartMinutesAgo) {
        List<Candle> out = new ArrayList<>();
        Instant end = NOW.minusSeconds(60L * lastStartMinutesAgo);
        for (Instant t = ZonedDateTime.of(2026, 12, 23, 4, 0, 0, 0, NY).toInstant(); !t.isAfter(end); t = t.plusSeconds(60)) {
            out.add(new Candle(t, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, 100));
        }
        return out;
    }

    @Test
    void freshBarsAreRealTime() {
        assertThat(ConnectionCheck.freshness(barsUntil(1), NOW, NY)).startsWith("REAL-TIME").contains("New York");
    }

    @Test
    void barsFifteenMinutesBehindAreDelayed() {
        assertThat(ConnectionCheck.freshness(barsUntil(16), NOW, NY)).startsWith("DELAYED").contains("MARKETDATA.md");
    }

    @Test
    void noBarsOrOnlyOldOnesMeanTheMarketIsClosed() {
        assertThat(ConnectionCheck.freshness(List.of(), NOW, NY)).contains("market closed");
        assertThat(ConnectionCheck.freshness(barsUntil(200), NOW, NY)).contains("market closed or quiet");
    }

    @Test
    void theBarStillFormingIsIgnored() {
        List<Candle> bars = barsUntil(1);
        bars.add(new Candle(NOW.minusSeconds(20), BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, 1));
        assertThat(ConnectionCheck.freshness(bars, NOW, NY)).startsWith("REAL-TIME");
    }
}
