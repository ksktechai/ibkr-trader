package nz.co.ksktech.trader.core;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Month;
import java.time.temporal.TemporalAdjusters;

/**
 * Pure: the NYSE's regular half days (13:00 New York close), for reports about past days, whose hours IBKR no longer lists.
 * The same rule as the Tiger trader's EarlyClose. Trading itself always asks IBKR, never this.
 */
public final class HalfDays {

    private HalfDays() {
    }

    public static LocalTime close(LocalDate day) {
        boolean monToThu = day.getDayOfWeek().getValue() <= DayOfWeek.THURSDAY.getValue();
        boolean half = monToThu && (day.getMonth() == Month.DECEMBER && day.getDayOfMonth() == 24
                || day.getMonth() == Month.JULY && day.getDayOfMonth() == 3)
                || day.getMonth() == Month.NOVEMBER
                && day.equals(day.with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY)).plusDays(1));
        return half ? LocalTime.of(13, 0) : LocalTime.of(16, 0);
    }
}
