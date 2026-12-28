package nz.co.ksktech.tigertrader;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Works one leg into the market patiently: a limit at the mid, then a few steps towards the far side, waiting a
 * little at each price. Never more than one order working at a time: an order is confirmed cancelled (or filled)
 * before the next price is tried; if Tiger won't confirm, it stops and reports the order as stuck.
 * <p>
 * A fill counts only when Tiger's answer is about this very order and shows exactly the quantity asked for
 * ({@link Broker.OrderState#proof}), and no earlier answer contradicts it: more than ordered, or a filled quantity that went
 * down, stays a contradiction whatever Tiger says next. Everything else that isn't clearly "nothing happened" is stuck, never
 * sent again.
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
            long id;
            try {
                id = broker.placeLimit(put, buy, qty, price);
            } catch (Broker.OrderRefused e) {
                throw e;   // Tiger said no: there is no order
            } catch (RuntimeException e) {
                // a timeout, say: the order may be at Tiger all the same, so it must not be sent again
                return Fill.stuck(0, "no clear answer to " + (buy ? "BUY " : "SELL ") + qty + " " + put.describe() + " at " + price
                        + " (" + e.getMessage() + "): the order may exist");
            }
            log.accept(String.format("order %d: %s %d %s at %.2f", id, buy ? "BUY" : "SELL", qty, put.describe(), price));
            Watch w = new Watch(id, qty);
            w.until(waitPerStepMillis);
            if (w.proof() == Broker.OrderState.Proof.FILLED) return filled(w.last, price, qty, id);
            if (w.proof() != Broker.OrderState.Proof.NOTHING_DONE) {
                try {
                    broker.cancel(id);
                } catch (RuntimeException e) {
                    log.accept("order " + id + ": cancel failed (" + e.getMessage() + "), asking what became of it");
                }
                w.until(30_000);
                if (w.proof() == Broker.OrderState.Proof.FILLED) return filled(w.last, price, qty, id);
            }
            // only one thing allows another order: Tiger says this one is over, and nothing ever hinted at an execution
            if (w.proof() != Broker.OrderState.Proof.NOTHING_DONE || w.executionSeen) return Fill.stuck(id, w.problem());
            if (!w.last.cancelled()) {
                return Fill.notFilled("order " + id + " " + w.last.status() + (w.last.reason() == null ? "" : ": " + w.last.reason()));
            }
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

    /**
     * Follows one order until Tiger's answers prove what became of it. A failed question proves nothing. What was once seen is
     * kept: the filled quantity can only grow, up to what was ordered, so any other sequence is never settled by a later answer.
     */
    private final class Watch {
        private final long id;
        private final int qty;
        private Broker.OrderState last;
        private boolean executionSeen;
        /** The most Tiger ever showed as filled. */
        private long mostFilled;
        /** The first impossible quantity, in words, or null. */
        private String contradiction;

        Watch(long id, int qty) {
            this.id = id;
            this.qty = qty;
        }

        void until(long maxMillis) {
            long waited = 0;
            ask();
            while (contradiction == null && proof() != Broker.OrderState.Proof.FILLED && proof() != Broker.OrderState.Proof.NOTHING_DONE
                    && waited < maxMillis) {
                sleeper.sleep(pollMillis);
                waited += pollMillis;
                ask();
            }
        }

        private void ask() {
            try {
                last = broker.order(id);
            } catch (RuntimeException e) {
                last = null;
                log.accept("order " + id + ": no answer (" + e.getMessage() + ")");
            }
            if (last == null || (last.id() != id && last.id() != -1)) return;   // nothing said about this order
            if (last.mayHaveExecuted(id)) executionSeen = true;
            long now = last.filled();
            if (contradiction == null && (now < 0 || now > qty)) contradiction = now + " filled, but only " + qty + " ordered";
            // an answer without an order number may be about another order: it can show a fill, but not take one back
            if (contradiction == null && last.id() == id && now < mostFilled) {
                contradiction = "the filled quantity went down from " + mostFilled + " to " + now;
            }
            mostFilled = Math.max(mostFilled, now);
        }

        Broker.OrderState.Proof proof() {
            return last == null || contradiction != null ? Broker.OrderState.Proof.UNCLEAR : last.proof(id, qty);
        }

        String problem() {
            if (contradiction != null) return "order " + id + ": " + contradiction + (last == null ? "" : " (now " + last.status() + ")");
            if (last == null) return "order " + id + ": Tiger gives no answer about it";
            if (last.id() != id) return "order " + id + ": Tiger's answer was about " + (last.id() == -1 ? "no order number" : "order " + last.id());
            if (last.filled() > 0) return "order " + id + " partly filled: " + last.filled() + " of " + qty + " (" + last.status() + ")";
            if (last.done()) return "order " + id + ": Tiger's answers contradict each other (now " + last.status() + ", " + last.filled() + " filled)";
            return "order " + id + " not confirmed cancelled (" + last.status() + ")";
        }
    }
}
