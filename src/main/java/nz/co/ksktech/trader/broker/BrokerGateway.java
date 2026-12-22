package nz.co.ksktech.trader.broker;

import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.core.Position;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;

/** Everything the bot asks of a broker. Implementations: SimulatedBroker (dry run, tests) and IbkrBrokerGateway. */
public interface BrokerGateway {

    void connect();

    boolean isConnected();

    AccountState account();

    /** Daily bars, oldest first, ending with the last completed session. */
    List<Candle> dailyBars(Instrument instrument, int days);

    /** 5-minute regular-hours bars for one session, oldest first, completed bars only. */
    /**
     * Daily bars adjusted for splits and dividends, for research. Brokers without adjusted data fall back to
     * plain daily bars (split-adjusted only).
     */
    default List<Candle> dailyBarsAdjusted(Instrument instrument, int years) {
        return dailyBars(instrument, years * 252);
    }

    List<Candle> intradayBars(Instrument instrument, LocalDate session);

    /**
     * Today's 1-minute bars including premarket (from 04:00 New York), for the small-cap strategy. Brokers without
     * extended hours return the regular-hours bars.
     */
    /** IBKR's stock type for a stock (COMMON, ETF, ADR, REIT ...), empty if unknown. */
    default java.util.Optional<String> stockType(Instrument instrument) {
        return java.util.Optional.empty();
    }

    /** The stock's ISIN (e.g. KYG..., US...), empty if the broker doesn't give one. Its first two letters are the country. */
    default java.util.Optional<String> isin(Instrument instrument) {
        return java.util.Optional.empty();
    }

    default List<Candle> intradayBarsExtended(Instrument instrument, LocalDate session) {
        return intradayBars(instrument, session);
    }

    /**
     * A one-off market scan (e.g. top % gainers), filtered by price, volume and market cap. Read-only.
     * Brokers without a scanner return an empty list.
     */
    default List<ScanHit> scan(String scanCode, String location, int rows, double minPrice, double maxPrice,
                               int minVolume, double maxMarketCap) {
        return List.of();
    }

    /**
     * 5-minute bars for several sessions in one request: the {@code tradingDays} sessions ending with
     * {@code lastDay}, keyed by date. Used by the backtest download. A broker that cannot do this returns an empty
     * map and callers fall back to one {@link #intradayBars} call per day.
     */
    default java.util.Map<LocalDate, List<Candle>> intradayBarsRange(Instrument instrument, LocalDate lastDay,
                                                                    int tradingDays) {
        return java.util.Map.of();
    }

    List<Position> positions();

    /**
     * Sends entry, take-profit and stop as one bracket. The entry expires at the broker at {@code entryExpiry}
     * if it has not filled, so a late fill cannot happen even if the bot is down. Returns the entry order's id.
     */
    String placeBracket(BracketOrder order, Instant entryExpiry);

    /** Cancels entry orders that have not filled (backup for the broker-side expiry). Returns their ids. */
    List<String> cancelUnfilledEntries();

    /** The accounts this connection can trade (IBKR's managed accounts); empty until the broker reports them. */
    List<String> accounts();

    /** Use this account for every order and account query from now on. */
    void useAccount(String account);

    /** Symbols with at least one of the bot's own orders still working. */
    java.util.Set<String> workingOrderSymbols();

    /** The bot's OWN orders for this symbol that are still working: not filled, cancelled or rejected. */
    int workingOrders(String symbol);

    /** Cancels the bot's own working orders for this symbol, and nothing else. Returns how many cancels were sent. */
    int cancelBotOrders(String symbol);

    /** Sells exactly {@code quantity} shares at market as a bot order (reported with role CLOSE). Returns its id. */
    String closePosition(Instrument instrument, long quantity);

    /**
     * Today's regular-hours close for this instrument, New York time: 16:00 normally, 13:00 on half days,
     * empty when the market is closed all day. Throws if the broker cannot tell.
     */
    java.util.Optional<java.time.LocalTime> sessionClose(Instrument instrument, LocalDate day);

    /** Realised P&amp;L for today's session in USD. */
    BigDecimal realisedPnlToday();

    /** Receives fills, cancellations and rejections. Called on a broker thread: hand work off quickly. */
    void setOrderListener(Consumer<OrderUpdate> listener);
}
