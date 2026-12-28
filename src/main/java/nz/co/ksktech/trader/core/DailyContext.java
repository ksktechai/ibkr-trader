package nz.co.ksktech.trader.core;

import java.math.BigDecimal;

/**
 * What the strategy needs to know from previous days, loaded once before the open.
 *
 * @param avgOpeningRangeVolume average volume of the opening range over the lookback days
 */
public record DailyContext(BigDecimal prevHigh, BigDecimal prevLow, BigDecimal prevClose, long avgOpeningRangeVolume) {
}
