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
}
