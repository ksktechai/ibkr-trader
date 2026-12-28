package nz.co.ksktech.trader.risk;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.strategy.Signal;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Picks the share count so that a stop-out, commissions included, loses no more than the per-trade limit. */
public final class PositionSizer {

    private final TraderConfig.Risk risk;
    private final CommissionModel commissions;

    public PositionSizer(TraderConfig.Risk risk, CommissionModel commissions) {
        this.risk = risk;
        this.commissions = commissions;
    }

    /** @return shares to buy, 0 when no size fits the limits */
    public long size(Signal s, BigDecimal settledCash) {
        BigDecimal perShareRisk = s.entryLimit().subtract(s.stop());
        if (perShareRisk.signum() <= 0) {
            return 0;
        }
        BigDecimal spendable = risk.maxPositionUsd().min(settledCash);
        long byCash = spendable.divide(s.entryLimit(), 0, RoundingMode.DOWN).longValue();
        long byRisk = risk.maxLossPerTradeUsd().divide(perShareRisk, 0, RoundingMode.DOWN).longValue();
        long qty = Math.min(byCash, byRisk);
        // Commissions count against the loss limit; shrink until the worst case fits.
        while (qty > 0 && worstCaseLoss(qty, s).compareTo(risk.maxLossPerTradeUsd()) > 0) {
            qty--;
        }
        return Math.max(qty, 0);
    }

    public BigDecimal worstCaseLoss(long qty, Signal s) {
        BigDecimal priceLoss = s.entryLimit().subtract(s.stop()).multiply(BigDecimal.valueOf(qty));
        return priceLoss.add(commissions.roundTrip(qty, s.entryLimit(), s.stop()));
    }
}
