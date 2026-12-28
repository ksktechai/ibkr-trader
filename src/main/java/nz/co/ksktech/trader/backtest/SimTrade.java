package nz.co.ksktech.trader.backtest;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** One simulated round trip. {@code pnl} is after commissions. */
public record SimTrade(LocalDate date, String symbol, long quantity, Instant entryTime, BigDecimal entryPrice,
                       Instant exitTime, BigDecimal exitPrice, String exitReason, BigDecimal fees, BigDecimal pnl) {

    public static String csvHeader() {
        return "date,symbol,qty,entry_time,entry,exit_time,exit,reason,fees,pnl";
    }

    public String csv() {
        return String.join(",", date.toString(), symbol, Long.toString(quantity), entryTime.toString(),
                entryPrice.toPlainString(), exitTime.toString(), exitPrice.toPlainString(), exitReason,
                fees.toPlainString(), pnl.toPlainString());
    }
}
