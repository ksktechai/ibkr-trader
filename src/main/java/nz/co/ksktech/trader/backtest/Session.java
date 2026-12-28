package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.core.Candle;

import java.time.LocalDate;
import java.util.List;

/** One trading day of 5-minute regular-hours bars for one instrument, oldest first. */
public record Session(LocalDate date, List<Candle> bars) {
}
