package nz.co.ksktech.tigertrader;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Works one leg into the market patiently: a limit at the mid, then a few steps towards the far side, waiting a
 * little at each price. Never more than one order working at a time: an order is confirmed cancelled (or filled)
 * before the next price is tried; if Tiger won't confirm, it stops and reports the order as stuck.
 */
public final class Executor {

    public enum Outcome { FILLED, NOT_FILLED, STUCK }

    /** @param fee what to count for now: Tiger's commission, or {@link Settlement#ASSUMED_FEE} while it is unknown */
    public record Fill(Outcome outcome, double price, double fee, boolean feeKnown, long orderId, String note) {
        static Fill filled(double price, java.util.OptionalDouble fee, int qty, long id) {
            return new Fill(Outcome.FILLED, price, fee.orElse(Settlement.ASSUMED_FEE * qty), fee.isPresent(), id, "filled");
        }
        static Fill notFilled(String note) { return new Fill(Outcome.NOT_FILLED, 0, 0, true, 0, note); }
        static Fill stuck(long id, String note) { return new Fill(Outcome.STUCK, 0, 0, true, id, note); }
        public boolean isFilled() { return outcome == Outcome.FILLED; }
    }

    public interface Sleeper {
        void sleep(long millis);
    }

    private final Broker broker;
    private final Sleeper sleeper;
    private final Consumer<String> log;
    private final int steps;
    private final long waitPerStepMillis;
    private final long pollMillis;

    public Executor(Broker broker, Sleeper sleeper, Consumer<String> log, int steps, long waitPerStepMillis,
                    long pollMillis) {
        this.broker = broker;
        this.sleeper = sleeper;
        this.log = log;
        this.steps = steps;
        this.waitPerStepMillis = waitPerStepMillis;
        this.pollMillis = pollMillis;
    }

    /** Waits without touching any order (between two looks at the prices). */
    public void pause(long millis) {
        sleeper.sleep(millis);
    }

    /**
     * @param limit worst acceptable price: highest when buying, lowest when selling (null: up to the far side)
     */
    public Fill work(Broker.Put put, boolean buy, int qty, Double limit) {
        Optional<OptionQuote> q = quote(put);
        if (q.isEmpty()) return Fill.notFilled("no quote for the " + put.describe());
        boolean noBid = q.get().bid() == null || q.get().bid() <= 0;
        if (!(q.get().hasMarket() || (buy && noBid && q.get().buyable()))) {
            return Fill.notFilled("no market in the " + put.describe());
        }
        List<Double> prices = Prices.ladder(noBid ? 0.0 : q.get().bid(), q.get().ask(), buy, steps, limit);
        if (prices.isEmpty()) {
            return Fill.notFilled(String.format("market %.2f/%.2f is worse than the limit %.2f",
                    q.get().bid(), q.get().ask(), limit));
        }
        for (double price : prices) {
            long id = broker.placeLimit(put, buy, qty, price);
            log.accept(String.format("order %d: %s %d %s at %.2f", id, buy ? "BUY" : "SELL", qty, put.describe(), price));
            Broker.OrderState s = waitFor(id, waitPerStepMillis, qty);
            if (s.filled(qty)) return filled(s, price, qty, id);
            if (s.done()) {
                if (!"cancelled".equalsIgnoreCase(s.status()) && !"canceled".equalsIgnoreCase(s.status())) {
                    return Fill.notFilled("order " + id + " " + s.status() + (s.reason() == null ? "" : ": " + s.reason()));
                }
                continue;
            }
            broker.cancel(id);
            Broker.OrderState after = waitDone(id, qty);
            if (after.filled(qty)) return filled(after, price, qty, id);
            if (!after.done()) return Fill.stuck(id, "order " + id + " not confirmed cancelled (" + after.status() + ")");
            if (after.filled() > 0) return Fill.stuck(id, "order " + id + " partly filled: " + after.filled() + " of " + qty);
        }
        return Fill.notFilled("not filled between " + prices.getFirst() + " and " + prices.getLast());
    }

    private Fill filled(Broker.OrderState s, double limit, int qty, long id) {
        double price = s.avgPrice() == null || s.avgPrice() <= 0 ? limit : Prices.round(s.avgPrice());
        return Fill.filled(price, s.knownFee(), qty, id);
    }

    private Optional<OptionQuote> quote(Broker.Put put) {
        return broker.chain(put.underlying(), put.expiry()).stream()
                .filter(o -> "PUT".equals(o.right()) && o.strike().compareTo(put.strike()) == 0)
                .findFirst();
    }

    private Broker.OrderState waitFor(long id, long maxMillis, int qty) {
        long waited = 0;
        Broker.OrderState s = broker.order(id);
        while (!s.filled(qty) && !s.done() && waited < maxMillis) {
            sleeper.sleep(pollMillis);
            waited += pollMillis;
            s = broker.order(id);
        }
        return s;
    }

    private Broker.OrderState waitDone(long id, int qty) {
        long waited = 0;
        Broker.OrderState s = broker.order(id);
        while (!s.done() && waited < 30_000) {
            sleeper.sleep(pollMillis);
            waited += pollMillis;
            s = broker.order(id);
        }
        return s;
    }
}
