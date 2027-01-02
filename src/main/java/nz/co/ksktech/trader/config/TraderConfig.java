package nz.co.ksktech.trader.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

/** Every tunable setting of the bot. Values live in application.yaml; secrets come from files. */
@ConfigMapping(prefix = "trader")
public interface TraderConfig {

    /** PAPER or LIVE. Must agree with the gateway port, see ModeGuard. */
    Mode mode();

    /** sim = in-memory broker (dry run / tests), ibkr = real IB Gateway (needs the -Pibkr build). */
    @WithDefault("sim")
    String broker();

    Gateway gateway();

    List<InstrumentConfig> instruments();

    Risk risk();

    Schedule schedule();

    Strategy strategy();

    /** The small-cap gapper strategy (used when strategy.kind is "smallcap"). See docs/SMALLCAP.md. */
    SmallCap smallcap();

    Commission commission();

    RealSize realSize();

    Telegram telegram();

    /** Folder for the trade journal and the pause flag. */
    @WithDefault("data")
    String dataDir();

    enum Mode { PAPER, LIVE }

    interface Gateway {
        @WithDefault("127.0.0.1")
        String host();

        int port();

        @WithDefault("17")
        int clientId();

        /** Ports allowed per mode. IB Gateway: paper 4002 / live 4001. gnzsnz docker relay: 4004 / 4003. TWS: 7497 / 7496. */
        @WithDefault("4002,4004,7497")
        List<Integer> paperPorts();

        @WithDefault("4001,4003,7496")
        List<Integer> livePorts();

        /**
         * IBKR account IDs the bot may trade. Optional on paper (the single paper account is used); required for
         * LIVE, and whenever the login can see several accounts. Env: TRADER_GATEWAY_ALLOWED_ACCOUNTS=DU1234567
         */
        java.util.Optional<List<String>> allowedAccounts();
    }

    interface InstrumentConfig {
        String symbol();

        @WithDefault("SMART")
        String exchange();

        /**
         * Pins the listing: ARCA, NASDAQ or NYSE. SOXL/SOXS also exist as Canadian BetaPro funds, which this
         * keeps out.
         */
        String primaryExchange();

        String currency();

        /**
         * true: the live (paper) bot may trade it. false: backtest only. New symbols start as false and are switched
         * on only after they test well and the owner agrees.
         */
        @WithDefault("true")
        boolean live();

        /**
         * Backtest only: rescale old prices that a later reverse split made untradeably high (leveraged ETFs such as
         * SOXS). Off for ordinary stocks, whose high prices are real.
         */
        @WithDefault("false")
        boolean rescaleSplitHistory();

        /** An inverse ETF (rises when its index falls), e.g. SOXS, SQQQ. Used by the backtest's down-day mode. */
        @WithDefault("false")
        boolean inverse();
    }

    interface Risk {
        /** Worst-case loss per trade in USD, including commissions. */
        BigDecimal maxLossPerTradeUsd();

        BigDecimal maxPositionUsd();

        @WithDefault("1")
        int maxTradesPerDay();

        /** Realised loss for the ISO week at which the bot pauses itself. */
        BigDecimal weeklyLossLimitUsd();
    }

    interface Schedule {
        @WithDefault("America/New_York")
        String timeZone();

        @WithDefault("09:45")
        LocalTime entryStart();

        @WithDefault("11:30")
        LocalTime entryEnd();

        @WithDefault("15:50")
        LocalTime flattenAt();
    }

    interface Strategy {
        /**
         * "orb": opening-range breakout on the configured instruments (docs/STRATEGY.md).
         * "smallcap": scan each morning for small caps gapping up and trade the break of the premarket high
         * (docs/SMALLCAP.md). Only one runs at a time, so the account never has two strategies fighting.
         */
        @WithDefault("orb")
        String kind();

        @WithDefault("15")
        int openingRangeMinutes();

        /** Minimum gap up of today's open versus yesterday's close, e.g. 0.01 = 1%. */
        @WithDefault("0.01")
        BigDecimal minGapPct();

        /** Opening-range volume versus its average over recent days. */
        @WithDefault("1.5")
        BigDecimal minRelativeVolume();

        @WithDefault("2.0")
        BigDecimal rewardToRisk();

        /** Limit price = breakout price plus this buffer, so the bot never chases far. */
        @WithDefault("0.001")
        BigDecimal entryLimitBufferPct();

        /** Days of history used for the average opening-range volume. */
        @WithDefault("14")
        int volumeLookbackDays();
    }

    /** The small-cap trades worked out for a small account of its own (report only). Off unless the money and the percentage are set. All USD limits follow from them. */
    interface RealSize {
        Optional<BigDecimal> startUsd();

        /** Risked per trade, in percent of the money at the start. The day may lose twice that, the week four times. */
        Optional<BigDecimal> riskPct();

        /** The first day whose orders count. A new account gets a day nobody has seen yet. */
        @WithDefault("2026-12-31")
        java.time.LocalDate startDay();

        /** What the real-time prices cost, shown apart: {@code 2026-12=10,2027-03=5}. A new price is a new entry; it never changes the months before. */
        Optional<String> dataUsdByMonth();
    }

    interface Commission {
        /** IBKR Pro Fixed: USD 0.005 per share, USD 1.00 minimum, 1% of trade value maximum. */
        @WithDefault("0.005")
        BigDecimal perShare();

        @WithDefault("1.00")
        BigDecimal minimumPerOrder();

        @WithDefault("0.01")
        BigDecimal maxPctOfTradeValue();
    }

    interface Telegram {
        /** Path to a file holding the bot token. Empty = notifications go to the log only. */
        Optional<String> tokenFile();

        /** Only this chat may receive messages or send commands. */
        Optional<Long> chatId();

        @WithDefault("https://api.telegram.org")
        String apiBaseUrl();
    }

    interface SmallCap {
        /** IBKR scanner code; TOP_PERC_GAIN = biggest % gainers since yesterday's close (premarket included). */
        @WithDefault("TOP_PERC_GAIN")
        String scanCode();

        @WithDefault("STK.US.MAJOR")
        String scanLocation();

        /** Rows requested from the scanner; the best few that pass the filters are watched. */
        @WithDefault("20")
        int scanRows();

        @WithDefault("5")
        int maxWatched();

        @WithDefault("2.00")
        BigDecimal minPrice();

        @WithDefault("20.00")
        BigDecimal maxPrice();

        /** Up at least this much since yesterday's close, e.g. 0.20 = 20%. */
        @WithDefault("0.20")
        BigDecimal minGapPct();

        /** Shares traded before 09:30: real interest, not a thin drift. */
        @WithDefault("500000")
        long minPremarketVolume();

        /** Scanner filter: skip anything bigger than this (USD). Small caps only. */
        @WithDefault("2000000000")
        long maxMarketCapUsd();

        /** New York time: watch for the break of the premarket high in this window. */
        @WithDefault("09:31")
        LocalTime entryStart();

        @WithDefault("10:30")
        LocalTime entryEnd();

        /** Rescan every few minutes until this time; later gappers are ignored. */
        @WithDefault("10:00")
        LocalTime rescanUntil();

        /** The stop sits under the last 3 one-minute lows, but never further than this below the entry. */
        @WithDefault("0.06")
        BigDecimal maxStopPct();

        @WithDefault("2.0")
        BigDecimal rewardToRisk();

        /** Limit = breakout close plus this, so the bot never chases a spike. */
        @WithDefault("0.005")
        BigDecimal entryLimitBufferPct();

        /** An unfilled entry is cancelled after this many minutes: small caps move on fast. */
        @WithDefault("5")
        int entryExpiryMinutes();

        /**
         * Asked of IBKR's scanner: CORP = company shares, no ETFs. If IBKR refuses it, the bot scans again without it
         * (the stock-type check below still applies).
         */
        @WithDefault("CORP")
        String scanStockTypeFilter();

        /** Checked on each pick's contract details: only these IBKR stock types are watched (COMMON = ordinary shares). */
        @WithDefault("COMMON")
        java.util.Set<String> allowedStockTypes();

        /** Filled trades a day; unfilled entries don't count (the opening range keeps risk.max-trades-per-day). */
        @WithDefault("10")
        int maxTradesPerDay();

        /** Orders sent a day, filled or not: a backstop against a runaway loop. */
        @WithDefault("20")
        int maxOrdersPerDay();

        /** No new trades once the day's closed trades have lost this much (USD, after fees). */
        @WithDefault("120")
        BigDecimal dailyLossLimitUsd();
    }
}
