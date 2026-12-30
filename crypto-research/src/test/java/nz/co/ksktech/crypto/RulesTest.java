package nz.co.ksktech.crypto;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.function.ToDoubleFunction;

import static nz.co.ksktech.crypto.Rule.Decision.*;
import static org.assertj.core.api.Assertions.assertThat;

class RulesTest {
    static final LocalDate S = LocalDate.of(2020, 3, 1);
    static final Costs FREE = new Costs("free", 0, 0, 0);
    static final Rule.State HELD = new Rule.State(S.minusDays(5), null), NOTHING = Rule.State.NOTHING;

    /** Close by the number of days before S: 1 is the last completed day. */
    static Prices before(ToDoubleFunction<Integer> close) {
        return Made.prices("A", S.minusDays(60), S, d -> close.applyAsDouble((int) (S.toEpochDay() - d.toEpochDay())));
    }

    @Test void c2BuysOnlyAboveTheHighOfExactlyThe20DaysBefore() {
        assertThat(Rule.C2.decide(before(i -> i == 1 ? 101 : 100), S, NOTHING)).isEqualTo(HOLD);
        assertThat(Rule.C2.decide(before(i -> 100), S, NOTHING)).isEqualTo(NO_NEW_PURCHASE);                       // equal is not above
        assertThat(Rule.C2.decide(before(i -> i == 1 ? 101 : i == 21 ? 102 : 100), S, NOTHING)).isEqualTo(NO_NEW_PURCHASE);
        assertThat(Rule.C2.decide(before(i -> i == 1 ? 101 : i == 22 ? 102 : 100), S, NOTHING)).isEqualTo(HOLD);
    }

    @Test void c2SellsOnlyBelowTheLowOfExactlyThe10DaysBefore() {
        assertThat(Rule.C2.decide(before(i -> i == 1 ? 99 : 100), S, HELD)).isEqualTo(CASH);
        assertThat(Rule.C2.decide(before(i -> 100), S, HELD)).isEqualTo(HOLD);
        assertThat(Rule.C2.decide(before(i -> i == 1 ? 99 : i == 11 ? 98 : 100), S, HELD)).isEqualTo(HOLD);
        assertThat(Rule.C2.decide(before(i -> i == 1 ? 99 : i == 12 ? 98 : 100), S, HELD)).isEqualTo(CASH);
    }

    @Test void c2MissingDays() {
        assertThat(Rule.C2.decide(before(i -> i == 1 ? Double.NaN : 100), S, HELD)).isEqualTo(NONE);
        assertThat(Rule.C2.decide(before(i -> i == 7 ? Double.NaN : i == 1 ? 101 : 100), S, NOTHING)).isEqualTo(NO_NEW_PURCHASE);
        assertThat(Rule.C2.decide(before(i -> i == 7 ? Double.NaN : i == 1 ? 99 : 100), S, HELD)).isEqualTo(CASH);
    }

    @Test void c3BuysOnlyMoreThanTwoDeviationsBelow() {
        // 19 closes of 100 and one of x: average 100 - (100-x)/20, deviation (100-x)*sqrt(19)/20: always 4.36 deviations below.
        assertThat(Rule.C3.decide(before(i -> i == 1 ? 90 : 100), S, NOTHING)).isEqualTo(HOLD);
        assertThat(Rule.C3.decide(before(i -> 100), S, NOTHING)).isEqualTo(NO_NEW_PURCHASE);
        // Four low days of 20: exactly 2 deviations below (divided by 20). Not more than 2: no purchase. Three: 2.38, purchase.
        assertThat(Rule.C3.decide(before(i -> i <= 4 ? 96 : 100), S, NOTHING)).isEqualTo(NO_NEW_PURCHASE);
        assertThat(Rule.C3.decide(before(i -> i <= 3 ? 96 : 100), S, NOTHING)).isEqualTo(HOLD);
        // 2.046 deviations when divided by 20, but 1.995 when divided by 19: the registered kind buys.
        assertThat(Rule.C3.decide(before(i -> i == 1 ? 95.9 : i <= 4 ? 96 : 100), S, NOTHING)).isEqualTo(HOLD);
        assertThat(Rule.C3.decide(before(i -> i == 1 ? 90 : i == 9 ? Double.NaN : 100), S, NOTHING)).isEqualTo(NO_NEW_PURCHASE);
    }

    @Test void c3SellsAtTheAverageOrAfter20Days() {
        assertThat(Rule.C3.decide(before(i -> 100), S, HELD)).isEqualTo(CASH);                                      // equal counts
        Prices low = before(i -> i == 1 ? 90 : 100);
        assertThat(Rule.C3.decide(low, S, new Rule.State(S.minusDays(19), null))).isEqualTo(HOLD);
        assertThat(Rule.C3.decide(low, S, new Rule.State(S.minusDays(20), null))).isEqualTo(TIME_LIMIT);
        assertThat(Rule.C3.decide(before(i -> 100), S, new Rule.State(S.minusDays(20), null))).isEqualTo(CASH);     // the average comes first
    }

    @Test void c3WaitsForTheAverageAfterATimeLimitSale() {
        Prices falling = before(i -> i == 1 ? 40 : 100 + i);
        assertThat(Rule.C3.decide(falling, S, NOTHING)).isEqualTo(HOLD);
        assertThat(Rule.C3.decide(falling, S, new Rule.State(null, S.minusDays(4)))).isEqualTo(NO_NEW_PURCHASE);
        Prices touched = before(i -> i == 1 ? 40 : i == 3 ? 115 : 100 + i);
        assertThat(Rule.C3.decide(touched, S, new Rule.State(null, S.minusDays(4)))).isEqualTo(HOLD);
        assertThat(Rule.C3.decide(touched, S, new Rule.State(null, S.minusDays(2)))).isEqualTo(NO_NEW_PURCHASE);     // the touch was before the sale
    }

    @Test void c3SellsInTheSimulatorAfterExactly20DaysAndSaysWhy() {
        // A crash that keeps falling: never back at the average.
        Prices p = Made.prices("A", S.minusDays(60), S.plusDays(60), d -> { long i = d.toEpochDay() - S.toEpochDay(); return i < 0 ? 100 : 70 * Math.pow(0.99, i); });
        var r = Simulator.run(List.of(p), Rule.C3, 1, FREE, S, S.plusDays(50), Simulator.Variant.NORMAL);
        assertThat(r.orders()).hasSize(2);
        assertThat(r.orders().get(1).why()).isEqualTo("time limit");
        assertThat(java.time.Duration.between(r.orders().get(0).time(), r.orders().get(1).time()).toDays()).isEqualTo(20);
    }

    @Test void noRuleSeesTheFuture() {
        for (Strategy s : Strategy.values()) {
            Prices a = Made.walk("A", 21, 0.0005, 0.04);
            LocalDate cut = LocalDate.of(2022, 2, 2);
            Prices b = Made.prices("A", Registered.DATA_START, Registered.END, d -> d.isBefore(cut) ? a.close(d) : 3);
            var x = Simulator.run(List.of(a), s.rule, 1, Registered.MAIN, Registered.START, Registered.END, Simulator.Variant.NORMAL);
            var y = Simulator.run(List.of(b), s.rule, 1, Registered.MAIN, Registered.START, Registered.END, Simulator.Variant.NORMAL);
            for (int i = 0; i < cut.toEpochDay() - Registered.START.toEpochDay(); i++) assertThat(x.days().get(i).equity()).isEqualTo(y.days().get(i).equity());
            assertThat(x.roundTrips().size()).isGreaterThan(10);
        }
    }
}
