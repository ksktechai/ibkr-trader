package nz.co.ksktech.crypto;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class SimulatorTest {
    static final LocalDate S = LocalDate.of(2020, 1, 1);
    static final Costs FREE = new Costs("free", 0, 0, 0), MAIN = Registered.MAIN;

    static Prices two(String coin, double before, LocalDate jump, double after, int days) {
        return Made.prices(coin, S.minusDays(120), S.plusDays(days), d -> d.isBefore(jump) ? before : after);
    }

    static Simulator.Result run(List<Prices> p, double share, Costs c, int days) {
        return Simulator.run(p, Rule.C1, share, c, S, S.plusDays(days), Simulator.Variant.NORMAL);
    }

    @Test void equalToTheAverageIsNotAbove() {
        assertThat(Rule.C1.decide(two("A", 100, S.plusDays(99), 1, 5), S, Rule.State.NOTHING)).isEqualTo(Rule.Decision.CASH);
    }

    @Test void theAverageHasExactlyTheLast100Days() {
        Prices p = Made.prices("A", S.minusDays(200), S, d -> d.equals(S.minusDays(101)) ? 1e9 : d.equals(S.minusDays(1)) ? 101 : 100);
        assertThat(Rule.C1.decide(p, S, Rule.State.NOTHING)).isEqualTo(Rule.Decision.HOLD);
        Prices q = Made.prices("A", S.minusDays(200), S, d -> d.equals(S.minusDays(100)) ? 1e9 : d.equals(S.minusDays(1)) ? 101 : 100);
        assertThat(Rule.C1.decide(q, S, Rule.State.NOTHING)).isEqualTo(Rule.Decision.CASH);
    }

    @Test void aDecisionNeverSeesItsOwnDayOrLater() {
        Prices p = two("A", 100, S.plusDays(3), 200, 10);
        assertThat(Rule.C1.decide(p, S.plusDays(3), Rule.State.NOTHING)).isEqualTo(Rule.Decision.CASH);
        assertThat(Rule.C1.decide(p, S.plusDays(4), Rule.State.NOTHING)).isEqualTo(Rule.Decision.HOLD);
        var r = run(List.of(p), 1, FREE, 10);
        assertThat(r.orders().getFirst().time()).isEqualTo(Instant.parse("2020-01-05T01:00:00Z"));
    }

    @Test void changingTheFutureChangesNothingBefore() {
        Prices a = Made.walk("A", 1, 0.001, 0.03);
        LocalDate cut = LocalDate.of(2021, 6, 1);
        Prices b = Made.prices("A", Registered.DATA_START, Registered.END, d -> d.isBefore(cut) ? a.close(d) : 7);
        var x = Simulator.run(List.of(a), Rule.C1, 1, MAIN, Registered.START, Registered.END, Simulator.Variant.NORMAL);
        var y = Simulator.run(List.of(b), Rule.C1, 1, MAIN, Registered.START, Registered.END, Simulator.Variant.NORMAL);
        int n = (int) (cut.toEpochDay() - Registered.START.toEpochDay());
        for (int i = 0; i < n; i++) assertThat(x.days().get(i).equity()).isEqualTo(y.days().get(i).equity());
    }

    @Test void moneyAddsUpToTheCent() {
        // Buys 150 of money at 200 with fee and gap, sells at 300.
        Prices p = Made.prices("A", S.minusDays(120), S.plusDays(4), d -> d.isBefore(S.minusDays(1)) ? 100 : d.isBefore(S.plusDays(1)) ? 200 : 300);
        var r = run(List.of(p), 0.15, MAIN, 4);
        double coins = Math.floor(150 / 1.001 / (200 * 1.0005) * 1e6) / 1e6;
        double buy = coins * 200 * 1.0005, sell = coins * 300 * 0.9995;
        assertThat(r.orders()).hasSize(2);
        assertThat(r.orders().getFirst().coins()).isEqualTo(coins, within(1e-9));
        assertThat(r.days().getLast().equity()).isEqualTo(1000 - buy * 1.001 + sell * 0.999, within(1e-9));
        assertThat(r.roundTrips().getFirst().profit()).isEqualTo(r.days().getLast().equity() - 1000, within(1e-9));
        assertThat(r.totalFees()).isEqualTo((buy + sell) * 0.001, within(1e-9));
        assertThat(r.roundTrips().getFirst().costs()).isEqualTo(r.totalFees() + r.totalGap(), within(1e-9));
    }

    @Test void profitsOfAllRoundTripsAreTheWholeResult() {
        var r = Simulator.run(List.of(Made.walk("A", 3, 0.001, 0.04), Made.walk("B", 4, 0.0005, 0.05)), Rule.C1, 1, MAIN, Registered.START, Registered.END, Simulator.Variant.NORMAL);
        assertThat(r.roundTrips().size()).isGreaterThan(20);
        assertThat(1000 + r.roundTrips().stream().mapToDouble(Simulator.RoundTrip::profit).sum()).isEqualTo(r.days().getLast().equity(), within(1e-6));
        assertThat(r.days()).allMatch(d -> d.cash() >= 0);
    }

    @Test void eachCoinGetsHalfAndNothingIsTrimmedWhileHeld() {
        Prices a = two("A", 100, S.minusDays(1), 200, 10);
        Prices b = Made.prices("B", S.minusDays(120), S.plusDays(10), d -> d.isBefore(S.minusDays(1)) ? 100 : d.isBefore(S.plusDays(5)) ? 200 : 2000);
        var r = run(List.of(a, b), 0.15, FREE, 10);
        assertThat(r.days().getFirst().coinValue()).containsExactly(new double[]{75, 75}, within(0.01));
        assertThat(r.days().get(7).coinValue()[1]).isEqualTo(750, within(0.1));   // ten times as much, still held whole
        assertThat(r.days().get(7).share()).isGreaterThan(0.40);
    }

    @Test void neverSpendsMoreThanTheCash() {
        var r = run(List.of(two("A", 100, S.minusDays(1), 200, 5), two("B", 100, S.minusDays(1), 200, 5)), 1, Registered.SENSITIVITY.getLast(), 5);
        assertThat(r.orders().stream().filter(o -> o.side().equals("BUY"))).hasSize(2);
        assertThat(r.days().getFirst().cash()).isBetween(0.0, 0.01);
    }

    @Test void theSmallestFeeIsCharged() {
        var r = run(List.of(two("A", 100, S.minusDays(1), 200, 3)), 0.15, new Costs("min", 0.001, 0, 2), 3);
        assertThat(r.orders().getFirst().fee()).isEqualTo(2);
        assertThat(r.orders().getFirst().value() + 2).isLessThanOrEqualTo(150.0);
    }

    @Test void anOrderUnderTenDollarsIsNotSent() {
        var r = run(List.of(two("A", 100, S.minusDays(1), 200, 3)), 0.009, FREE, 3);
        assertThat(r.orders()).isEmpty();
        assertThat(r.tooSmall()).isPositive();
    }

    @Test void aMissingCloseMeansNoDecision() {
        Prices p = Made.prices("A", S.minusDays(120), S.plusDays(8), d -> d.equals(S.plusDays(2)) ? Double.NaN : d.isBefore(S.minusDays(1)) ? 100 : d.isBefore(S.plusDays(2)) ? 200 : 10);
        assertThat(Rule.C1.decide(p, S.plusDays(3), Rule.State.NOTHING)).isEqualTo(Rule.Decision.NONE);
        assertThat(run(List.of(p), 1, FREE, 8).orders().getLast().time()).isEqualTo(Instant.parse("2020-01-05T01:00:00Z"));
    }

    @Test void moreThanTwoMissingDaysStopPurchasesNotSales() {
        for (int missing : new int[]{2, 3}) {
            Prices up = Made.prices("A", S.minusDays(120), S, d -> d.isAfter(S.minusDays(51)) && d.isBefore(S.minusDays(50 - missing)) ? Double.NaN : d.equals(S.minusDays(1)) ? 200 : 100);
            assertThat(Rule.C1.decide(up, S, Rule.State.NOTHING)).isEqualTo(missing == 2 ? Rule.Decision.HOLD : Rule.Decision.NO_NEW_PURCHASE);
            Prices down = Made.prices("A", S.minusDays(120), S, d -> d.isAfter(S.minusDays(51)) && d.isBefore(S.minusDays(50 - missing)) ? Double.NaN : d.equals(S.minusDays(1)) ? 50 : 100);
            assertThat(Rule.C1.decide(down, S, Rule.State.NOTHING)).isEqualTo(Rule.Decision.CASH);
        }
    }

    @Test void theOrderWaitsForAnHourWithTradesButNotForTheNextDay() {
        Prices p = two("A", 100, S.minusDays(1), 200, 3);
        long day = S.toEpochDay() * 86_400;
        for (int h = 1; h < 7; h++) p.hours.remove(day + h * 3600L);
        assertThat(run(List.of(p), 1, FREE, 3).orders().getFirst().time()).isEqualTo(Instant.parse("2020-01-01T07:00:00Z"));
        for (int h = 7; h < 24; h++) p.hours.remove(day + h * 3600L);
        var r = run(List.of(p), 1, FREE, 3);
        assertThat(r.orders().getFirst().time()).isEqualTo(Instant.parse("2020-01-02T01:00:00Z"));
        assertThat(r.noCandle()).isEqualTo(1);
    }

    @Test void salesPayForPurchasesOfTheSameDay() {
        Prices a = Made.prices("A", S.minusDays(120), S.plusDays(6), d -> d.isBefore(S.minusDays(1)) ? 100 : d.isBefore(S.plusDays(2)) ? 200 : 10);
        Prices b = Made.prices("B", S.minusDays(120), S.plusDays(6), d -> d.isBefore(S.plusDays(2)) ? 100 : 200);
        var r = run(List.of(a, b), 1, FREE, 6);
        List<String> o = r.orders().stream().map(x -> x.coin() + x.side()).toList();
        assertThat(o).containsExactly("ABUY", "ASELL", "BBUY", "BSELL");
        assertThat(r.orders().get(1).time()).isEqualTo(r.orders().get(2).time());
    }

    @Test void weekdayDecisionsFollowMondayToFridayCloses() {
        List<DayOfWeek> days = new ArrayList<>();
        for (LocalDate d = S; d.isBefore(S.plusDays(7)); d = d.plusDays(1)) if (Experiment.WEEKDAYS.mayDecide().test(d)) days.add(d.getDayOfWeek());
        assertThat(days).containsExactlyInAnyOrder(DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY);
    }

    @Test void oneDayLateIsTheSameOrderOneDayLater() {
        Prices p = two("A", 100, S.plusDays(3), 200, 10);
        var r = Simulator.run(List.of(p), Rule.C1, 1, FREE, S, S.plusDays(10), new Simulator.Variant("late", d -> true, 1));
        assertThat(r.orders().getFirst().time()).isEqualTo(Instant.parse("2020-01-06T01:00:00Z"));
    }

    @Test void theMatchedHoldingOfASteadyHoldingIsThatHolding() {
        Prices p = Made.walk("A", 9, 0.0005, 0.03);
        var hold = Holding.buyAndHold(List.of(p), "h", 1, FREE, Registered.START, Registered.END);
        double[] m = Holding.matched(hold, List.of(p));
        double end = hold.days().getLast().equity() / hold.days().getFirst().equity();
        assertThat(m[m.length - 1] / m[0]).isEqualTo(end, within(end * 0.001));
    }
}
