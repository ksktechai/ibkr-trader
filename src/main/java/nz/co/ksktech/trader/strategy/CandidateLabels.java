package nz.co.ksktech.trader.strategy;

import nz.co.ksktech.trader.core.Candle;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

/**
 * Labels for the small-cap candidate log (not trading rules). Pure: no I/O, no clock.
 */
public final class CandidateLabels {

    /** A US limit-up/limit-down trading pause lasts at least 5 minutes. */
    public static final long HALT_MINUTES = 5;

    private CandidateLabels() {
    }

    /** Average full-day volume over the last {@code days} completed daily bars before {@code day}; 0 if none. */
    public static long averageDailyVolume(List<Candle> daily, LocalDate day, ZoneId zone, int days) {
        List<Candle> before = daily.stream().filter(b -> b.start().atZone(zone).toLocalDate().isBefore(day)).toList();
        if (before.isEmpty()) return 0;
        List<Candle> last = before.subList(Math.max(0, before.size() - days), before.size());
        return Math.round(last.stream().mapToLong(Candle::volume).average().orElse(0));
    }

    /**
     * Volume traded today so far (premarket included, completed bars only) as a multiple of an average full day.
     * 3.0 = already three normal days' worth. Null when there is no average to compare with.
     */
    public static BigDecimal volumeVsAverageDay(List<Candle> intraday, long averageDayVolume, Instant now) {
        if (averageDayVolume <= 0) return null;
        long today = intraday.stream().filter(b -> !b.start().plusSeconds(60).isAfter(now)).mapToLong(Candle::volume).sum();
        return BigDecimal.valueOf(today).divide(BigDecimal.valueOf(averageDayVolume), 2, RoundingMode.HALF_UP);
    }

    /** A pause in trading of 5 minutes or more after the open: most likely a volatility halt. */
    public record Halts(int count, LocalTime last) {
    }

    /**
     * Counts gaps of 5+ minutes between consecutive 1-minute bars during regular hours (from 09:30, completed bars).
     * A busy small cap that stops printing for 5 minutes was almost certainly halted; on a quiet stock a gap can
     * just mean no trades, so read it together with the volume label.
     */
    public static Halts likelyHalts(List<Candle> intraday, Instant now, ZoneId zone) {
        List<Candle> rth = intraday.stream()
                .filter(b -> !b.start().atZone(zone).toLocalTime().isBefore(LocalTime.of(9, 30)))
                .filter(b -> !b.start().plusSeconds(60).isAfter(now))
                .toList();
        int count = 0;
        LocalTime last = null;
        for (int k = 1; k < rth.size(); k++) {
            long gap = Duration.between(rth.get(k - 1).start(), rth.get(k).start()).toMinutes() - 1;
            if (gap >= HALT_MINUTES) {
                count++;
                last = rth.get(k - 1).start().plusSeconds(60).atZone(zone).toLocalTime();
            }
        }
        return new Halts(count, last);
    }
}
