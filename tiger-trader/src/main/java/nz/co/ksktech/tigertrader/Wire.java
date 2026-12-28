package nz.co.ksktech.tigertrader;

import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Request/response log, same style as the trader's {@code taihoro.wire}: {@code >>> [tiger#N] what} going out,
 * {@code <<< [tiger#N] summary (ms)} coming back, {@code <<< [tiger#N] FAILED ...} on an error. Only method names,
 * symbols and counts are logged: never the private key, token or account.
 */
public final class Wire {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private final AtomicLong ids = new AtomicLong();
    private final Consumer<String> out;

    public Wire(Consumer<String> out) {
        this.out = out;
    }

    /** Standard output, timestamped in New York time like the rest of the trader's log. */
    public static Wire stdout() {
        return new Wire(s -> System.out.println(Instant.now().atZone(NY).toLocalDateTime().withNano(0) + " " + s));
    }

    public <T> T call(String request, Supplier<T> call, Function<T, String> summary) {
        long id = ids.incrementAndGet();
        out.accept(">>> [tiger#" + id + "] " + request);
        long start = System.nanoTime();
        try {
            T result = call.get();
            out.accept("<<< [tiger#" + id + "] " + summary.apply(result) + " (" + ms(start) + " ms)");
            return result;
        } catch (RuntimeException e) {
            out.accept("<<< [tiger#" + id + "] FAILED " + e.getMessage() + " (" + ms(start) + " ms)");
            throw e;
        }
    }

    private static long ms(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
