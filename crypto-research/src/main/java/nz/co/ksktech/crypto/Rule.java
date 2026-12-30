package nz.co.ksktech.crypto;

import java.time.LocalDate;

/** What to do with one coin at 00:00 UTC of a day, from completed days only. */
public interface Rule {

    enum Decision {
        HOLD, CASH, TIME_LIMIT, NO_NEW_PURCHASE, NONE;

        boolean sells() { return this == CASH || this == TIME_LIMIT; }
    }

    /** What the rule may know about its own position: the day it decided to buy (null: no coins), and the day of a time-limit sale (null: the last sale was another kind). */
    record State(LocalDate boughtOn, LocalDate timeLimitOn) {
        public static final State NOTHING = new State(null, null);
    }

    Decision decide(Prices prices, LocalDate day, State state);

    /** C1: hold while the last close is above the average of the last 100 calendar days' closes. */
    Rule C1 = (prices, day, state) -> {
        double last = prices.close(day.minusDays(1));
        if (Double.isNaN(last)) return Decision.NONE;
        Window w = Window.of(prices, day.minusDays(1), Registered.AVERAGE_DAYS);
        if (last <= w.average()) return Decision.CASH;
        return w.missing() > Registered.MAX_MISSING_IN_AVERAGE ? Decision.NO_NEW_PURCHASE : Decision.HOLD;
    };

    /** C2: buy above the highest close of the 20 days before the last one, sell below the lowest of the 10 days before it. */
    Rule C2 = (prices, day, state) -> {
        LocalDate lastDay = day.minusDays(1);
        double last = prices.close(lastDay);
        if (Double.isNaN(last)) return Decision.NONE;
        if (state.boughtOn() != null) return last < Window.of(prices, lastDay.minusDays(1), Registered.LOW_DAYS).lowest() ? Decision.CASH : Decision.HOLD;
        Window w = Window.of(prices, lastDay.minusDays(1), Registered.HIGH_DAYS);
        return w.missing() == 0 && last > w.highest() ? Decision.HOLD : Decision.NO_NEW_PURCHASE;
    };

    /** C3: buy more than 2 deviations below the 20-day average; sell at the average or after 20 days; after that limit wait for the average. */
    Rule C3 = (prices, day, state) -> {
        LocalDate lastDay = day.minusDays(1);
        double last = prices.close(lastDay);
        if (Double.isNaN(last)) return Decision.NONE;
        Window w = Window.of(prices, lastDay, Registered.RETURN_DAYS);
        if (state.boughtOn() != null) {
            if (last >= w.average()) return Decision.CASH;
            return day.toEpochDay() - state.boughtOn().toEpochDay() >= Registered.TIME_LIMIT_DAYS ? Decision.TIME_LIMIT : Decision.HOLD;
        }
        if (w.missing() > 0 || !(last < w.average() - Registered.DEVIATIONS * w.deviation())) return Decision.NO_NEW_PURCHASE;
        return state.timeLimitOn() == null || beenAtTheAverage(prices, state.timeLimitOn(), lastDay) ? Decision.HOLD : Decision.NO_NEW_PURCHASE;
    };

    /** Has a close been at or above its 20-day average, from the day of the time-limit sale on? */
    private static boolean beenAtTheAverage(Prices prices, LocalDate from, LocalDate to) {
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            double c = prices.close(d);
            if (!Double.isNaN(c) && c >= Window.of(prices, d, Registered.RETURN_DAYS).average()) return true;
        }
        return false;
    }

    /** The closes of some calendar days ending on a day, as far as they exist. */
    record Window(int missing, double average, double deviation, double highest, double lowest) {
        static Window of(Prices prices, LocalDate last, int days) {
            double sum = 0, high = Double.NEGATIVE_INFINITY, low = Double.POSITIVE_INFINITY;
            int n = 0;
            for (int i = 0; i < days; i++) {
                double c = prices.close(last.minusDays(i));
                if (Double.isNaN(c)) continue;
                sum += c;
                high = Math.max(high, c);
                low = Math.min(low, c);
                n++;
            }
            double average = sum / n, squares = 0;
            for (int i = 0; i < days; i++) {
                double c = prices.close(last.minusDays(i));
                if (!Double.isNaN(c)) squares += (c - average) * (c - average);
            }
            return new Window(days - n, average, Math.sqrt(squares / n), high, low);
        }
    }
}
