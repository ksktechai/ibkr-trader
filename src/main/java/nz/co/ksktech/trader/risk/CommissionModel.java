package nz.co.ksktech.trader.risk;

import nz.co.ksktech.trader.config.TraderConfig;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** IBKR Pro Fixed pricing for US stocks: per share, with a minimum and a cap per order. */
public final class CommissionModel {

    private final TraderConfig.Commission cfg;

    public CommissionModel(TraderConfig.Commission cfg) {
        this.cfg = cfg;
    }

    public BigDecimal perOrder(long quantity, BigDecimal price) {
        BigDecimal raw = cfg.perShare().multiply(BigDecimal.valueOf(quantity));
        BigDecimal cap = price.multiply(BigDecimal.valueOf(quantity)).multiply(cfg.maxPctOfTradeValue());
        BigDecimal fee = raw.max(cfg.minimumPerOrder());
        if (cap.signum() > 0) {
            fee = fee.min(cap.max(cfg.minimumPerOrder()));
        }
        return fee.setScale(2, RoundingMode.UP);
    }

    /** Entry plus exit commission for a round trip. */
    public BigDecimal roundTrip(long quantity, BigDecimal entry, BigDecimal exit) {
        return perOrder(quantity, entry).add(perOrder(quantity, exit));
    }
}
