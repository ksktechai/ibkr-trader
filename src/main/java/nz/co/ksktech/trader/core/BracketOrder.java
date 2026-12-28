package nz.co.ksktech.trader.core;

import java.math.BigDecimal;

/** A long entry with its take-profit and stop attached. All three go to the broker together. */
public record BracketOrder(Instrument instrument, long quantity, BigDecimal entryLimit, BigDecimal stop, BigDecimal target) {

    public BracketOrder {
        if (quantity <= 0) throw new IllegalArgumentException("quantity must be positive");
        if (!(stop.compareTo(entryLimit) < 0 && entryLimit.compareTo(target) < 0)) {
            throw new IllegalArgumentException("need stop < entry < target, got " + stop + " / " + entryLimit + " / " + target);
        }
    }

    public BigDecimal notional() {
        return entryLimit.multiply(BigDecimal.valueOf(quantity));
    }
}
