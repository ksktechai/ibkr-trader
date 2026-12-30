package nz.co.ksktech.cryptoforward;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/** Public prices, and nothing else: there is no way to send anything to a market through this interface. */
public interface Market {

    enum Size { DAY(86_400), HOUR(3_600); public final long seconds; Size(long s) { seconds = s; } }

    /** Trades is 0 for a candle in which nothing was traded. */
    record Candle(long start, double open, double close, long trades) {}

    /** serverTime: the market's own clock when it answered. raw: the saved answer. */
    record Candles(List<Candle> candles, Instant serverTime, String raw) {}

    /** The best buying and selling price. A side that is missing is null. newest: when the book last changed, if the market says so. */
    record Quote(Double bid, Double bidSize, Double ask, Double askSize, Instant asked, Instant answered, Instant serverTime, Instant newest, boolean fromCache, String raw) {}

    /** The market's own order limits. */
    record Limits(boolean open, String coinStep, double minCoins, double minValue, String raw) {}

    Candles candles(Settings.Venue venue, String coin, Size size, Instant from) throws IOException;

    Quote quote(Settings.Venue venue, String coin) throws IOException;

    Limits limits(Settings.Venue venue, String coin) throws IOException;
}
