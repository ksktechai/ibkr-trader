package nz.co.ksktech.tigertrader;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Pure: retries a Tiger call that was refused for going over a per-minute limit (for example "rate limit error
 * (current limiting interface:quote_delay, up to 10 times per minute)"). The collector and the trader share one
 * Tiger account and its limits, so a busy minute in one can make the other's call fail; waiting for the next
 * minute fixes it. Any other error is thrown straight away.
 */
public final class RateLimit {

    public interface Sleeper {
        void sleep(long millis);
    }

    private RateLimit() {
    }

    public static boolean isRateLimit(Throwable e) {
        String m = e.getMessage();
        return m != null && m.toLowerCase().contains("rate limit");
    }

    /**
     * @param attempts   total tries, at least 1
     * @param waitMillis pause before each retry (just over a minute clears a per-minute limit)
     */
    public static <T> T retry(String what, Supplier<T> call, int attempts, long waitMillis, Sleeper sleeper,
                              Consumer<String> log) {
        for (int i = 1; ; i++) {
            try {
                return call.get();
            } catch (RuntimeException e) {
                if (!isRateLimit(e) || i >= attempts) throw e;
                log.accept(String.format("%s: Tiger rate limit, waiting %d s before try %d of %d", what,
                        waitMillis / 1000, i + 1, attempts));
                sleeper.sleep(waitMillis);
            }
        }
    }
}
