package nz.co.ksktech.trader.core;

import org.jboss.logging.Logger;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Logs everything that goes out to, and comes back from, Telegram and IBKR on one logger: {@code taihoro.wire}.
 * Lines look like {@code >>> [telegram#12] POST /bot***&#47;sendMessage {...}} and
 * {@code <<< [telegram#12] 200 in 180 ms {...}}. Secrets are masked before they reach this class.
 *
 * <p>Turn it down without rebuilding: {@code QUARKUS_LOG_CATEGORY__TAIHORO_WIRE__LEVEL=WARN}.
 */
public final class WireLog {

    public static final Logger LOG = Logger.getLogger("taihoro.wire");
    private static final AtomicLong IDS = new AtomicLong();
    private static final int MAX_BODY = 600;

    private WireLog() {
    }

    public static String nextId(String channel) {
        return channel + "#" + IDS.incrementAndGet();
    }

    public static void out(String id, String what) {
        LOG.infof(">>> [%s] %s", id, truncate(what));
    }

    public static void in(String id, long startNanos, String what) {
        LOG.infof("<<< [%s] %s (%d ms)", id, truncate(what), (System.nanoTime() - startNanos) / 1_000_000);
    }

    public static void inDebug(String id, long startNanos, String what) {
        LOG.debugf("<<< [%s] %s (%d ms)", id, truncate(what), (System.nanoTime() - startNanos) / 1_000_000);
    }

    public static void outDebug(String id, String what) {
        LOG.debugf(">>> [%s] %s", id, truncate(what));
    }

    public static void failed(String id, long startNanos, String what) {
        LOG.warnf("<<< [%s] FAILED %s (%d ms)", id, truncate(what), (System.nanoTime() - startNanos) / 1_000_000);
    }

    /** Keeps the last 4 characters: DU1234567 becomes ***4567. */
    public static String maskAccount(String account) {
        if (account == null || account.length() <= 4) return "***";
        return "***" + account.substring(account.length() - 4);
    }

    public static String truncate(String s) {
        if (s == null) return "null";
        String oneLine = s.replace('\n', ' ').replace('\r', ' ');
        return oneLine.length() <= MAX_BODY ? oneLine : oneLine.substring(0, MAX_BODY) + "... (" + oneLine.length() + " chars)";
    }
}
