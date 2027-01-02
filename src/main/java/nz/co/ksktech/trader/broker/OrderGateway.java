package nz.co.ksktech.trader.broker;

import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.core.Position;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

/**
 * The trading half of a broker: the account, positions and the bot's own orders. Only the live engine (through
 * {@link BrokerGateway}) holds this; research and shadow code get {@link MarketData} only.
 */
public interface OrderGateway {

    AccountState account();

    List<Position> positions();

    /**
     * Sends entry, take-profit and stop as one bracket. The entry expires at the broker at {@code entryExpiry}
     * if it has not filled, so a late fill cannot happen even if the bot is down. Returns the entry order's id.
     * Throws {@link NotSent} if it was certainly not sent.
     *
     * @param entryId from {@link #nextEntryId()}
     */
    String placeBracket(BracketOrder order, Instant entryExpiry, String entryId);

    /** The order number of the next entry (its target and stop follow it). Written down before the bracket is sent. */
    String nextEntryId();

    /** Cancels entry orders that have not filled (backup for the broker-side expiry). Returns their ids. */
    List<String> cancelUnfilledEntries();

    /** The bot's entry orders, of any stock, that can still buy or of which nobody knows yet that they can't. */
    int entriesNotEnded();

    /** This entry was written down and its end isn't known. As {@link #expectClose}. */
    default void expectEntry(String symbol, String orderId, long quantity, java.time.Instant sentAt) {
    }

    /**
     * Order numbers of the bot that another order at the broker has too, with what was seen. Nothing said about such a
     * number counts for the bot's order unless the broker's lasting number proves it, and no cancel is sent for it.
     */
    default java.util.Map<String, String> numberConflicts() {
        return java.util.Map.of();
    }

    /**
     * Can this trade be another order's, although it has the number of one of the bot's? True in a conflict, unless the
     * broker's lasting number proves it; also if the trade has another lasting number than the bot's order.
     */
    default boolean mayBeAnothers(Fill trade) {
        return false;
    }

    /** Asks the broker now: true only if it answered and lists no buy order with this number, active or not. */
    default boolean certainlyNotListed(String orderId) {
        return true;
    }

    /** Buy orders that the broker lists now, active or not, or that it mentioned again after {@link #ownerSaysEnded}. */
    default java.util.Set<String> listedEntries() {
        return java.util.Set.of();
    }

    /** The owner has looked: this order has ended. Counts only as long as the broker doesn't list it as open. */
    default void ownerSaysEnded(String orderId) {
    }

    /** A conflict found before a restart. */
    default void expectConflict(String orderId) {
    }

    /** The accounts this connection can trade (IBKR's managed accounts); empty until the broker reports them. */
    List<String> accounts();

    /** Use this account for every order and account query from now on. */
    void useAccount(String account);

    /** Symbols with at least one of the bot's own orders still working. */
    java.util.Set<String> workingOrderSymbols();

    /** The bot's OWN orders for this symbol that are still working: not filled, cancelled or rejected. */
    int workingOrders(String symbol);

    /**
     * The bot's own orders for one symbol at one moment.
     *
     * @param working    can still trade
     * @param unresolved the broker stopped listing them without saying what became of them: they may still trade
     * @param version    changes with every change in the state of one of them
     */
    record OpenOrders(int working, int unresolved, long version) {

        /** While this isn't 0, nothing may be sold in their place. */
        public int busy() {
            return working + unresolved;
        }
    }

    /** All of it read at once: an order can't slip from one number to the other in between. */
    OpenOrders orders(String symbol);

    /**
     * The bot holds shares bought with this order, so there was a stop and a target for them. If the broker doesn't list
     * them (after a restart), they count as unresolved until there is proof of their end.
     *
     * @param boughtAt nothing traded before this can be theirs, whatever its number
     */
    default void expectExits(String symbol, String entryOrderId, java.time.Instant boughtAt) {
    }

    /** The sale was certainly not sent. Any other failure leaves that open. */
    class NotSent extends IllegalStateException {
        public NotSent(String message) {
            super(message);
        }
    }

    /** The bot's orders changed since they were looked at: nothing was sent. */
    final class OrdersChanged extends NotSent {
        public OrdersChanged(String message) {
            super(message);
        }
    }

    /** The order number of the next sale. Written down before the sale is sent, so it can be asked for after a restart. */
    String nextCloseId();

    /**
     * This sale was written down and its end isn't known. If the broker doesn't list it, it counts as unresolved.
     *
     * @param sentAt nothing traded before this can be its own, whatever its number
     */
    default void expectClose(String symbol, String orderId, long quantity, java.time.Instant sentAt) {
    }

    /** True only with proof that this order can't trade any more. Not being listed is no proof. */
    boolean hasEnded(String orderId);

    /** How many shares the bot's own working stop-loss orders for this symbol would sell; 0 = no stop. */
    long stopQuantity(String symbol);

    /** What the broker said when it put one of the bot's working orders for this symbol on hold; empty if it didn't. */
    default java.util.Optional<String> orderOnHold(String symbol) {
        return java.util.Optional.empty();
    }

    /** Cancels the bot's own working orders for this symbol, and nothing else. Returns how many cancels were sent. */
    int cancelBotOrders(String symbol);

    /**
     * Sells exactly {@code quantity} shares at market as a bot order (reported with role CLOSE). Returns its id.
     * Throws {@link OrdersChanged}, and sends nothing, if another bot order for this symbol is open or unresolved, or if
     * any of them changed since {@code version} was read. Checking and sending is one step.
     *
     * @param orderId from {@link #nextCloseId()}
     */
    String closePosition(Instrument instrument, long quantity, long version, String orderId);

    /**
     * What the bot's own orders really did, from the broker's records: every execution the
     * broker still has. IB Gateway: only those of the current day. Read-only. Used after a restart or a lost connection, to find fills the bot didn't see.
     * Throws if the broker can't answer: an empty list always means "nothing was traded".
     */
    List<Fill> executions();

    /** Realised P&amp;L for today's session in USD, whatever the account's own currency. Throws if it isn't known. */
    BigDecimal realisedPnlToday();

    /** Receives fills, cancellations and rejections. Called on a broker thread: hand work off quickly. */
    void setOrderListener(Consumer<OrderUpdate> listener);
}
