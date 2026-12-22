package nz.co.ksktech.trader.core;

import java.math.BigDecimal;
import java.time.Instant;

/** One price bar. {@code start} is the bar's opening time. */
public record Candle(Instant start, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close, long volume) {
}
