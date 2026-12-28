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
    private static final Set<LocalDate> CLOSED = Set.of(LocalDate.parse("2026-11-26"), LocalDate.parse("2026-12-25"));

    /** A stock with 500,000 shares or more that day. {@code previous}: null if unknown. {@code rising}: it could pass by the 10% shortcut. */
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

    static List<LocalDate> tradingDays(YearMonth m) {
        return m.atDay(1).datesUntil(m.atEndOfMonth().plusDays(1)).filter(d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY)
                .filter(d -> !CLOSED.contains(d)).toList();
    }

    Tables(PriceFolder prices, List<YearMonth> months, Map<String, List<PriceFolder.Split>> splits) throws IOException {
        Map<String, Close> closes = new HashMap<>();
        List<LocalDate> there = prices.tables();
        for (YearMonth m : months) for (LocalDate d : tradingDays(m)) if (!there.contains(d)) missing.add(d);
        for (LocalDate day : there) {
            newest = day;
            boolean inside = months.contains(YearMonth.from(day));
            Map<String, Stock> today = new HashMap<>();
            for (PriceFolder.DayRow r : prices.table(day)) {
                Close c = closes.put(r.ticker(), new Close(day, r.close()));
                lastDay.put(r.ticker(), day);
                if (!inside) continue;
                List<PriceFolder.Split> own = splits.getOrDefault(r.ticker(), List.of());
                if (c != null) {
                    for (var s : own) if (s.day().equals(day) && c.day().equals(before(day, there)) && r.open().signum() > 0) splitsSeen.add(new SplitSeen(s, c.price(), r.open()));
                }
                if (r.volume().compareTo(BUSY) < 0) continue;
                BigDecimal prev = c == null ? null : Sizes.price(c.price(), c.day(), day, own);
                today.put(r.ticker(), new Stock(prev, prev == null || r.high().compareTo(prev.multiply(RISING)) >= 0));
            }
            if (inside) busy.put(day, today);
        }
        splitsSeen.sort(Comparator.comparingDouble(SplitSeen::size).reversed().thenComparing(s -> s.split().ticker()));
    }

    private static LocalDate before(LocalDate day, List<LocalDate> there) {
        int k = there.indexOf(day);
        return k <= 0 ? null : there.get(k - 1);
    }
}
