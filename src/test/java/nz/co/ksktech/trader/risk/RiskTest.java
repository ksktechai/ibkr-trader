package nz.co.ksktech.trader.risk;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.strategy.Signal;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RiskTest {

    private final TraderConfig cfg = TestSupport.config();
    private final CommissionModel fees = new CommissionModel(cfg.commission());
    private final PositionSizer sizer = new PositionSizer(cfg.risk(), fees);
    private final RiskGuard guard = new RiskGuard(cfg, fees);
    private final AccountState cash1000 = new AccountState(new BigDecimal("1000"), new BigDecimal("1000"));
    private final Signal signal = new Signal(SOXL, new BigDecimal("31.24"), new BigDecimal("30.40"),
            new BigDecimal("32.92"), "test");

    @Test
    void fixedPricingHasOneDollarMinimum() {
        assertThat(fees.perOrder(15, new BigDecimal("31"))).isEqualByComparingTo("1.00");
        assertThat(fees.perOrder(400, new BigDecimal("31"))).isEqualByComparingTo("2.00");
    }

    @Test
    void sizeKeepsWorstCaseWithinLimitIncludingFees() {
        long qty = sizer.size(signal, cash1000.settledCash());
        // 0.84 risk/share: 15 shares = 12.60 + 2.00 fees = 14.60 <= 15; 16 shares = 13.44 + 2 = 15.44 > 15
        assertThat(qty).isEqualTo(15);
        assertThat(sizer.worstCaseLoss(qty, signal)).isLessThanOrEqualTo(new BigDecimal("15"));
    }

    @Test
    void sizeIsCappedByCashAndPositionLimit() {
        Signal tightStop = new Signal(SOXL, new BigDecimal("31.24"), new BigDecimal("31.14"),
                new BigDecimal("31.44"), "tight");
        assertThat(sizer.size(tightStop, new BigDecimal("1000"))).isEqualTo(19);  // 600 / 31.24
        assertThat(sizer.size(tightStop, new BigDecimal("200"))).isEqualTo(6);    // 200 / 31.24
    }

    @Test
    void approvesAValidOrder() {
        RiskDecision d = guard.check(order(15), cash1000, 0, BigDecimal.ZERO, 0, false, at(DAY, 9, 50));
        assertThat(d.approved()).as(d.rejections().toString()).isTrue();
    }

    @Test
    void liveBotRefusesBacktestOnlySymbols_backtestAllowsThem() {
        TraderConfig c = TestSupport.config("trader.instruments[2].symbol", "NVDA",
                "trader.instruments[2].primary-exchange", "NASDAQ", "trader.instruments[2].currency", "USD",
                "trader.instruments[2].live", "false");
        Instrument nvda = new Instrument("NVDA", "SMART", "NASDAQ", "USD");
        BracketOrder o = new BracketOrder(nvda, 10, new BigDecimal("25"), new BigDecimal("24"), new BigDecimal("27"));

        RiskDecision live = new RiskGuard(c, fees).check(o, cash1000, 0, BigDecimal.ZERO, 0, false, at(DAY, 9, 50));
        assertThat(live.approved()).isFalse();
        assertThat(live.rejections()).anyMatch(r -> r.startsWith("instrument not allowed"));

        RiskDecision backtest = RiskGuard.forBacktest(c, fees).check(o, cash1000, 0, BigDecimal.ZERO, 0, false,
                at(DAY, 9, 50));
        assertThat(backtest.approved()).as(backtest.rejections().toString()).isTrue();
    }

    @Test
    void rejectsTheCanadianListing() {
        Instrument betaPro = new Instrument("SOXL", "SMART", "TSE", "CAD");
        BracketOrder o = new BracketOrder(betaPro, 10, new BigDecimal("25"), new BigDecimal("24"), new BigDecimal("27"));
        RiskDecision d = guard.check(o, cash1000, 0, BigDecimal.ZERO, 0, false, at(DAY, 9, 50));
        assertThat(d.approved()).isFalse();
        assertThat(d.rejections()).anyMatch(r -> r.startsWith("instrument not allowed"));
    }

    @Test
    void rejectsEachBrokenRule() {
        assertThat(guard.check(order(15), cash1000, 1, BigDecimal.ZERO, 0, false, at(DAY, 9, 50)).rejections())
                .anyMatch(r -> r.startsWith("daily trade limit"));
        assertThat(guard.check(order(15), cash1000, 0, new BigDecimal("-40"), 0, false, at(DAY, 9, 50)).rejections())
                .anyMatch(r -> r.startsWith("weekly loss limit"));
        assertThat(guard.check(order(15), cash1000, 0, BigDecimal.ZERO, 0, false, at(DAY, 12, 0)).rejections())
                .anyMatch(r -> r.startsWith("outside entry window"));
        assertThat(guard.check(order(15), cash1000, 0, BigDecimal.ZERO, 0, true, at(DAY, 9, 50)).rejections())
                .contains("bot is paused");
        assertThat(guard.check(order(15), cash1000, 0, BigDecimal.ZERO, 1, false, at(DAY, 9, 50)).rejections())
                .contains("already holding a position");
        AccountState poor = new AccountState(new BigDecimal("100"), new BigDecimal("100"));
        assertThat(guard.check(order(15), poor, 0, BigDecimal.ZERO, 0, false, at(DAY, 9, 50)).rejections())
                .anyMatch(r -> r.startsWith("not enough settled cash"));
        assertThat(guard.check(order(19), cash1000, 0, BigDecimal.ZERO, 0, false, at(DAY, 9, 50)).rejections())
                .anyMatch(r -> r.startsWith("worst-case loss too high"));
    }

    @Test
    void bracketMustHaveStopBelowEntryBelowTarget() {
        assertThatThrownBy(() -> new BracketOrder(SOXL, 1, new BigDecimal("30"), new BigDecimal("31"), new BigDecimal("32")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private BracketOrder order(long qty) {
        return new BracketOrder(SOXL, qty, signal.entryLimit(), signal.stop(), signal.target());
    }
}
