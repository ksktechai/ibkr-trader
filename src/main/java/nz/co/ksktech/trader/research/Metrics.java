package nz.co.ksktech.trader.research;

import java.util.List;

/**
 * Results of one strategy over one window. Equity starts at 1.0.
 *
 * @param cagr        yearly growth rate (252 trading days a year)
 * @param maxDrawdown largest fall from a peak, as a fraction (0.12 = 12%)
 * @param mar         CAGR divided by max drawdown: "return per drawdown", the number every idea is judged on
 */
public record Metrics(double totalReturn, double cagr, double maxDrawdown, double mar, int trades, double winRate,
                      double profitFactor, int days) {

    public static Metrics of(double[] equity, List<Double> tradeReturns) {
        int days = equity.length;
        double end = days == 0 ? 1 : equity[days - 1];
        double years = Math.max(days, 1) / 252.0;
        double cagr = end <= 0 ? -1 : Math.pow(end, 1 / years) - 1;
        double peak = 1, dd = 0;
        for (double e : equity) {
            peak = Math.max(peak, e);
            dd = Math.max(dd, 1 - e / peak);
        }
        double wins = 0, gross = 0, losses = 0;
        for (double r : tradeReturns) {
            if (r > 0) {
                wins++;
                gross += r;
            } else {
                losses -= r;
            }
        }
        int n = tradeReturns.size();
        return new Metrics(end - 1, cagr, dd, dd == 0 ? (cagr > 0 ? 99 : 0) : cagr / dd, n, n == 0 ? 0 : wins / n,
                losses == 0 ? (gross > 0 ? 99 : 0) : gross / losses, days);
    }

    public String line() {
        return String.format("%+7.1f%% total, %+6.1f%%/yr, max drawdown %5.1f%%, return/drawdown %5.2f, %3d trades, "
                        + "%3.0f%% wins, profit factor %4.2f", 100 * totalReturn, 100 * cagr, 100 * maxDrawdown, mar,
                trades, 100 * winRate, profitFactor);
    }
}
