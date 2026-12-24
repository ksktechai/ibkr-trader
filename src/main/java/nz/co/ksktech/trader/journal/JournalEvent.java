package nz.co.ksktech.trader.journal;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;

/** One line of the append-only trade journal (data/journal.jsonl). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record JournalEvent(Instant time, Type type, String symbol, Long quantity, BigDecimal price,
                           BigDecimal stop, BigDecimal target, BigDecimal pnl, String detail) {

    public enum Type {
        ENTRY_SUBMITTED, ENTRY_REJECTED, ENTRY_FILLED, ENTRY_EXPIRED, EXITED, ORDER_REJECTED,
        FLATTENED, DAY_SUMMARY, PAUSED, RESUMED, ERROR, CONNECTION_LOST, CONNECTION_RESTORED
    }

    private static final java.util.regex.Pattern ORDER = java.util.regex.Pattern.compile("^(?:[A-Za-z_-]+ )?order ([^ ,:]+)");

    /**
     * The broker's order number this line is about, or null. Read from the start of the detail ("order 41",
     * "stop-loss order 43", "CLOSE order 44 cancelled"), so the file format is unchanged and old lines work too.
     */
    public String orderNumber() {
        if (detail == null) return null;
        var m = ORDER.matcher(detail);
        return m.find() ? m.group(1) : null;
    }

    public static JournalEvent of(Instant time, Type type, String detail) {
        return new JournalEvent(time, type, null, null, null, null, null, null, detail);
    }
}
