package nz.co.ksktech.tiger;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One option's quote at snapshot time. Prices are per share (multiply by {@code multiplier}, normally 100, for one
 * contract). Any field the broker didn't send is null.
 */
public record OptionQuote(String underlying, LocalDate expiry, BigDecimal strike, String right, Double bid,
                          Double ask, Double last, Integer volume, Integer openInterest, Double impliedVol,
                          Double delta, Double gamma, Double theta, Double vega, Integer multiplier) {

    /** Halfway between bid and ask, or null without both. */
    public Double mid() {
        return bid == null || ask == null || bid <= 0 || ask <= 0 ? null : (bid + ask) / 2;
    }
}
