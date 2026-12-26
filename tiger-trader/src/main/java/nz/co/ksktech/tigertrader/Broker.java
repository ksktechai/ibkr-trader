package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * What the trader needs from Tiger. Orders are limit orders on single put options of the pinned underlying only:
 * there is no market order and no other instrument in this interface.
 */
public interface Broker {

    /** A put option of the underlying. */
    record Put(String underlying, LocalDate expiry, BigDecimal strike) {
        public String describe() {
            return underlying + " " + expiry + " " + Position.plain(strike) + " put";
        }
    }

    /** {@code id} is the one in Tiger's answer, or -1 when the answer had none. */
    record OrderState(long id, String status, long filled, Double avgPrice, Double commission, String reason) {
        /** What this answer proves about one order. */
        public enum Proof {
            /** This order, executed in exactly the quantity asked for. */ FILLED,
            /** This order, over, with nothing executed. */ NOTHING_DONE,
            /** This order, still working (a part may have executed). */ WORKING,
            /** Another order, no order number, too much, a part of an order that is over, or a status, price or commission that contradicts it. */ UNCLEAR
        }

        public Proof proof(long orderId, int qty) {
            if (id != orderId || filled < 0 || filled > qty || status == null) return Proof.UNCLEAR;
            boolean refused = status.toLowerCase().matches("invalid|inactive|rejected|unknown");
            if (filled == qty) return refused ? Proof.UNCLEAR : Proof.FILLED;
            if ("Filled".equalsIgnoreCase(status) || "Unknown".equalsIgnoreCase(status)) return Proof.UNCLEAR;
            if (!done()) return Proof.WORKING;
            return filled == 0 && !tracesOfAFill() ? Proof.NOTHING_DONE : Proof.UNCLEAR;
        }

        /** An average execution price or a commission. Tiger sends 0 (or none) for both until something has been executed. */
        private boolean tracesOfAFill() {
            return (avgPrice != null && avgPrice != 0) || (commission != null && commission != 0);
        }

        /** Anything at all may have been bought or sold, however odd the answer. An answer about another order says nothing. */
        public boolean mayHaveExecuted(long orderId) {
            return (id == orderId || id == -1) && (filled != 0 || tracesOfAFill() || "Filled".equalsIgnoreCase(status));
        }

        /** No longer working at Tiger: filled, cancelled, rejected or expired. */
        public boolean done() {
            return status != null && status.toLowerCase().matches("filled|cancelled|canceled|invalid|inactive|expired|rejected");
        }

        public boolean cancelled() {
            return "cancelled".equalsIgnoreCase(status) || "canceled".equalsIgnoreCase(status);
        }

        /**
         * The commission Tiger reports, or empty when it reports none <b>or zero</b>. Tiger shows 0 on orders that have not
         * filled, so a zero right after a fill may only mean "not worked out yet" ({@link Settlement}).
         */
        public java.util.OptionalDouble knownFee() {
            return commission == null || commission == 0 || !Double.isFinite(commission) ? java.util.OptionalDouble.empty()
                    : java.util.OptionalDouble.of(Math.abs(commission));
        }

        public boolean zeroFee() {
            return commission != null && commission == 0;
        }
    }

    /** {@code open} is today's opening price, when Tiger gives one (null otherwise). */
    record Spot(double price, Instant time, boolean delayed, Double open) {
        public Spot(double price, Instant time, boolean delayed) {
            this(price, time, delayed, null);
        }
    }

    record OptionPosition(LocalDate expiry, BigDecimal strike, String right, long qty) {
    }

    /** The account orders go to (from Tiger's config file). */
    String account();

    /** Tiger's raw account list (JSON), for {@link PaperCheck}. */
    String accountsJson();

    /** Takes real-time quotes for this device (Tiger gives them to one device at a time). */
    void grabQuotes();

    Spot spot(String underlying);

    List<LocalDate> expirations(String underlying);

    /** Puts and calls of one expiry, with bid and ask. The delta is empty: {@link LiveDelta} works it out for new spreads. */
    List<OptionQuote> chain(String underlying, LocalDate expiry);

    /** Daily closes, oldest first, completed sessions only (not today's). */
    List<Double> dailyCloses(String underlying, int days, LocalDate today);

    /** One finished session and its close. */
    record DayClose(LocalDate day, double close) {
    }

    /** The closes with their dates from {@code from} on, oldest first, completed sessions only (not today's). For the studies. */
    List<DayClose> closesFrom(String underlying, LocalDate from, LocalDate today);

    /** Tiger said no: the order certainly doesn't exist. Any other failure to place one leaves that open. */
    final class OrderRefused extends IllegalStateException {
        public OrderRefused(String message) {
            super(message);
        }
    }

    /** A DAY limit order. Returns Tiger's order id. Throws {@link OrderRefused} only when the order certainly doesn't exist. */
    long placeLimit(Put put, boolean buy, int qty, double limit);

    OrderState order(long id);

    void cancel(long id);

    /** Option positions of the underlying in the account. */
    List<OptionPosition> optionPositions(String underlying);

    /** As above, but empty unless Tiger's answer is complete and readable: "no positions" is then a fact, not a guess. */
    java.util.Optional<List<OptionPosition>> confirmedOptionPositions(String underlying);

    /**
     * Shares of the underlying in the account (negative when short): not zero after a put was exercised. Empty unless
     * Tiger's answer is complete and readable. Read-only.
     */
    java.util.OptionalLong confirmedShares(String underlying);

    /**
     * What happened to the underlying in the account from {@code from} on, besides ordinary option trades: share trades,
     * an exercise, an assignment or a forced sale, in words. An empty list means Tiger confirmed there was none; an empty
     * Optional means it isn't known.
     */
    java.util.Optional<List<String>> settlementEvents(String underlying, LocalDate from, LocalDate today);

    /** The official close of that one day, or empty while Tiger doesn't have it. */
    java.util.OptionalDouble closeOn(String underlying, LocalDate day);
}
