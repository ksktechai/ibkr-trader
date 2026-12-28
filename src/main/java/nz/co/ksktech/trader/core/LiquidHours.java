package nz.co.ksktech.trader.core;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

/**
 * Reads IBKR's {@code liquidHours} (regular trading hours), e.g.
 * {@code 20261224:0930-20261224:1300;20261225:CLOSED;20261228:0930-20261228:1600}.
 * The older form {@code 20261224:0930-1300} is understood too.
 */
public final class LiquidHours {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HHmm");

    private LiquidHours() {
    }

    /** @return the day's close, empty if closed all day; throws if the string does not cover the day */
    public static Optional<LocalTime> close(String liquidHours, LocalDate day) {
        String key = day.format(DAY) + ":";
        LocalTime latest = null;
        boolean found = false;
        for (String segment : liquidHours.split(";")) {
            String seg = segment.trim();
            if (!seg.startsWith(key)) continue;
            found = true;
            if (seg.endsWith("CLOSED")) continue;
            String end = seg.substring(seg.indexOf('-') + 1);
            String hhmm = end.contains(":") ? end.substring(end.indexOf(':') + 1) : end;
            LocalTime t = LocalTime.parse(hhmm, HHMM);
            if (latest == null || t.isAfter(latest)) latest = t;
        }
        if (!found) throw new IllegalStateException("no trading hours listed for " + day);
        return Optional.ofNullable(latest);
    }
}
