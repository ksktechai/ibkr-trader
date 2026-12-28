package nz.co.ksktech.trader.core;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Account figures. {@code settledCash} and {@code netLiquidation} are USD, what a cash account may spend on
 * US stocks. {@code cashByCurrency} lists every currency's cash balance (e.g. NZD), for reporting only.
 */
public record AccountState(BigDecimal settledCash, BigDecimal netLiquidation, Map<String, BigDecimal> cashByCurrency) {

    public AccountState {
        cashByCurrency = Map.copyOf(cashByCurrency);
    }

    public AccountState(BigDecimal settledCash, BigDecimal netLiquidation) {
        this(settledCash, netLiquidation, Map.of("USD", settledCash));
    }
}
