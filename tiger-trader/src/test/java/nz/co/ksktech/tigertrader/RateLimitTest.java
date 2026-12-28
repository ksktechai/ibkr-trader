package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RateLimitTest {

    private static final String LIMIT =
            "Tiger 4: 5:rate limit error(current limiting interface:quote_delay, up to 10 times per minute)";

    @Test
    void waitsAndRetriesOnARateLimit() {
        AtomicInteger calls = new AtomicInteger();
        List<Long> slept = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        String r = RateLimit.retry("delayedQuote AMD", () -> {
            if (calls.incrementAndGet() < 3) throw new IllegalStateException(LIMIT);
            return "ok";
        }, 3, 61_000, slept::add, logs::add);
        assertThat(r).isEqualTo("ok");
        assertThat(slept).containsExactly(61_000L, 61_000L);
        assertThat(logs).hasSize(2).allMatch(l -> l.contains("rate limit"));
    }

    @Test
    void givesUpAfterTheLastTry() {
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> RateLimit.retry("x", () -> {
            calls.incrementAndGet();
            throw new IllegalStateException(LIMIT);
        }, 2, 1, ms -> { }, s -> { })).hasMessageContaining("rate limit");
        assertThat(calls).hasValue(2);
    }

    @Test
    void otherErrorsAreNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> RateLimit.retry("x", () -> {
            calls.incrementAndGet();
            throw new IllegalStateException("Tiger 4: 4000:permission denied");
        }, 3, 1, ms -> { }, s -> { })).hasMessageContaining("permission");
        assertThat(calls).hasValue(1);
    }
}
