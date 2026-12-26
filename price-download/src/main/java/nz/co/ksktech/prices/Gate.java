package nz.co.ksktech.prices;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Keeps us under Massive's 5 requests a minute: at least 13 seconds from one request to the next. The time is saved <b>before</b> a request
 * goes out, so a crash or a restart can't cause a burst.
 */
final class Gate {

    static final Duration GAP = Duration.ofSeconds(13);

    /** Waiting, replaceable in tests. */
    interface Sleeper {
        void sleep(Duration d) throws InterruptedException;
    }

    private final Path file;
    private final Clock clock;
    private final Sleeper sleeper;

    private final Duration gap;

    Gate(Path file, Clock clock, Sleeper sleeper) {
        this(file, clock, sleeper, GAP);
    }

    Gate(Path file, Clock clock, Sleeper sleeper, Duration gap) {
        this.gap = gap;
        this.file = file;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    void pass() throws IOException, InterruptedException {
        String saved = Store.text(file);
        if (!saved.isEmpty()) {
            Duration wait;
            try {
                wait = gap.minus(Duration.between(Instant.parse(saved), clock.instant()));
            } catch (java.time.format.DateTimeParseException e) {
                wait = gap;
            }
            if (wait.compareTo(gap) > 0) wait = gap;   // the clock was set back
            if (wait.isPositive()) sleeper.sleep(wait);
        }
        Store.write(file, clock.instant().toString());
    }

    /** Slow enough that the time to go is worth saying. */
    boolean paced() {
        return gap.compareTo(Duration.ofSeconds(5)) > 0;
    }

    void waitFor(Duration d) throws InterruptedException {
        sleeper.sleep(d);
    }
}
