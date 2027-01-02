package nz.co.ksktech.trader.journal;

import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The bot's decision to sell its shares of one stock, written down before it cancels the stop and the target
 * (docs/RECOVERY.md). After a restart the bot still knows that it was selling, and how many shares weren't its own.
 * It sells nothing and subtracts nothing: a sale is only FLATTENED. Pure.
 *
 * <p>Kept as an ERROR line with a stock: an older version of the bot can still read the journal, a new type of line
 * it couldn't.
 *
 * @param mine       the bot's shares at that moment
 * @param held       all shares of this stock in the account at that moment
 * @param stopFailed decided because the stop didn't sell (true) or for the close-out (false)
 */
public record ExitDecision(String symbol, long mine, long held, boolean stopFailed, Instant at) {

    private static final Pattern DETAIL = Pattern.compile("^EXIT DECIDED \\((stop didn't sell|close-out)\\): (\\d+) of the bot, (\\d+) held$");

    public JournalEvent event() {
        return new JournalEvent(at, JournalEvent.Type.ERROR, symbol, mine, null, null, null, null,
                "EXIT DECIDED (%s): %d of the bot, %d held".formatted(stopFailed ? "stop didn't sell" : "close-out", mine, held));
    }

    /** The shares that aren't the bot's: never sold. */
    public long others() {
        return Math.max(0, held - mine);
    }

    /** The latest decision since the bot last bought this stock, or null. */
    public static ExitDecision latest(List<JournalEvent> journal, String symbol) {
        ExitDecision d = null;
        for (JournalEvent e : journal) {
            if (!symbol.equals(e.symbol())) continue;
            if (e.type() == JournalEvent.Type.ENTRY_SUBMITTED || e.type() == JournalEvent.Type.ENTRY_FILLED) d = null;
            if (e.type() != JournalEvent.Type.ERROR || e.detail() == null) continue;
            Matcher m = DETAIL.matcher(e.detail());
            if (m.matches()) {
                d = new ExitDecision(symbol, Long.parseLong(m.group(2)), Long.parseLong(m.group(3)), m.group(1).startsWith("stop"), e.time());
            }
        }
        return d;
    }
}
