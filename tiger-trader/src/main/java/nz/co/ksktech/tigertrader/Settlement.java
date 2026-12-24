package nz.co.ksktech.tigertrader;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;

/**
 * Books a finished spread, once the commission of every order is really known. Until then the result is provisional: it
 * already counts towards the loss limits, with a slightly high assumed fee, but it is not in trades.csv.
 *
 * <p>Known means Tiger reports an amount above zero. A missing commission is unknown, not free. A zero is believed only
 * when Tiger still says zero on a later New York day.
 */
public final class Settlement {

    /** Counted per contract and order while unknown: a little above the USD 3.02-3.03 Tiger charged on 22 Dec 2026. */
    public static final double ASSUMED_FEE = 3.10;

    /** One order of the open spread: the fee counted so far, and whether Tiger confirmed it. */
    public record OrderFee(long id, double counted, boolean known) {
    }

    private Settlement() {
    }

    /** Asks Tiger again for every order's commission, then books the spread if all are known. Returns its P&L if so. */
    public static OptionalDouble book(StateStore store, Broker broker, LocalDate today) {
        Position pos = store.position().orElseThrow();
        StateStore.Closing closing = store.closing().orElseThrow();
        List<OrderFee> fees = new ArrayList<>();
        double total = pos.fees();
        boolean all = true;
        for (OrderFee f : store.orderFees()) {
            OrderFee now = ask(broker, f, today.isAfter(closing.day()));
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

    private static OrderFee ask(Broker broker, OrderFee f, boolean laterDay) {
        Broker.OrderState s;
        try {
            s = broker.order(f.id());
        } catch (RuntimeException e) {
            return f;   // no answer now: what was known stays known
        }
        if (s == null) return f;
        OptionalDouble fee = s.knownFee();
        if (fee.isPresent()) return new OrderFee(f.id(), fee.getAsDouble(), true);
        if (!f.known() && s.zeroFee() && laterDay) return new OrderFee(f.id(), 0, true);
        return f;
    }
}
