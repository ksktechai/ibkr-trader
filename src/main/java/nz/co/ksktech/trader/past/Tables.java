package nz.co.ksktech.trader.past;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** One pass over all daily tables: who traded enough on each day of the wanted months, yesterday's closes, last days, and splits seen in prices. */
final class Tables {

    static final BigDecimal BUSY = BigDecimal.valueOf(500_000);
    private static final BigDecimal RISING = new BigDecimal("1.10");
    /** Whole-day closings, the same list as the download's (price-download, Market.HOLIDAYS). */
    static final Set<LocalDate> CLOSED = java.util.stream.Stream.of("2024-12-25", "2025-01-01", "2025-01-09", "2025-01-20", "2025-02-17", "2025-04-18", "2025-05-26", "2025-06-19", "2025-07-04",
            "2025-09-01", "2025-11-27", "2025-12-25", "2026-01-01", "2026-01-19", "2026-02-16", "2026-04-03", "2026-05-25", "2026-06-19", "2026-07-03", "2026-09-07", "2026-11-26", "2026-12-25")
            .map(LocalDate::parse).collect(java.util.stream.Collectors.toUnmodifiableSet());

    /** A stock with 500,000 shares or more that day. {@code previous}: the close of the trading day before, null if the stock isn't in that day's table. {@code rising}: it could pass by the 10% shortcut; never without that close. */
    record Stock(BigDecimal previous, boolean rising) {
    }

    /** A split and what the prices did that morning. */
    record SplitSeen(PriceFolder.Split split, BigDecimal before, BigDecimal open) {
        double size() {
            return Math.abs(Math.log(split.from().doubleValue() / split.to().doubleValue()));
        }

        /** The open is nearer to the converted close than to the unconverted one: the prices are as they were. */
        boolean jumps() {
            double o = Math.log(open.doubleValue()), b = Math.log(before.doubleValue());
            double converted = b + Math.log(split.from().doubleValue() / split.to().doubleValue());
            return Math.abs(o - converted) < Math.abs(o - b);
        }
    }

    private record Close(LocalDate day, BigDecimal price) {
    }

    final Map<LocalDate, Map<String, Stock>> busy = new TreeMap<>();
    final Map<String, LocalDate> lastDay = new HashMap<>();
    final List<SplitSeen> splitsSeen = new ArrayList<>();
    final List<LocalDate> missing = new ArrayList<>();
    LocalDate newest;
    /** Stock-days whose only known close was older than the trading day before, so the stock wasn't looked at. */
    int olderOnly;

    static List<LocalDate> tradingDays(YearMonth m) {
        return m.atDay(1).datesUntil(m.atEndOfMonth().plusDays(1)).filter(Tables::trading).toList();
    }

    static boolean trading(LocalDate d) { return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && !CLOSED.contains(d); }

    Tables(PriceFolder prices, List<YearMonth> months, Map<String, List<PriceFolder.Split>> splits) throws IOException {
        Map<String, Close> closes = new HashMap<>();
        List<LocalDate> there = prices.tables();
        LocalDate before = sessionBefore(months.getFirst().atDay(1));                  // the first month needs yesterday's close too
        if (!there.contains(before)) missing.add(before);
        for (YearMonth m : months) for (LocalDate d : tradingDays(m)) if (!there.contains(d)) missing.add(d);
        for (LocalDate day : there) {
            newest = day;
            LocalDate yesterday = sessionBefore(day);
            boolean inside = months.contains(YearMonth.from(day));
            Map<String, Stock> today = new HashMap<>();
            for (PriceFolder.DayRow r : prices.table(day)) {
                Close c = closes.put(r.ticker(), new Close(day, r.close()));
                lastDay.put(r.ticker(), day);
                if (!inside) continue;
                boolean older = c != null && !c.day().equals(yesterday);
                if (older) c = null;                                                   // nobody knows what happened in between
                List<PriceFolder.Split> own = splits.getOrDefault(r.ticker(), List.of());
                if (c != null) {
                    for (var s : own) if (s.day().equals(day) && r.open().signum() > 0) splitsSeen.add(new SplitSeen(s, c.price(), r.open()));
                }
                if (r.volume().compareTo(BUSY) < 0) continue;
                if (older) olderOnly++;
                BigDecimal prev = c == null ? null : Sizes.price(c.price(), c.day(), day, own);
                today.put(r.ticker(), new Stock(prev, prev != null && r.high().compareTo(prev.multiply(RISING)) >= 0));
            }
            if (inside) busy.put(day, today);
        }
        splitsSeen.sort(Comparator.comparingDouble(SplitSeen::size).reversed().thenComparing(s -> s.split().ticker()));
    }

    /** The last trading day before {@code day}. */
    static LocalDate sessionBefore(LocalDate day) {
        LocalDate d = day.minusDays(1);
        while (!trading(d)) d = d.minusDays(1);
        return d;
    }
}
