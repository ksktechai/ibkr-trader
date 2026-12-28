package nz.co.ksktech.trader.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Turns IBKR's {@code $LEDGER:ALL} account summary into an {@link AccountState}.
 * Keys arrive as {@code CURRENCY:TAG}, and IBKR prefixes the tags: {@code USD:$LEDGER-CashBalance}.
 * The prefix is stripped, so both {@code $LEDGER-CashBalance} and {@code CashBalance} are understood.
 */
public final class LedgerParser {

    private static final String PREFIX = "$LEDGER-";

    private LedgerParser() {
    }

    public static AccountState parse(Map<String, String> raw) {
        Map<String, Map<String, String>> byCurrency = new TreeMap<>();
        raw.forEach((key, value) -> {
            String[] parts = key.split(":", 2);
            if (parts.length != 2) return;
            String tag = parts[1].startsWith(PREFIX) ? parts[1].substring(PREFIX.length()) : parts[1];
            byCurrency.computeIfAbsent(parts[0], c -> new TreeMap<>()).put(tag, value);
        });

        Map<String, BigDecimal> cash = new TreeMap<>();
        byCurrency.forEach((currency, tags) -> {
            if (!"BASE".equals(currency) && tags.containsKey("CashBalance")) {
                cash.put(currency, number(tags.get("CashBalance")));
            }
        });
        Map<String, String> usd = byCurrency.getOrDefault("USD", Map.of());
        BigDecimal usdCash = number(usd.getOrDefault("CashBalance", "0"));
        BigDecimal usdNetLiq = number(usd.getOrDefault("NetLiquidationByCurrency", usdCash.toPlainString()));
        return new AccountState(usdCash, usdNetLiq, cash);
    }

    /**
     * How much of the account's own (base) currency one US dollar is worth, e.g. 0.9 for a EUR account and 1 for a
     * USD account. Empty when IBKR didn't send a usable rate: callers must not guess.
     */
    public static Optional<BigDecimal> usdRate(Map<String, String> raw) {
        String v = raw.getOrDefault("USD:" + PREFIX + "ExchangeRate", raw.get("USD:ExchangeRate"));
        BigDecimal rate = v == null ? BigDecimal.ZERO : number(v);
        return rate.signum() > 0 ? Optional.of(rate) : Optional.empty();
    }

    /** An amount in the account's base currency, in USD. IBKR reports the day's P&amp;L in the base currency. */
    public static BigDecimal toUsd(BigDecimal baseAmount, BigDecimal usdRate) {
        return baseAmount.divide(usdRate, 2, RoundingMode.HALF_UP);
    }

    /** One short line per currency for the log: cash, net liquidation and exchange rate. */
    public static String summary(Map<String, String> raw) {
        StringBuilder sb = new StringBuilder();
        new TreeMap<>(raw).forEach((key, value) -> {
            String k = key.replace(PREFIX, "");
            if (k.endsWith(":CashBalance") || k.endsWith(":NetLiquidationByCurrency") || k.endsWith(":ExchangeRate")) {
                if (!sb.isEmpty()) sb.append(", ");
                sb.append(k).append('=').append(value);
            }
        });
        return sb.isEmpty() ? "(no ledger values)" : sb.toString();
    }

    private static BigDecimal number(String s) {
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }
}
