package nz.co.ksktech.prices;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

/** New York's trading days for the free two years. Pure: no I/O, no clock. */
final class Market {

    static final ZoneId NY = ZoneId.of("America/New_York");
    static final LocalTime FROM = LocalTime.of(4, 0);
    static final LocalTime TO = LocalTime.of(20, 0);

    /** Whole-day closings. An empty answer on any other weekday is a hole, not a holiday. */
    static final Set<LocalDate> HOLIDAYS = Set.of(
            d("2024-12-25"),
            d("2025-01-01"), d("2025-01-09"), d("2025-01-20"), d("2025-02-17"), d("2025-04-18"), d("2025-05-26"),
            d("2025-06-19"), d("2025-07-04"), d("2025-09-01"), d("2025-11-27"), d("2025-12-25"),
            d("2026-01-01"), d("2026-01-19"), d("2026-02-16"), d("2026-04-03"), d("2026-05-25"), d("2026-06-19"),
            d("2026-07-03"), d("2026-09-07"), d("2026-11-26"), d("2026-12-25"));

    private Market() {
    }

    private static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    static boolean open(LocalDate day) {
        return day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY && !HOLIDAYS.contains(day);
    }

    /** From the first to the last day, both included. */
    static List<LocalDate> days(LocalDate first, LocalDate last) {
        return first.isAfter(last) ? List.of() : first.datesUntil(last.plusDays(1)).filter(Market::open).toList();
    }

    static List<LocalDate> days(YearMonth m) {
        return days(m.atDay(1), m.atEndOfMonth());
    }

    static LocalDate dayBefore(LocalDate day) {
        LocalDate d = day.minusDays(1);
        while (!open(d)) d = d.minusDays(1);
        return d;
    }

    static long ms(LocalDate day, LocalTime time) {
        return day.atTime(time).atZone(NY).toInstant().toEpochMilli();
    }

    static LocalDate dayOf(long ms) {
        return Instant.ofEpochMilli(ms).atZone(NY).toLocalDate();
    }

    /** The oldest day the free plan still gives: two years back, and one day to be safe. */
    static LocalDate reach(LocalDate today) {
        return today.minusYears(2).plusDays(1);
    }

    /** The first whole month whose previous trading day (for yesterday's close) is still within reach. */
    static YearMonth firstMonth(LocalDate today) {
        YearMonth m = YearMonth.from(reach(today));
        while (dayBefore(m.atDay(1)).isBefore(reach(today))) m = m.plusMonths(1);
        return m;
    }
}
