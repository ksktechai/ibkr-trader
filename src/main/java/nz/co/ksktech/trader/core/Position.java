package nz.co.ksktech.trader.core;

import java.math.BigDecimal;

public record Position(Instrument instrument, long quantity, BigDecimal averageCost) {
}
