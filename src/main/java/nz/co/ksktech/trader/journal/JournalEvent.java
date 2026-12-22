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

    public static JournalEvent of(Instant time, Type type, String detail) {
        return new JournalEvent(time, type, null, null, null, null, null, null, detail);
    }
}
