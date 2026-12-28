package nz.co.ksktech.trader.broker;

import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Collects IBKR's answer to one live-quote request and turns it into a verdict: may this login see real-time
 * quotes for this stock? Used only by the read-only connection check. No I/O here, so it can be tested offline.
 *
 * <p>The request asks for live data, or the last live values when the market is closed ("frozen"). Both need the
 * real-time subscription, so the answer does not depend on the market being open.
 */
public final class QuoteProbe {

    public enum Access {
        /** Real-time quotes arrive. */ YES,
        /** IBKR marked the stream as live but sent no price before the timeout. */ LIKELY,
        /** Some of the exchanges behind the quote are not subscribed. */ PARTLY,
        /** Not subscribed (or not shared with the paper login). */ NO,
        /** The live account is logged in elsewhere and holds the data. */ BLOCKED,
        /** No usable answer. */ UNKNOWN
    }

    public record Result(Access access, String detail) { }

    /** Not subscribed: 354, 10089 (needs an extra subscription for the API), 10167/10168 (delayed data instead), 10186. */
    private static final Set<Integer> NOT_SUBSCRIBED = Set.of(354, 10089, 10167, 10168, 10186);
    private static final int PARTLY_SUBSCRIBED = 10090;
    private static final int COMPETING_SESSION = 10197;

    private final CountDownLatch settled = new CountDownLatch(1);
    private int dataType;
    private boolean livePrice;
    private int errorCode;
    private String errorText = "";

    /** IBKR's data type for this request: 1 live, 2 frozen (last live values), 3 delayed, 4 delayed-frozen. */
    public synchronized void dataType(int type) {
        dataType = type;
        settleIfClear();
    }

    /** A price arrived. Tick types 66 and up are the delayed ones; IBKR sends -1 when there is no price. */
    public synchronized void price(int tickType, double price) {
        if (tickType < 66 && price > 0) livePrice = true;
        settleIfClear();
    }

    public synchronized void error(int code, String text) {
        errorCode = code;
        errorText = text == null ? "" : text;
        settled.countDown();
    }

    private void settleIfClear() {
        if (dataType >= 3 || (dataType > 0 && livePrice)) settled.countDown();
    }

    /** Waits until the answer is clear or the time is up, then gives the verdict. */
    public Result await(long timeout, TimeUnit unit) {
        try {
            settled.await(timeout, unit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return result();
    }

    synchronized Result result() {
        if (errorCode != 0) {
            String detail = "IB " + errorCode + ": " + errorText;
            if (errorCode == COMPETING_SESSION) return new Result(Access.BLOCKED, detail);
            if (errorCode == PARTLY_SUBSCRIBED) return new Result(Access.PARTLY, detail);
            return new Result(NOT_SUBSCRIBED.contains(errorCode) ? Access.NO : Access.UNKNOWN, detail);
        }
        if (dataType >= 3) return new Result(Access.NO, "IBKR sends delayed quotes only");
        if (dataType > 0 && livePrice) {
            return new Result(Access.YES, dataType == 1 ? "live quotes" : "last live values, market closed");
        }
        if (dataType > 0) return new Result(Access.LIKELY, "marked as live, but no price arrived");
        return new Result(Access.UNKNOWN, "IBKR did not answer");
    }
}
