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

    record OrderState(long id, String status, long filled, Double avgPrice, Double commission, String reason) {
        public boolean filled(int qty) {
            return filled >= qty || "Filled".equalsIgnoreCase(status);
        }

        /** No longer working at Tiger: filled, cancelled, rejected or expired. */
        public boolean done() {
            return status != null && status.toLowerCase().matches("filled|cancelled|canceled|invalid|inactive|expired|rejected");
        }

        public double fee() {
            return commission == null ? 0 : Math.abs(commission);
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

    /** A DAY limit order. Returns Tiger's order id. */
    long placeLimit(Put put, boolean buy, int qty, double limit);

    OrderState order(long id);

    void cancel(long id);

    /** Option positions of the underlying in the account. */
    List<OptionPosition> optionPositions(String underlying);
}
