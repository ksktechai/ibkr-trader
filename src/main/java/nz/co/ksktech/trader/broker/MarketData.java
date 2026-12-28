package nz.co.ksktech.trader.broker;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;

import java.time.LocalDate;
import java.util.List;

/**
 * The read-only half of a broker: connection, bars, scans, contract details and trading hours. Nothing here can
 * place, change or cancel an order. Research, backtests, the forward record and other shadow code take this type,
 * so the compiler guarantees they cannot trade.
 */
public interface MarketData {

    void connect();

    boolean isConnected();

    /**
     * Since when the gateway has been without its own line to the broker, or empty if all is well as far as it said.
     * {@link #isConnected()} only covers the way from here to the gateway, and stays true meanwhile.
     */
    default java.util.Optional<java.time.Instant> linkLostSince() {
        return java.util.Optional.empty();
    }

    /** How often that line has broken so far. A change means something may have been missed, even if it is back. */
    default int linkBreaks() {
        return 0;
    }

    /** Daily bars, oldest first, ending with the last completed session. */
    List<Candle> dailyBars(Instrument instrument, int days);

    /**
     * Daily bars adjusted for splits and dividends, for research. Brokers without adjusted data fall back to
     * plain daily bars (split-adjusted only).
     */
    default List<Candle> dailyBarsAdjusted(Instrument instrument, int years) {
        return dailyBars(instrument, years * 252);
    }

    /** 5-minute regular-hours bars for one session, oldest first, completed bars only. */
    List<Candle> intradayBars(Instrument instrument, LocalDate session);

    /** IBKR's stock type for a stock (COMMON, ETF, ADR, REIT ...), empty if unknown. */
    default java.util.Optional<String> stockType(Instrument instrument) {
        return java.util.Optional.empty();
    }

    /** The stock's ISIN (e.g. KYG..., US...), empty if the broker doesn't give one. Its first two letters are the country. */
    default java.util.Optional<String> isin(Instrument instrument) {
        return java.util.Optional.empty();
    }

    /**
     * Today's 1-minute bars including premarket (from 04:00 New York), for the small-cap strategy. Brokers without
     * extended hours return the regular-hours bars.
     */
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

    /** May this login see real-time quotes for this stock? For the read-only connection check; never used to trade. */
    default QuoteProbe.Result quoteAccess(Instrument instrument) {
        return new QuoteProbe.Result(QuoteProbe.Access.UNKNOWN, "this broker cannot tell");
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

    /**
     * Today's regular-hours close for this instrument, New York time: 16:00 normally, 13:00 on half days,
     * empty when the market is closed all day. Throws if the broker cannot tell.
     */
    java.util.Optional<java.time.LocalTime> sessionClose(Instrument instrument, LocalDate day);
}
