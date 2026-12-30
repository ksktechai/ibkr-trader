package nz.co.ksktech.watcher;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.temporal.TemporalAdjusters;
import java.util.List;

/**
 * Pure: the days the NYSE is open, by its regular holiday rules (compared with a published calendar for 2023 to 2035).
 * Same rules as the paper trader's own copy (separate projects). Only decides when something is expected. Half days are
 * trading days. A closure nobody planned (a day of mourning, a storm) isn't in here: then one warning too many.
 */
public final class TradingDays {

    private TradingDays() {
    }

    /** Every trading day from {@code from} to {@code to}, both included. */
    public static List<LocalDate> between(LocalDate from, LocalDate to) {
        return to.isBefore(from) ? List.of() : from.datesUntil(to.plusDays(1)).filter(TradingDays::on).toList();
    }

    public static boolean on(LocalDate day) {
        return day.getDayOfWeek().getValue() <= DayOfWeek.FRIDAY.getValue() && !holiday(day);
    }

    /** The regular half days close at 13:00 New York. */
    static java.time.LocalTime close(LocalDate d) {
        boolean monToThu = d.getDayOfWeek().getValue() <= DayOfWeek.THURSDAY.getValue();
        boolean half = monToThu && (d.getMonth() == Month.DECEMBER && d.getDayOfMonth() == 24 || d.getMonth() == Month.JULY && d.getDayOfMonth() == 3)
                || d.equals(nth(d.getYear(), Month.NOVEMBER, 4, DayOfWeek.THURSDAY).plusDays(1));
        return java.time.LocalTime.of(half ? 13 : 16, 0);
    }

    private static boolean holiday(LocalDate d) {
        int year = d.getYear();
        return d.equals(newYear(year))
                || d.equals(nth(year, Month.JANUARY, 3, DayOfWeek.MONDAY))       // Martin Luther King
                || d.equals(nth(year, Month.FEBRUARY, 3, DayOfWeek.MONDAY))      // Presidents' Day
                || d.equals(easter(year).minusDays(2))                           // Good Friday
                || d.equals(LocalDate.of(year, Month.MAY, 1).with(TemporalAdjusters.lastInMonth(DayOfWeek.MONDAY)))
                || d.equals(observed(LocalDate.of(year, Month.JUNE, 19)))
                || d.equals(observed(LocalDate.of(year, Month.JULY, 4)))
                || d.equals(nth(year, Month.SEPTEMBER, 1, DayOfWeek.MONDAY))     // Labor Day
                || d.equals(nth(year, Month.NOVEMBER, 4, DayOfWeek.THURSDAY))    // Thanksgiving
                || d.equals(observed(LocalDate.of(year, Month.DECEMBER, 25)));
    }

    /** On a Saturday it isn't moved: the exchange stays open on 31 December. */
    private static LocalDate newYear(int year) {
        LocalDate d = LocalDate.of(year, Month.JANUARY, 1);
        return d.getDayOfWeek() == DayOfWeek.SUNDAY ? d.plusDays(1) : d;
    }

    private static LocalDate observed(LocalDate d) {
        return switch (d.getDayOfWeek()) {
            case SATURDAY -> d.minusDays(1);
            case SUNDAY -> d.plusDays(1);
            default -> d;
        };
    }

    private static LocalDate nth(int year, Month month, int n, DayOfWeek day) {
        return LocalDate.of(year, month, 1).with(TemporalAdjusters.dayOfWeekInMonth(n, day));
    }

    /** Easter Sunday (the anonymous Gregorian method). */
    private static LocalDate easter(int year) {
        int a = year % 19, b = year / 100, c = year % 100;
        int h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30;
        int l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int n = h + l - 7 * m + 114;
        return LocalDate.of(year, n / 31, n % 31 + 1);
    }
}
