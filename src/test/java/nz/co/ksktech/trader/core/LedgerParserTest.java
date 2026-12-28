package nz.co.ksktech.trader.core;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LedgerParserTest {

    /** Keys exactly as IBKR sent them in the first paper-account log (20 Dec 2026). */
    @Test
    void readsPrefixedTagsAsIbkrSendsThem() {
        Map<String, String> raw = Map.of(
                "BASE:$LEDGER-CashBalance", "1000000.00",
                "BASE:$LEDGER-Currency", "BASE",
                "NZD:$LEDGER-CashBalance", "998300.00",
                "NZD:$LEDGER-ExchangeRate", "1.00",
                "USD:$LEDGER-CashBalance", "1000.00",
                "USD:$LEDGER-NetLiquidationByCurrency", "1000.00",
                "USD:$LEDGER-ExchangeRate", "1.70");
        AccountState a = LedgerParser.parse(raw);
        assertThat(a.settledCash()).isEqualByComparingTo("1000.00");
        assertThat(a.netLiquidation()).isEqualByComparingTo("1000.00");
        assertThat(a.cashByCurrency()).containsOnlyKeys("NZD", "USD");
        assertThat(a.cashByCurrency().get("NZD")).isEqualByComparingTo("998300.00");
        assertThat(LedgerParser.summary(raw)).contains("USD:CashBalance=1000.00").doesNotContain("$LEDGER");
    }

    @Test
    void noUsdMeansZeroUsd() {
        AccountState a = LedgerParser.parse(Map.of(
                "BASE:$LEDGER-CashBalance", "1000000.00", "NZD:$LEDGER-CashBalance", "1000000.00"));
        assertThat(a.settledCash()).isZero();
        assertThat(a.cashByCurrency()).containsEntry("NZD", new BigDecimal("1000000.00"));
    }

    @Test
    void unprefixedTagsStillWork() {
        assertThat(LedgerParser.parse(Map.of("USD:CashBalance", "250")).settledCash()).isEqualByComparingTo("250");
    }

    /** IBKR's day result comes in the account's own currency, not in USD. */
    @Test
    void baseCurrencyAmountsBecomeUsd() {
        var rate = LedgerParser.usdRate(Map.of("EUR:$LEDGER-ExchangeRate", "1.00", "USD:$LEDGER-ExchangeRate", "1.8561698"));
        assertThat(rate).isPresent();
        assertThat(LedgerParser.toUsd(new BigDecimal("-111.07"), rate.get())).isEqualByComparingTo("-59.84");
    }

    @Test
    void aUsdAccountNeedsNoConversion() {
        assertThat(LedgerParser.toUsd(new BigDecimal("-59.94"),
                LedgerParser.usdRate(Map.of("USD:ExchangeRate", "1.00")).orElseThrow())).isEqualByComparingTo("-59.94");
    }

    @Test
    void noUsableRateIsNeverGuessed() {
        assertThat(LedgerParser.usdRate(Map.of("EUR:ExchangeRate", "1.00"))).isEmpty();
        assertThat(LedgerParser.usdRate(Map.of("USD:ExchangeRate", "0"))).isEmpty();
        assertThat(LedgerParser.usdRate(Map.of("USD:ExchangeRate", "?"))).isEmpty();
    }
}
