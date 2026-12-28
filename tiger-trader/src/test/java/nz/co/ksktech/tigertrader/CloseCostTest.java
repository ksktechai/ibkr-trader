package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class CloseCostTest {

    private static OptionQuote q(Double bid, Double ask) {
        return new OptionQuote(LocalDate.of(2027, 1, 29), new BigDecimal("690"), "PUT", bid, ask, -0.3);
    }

    @Test
    void realCostIsShortAskMinusLongBid() {
        CloseCost c = CloseCost.of(q(1.50, 1.55), q(1.00, 1.05), 0.15);
        assertThat(c.real()).isTrue();
        assertThat(c.value()).isEqualTo(0.55);
        assertThat(c.mid()).isEqualTo(0.50);   // mid would have said take profit earlier
        assertThat(c.describe()).isEqualTo("0.55 (mid 0.50)");
    }

    @Test
    void wideQuotesFallBackToMidAndSaySo() {
        CloseCost c = CloseCost.of(q(1.20, 1.80), q(1.00, 1.05), 0.15);
        assertThat(c.real()).isFalse();
        assertThat(c.value()).isEqualTo(c.mid());
        assertThat(c.describe()).contains("quotes too wide");
    }

    @Test
    void longPutWithNoBidCountsAsZero() {
        CloseCost c = CloseCost.of(q(0.05, 0.10), q(null, 0.05), 0.15);
        assertThat(c.real()).isTrue();
        assertThat(c.value()).isEqualTo(0.10);
    }

    @Test
    void realCreditAtEntryIsShortBidMinusLongAsk() {
        assertThat(CloseCost.realCredit(q(4.00, 4.10), q(2.90, 3.00))).isEqualTo(1.00);
    }

    @Test
    void stopTriggersSoonerOnRealCostThanOnMid() {
        // credit 0.64, stop at 2x = 1.28: mid 1.25 would hold, real 1.30 stops
        CloseCost c = CloseCost.of(q(1.60, 1.65), q(0.35, 0.40), 0.15);
        assertThat(c.mid()).isLessThan(1.28);
        assertThat(c.value()).isGreaterThanOrEqualTo(1.28);
    }
}
