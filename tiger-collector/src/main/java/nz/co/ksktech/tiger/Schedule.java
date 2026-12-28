package nz.co.ksktech.tiger;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * When the next snapshot is due: {@code time} (New York) on the next weekday at or after now. On a half day (13:00
 * close) {@code halfDayTime} replaces it; without one, a time at or after the early close is skipped. Pure.
 */
public record Schedule(LocalTime time, ZoneId zone, LocalTime halfDayTime) {

    public Schedule(LocalTime time, ZoneId zone) {
        this(time, zone, null);
    }

    /** The earliest next run among several daily times (empty list: never). */
    public static java.util.Optional<Instant> earliest(java.util.List<Schedule> schedules, Instant now) {
        return schedules.stream().map(s -> s.next(now)).min(Instant::compareTo);
    }

    public Instant next(Instant now) {
        ZonedDateTime n = now.atZone(zone);
        for (LocalDate d = n.toLocalDate(); ; d = d.plusDays(1)) {
            if (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) continue;
            LocalTime due = on(d);
            if (due == null || (d.equals(n.toLocalDate()) && !n.toLocalTime().isBefore(due))) continue;
            return ZonedDateTime.of(d, due, zone).toInstant();
        }
    }

    /** The time due on this day, or null if none. */
    private LocalTime on(LocalDate d) {
        if (!EarlyClose.on(d) || time.isBefore(EarlyClose.CLOSE)) return time;
        return halfDayTime;
    }
}
