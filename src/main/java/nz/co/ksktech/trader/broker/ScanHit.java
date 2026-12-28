package nz.co.ksktech.trader.broker;

import nz.co.ksktech.trader.core.Instrument;

/** One row from a market scanner: the stock and its rank (0 = top). */
public record ScanHit(Instrument instrument, int rank) {
}
