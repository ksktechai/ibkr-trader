package nz.co.ksktech.cryptoforward;

import nz.co.ksktech.crypto.Costs;
import nz.co.ksktech.crypto.Registered;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;

/** Every fixed figure of docs/CRYPTO-C2-FORWARD.md. A change is a new version: a running journal refuses it. */
public final class Settings {

    public static final String VERSION = "c2-forward-4";
    public static final List<String> COINS = List.of("BTC", "ETH");

    public enum Venue {
        KRAKEN("USD", 0.0080, "kraken.com/pro/fees, lowest level, immediate orders, read 2026-12-29"),
        BINANCE("USDT", 0.0010, "second-hand: help page example and reviews, 2026-12-29; the fee page was not read");

        public final String money;
        public final double fee;
        public final String feeSource;

        Venue(String money, double fee, String feeSource) { this.money = money; this.fee = fee; this.feeSource = feeSource; }
    }

    public enum Model {
        PAST(false, Registered.MAIN, 1), PAST_DOUBLED(false, Registered.DOUBLED, 1), QUOTE(true, null, 1), QUOTE_STRESS(true, null, 2);

        public final boolean quotes;
        public final Costs costs;
        /** Times the fee and the distance from the middle price. */
        public final int stress;

        Model(boolean quotes, Costs costs, int stress) { this.quotes = quotes; this.costs = costs; this.stress = stress; }
    }

    public static final Duration SETTLE = Duration.ofMinutes(2);
    public static final Duration CLOSE_WAIT = Duration.ofMinutes(55);
    /** Started after CLOSE_WAIT: a market without a usable answer gets this long, once for each coin, day and kind of price. */
    public static final Duration LATE_START = Duration.ofMinutes(15);
    public static final Duration ELIGIBLE = Duration.ofHours(Registered.FIRST_FILL_HOUR);
    public static final Duration SAMPLE = Duration.ofSeconds(30);
    public static final Duration CANDLE_POLL = Duration.ofMinutes(5);
    public static final Duration TIMEOUT = Duration.ofSeconds(10);
    public static final Duration SLOWEST_QUOTE = Duration.ofSeconds(5);
    public static final Duration CLOCKS_APART = Duration.ofSeconds(10);
    public static final Duration QUIET_BOOK = Duration.ofSeconds(60);
    /** Kraken keeps 720 hourly candles. An older day can't be read completely, so its orders are missed. */
    public static final Duration HOURS_KEPT = Duration.ofDays(29);
    /** An alert is prepared when a request that something waits for has only failed for this long. */
    public static final Duration SILENT_MARKET = Duration.ofMinutes(15);
    /** Closes needed before the first decision: the last one and the 20 before it. */
    public static final int WARM_UP = Registered.HIGH_DAYS + 1;

    /** Changes when any figure that could change a result changes. */
    public static String fingerprint() {
        StringBuilder s = new StringBuilder(VERSION).append(COINS).append(Registered.SHARES).append(Registered.HIGH_DAYS).append(',').append(Registered.LOW_DAYS)
                .append(Registered.CAPITAL).append(Registered.MIN_ORDER).append(Registered.COIN_STEP);
        for (Venue v : Venue.values()) s.append(v).append(v.money).append(v.fee);
        for (Model m : Model.values()) s.append(m).append(m.costs).append(m.stress);
        for (Duration d : List.of(SETTLE, CLOSE_WAIT, LATE_START, ELIGIBLE, SAMPLE, CANDLE_POLL, TIMEOUT, SLOWEST_QUOTE, CLOCKS_APART, QUIET_BOOK, HOURS_KEPT)) s.append(d);
        return sha256(s.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 12);
    }

    public static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String shareName(double share) { return "C2-" + Math.round(share * 100); }

    private Settings() {}
}
