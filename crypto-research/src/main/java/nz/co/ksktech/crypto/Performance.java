package nz.co.ksktech.crypto;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Describes a finished run in more ways. Nothing here is a pass mark, and nothing here can change a verdict. */
public record Performance(double medianMonth, double averageMonth, double worstMonth, double bestMonth, int monthsUp, int months,
                          double worstFall, LocalDate top, LocalDate back, long daysUnder, boolean stillUnder,
                          double rollingLowest, double rollingMedian, double rollingHighest, int rollingDown, int rollings,
                          double profitFactor, double winRate, int trades, double bestFive, double profit, int losingStreak,
                          double averageShare, double largestShare) {

    public static Performance of(Simulator.Result r) {
        List<Double> ends = new ArrayList<>(List.of(Registered.CAPITAL)), months = new ArrayList<>();
        for (var d : r.days()) if (d.date().equals(d.date().with(TemporalAdjusters.lastDayOfMonth()))) {
            months.add(d.equity() - ends.getLast());
            ends.add(d.equity());
        }
        double[] m = sorted(months);
        double[] year = new double[Math.max(0, ends.size() - 12)];
        for (int i = 0; i < year.length; i++) year[i] = ends.get(i + 12) / ends.get(i) - 1;
        Arrays.sort(year);

        double top = Registered.CAPITAL, worst = 0;
        LocalDate first = r.days().getFirst().date().minusDays(1), topDay = first, worstTop = first, back = null;
        long longest = 0;
        boolean longestOpen = false, open = false;
        for (var d : r.days()) {
            if (d.equity() >= top) {
                long under = ChronoUnit.DAYS.between(topDay, d.date());
                if (open && under > longest) longest = under;
                if (open && back == null && worst > 0 && topDay.equals(worstTop)) back = d.date();
                top = d.equity();
                topDay = d.date();
                open = false;
            } else {
                open = true;
                if (1 - d.equity() / top > worst) { worst = 1 - d.equity() / top; worstTop = topDay; back = null; }
            }
        }
        if (open) {
            long under = ChronoUnit.DAYS.between(topDay, r.days().getLast().date());
            if (under > longest) { longest = under; longestOpen = true; }
        }

        double won = 0, lost = 0, sum = 0;
        int wins = 0, streak = 0, longestStreak = 0;
        for (var t : r.roundTrips()) {
            sum += t.profit();
            if (t.profit() > 0) { won += t.profit(); wins++; streak = 0; } else { lost -= t.profit(); longestStreak = Math.max(longestStreak, ++streak); }
        }
        double five = r.roundTrips().stream().mapToDouble(t -> -t.profit()).sorted().limit(5).sum() * -1;
        int n = r.roundTrips().size();
        return new Performance(median(m), Arrays.stream(m).average().orElse(0), m[0], m[m.length - 1], (int) Arrays.stream(m).filter(x -> x > 0).count(), m.length,
                worst, worstTop, back, longest, longestOpen,
                year.length == 0 ? Double.NaN : year[0], median(year), year.length == 0 ? Double.NaN : year[year.length - 1], (int) Arrays.stream(year).filter(x -> x < 0).count(), year.length,
                lost == 0 ? Double.POSITIVE_INFINITY : won / lost, n == 0 ? 0 : wins / (double) n, n, five, sum, longestStreak,
                r.days().stream().mapToDouble(Simulator.Day::share).average().orElse(0), r.days().stream().mapToDouble(Simulator.Day::share).max().orElse(0));
    }

    static double[] sorted(List<Double> v) { return v.stream().mapToDouble(Double::doubleValue).sorted().toArray(); }

    static double median(double[] s) {
        if (s.length == 0) return Double.NaN;
        return s.length % 2 == 1 ? s[s.length / 2] : (s[s.length / 2 - 1] + s[s.length / 2]) / 2;
    }

    /** Ends of the runs in which the program was down for three days from the day of each real order, sorted. */
    public static double[] outages(List<Prices> coins, Rule rule, Simulator.Result normal, String side) {
        return normal.orders().stream().filter(o -> o.side().equals(side) && !o.why().equals("end of the test"))
                .map(o -> LocalDate.ofEpochDay(o.time().getEpochSecond() / 86_400)).distinct()
                .mapToDouble(day -> Simulator.run(coins, rule, normal.sharePlanned(), normal.costs(), normal.days().getFirst().date(), normal.days().getLast().date(),
                        new Simulator.Variant("outage", d -> d.isBefore(day) || d.isAfter(day.plusDays(2)), 0)).days().getLast().equity())
                .sorted().toArray();
    }
}
