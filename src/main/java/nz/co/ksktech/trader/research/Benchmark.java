package nz.co.ksktech.trader.research;

import nz.co.ksktech.trader.core.Candle;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * Pure: "would just holding SPY have done better?" Compares a strategy's return on its capital with buying SPY on the
 * first day and holding it to the last, over the same dates.
 */
public final class Benchmark {

    /**
     * @param holdPct     SPY buy-and-hold return over the period, in percent
     * @param strategyPct the strategy's return on its capital, in percent
     */
    public record Result(LocalDate from, LocalDate to, double holdPct, double strategyPct) {

        public boolean beatHold() {
            return strategyPct > holdPct;
        }

        public String describe() {
            return String.format("Just holding SPY %s to %s: %+.1f%%; this strategy: %+.1f%% on the same capital (%s)",
                    from, to, holdPct, strategyPct, beatHold() ? "beat holding" : "did NOT beat holding");
        }
    }

    private Benchmark() {
    }

    /**
     * @param spyDaily SPY daily bars covering the period (any order)
     * @param profit   the strategy's total profit over the period, in the same currency as {@code capital}
     */
    public static Optional<Result> compare(List<Candle> spyDaily, ZoneId zone, LocalDate from, LocalDate to,
                                           double profit, double capital) {
        if (capital <= 0 || from == null || to == null || to.isBefore(from)) return Optional.empty();
        Candle first = null, last = null;
        for (Candle c : spyDaily) {
            LocalDate d = c.start().atZone(zone).toLocalDate();
            if (d.isBefore(from) || d.isAfter(to)) continue;
            if (first == null || c.start().isBefore(first.start())) first = c;
            if (last == null || c.start().isAfter(last.start())) last = c;
        }
        if (first == null || first == last && first.open().signum() == 0) return Optional.empty();
        double hold = (last.close().doubleValue() / first.open().doubleValue() - 1) * 100;
        return Optional.of(new Result(from, to, Math.round(hold * 10) / 10.0,
                Math.round(profit / capital * 1000) / 10.0));
    }
}
