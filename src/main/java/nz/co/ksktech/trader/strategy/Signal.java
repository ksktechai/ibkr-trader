package nz.co.ksktech.trader.strategy;

import nz.co.ksktech.trader.core.Instrument;

import java.math.BigDecimal;

/** A long trade idea: buy up to {@code entryLimit}, protect at {@code stop}, take profit at {@code target}. */
public record Signal(Instrument instrument, BigDecimal entryLimit, BigDecimal stop, BigDecimal target, String reason) {
}
