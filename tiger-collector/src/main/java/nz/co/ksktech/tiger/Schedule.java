package nz.co.ksktech.tiger;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** When the next snapshot is due: {@code time} (New York) on the next weekday at or after now. Pure. */
public record Schedule(LocalTime time, ZoneId zone) {

    /** The earliest next run among several daily times (empty list: never). */
    public static java.util.Optional<Instant> earliest(java.util.List<Schedule> schedules, Instant now) {
        return schedules.stream().map(s -> s.next(now)).min(Instant::compareTo);
    }

    public Instant next(Instant now) {
        ZonedDateTime n = now.atZone(zone);
        LocalDate d = n.toLocalDate();
        if (!n.toLocalTime().isBefore(time)) d = d.plusDays(1);
        while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) d = d.plusDays(1);
        return ZonedDateTime.of(d, time, zone).toInstant();
    }
}
