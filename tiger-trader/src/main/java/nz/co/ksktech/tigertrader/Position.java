package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * The one spread the bot holds, leg by leg. Legs are traded one at a time in a safe order, so at every moment the
 * risk is defined: the long put is bought before the short put is sold, and the short put is bought back before the
 * long put is sold.
 *
 * <ul>
 *   <li>{@code LONG_ONLY}: the long put is held, the short not (yet) sold: an entry in progress or abandoned</li>
 *   <li>{@code OPEN}: both legs held</li>
 *   <li>{@code SHORT_CLOSED}: the short put is bought back, the long put still to sell</li>
 *   <li>{@code PENDING_EXPIRY}: as SHORT_CLOSED, but nobody bids for the long put: it is left to expire, and what became
 *       of it is not known yet (same-day strategy only)</li>
 *   <li>{@code SETTLING}: nothing is held any more; the result is booked once every order's commission is known</li>
 * </ul>
 * Prices are per share; one contract is 100 shares.
 */
public record Position(String underlying, LocalDate expiry, BigDecimal shortStrike, BigDecimal longStrike, int qty,
                       Status status, double longOpen, Double shortOpen, Double shortClose, double fees,
                       LocalDate openedOn) {

    public enum Status { LONG_ONLY, OPEN, SHORT_CLOSED, PENDING_EXPIRY, SETTLING }

    /** The long put is (or may still be) in the account. */
    public boolean holdsLong() {
        return status != Status.SETTLING;
    }

    public double credit() {
        return shortOpen == null ? 0 : Prices.round(shortOpen - longOpen);
    }

    public Position withShortOpen(double price, double fee) {
        return new Position(underlying, expiry, shortStrike, longStrike, qty, Status.OPEN, longOpen, price, null,
                fees + fee, openedOn);
    }

    public Position withShortClosed(double price, double fee) {
        return new Position(underlying, expiry, shortStrike, longStrike, qty, Status.SHORT_CLOSED, longOpen, shortOpen,
                price, fees + fee, openedOn);
    }

    public Position withStatus(Status s) {
        return new Position(underlying, expiry, shortStrike, longStrike, qty, s, longOpen, shortOpen, shortClose, fees, openedOn);
    }

    public Position withFees(double f) {
        return new Position(underlying, expiry, shortStrike, longStrike, qty, status, longOpen, shortOpen, shortClose, f, openedOn);
    }

    /** Realised result once the long put is sold at {@code longClose}, after all fees. */
    public double pnl(double longClose, double lastFee) {
        double perShare = (longClose - longOpen) + (shortOpen == null ? 0 : shortOpen - shortClose);
        return Prices.round(perShare * 100 * qty - fees - lastFee);
    }

    public String describe() {
        return String.format("%s %s %s/%s put spread", underlying, expiry, plain(shortStrike), plain(longStrike));
    }

    /** 640.0 and 640 as the same number: no trailing zeros, never an exponent. */
    static BigDecimal norm(BigDecimal b) {
        BigDecimal s = b.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    static String plain(BigDecimal b) {
        return b.stripTrailingZeros().toPlainString();
    }
}
