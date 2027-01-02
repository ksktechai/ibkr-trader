package nz.co.ksktech.trader.broker;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One execution of one of the bot's own orders, as the broker's records show it. An order can have several.
 *
 * @param id           the broker's execution id; a correction keeps the id up to its last dot
 * @param buy          true for a purchase, false for a sale
 * @param time         when it happened at the broker; null if the broker's text couldn't be read
 * @param orderWorking the order can still fill more: it isn't final yet, and its end will be reported normally
 * @param permId       the broker's own lasting number of the order; 0 if it didn't say. {@code orderId} can begin again at 1
 */
public record Fill(String id, String orderId, String symbol, boolean buy, long quantity, BigDecimal price, Instant time,
                   boolean orderWorking, long permId) {

    public Fill(String id, String orderId, String symbol, boolean buy, long quantity, BigDecimal price, Instant time, boolean orderWorking) {
        this(id, orderId, symbol, buy, quantity, price, time, orderWorking, 0);
    }
}
