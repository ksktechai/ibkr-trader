package nz.co.ksktech.backup;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;

/** Which trading day is due. New York time, so it doesn't matter where the computer is. */
final class Days {

    static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    private Days() {
    }

    /** A weekday counts as finished from 18:00 New York, when the evening downloads are done. Empty at weekends. */
    static Optional<LocalDate> finished(Instant now) {
        LocalDate d = now.atZone(NEW_YORK).toLocalDateTime().minusHours(18).toLocalDate();
        return d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY
                ? Optional.empty() : Optional.of(d);
    }
}
