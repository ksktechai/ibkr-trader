package nz.co.ksktech.tiger;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Month;
import java.time.temporal.TemporalAdjusters;

/**
 * Pure: the NYSE's regular half days (13:00 New York close; checked against its 2026-2028 calendar): the day after
 * Thanksgiving, and 24 December and 3 July when they fall on Monday to Thursday. On a Friday those two are the
 * observed holiday instead (closed all day), which the price-freshness checks already handle. Same rule as the trader's own copy (separate projects).
 */
public final class EarlyClose {

    public static final LocalTime CLOSE = LocalTime.of(13, 0);

    private EarlyClose() {
    }

    public static boolean on(LocalDate day) {
        DayOfWeek w = day.getDayOfWeek();
        boolean monToThu = w.getValue() <= DayOfWeek.THURSDAY.getValue();
        if (day.getMonth() == Month.DECEMBER && day.getDayOfMonth() == 24) return monToThu;
        if (day.getMonth() == Month.JULY && day.getDayOfMonth() == 3) return monToThu;
        return day.getMonth() == Month.NOVEMBER && day.equals(day.with(
                TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY)).plusDays(1));
    }
}
