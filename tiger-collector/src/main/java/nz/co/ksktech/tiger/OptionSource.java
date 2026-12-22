package nz.co.ksktech.tiger;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Read-only market data for the collector. There is deliberately no order method here: this project only reads.
 */
public interface OptionSource {

    /**
     * The underlying's latest price and the time of that trade. {@code delayed} is true when it came from the free
     * delayed feed (about 15 minutes old) because the account has no real-time US stock permission.
     */
    record Spot(String symbol, double price, Instant time, boolean delayed) {

        public Spot(String symbol, double price, Instant time) {
            this(symbol, price, time, false);
        }
    }

    Spot spot(String symbol);

    /** Listed expiry dates, soonest first. */
    List<LocalDate> expirations(String symbol);

    /** Every strike (calls and puts) for the given expiries. */
    List<OptionQuote> chain(String symbol, List<LocalDate> expiries);

    /** Names of the market-data permissions the account holds, for the connection check. */
    List<String> quotePermissions();
}
