package nz.co.ksktech.prices;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/** Plain console lines. Never a key, never a price. */
final class Log {
    private Log() {
    }

    static void say(String s) {
        System.out.println("[prices] " + LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + s);
    }
}
