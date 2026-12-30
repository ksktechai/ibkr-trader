package nz.co.ksktech.crypto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Runs one rule over both coins on one simulated account, as docs/CRYPTO-C1-TEST.md describes. No network, no clock. */
public final class Simulator {

    /** Changes to the order of work for the checks: which days may decide, and how many days late an order is filled. */
    public record Variant(String name, Predicate<LocalDate> mayDecide, int delayDays, int fillHour) {
        public Variant(String name, Predicate<LocalDate> mayDecide, int delayDays) { this(name, mayDecide, delayDays, Registered.FIRST_FILL_HOUR); }

        public static final Variant NORMAL = new Variant("normal", d -> true, 0);
    }

    public record Order(String coin, String side, Instant time, double candlePrice, double paidPrice, double coins, double value,
                        double fee, double gapCost, String why) {}

    public record RoundTrip(String coin, Instant bought, double buyPrice, Instant sold, double sellPrice, double coins, double costs,
                            double profit, String end) {}

    /**
     * After the day's trading, valued at its close (the last known close when the day is missing). Always: equity = cash + coins. On the
     * last day everything has been sold, so the coins are worth 0; the real shares are those at the close, before that sale.
     */
    public record Day(LocalDate date, double equity, double cash, double[] coinValue, double[] shares) {
        public double share(int coin) { return shares[coin]; }
        public double share() { double s = 0; for (double v : shares) s += v; return s; }
    }

    public record Result(String name, double sharePlanned, Costs costs, List<Day> days, List<Order> orders, List<RoundTrip> roundTrips,
                         int noDecision, int noCandle, int tooSmall) {
        public double totalFees() { return orders.stream().mapToDouble(Order::fee).sum(); }
        public double totalGap() { return orders.stream().mapToDouble(Order::gapCost).sum(); }
    }

    public static Result run(List<Prices> coins, Rule rule, double share, Costs costs, LocalDate start, LocalDate end, Variant variant) {
        int n = coins.size();
        double cash = Registered.CAPITAL;
        double[] held = new double[n], paid = new double[n], costIn = new double[n];
        double[] known = new double[n];
        Order[] bought = new Order[n];
        LocalDate[] boughtOn = new LocalDate[n], timeLimitOn = new LocalDate[n];
        for (int i = 0; i < n; i++) known[i] = lastClose(coins.get(i), start.minusDays(1));
        List<Day> days = new ArrayList<>();
        List<Order> orders = new ArrayList<>();
        List<RoundTrip> trips = new ArrayList<>();
        int noDecision = 0, noCandle = 0, tooSmall = 0;

        for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
            double account = cash;
            for (int i = 0; i < n; i++) account += held[i] * known[i];
            LocalDate decided = day.minusDays(variant.delayDays());
            Rule.Decision[] d = new Rule.Decision[n];
            for (int i = 0; i < n; i++) {
                d[i] = decided.isBefore(start) || !variant.mayDecide().test(decided) ? Rule.Decision.NONE : rule.decide(coins.get(i), decided, new Rule.State(boughtOn[i], timeLimitOn[i]));
                if (d[i] == Rule.Decision.NONE) noDecision++;
            }
            for (int i = 0; i < n; i++) {   // sales first
                if (!d[i].sells() || held[i] == 0) continue;
                Prices.Candle c = coins.get(i).firstHour(day, variant.fillHour());
                if (c == null) { noCandle++; continue; }
                Order o = sell(coins.get(i).coin, held[i], c.open(), Instant.ofEpochSecond(c.epochSecond()), costs, d[i] == Rule.Decision.TIME_LIMIT ? "time limit" : "rule");
                cash += o.value() - o.fee();
                orders.add(o);
                trips.add(trip(bought[i], o, paid[i], costIn[i]));
                held[i] = 0;
                boughtOn[i] = null;
                timeLimitOn[i] = d[i] == Rule.Decision.TIME_LIMIT ? decided : null;
            }
            for (int i = 0; i < n; i++) {
                if (d[i] != Rule.Decision.HOLD || held[i] > 0) continue;
                Prices.Candle c = coins.get(i).firstHour(day, variant.fillHour());
                if (c == null) { noCandle++; continue; }
                double money = Math.min(share / n * account, cash);
                double q = costs.coinsFor(money, c.open());
                double price = costs.buyPrice(c.open()), value = q * price;
                if (value < Registered.MIN_ORDER) { tooSmall++; continue; }
                Order o = new Order(coins.get(i).coin, "BUY", Instant.ofEpochSecond(c.epochSecond()), c.open(), price, q, value,
                        costs.feeOn(value), q * (price - c.open()), "rule");
                cash -= value + o.fee();
                orders.add(o);
                bought[i] = o;
                boughtOn[i] = decided;
                held[i] = q;
                paid[i] = value + o.fee();
                costIn[i] = o.fee() + o.gapCost();
            }
            double[] value = new double[n];
            double equity = cash;
            for (int i = 0; i < n; i++) {
                double close = coins.get(i).close(day);
                if (!Double.isNaN(close)) known[i] = close;
                value[i] = held[i] * known[i];
                equity += value[i];
            }
            double[] shares = new double[n];
            for (int i = 0; i < n; i++) shares[i] = value[i] / equity;
            if (day.equals(end)) {   // everything becomes cash; the shares stay those at the close
                for (int i = 0; i < n; i++) {
                    if (held[i] == 0) continue;
                    Order o = sell(coins.get(i).coin, held[i], known[i], end.plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant(), costs, "end of the test");
                    cash += o.value() - o.fee();
                    value[i] = 0;
                    orders.add(o);
                    trips.add(trip(bought[i], o, paid[i], costIn[i]));
                    held[i] = 0;
                }
                equity = cash;
            }
            days.add(new Day(day, equity, cash, value, shares));
        }
        return new Result(variant.name(), share, costs, days, orders, trips, noDecision, noCandle, tooSmall);
    }

    private static Order sell(String coin, double q, double price, Instant time, Costs costs, String why) {
        double got = costs.sellPrice(price), value = q * got;
        return new Order(coin, "SELL", time, price, got, q, value, costs.feeOn(value), q * (price - got), why);
    }

    private static RoundTrip trip(Order in, Order out, double paid, double costIn) {
        return new RoundTrip(in.coin(), in.time(), in.paidPrice(), out.time(), out.paidPrice(), in.coins(),
                costIn + out.fee() + out.gapCost(), out.value() - out.fee() - paid, out.why());
    }

    static double lastClose(Prices p, LocalDate day) {
        var e = p.days.floorEntry(day);
        if (e == null) throw new IllegalArgumentException(p.coin + ": no price before the start");
        return e.getValue().close();
    }
}
