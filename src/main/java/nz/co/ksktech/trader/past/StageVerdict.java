package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.research.MonteCarlo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * The registered pass marks of stage 1 (docs/SMALLCAP-HISTORY-TEST.md) and what orders without an answer do to them (docs/STUDY-AMENDMENT-1.md). Pure. Never change a mark, a count or
 * the seed after a result.
 */
final class StageVerdict {

    static final int LEAST_TRADES = 150, LEAST_DAYS = 100, RUNS = 10_000, BEST_DAYS = 3;
    static final long SEED = 20261229L;
    static final double STRESS = 5;
    /** MonteCarlo rounds to 0.01. In ten-thousandths of R a small value isn't rounded to zero. */
    private static final double FINE = 10_000;

    enum Verdict { PASS, FAIL, NO_VERDICT }

    enum Mark {
        TOTAL("Total after fees, as recorded"), TWO("Total with stops 2 cents lower"), FIVE("Total with stops 5 cents lower"), CAUTIOUS("Average R with stops 2 cents lower, cautious end"),
        WITHOUT_BEST("Total as recorded, without its 3 best days");
        final String text;
        Mark(String t) { text = t; }
    }

    /** A finished trade: its result, the shares a stop sold, the risk taken. */
    private record T(LocalDate day, double pnl, long stopShares, double risk) {
        double worse(int cents) { return pnl - stopShares * cents / 100.0; }
    }

    /** What an order without an answer is taken for: a result in R on its own day. {@code week}: a day of the week it is drawn with, which the stress may change. */
    private record Guess(LocalDate day, LocalDate week, double r) {
        Guess(LocalDate day, double r) { this(day, day, r); }
    }

    private final List<StageOne.Played> orders;
    private final List<T> trades;
    private final double unit;
    private final TraderConfig cfg;
    /** Mondays of weeks in which a later day rests on a result nobody knows. */
    final List<LocalDate> unsureWeeks;
    final Map<Mark, Double> values;
    final Verdict verdict;
    final String reason;
    /** What each order without an answer was taken for, in R; 0 without such orders. */
    final double stress;

    StageVerdict(List<StageOne.Played> orders, TraderConfig cfg) {
        this.orders = orders;
        this.cfg = cfg;
        this.unit = cfg.risk().maxLossPerTradeUsd().doubleValue();
        this.trades = trades(orders, p -> true);
        this.values = values(trades, List.of());
        this.unsureWeeks = unsureWeeks();
        List<StageOne.Played> missing = orders.stream().filter(p -> p.why() != null).toList();
        boolean enough = trades.size() >= LEAST_TRADES && days() >= LEAST_DAYS, pass = passes(values);
        double against = pass ? -1 : 1;
        this.stress = missing.isEmpty() ? 0 : Math.max(STRESS, largest(against));
        if (!enough) {
            verdict = Verdict.NO_VERDICT;
            reason = "too few trades or days. It counts as not passed";
        } else if (!missing.isEmpty() && turned(against * stress)) {
            verdict = Verdict.NO_VERDICT;
            reason = "the orders without an answer could turn a pass mark around";
        } else if (!unsureWeeks.isEmpty()) {
            verdict = Verdict.NO_VERDICT;
            reason = "after an order without an answer the weekly limit may have allowed other days than those played";
        } else if (pass && missing.stream().anyMatch(StageOne.Played::open)) {
            verdict = Verdict.NO_VERDICT;
            reason = "an order without an answer may have been held through a halt, and no stress covers that";
        } else {
            verdict = pass ? Verdict.PASS : Verdict.FAIL;
            reason = pass ? "all marks are met" : "not shown. It isn't proven useless either";
        }
    }

    private static List<T> trades(List<StageOne.Played> orders, Predicate<StageOne.Played> which) {
        return orders.stream().filter(p -> p.trade() != null).filter(which)
                .map(p -> new T(p.day(), p.trade().pnl().doubleValue(), "stop".equals(p.trade().exitReason()) ? p.trade().quantity() : 0, p.risk().doubleValue())).toList();
    }

    private long days() { return trades.stream().map(T::day).distinct().count(); }

    private static LocalDate monday(LocalDate d) { return d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); }

    /**
     * The bot stops for the week at its weekly limit. If an order has no answer, a loss there could have stopped later days that were played, and a gain could have allowed days that were stopped. No
     * order is invented for them: such a week alone means no verdict (amendment 2).
     */
    private List<LocalDate> unsureWeeks() {
        Map<LocalDate, LocalDate> first = new TreeMap<>();
        orders.stream().filter(p -> p.why() != null).forEach(p -> first.merge(monday(p.day()), p.day(), (a, b) -> a.isBefore(b) ? a : b));
        double limit = cfg.risk().weeklyLossLimitUsd().doubleValue();
        return first.entrySet().stream().filter(e -> {
            List<T> week = trades.stream().filter(t -> monday(t.day()).equals(e.getKey())).toList();
            boolean stopped = week.stream().mapToDouble(T::pnl).sum() <= -limit + 0.005;
            return week.stream().anyMatch(t -> t.day().isAfter(e.getValue())) || stopped && e.getValue().plusDays(1).datesUntil(e.getKey().plusDays(5)).anyMatch(d -> Tables.trading(d) && !YearMonth.from(d).isAfter(StageOne.LAST));
        }).map(Map.Entry::getKey).toList();
    }

    private Map<Mark, Double> values(List<T> t, List<Guess> guesses) {
        double extra = guesses.stream().mapToDouble(Guess::r).sum() * unit;
        Map<Mark, Double> out = new EnumMap<>(Mark.class);
        out.put(Mark.TOTAL, t.stream().mapToDouble(T::pnl).sum() + extra);
        out.put(Mark.TWO, t.stream().mapToDouble(x -> x.worse(2)).sum() + extra);
        out.put(Mark.FIVE, t.stream().mapToDouble(x -> x.worse(5)).sum() + extra);
        out.put(Mark.CAUTIOUS, cautious(t, guesses));
        Map<LocalDate, Double> days = new TreeMap<>();
        t.forEach(x -> days.merge(x.day(), x.pnl(), Double::sum));
        guesses.forEach(g -> days.merge(g.day(), g.r() * unit, Double::sum));
        out.put(Mark.WITHOUT_BEST, out.get(Mark.TOTAL) - days.values().stream().sorted(java.util.Comparator.reverseOrder()).limit(BEST_DAYS).mapToDouble(x -> x).sum());
        return out;
    }

    private static double cautious(List<T> t, List<Guess> guesses) {
        List<MonteCarlo.Trade> m = new ArrayList<>();
        t.forEach(x -> m.add(new MonteCarlo.Trade(x.day(), x.worse(2) / x.risk() * FINE)));
        guesses.forEach(g -> m.add(new MonteCarlo.Trade(g.week(), g.r() * FINE)));
        return MonteCarlo.run(m.stream().sorted(java.util.Comparator.comparing(MonteCarlo.Trade::date)).toList(), RUNS, SEED).p5MeanPerTrade() / FINE;
    }

    /** Results are in whole cents, so half a cent keeps a sum of fractions from looking like a profit. The average is rounded to millionths of R and must be more than one of them. */
    private static boolean met(Mark m, double v) { return m == Mark.CAUTIOUS ? Math.round(v * 1_000_000) > 1 : v > 0.005; }

    static boolean passes(Map<Mark, Double> v) { return v.entrySet().stream().allMatch(e -> met(e.getKey(), e.getValue())); }

    /** The largest amount seen, in R, of one order or one whole day, on the side that speaks against the verdict. */
    private double largest(double side) {
        Map<LocalDate, Double> days = new TreeMap<>();
        double most = 0;
        for (T t : trades) {
            most = Math.max(most, side * t.pnl() / t.risk());
            days.merge(t.day(), t.pnl() / t.risk(), Double::sum);
        }
        for (double d : days.values()) most = Math.max(most, side * d);
        return most;
    }

    boolean turned(double r) { return !turnedBy(r).isEmpty(); }

    /**
     * The marks that turn around if every order without an answer ended with {@code r}: drawn with its own week, or all of them with the one week in which that hurts most. The days stay their own: two of
     * them never become one best day.
     */
    Set<Mark> turnedBy(double r) {
        List<LocalDate> own = orders.stream().filter(p -> p.why() != null).map(StageOne.Played::day).toList();
        Set<Mark> out = differs(own.stream().map(d -> new Guess(d, r)).toList());
        for (LocalDate w : weeks()) out.addAll(differs(own.stream().map(d -> new Guess(d, w, r)).toList()));
        return out;
    }

    /** Mondays of all weeks with a finished trade or an order without an answer. */
    Set<LocalDate> weeks() { return new TreeSet<>(orders.stream().filter(p -> p.why() != null || p.trade() != null).map(p -> monday(p.day())).toList()); }

    private Set<Mark> differs(List<Guess> g) {
        Map<Mark, Double> v = values(trades, g);
        Set<Mark> out = EnumSet.noneOf(Mark.class);
        for (Mark m : Mark.values()) if (met(m, v.get(m)) != met(m, values.get(m))) out.add(m);
        return out;
    }

    /** The smallest amount per order, in R and to 0.5, that turns a mark around; null above 200. Every mark moves one way only when {@code r} grows, so halving finds the first one. */
    private Double turnsAt(double side) {
        if (!turned(side * 200)) return null;
        double low = 0, high = 200;
        while (high - low > 0.5) {
            double mid = Math.round(low + high) / 2.0;
            if (mid <= low || mid >= high) break;
            if (turned(side * mid)) high = mid; else low = mid;
        }
        return high;
    }

    static String usd(BigDecimal v) { return usd(v.doubleValue()); }

    private static String usd(double v) { return "%+.2f USD".formatted(Math.abs(v) < 0.005 ? 0 : v); }

    String report() {
        StringBuilder s = new StringBuilder("STAGE 1: ").append(verdict.name().replace('_', ' ')).append(": ").append(reason).append(".\n");
        s.append("Minute prices of the past, not paper fills. A real order can do worse.\n\nPass marks\n");
        s.append("  %-52s %s%n".formatted("Closed trades (150 on 100 days)", trades.size() + " on " + days() + (trades.size() >= LEAST_TRADES && days() >= LEAST_DAYS ? "   met" : "   NOT met")));
        for (Mark m : Mark.values()) s.append("  %-52s %s   %s%n".formatted(m.text, m == Mark.CAUTIOUS ? "%+.6f R".formatted(values.get(m)) : usd(values.get(m)), met(m, values.get(m)) ? "met" : "NOT met"));

        long filled = trades.size(), none = orders.stream().filter(p -> p.trade() == null && p.why() == null).count();
        s.append("%nOrders: %d. Filled %d, not filled %d, without an answer %d. In %d an uncounted piece of a minute touched the limit. Perhaps a halt: %d.%n".formatted(orders.size(), filled, none,
                orders.size() - filled - none, orders.stream().filter(StageOne.Played::edge).count(), orders.stream().filter(StageOne.Played::pause).count()));
        List<StageOne.Played> missing = orders.stream().filter(p -> p.why() != null).toList();
        if (!missing.isEmpty()) {
            double side = passes(values) ? -1 : 1;
            Double at = turnsAt(side);
            s.append("Without an answer (never counted as a result):\n");
            missing.forEach(p -> s.append("  ").append(p.day()).append(' ').append(p.symbol()).append(": ").append(p.why()).append(". Not played: from ").append(p.sent().atZone(PriceFolder.NY).toLocalTime().withNano(0))
                    .append(" to ").append(cfg.smallcap().entryEnd()).append('\n'));
            s.append("  Each may hide a loss or a gain, and what the bot would have done later that day.\n");
            if (!unsureWeeks.isEmpty()) s.append("  Weeks whose later days could have gone differently because of the weekly limit: ").append(unsureWeeks).append('\n');
            s.append("  Each taken for %+.1f R: a mark %s. It %s.%n".formatted(side * stress, turned(side * stress) ? "TURNS" : "holds", at == null ? "would need more than 200 R each" : "turns at about %+.1f R each".formatted(side * at)));
            s.append("  Example only, a loss of 1 R each: total %s%n".formatted(usd(values(trades, missing.stream().map(p -> new Guess(p.day(), -1)).toList()).get(Mark.TOTAL))));
        }
        if (!trades.isEmpty()) s.append(details());
        s.append("\nEvery year (as recorded, 2 cents, 5 cents lower; for information)\n");
        for (int y = StageOne.FIRST.getYear(); y <= StageOne.LAST.getYear(); y++) {
            int year = y;
            s.append(line(year(y), trades.stream().filter(t -> t.day().getYear() == year).toList()));
        }
        List<T> known = trades(orders, p -> !p.unknownSize());
        if (known.size() < trades.size()) s.append(line("without stocks of unknown company size", known));
        List<String> untyped = orders.stream().filter(StageOne.Played::unknownType).map(p -> p.day() + " " + p.symbol()).toList();
        s.append("Orders in stocks of an unknown kind of share (kept): ").append(untyped.size()).append(untyped.isEmpty() ? "" : ": " + String.join(", ", untyped)).append('\n');
        return s.toString();
    }

    /** "2026 (January to September only)": the study holds only a part of that year. */
    private static String year(int y) {
        YearMonth from = YearMonth.of(y, 1), to = YearMonth.of(y, 12);
        if (from.isBefore(StageOne.FIRST)) from = StageOne.FIRST;
        if (to.isAfter(StageOne.LAST)) to = StageOne.LAST;
        return from.getMonthValue() == 1 && to.getMonthValue() == 12 ? String.valueOf(y) : "%d (%s to %s only)".formatted(y, name(from), name(to));
    }

    private static String name(YearMonth m) { return m.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH); }

    private static String line(String name, List<T> t) {
        return "  %s: %d trades, %d / %d / %d won, %s / %s / %s, average %+.3f / %+.3f / %+.3f R%n".formatted(name, t.size(), won(t, 0), won(t, 2), won(t, 5), usd(t.stream().mapToDouble(T::pnl).sum()),
                usd(t.stream().mapToDouble(x -> x.worse(2)).sum()), usd(t.stream().mapToDouble(x -> x.worse(5)).sum()), average(t, 0), average(t, 2), average(t, 5));
    }

    private static long won(List<T> t, int cents) { return t.stream().filter(x -> x.worse(cents) > 0.005).count(); }

    private static double average(List<T> t, int cents) { return t.stream().mapToDouble(x -> x.worse(cents) / x.risk()).average().orElse(0); }

    private String details() {
        double won = trades.stream().filter(t -> t.pnl() > 0).mapToDouble(T::pnl).sum(), lost = -trades.stream().filter(t -> t.pnl() <= 0).mapToDouble(T::pnl).sum();
        long wins = trades.stream().filter(t -> t.pnl() > 0).count(), losses = trades.size() - wins;
        double equity = 0, best = 0, fall = 0;
        long longest = 0;
        LocalDate since = trades.getFirst().day();
        for (T t : trades) {
            boolean below = equity < best - 0.005;
            equity += t.pnl();
            if (below || equity < best - 0.005) longest = Math.max(longest, ChronoUnit.DAYS.between(since, t.day()));      // the day it gets back counts too
            if (equity >= best - 0.005) { best = Math.max(best, equity); since = t.day(); }
            fall = Math.max(fall, best - equity);
        }
        double fees = orders.stream().filter(p -> p.trade() != null).mapToDouble(p -> p.trade().fees().doubleValue()).sum();
        double money = orders.stream().filter(p -> p.trade() != null).mapToDouble(p -> p.trade().entryPrice().doubleValue() * p.trade().quantity()).average().orElse(0);
        return ("%nFor information%n  Won %.0f%%. Average winner %s, average loser %s. For each USD lost, %s won. Average trade %s%n"
                + "  Largest fall %.2f USD, longest time below an old high %d days%s. Commissions %.2f USD. Average money in a trade %.0f USD%n")
                .formatted(100.0 * wins / trades.size(), usd(wins == 0 ? 0 : won / wins), usd(losses == 0 ? 0 : -lost / losses), lost == 0 ? "no loss to compare" : "%.2f".formatted(won / lost), usd(equity / trades.size()),
                        fall, longest, equity < best - 0.005 ? " (still going on)" : "", fees, money);
    }
}
