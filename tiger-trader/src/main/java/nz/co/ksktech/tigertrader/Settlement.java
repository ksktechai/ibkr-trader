package nz.co.ksktech.tigertrader;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;

/**
 * Books a finished spread, once the commission of every order is really known. Until then the result is provisional: it
 * already counts towards the loss limits, with a slightly high assumed fee, but it is not in trades.csv.
 *
 * <p>Known means Tiger reports an amount above zero, for that very order, filled in full. A missing commission is unknown,
 * not free. A zero is believed only when Tiger said zero on one New York day and says zero again on a later one; a missing
 * commission or a failed question is never such a zero.
 *
 * <p>A spread is booked once. If the bot stops between writing trades.csv and clearing the state file, the next start finds the
 * row by the spread's id, clears the state and changes nothing else.
 */
public final class Settlement {

    /** Counted per contract and order while unknown: a little above the USD 3.02-3.03 Tiger charged on 22 Dec 2026. */
    public static final double ASSUMED_FEE = 3.10;

    /**
     * One order of the open spread: the fee counted so far, and whether Tiger confirmed it.
     *
     * @param zeroSeen the first New York day Tiger answered an explicit zero for it, or null
     */
    public record OrderFee(long id, double counted, boolean known, LocalDate zeroSeen) {
        public OrderFee(long id, double counted, boolean known) {
            this(id, counted, known, null);
        }
    }

    /** The account doesn't match the bot's records: a person has to look before anything is booked. */
    public static final class Discrepancy extends IllegalStateException {
        Discrepancy(String message) {
            super(message);
        }
    }

    private Settlement() {
    }

    /** Asks Tiger again for every order's commission, then books the spread if all are known. Returns its P&L if so. */
    public static OptionalDouble book(StateStore store, Broker broker, LocalDate today) {
        OptionalDouble booked = store.alreadyBooked();
        if (booked.isPresent()) {
            store.clear();
            return booked;
        }
        Position pos = store.position().orElseThrow();
        StateStore.Closing closing = store.closing().orElseThrow();
        List<OrderFee> fees = new ArrayList<>();
        double total = pos.fees();
        boolean all = true;
        for (OrderFee f : store.orderFees()) {
            OrderFee now = ask(broker, f, pos.qty(), today);
            total += now.counted() - f.counted();
            all &= now.known();
            fees.add(now);
        }
        Position settled = pos.withFees(Prices.round(total));
        store.save(settled, fees);
        if (!all) return OptionalDouble.empty();
        store.close(settled, closing.day(), closing.longClose(), 0, closing.reason());
        return OptionalDouble.of(settled.pnl(closing.longClose(), 0));
    }

    private static OrderFee ask(Broker broker, OrderFee f, int qty, LocalDate today) {
        if (f.id() <= 0) return f;
        Broker.OrderState s;
        try {
            s = broker.order(f.id());
        } catch (RuntimeException e) {
            return f;   // no answer: what was known stays known, and nothing is learned about a zero
        }
        if (s == null) return f;
        if (s.id() == f.id() && s.filled() > qty) {
            throw new Discrepancy("order " + f.id() + " shows " + s.filled() + " filled, but the bot traded " + qty);
        }
        if (s.proof(f.id(), qty) != Broker.OrderState.Proof.FILLED) return f;   // another order, or not this fill
        OptionalDouble fee = s.knownFee();
        if (fee.isPresent()) return new OrderFee(f.id(), fee.getAsDouble(), true);
        if (f.known() || !s.zeroFee()) return f;
        if (f.zeroSeen() == null) return new OrderFee(f.id(), f.counted(), false, today);
        return today.isAfter(f.zeroSeen()) ? new OrderFee(f.id(), 0, true, f.zeroSeen()) : f;
    }
}
