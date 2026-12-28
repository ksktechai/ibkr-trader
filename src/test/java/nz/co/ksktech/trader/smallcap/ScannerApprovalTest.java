package nz.co.ksktech.trader.smallcap;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.risk.CommissionModel;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.risk.RiskGuard;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.smallcap.SmallCapFixture.GAPR;
import static org.assertj.core.api.Assertions.assertThat;

/** The one safety-check change for the scanner: a scanner pick may trade, for that day only, if it is a US listing. */
class ScannerApprovalTest {

    private final AccountState cash = new AccountState(new BigDecimal("1000"), new BigDecimal("1000"));
    private final BracketOrder order = new BracketOrder(GAPR, 20, new BigDecimal("6.64"), new BigDecimal("6.30"),
            new BigDecimal("7.32"));

    private RiskGuard guard(String kind) {
        TraderConfig cfg = TestSupport.config("trader.strategy.kind", kind);
        return new RiskGuard(cfg, new CommissionModel(cfg.commission()));
    }

    private boolean allowed(RiskGuard g, Instant now) {
        return g.check(order, cash, 0, BigDecimal.ZERO, 0, false, now).approved();
    }

    @Test
    void unknownSymbolIsRefusedUntilTheScannerApprovesIt() {
        RiskGuard g = guard("smallcap");
        Instant now = at(DAY, 9, 32);
        assertThat(allowed(g, now)).isFalse();
        assertThat(g.approveScannerPick(GAPR, now)).isTrue();
        assertThat(allowed(g, now)).isTrue();
    }

    @Test
    void approvalLastsOneDay() {
        RiskGuard g = guard("smallcap");
        g.approveScannerPick(GAPR, at(DAY, 9, 32));
        assertThat(allowed(g, at(DAY.plusDays(1), 9, 32))).isFalse();
    }

    @Test
    void openingRangeModeNeverApprovesScannerPicks() {
        RiskGuard g = guard("orb");
        assertThat(g.approveScannerPick(GAPR, at(DAY, 9, 50))).isFalse();
        assertThat(allowed(g, at(DAY, 9, 50))).isFalse();
    }

    @Test
    void otcForeignAndOddTickersAreRefused() {
        RiskGuard g = guard("smallcap");
        Instant now = at(DAY, 9, 32);
        assertThat(g.approveScannerPick(new Instrument("OTCX", "SMART", "PINK", "USD"), now)).isFalse();
        assertThat(g.approveScannerPick(new Instrument("CANX", "SMART", "NASDAQ", "CAD"), now)).isFalse();
        assertThat(g.approveScannerPick(new Instrument("ABC.WS", "SMART", "NYSE", "USD"), now)).isFalse();
        assertThat(g.approveScannerPick(new Instrument("AMXX", "SMART", "AMEX", "USD"), now)).isFalse();
    }

    @Test
    void smallCapEntryWindowIsUsed() {
        RiskGuard g = guard("smallcap");
        g.approveScannerPick(GAPR, at(DAY, 10, 0));
        assertThat(allowed(g, at(DAY, 10, 0))).isTrue();
        assertThat(allowed(g, at(DAY, 10, 45))).isFalse();  // after 10:30
    }

    @Test
    void smallCapModeRefusesToStartLive() {
        TraderConfig live = TestSupport.config("trader.mode", "LIVE", "trader.broker", "ibkr",
                "trader.gateway.port", "4001", "trader.strategy.kind", "smallcap");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> nz.co.ksktech.trader.safety.ModeGuard.verify(live,
                        java.util.Map.of(nz.co.ksktech.trader.safety.ModeGuard.LIVE_CONFIRM_VAR,
                                nz.co.ksktech.trader.safety.ModeGuard.LIVE_CONFIRM_VALUE)))
                .hasMessageContaining("paper-only");
    }

    @Test
    void smallCapModeStartsOnPaper() {
        org.assertj.core.api.Assertions.assertThatCode(() -> nz.co.ksktech.trader.safety.ModeGuard.verify(
                TestSupport.config("trader.strategy.kind", "smallcap"), java.util.Map.of()))
                .doesNotThrowAnyException();
    }

    @Test
    void smallCapAllowsTenTradesTheOpeningRangeOne() {
        RiskGuard sc = guard("smallcap");
        sc.approveScannerPick(GAPR, at(DAY, 9, 32));
        assertThat(sc.check(order, cash, 9, BigDecimal.ZERO, 0, false, at(DAY, 9, 32)).approved()).isTrue();
        assertThat(sc.check(order, cash, 10, BigDecimal.ZERO, 0, false, at(DAY, 9, 32)).approved()).isFalse();
        TraderConfig orbCfg = TestSupport.config();
        RiskGuard orb = new RiskGuard(orbCfg, new CommissionModel(orbCfg.commission()));
        var soxl = new BracketOrder(SOXL, 5, new BigDecimal("31.24"), new BigDecimal("30.40"), new BigDecimal("32.92"));
        assertThat(orb.check(soxl, cash, 1, BigDecimal.ZERO, 0, false, at(DAY, 9, 50)).rejections())
                .anyMatch(r -> r.startsWith("daily trade limit reached"));
    }
}
