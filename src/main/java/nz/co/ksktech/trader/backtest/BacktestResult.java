package nz.co.ksktech.trader.backtest;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Simulated trades plus the counts needed to judge the strategy. */
public record BacktestResult(List<SimTrade> trades, BigDecimal startEquity, int daysTested, int signals,
                             int skippedByRisk, int unfilledEntries, int daysPausedByWeeklyLimit,
                             int rescaledDays, LocalDate from, LocalDate to) {

    public BigDecimal endEquity() {
        return startEquity.add(totalPnl());
    }

    public BigDecimal totalPnl() {
        return trades.stream().map(SimTrade::pnl).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public BigDecimal totalFees() {
        return trades.stream().map(SimTrade::fees).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public long wins() {
        return trades.stream().filter(t -> t.pnl().signum() > 0).count();
    }

    public BigDecimal winRatePct() {
        return trades.isEmpty() ? BigDecimal.ZERO
                : BigDecimal.valueOf(wins() * 100.0 / trades.size()).setScale(1, RoundingMode.HALF_UP);
    }

    public BigDecimal averageWin() {
        return average(trades.stream().map(SimTrade::pnl).filter(p -> p.signum() > 0).toList());
    }

    public BigDecimal averageLoss() {
        return average(trades.stream().map(SimTrade::pnl).filter(p -> p.signum() <= 0).toList());
    }

    /** Average result per trade, after fees. Above zero means the rules made money in this period. */
    public BigDecimal expectancy() {
        return average(trades.stream().map(SimTrade::pnl).toList());
    }

    /** Largest fall from a previous equity high, in USD. */
    public BigDecimal maxDrawdown() {
        BigDecimal equity = startEquity, peak = startEquity, worst = BigDecimal.ZERO;
        for (SimTrade t : trades) {
            equity = equity.add(t.pnl());
            peak = peak.max(equity);
            worst = worst.max(peak.subtract(equity));
        }
        return worst;
    }

    public int worstLosingStreak() {
        int streak = 0, worst = 0;
        for (SimTrade t : trades) {
            streak = t.pnl().signum() <= 0 ? streak + 1 : 0;
            worst = Math.max(worst, streak);
        }
        return worst;
    }

    public String report() {
        Map<String, Long> reasons = trades.stream().collect(Collectors.groupingBy(SimTrade::exitReason,
                TreeMap::new, Collectors.counting()));
        Map<String, BigDecimal> bySymbol = trades.stream().collect(Collectors.groupingBy(SimTrade::symbol,
                TreeMap::new, Collectors.reducing(BigDecimal.ZERO, SimTrade::pnl, BigDecimal::add)));
        return """
                Backtest %s to %s (%d trading days), start %s USD
                Trades: %d (signals %d, skipped by risk rules %d, entries not filled %d, days paused %d)
                Win rate: %s%% | average win %s | average loss %s
                Expectancy per trade (after fees): %s USD
                Total P&L: %s USD | end equity %s USD | fees paid %s USD
                Max drawdown: %s USD | worst losing streak: %d
                Exits: %s
                P&L by symbol: %s
                Symbol-days rescaled for split-adjusted prices: %d
                """.formatted(from, to, daysTested, startEquity, trades.size(), signals, skippedByRisk,
                unfilledEntries, daysPausedByWeeklyLimit, winRatePct(), averageWin(), averageLoss(), expectancy(),
                totalPnl(), endEquity(), totalFees(), maxDrawdown(), worstLosingStreak(), reasons, bySymbol,
                rescaledDays);
    }

    private static BigDecimal average(List<BigDecimal> values) {
        if (values.isEmpty()) return BigDecimal.ZERO;
        return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(values.size()), 2, RoundingMode.HALF_UP);
    }
}
