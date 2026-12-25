package nz.co.ksktech.trader.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * Leaves out price bars that can't be real. IBKR sometimes sends a bar with a price of 0 (or -1): one of those makes a
 * day's low zero, and with it a stop or a range that means nothing.
 */
public final class PriceBars {

    private PriceBars() {
    }

    public static boolean usable(Candle c) {
        return c.open().signum() > 0 && c.high().signum() > 0 && c.low().signum() > 0 && c.close().signum() > 0;
    }

    /** Bars of a few minutes: a bad one counts as minutes without a trade. */
    public static List<Candle> intraday(List<Candle> bars) {
        return bars.stream().filter(PriceBars::usable).toList();
    }

    /**
     * Daily bars. A bad one is left out, today's unfinished one too. Only the last finished day is an error: the bot
     * takes "yesterday's close" from it and must not take the day before for it without a word.
     */
    public static List<Candle> daily(List<Candle> bars, LocalDate today, ZoneId zone) {
        Candle yesterday = bars.stream().filter(c -> c.start().atZone(zone).toLocalDate().isBefore(today))
                .reduce((a, b) -> b).orElse(null);
        if (yesterday != null && !usable(yesterday)) {
            throw new IllegalStateException("IBKR sent the last daily bar without a price: " + yesterday);
        }
        return intraday(bars);
    }

    /** For prices that arrive as a number that isn't one. */
    public static BigDecimal price(double v) {
        return Double.isFinite(v) ? BigDecimal.valueOf(v) : BigDecimal.ZERO;
    }
}
