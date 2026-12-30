package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * One order in the three versions of the registered exit test (docs/SMALLCAP-EXIT-TEST.md with docs/STUDY-AMENDMENT-1.md): the same purchase, only the target differs.
 * Frozen before the first result. Nothing calls it yet: the test runs once, when its sample is complete.
 */
public final class ExitArms {

    public enum Arm { R2, R3, NONE }

    /** An order counts in all three versions or in none, so that every version is judged on the same trades. */
    public record Result(boolean counts, Map<Arm, LaterFills.Result> arms) { }

    private final LaterFills fills;

    public ExitArms(LaterFills fills) { this.fills = fills; }

    public Result play(BracketOrder asSent, LocalDate day, List<Candle> bars, Instant sentAt, Instant expiry, LocalTime closes) {
        Map<Arm, LaterFills.Result> out = new EnumMap<>(Arm.class);
        for (Arm a : Arm.values()) out.put(a, fills.play(with(asSent, a), day, bars, sentAt, expiry, closes));
        return new Result(out.values().stream().allMatch(r -> r.outcome() == LaterFills.Outcome.FILLED), out);
    }

    /** 2R is the order as the bot sends it; 3R is rounded the way the bot rounds 2R; without a target it is a price that no stock reaches in a day. */
    static BracketOrder with(BracketOrder o, Arm a) {
        BigDecimal risk = o.entryLimit().subtract(o.stop());
        return a == Arm.R2 ? o : new BracketOrder(o.instrument(), o.quantity(), o.entryLimit(), o.stop(),
                a == Arm.R3 ? o.entryLimit().add(risk.multiply(BigDecimal.valueOf(3))).setScale(2, RoundingMode.UP) : o.entryLimit().multiply(BigDecimal.valueOf(1_000_000)));
    }
}
