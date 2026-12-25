package nz.co.ksktech.trader.risk;

import java.math.BigDecimal;

/**
 * Pure: small caps stop for the day once the losses leave less than half a full loss of room under the daily limit.
 * Comparing with the limit alone let a third trade through: two real full losses are 2 x 59.94 = 119.88, just under
 * 120 (found 24 Dec 2026). Used by the live engine and the replay alike.
 */
public final class DailyLossStop {

    private DailyLossStop() {
    }

    /**
     * @param realised        the day's closed trades after fees, negative for a loss
     * @param dailyLimit      the most a day should lose
     * @param maxLossPerTrade the planned worst case of one trade
     */
    public static boolean reached(BigDecimal realised, BigDecimal dailyLimit, BigDecimal maxLossPerTrade) {
        if (realised.signum() >= 0) return false;
        BigDecimal room = dailyLimit.add(realised);
        return room.signum() <= 0 || room.multiply(BigDecimal.TWO).compareTo(maxLossPerTrade) < 0;
    }
}
