package nz.co.ksktech.trader.strategy;

import nz.co.ksktech.trader.core.Candle;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * The day's market backdrop, as a label for the candidate log (not a trading rule): is QQQ's last close above or
 * below its 20-day average? Breakouts are said to work better in an up-trend; the log will show whether ours do.
 * Pure: completed daily bars before {@code day} only.
 */
public final class MarketTrend {

    public static final int DAYS = 20;

    private MarketTrend() {
    }

    public static String label(List<Candle> daily, LocalDate day, ZoneId zone) {
        List<Candle> before = daily.stream().filter(b -> b.start().atZone(zone).toLocalDate().isBefore(day)).toList();
        if (before.size() < DAYS) return "unknown";
        List<Candle> last = before.subList(before.size() - DAYS, before.size());
        BigDecimal avg = last.stream().map(Candle::close).reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(DAYS), 4, RoundingMode.HALF_UP);
        return before.getLast().close().compareTo(avg) >= 0 ? "up" : "down";
    }
}
