package nz.co.ksktech.trader.risk;

import nz.co.ksktech.trader.core.Candle;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Should the stop have sold by now? Pure: bars in, answer out (docs/RECOVERY.md, "The stop is there but doesn't sell").
 * Suspected if a whole minute after the purchase ended at or below the stop, and the stock was traded in a later minute
 * too. Without that later trade the stock may be halted, and then a stop that works can't sell either. Bars are a reason
 * to look, not proof that the broker failed.
 */
public final class StopCheck {

    private static final LocalTime OPEN = LocalTime.of(9, 30);
    private static final LocalTime CLOSE = LocalTime.of(16, 0);
    /** The newest traded minute must have ended at most this long ago. */
    private static final Duration FRESH = Duration.ofMinutes(2);

    private StopCheck() {
    }

    /** The first minute that should have set off the stop, or empty. IBKR's stops only work in the regular session. */
    public static Optional<Candle> missed(List<Candle> minutes, BigDecimal stop, Instant boughtAt, ZoneId zone) {
        // The minute of the purchase is left out: part of it was before the purchase.
        Instant from = boughtAt.truncatedTo(ChronoUnit.MINUTES).plus(1, ChronoUnit.MINUTES);
        List<Candle> mine = traded(minutes).stream().filter(b -> !b.start().isBefore(from)).filter(b -> {
            LocalTime t = b.start().atZone(zone).toLocalTime();
            return !t.isBefore(OPEN) && t.isBefore(CLOSE);
        }).toList();
        for (int k = 0; k < mine.size() - 1; k++) {
            if (mine.get(k).close().compareTo(stop) <= 0) return Optional.of(mine.get(k));
        }
        return Optional.empty();
    }

    /** Was the stock traded in the last finished minutes? If not, it may be halted or the prices may be old. */
    public static boolean fresh(List<Candle> minutes, Instant now) {
        List<Candle> t = traded(minutes);
        return !t.isEmpty() && !t.getLast().start().plusSeconds(60).isBefore(now.minus(FRESH));
    }

    /** Minutes with a trade, each once and in the order of time. A minute with two different versions is left out. */
    private static List<Candle> traded(List<Candle> minutes) {
        Map<Instant, Optional<Candle>> byTime = new TreeMap<>();
        for (Candle c : minutes) {
            byTime.merge(c.start(), Optional.of(c), (a, b) -> a.equals(b) ? a : Optional.empty());
        }
        return byTime.values().stream().flatMap(Optional::stream).filter(c -> c.volume() > 0).toList();
    }
}
