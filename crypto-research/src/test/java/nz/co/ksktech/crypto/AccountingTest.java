package nz.co.ksktech.crypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** The books must balance on every day, the last one included (found by the external review of 29 December 2026). */
class AccountingTest {
    static final List<Prices> P = List.of(Made.walk("BTC/USD", 11, 0.0005, 0.035), Made.walk("ETH/USD", 12, 0.0004, 0.045));

    static Simulator.Result run(Rule rule, double share, Costs c) {
        return Simulator.run(P, rule, share, c, Registered.START, Registered.END, Simulator.Variant.NORMAL);
    }

    @ParameterizedTest @EnumSource(Strategy.class)
    void accountIsCashPlusCoinsEveryDayAtEveryShareAndCost(Strategy s) {
        for (double share : Registered.SHARES) for (Costs c : Registered.SENSITIVITY) {
            var r = run(s.rule, share, c);
            for (var d : r.days()) {
                assertThat(d.equity()).as("%s %s %s %s", s, share, c.name(), d.date()).isEqualTo(d.cash() + d.coinValue()[0] + d.coinValue()[1], within(1e-9));
                assertThat(d.cash()).isGreaterThanOrEqualTo(-1e-9);
                assertThat(d.share()).isBetween(0.0, 1.0 + 1e-12);
            }
            var last = r.days().getLast();
            assertThat(last.coinValue()).containsExactly(0, 0);
            assertThat(last.equity()).isEqualTo(last.cash());
        }
    }

    /** The money can be rebuilt from the orders alone. */
    @ParameterizedTest @EnumSource(Strategy.class)
    void theOrdersAloneGiveTheEndOfTheAccount(Strategy s) {
        var r = run(s.rule, 1, Registered.DOUBLED);
        double cash = Registered.CAPITAL;
        for (var o : r.orders()) cash += (o.side().equals("BUY") ? -o.value() : o.value()) - o.fee();
        assertThat(cash).isEqualTo(r.days().getLast().equity(), within(1e-6));
        assertThat(Registered.CAPITAL + r.roundTrips().stream().mapToDouble(Simulator.RoundTrip::profit).sum()).isEqualTo(cash, within(1e-6));
        assertThat(r.roundTrips().stream().mapToDouble(Simulator.RoundTrip::costs).sum()).isEqualTo(r.totalFees() + r.totalGap(), within(1e-6));
        assertThat(r.orders()).hasSize(2 * r.roundTrips().size());
    }

    @Test void theLastSaleCostsExactlyItsFeeAndGap() {
        Prices p = Made.prices("A", LocalDate.of(2019, 1, 1), LocalDate.of(2020, 1, 3), d -> d.getYear() == 2019 && d.getDayOfYear() < 365 ? 100 : 200);
        LocalDate s = LocalDate.of(2020, 1, 1);
        var r = Simulator.run(List.of(p), Rule.C1, 0.15, Registered.MAIN, s, s.plusDays(2), Simulator.Variant.NORMAL);
        var before = r.days().get(1);
        var sale = r.orders().getLast();
        assertThat(sale.why()).isEqualTo("end of the test");
        assertThat(before.equity() - r.days().getLast().equity()).isEqualTo(sale.fee() + sale.gapCost(), within(1e-9));
        assertThat(r.days().getLast().share()).isEqualTo(before.share(), within(1e-12));   // the share at the close, before the sale
    }

    /** End values of the program before the repair, same invented prices: the repair moved no money. */
    @Test void theRepairChangedNoResult() {
        double[][] before = {{0.15, 1422.59382651, 1364.31258377}, {0.25, 1733.86950129, 1617.70531357}, {0.5, 2550.67518140, 2223.65273793}, {1, 2987.93310957, 2306.42292724}};
        for (double[] b : before) {
            assertThat(run(Rule.C1, b[0], Registered.MAIN).days().getLast().equity()).isEqualTo(b[1], within(1e-7));
            assertThat(run(Rule.C1, b[0], Registered.DOUBLED).days().getLast().equity()).isEqualTo(b[2], within(1e-7));
        }
    }
}
