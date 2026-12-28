package nz.co.ksktech.tigertrader;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** Pure: when to close an open spread. */
public final class ExitRule {

    public enum Exit { HOLD, TAKE_PROFIT, STOP_LOSS, TIME }

    private final Rules rules;

    public ExitRule(Rules rules) {
        this.rules = rules;
    }

    /**
     * @param credit     credit received when opening (per share)
     * @param closeValue what it costs now to buy the spread back (per share; see {@link CloseCost})
     */
    public Exit decide(double credit, double closeValue, LocalDate expiry, LocalDate today) {
        if (ChronoUnit.DAYS.between(today, expiry) <= rules.exitDays()) return Exit.TIME;
        if (closeValue >= credit * (1 + rules.stopMultiple()) - 1e-9) return Exit.STOP_LOSS;
        if (closeValue >= rules.width() * 0.9) return Exit.STOP_LOSS;
        if (closeValue <= credit * rules.takeProfit() + 1e-9) return Exit.TAKE_PROFIT;
        return Exit.HOLD;
    }
}
