package nz.co.ksktech.trader.broker;

import java.math.BigDecimal;

/**
 * A final state of one order, reported by the broker: filled, cancelled or rejected.
 * Intermediate states (submitted, partly filled) are not reported.
 */
public record OrderUpdate(String orderId, Role role, String symbol, Status status, long filledQuantity,
                          BigDecimal averagePrice, String message) {

    public enum Role { ENTRY, TAKE_PROFIT, STOP_LOSS, CLOSE }

    public enum Status { FILLED, CANCELLED, REJECTED }
}
