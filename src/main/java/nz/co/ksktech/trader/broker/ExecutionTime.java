package nz.co.ksktech.trader.broker;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** Reads IBKR's execution times: "20261224 10:05:15 US/Eastern", or "20261224-15:05:15" in UTC. */
public final class ExecutionTime {

    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyyMMdd HH:mm:ss");
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyyMMdd-HH:mm:ss");

    private ExecutionTime() {
    }

    /** Null when the time can't be read or names no time zone: guessing one could put a trade on the wrong day. */
    public static Instant parse(String raw) {
        if (raw == null) return null;
        String[] p = raw.trim().split("\\s+");
        try {
            if (p.length == 1) return LocalDateTime.parse(p[0], UTC).toInstant(ZoneOffset.UTC);
            if (p.length == 3) return LocalDateTime.parse(p[0] + " " + p[1], LOCAL).atZone(ZoneId.of(p[2])).toInstant();
            return null;
        } catch (DateTimeException e) {
            return null;
        }
    }
}
