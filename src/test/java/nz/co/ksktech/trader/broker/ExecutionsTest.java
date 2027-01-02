package nz.co.ksktech.trader.broker;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExecutionsTest {

    private static Fill f(String id, String order, String symbol, boolean buy, long shares, long permId) {
        return new Fill(id, order, symbol, buy, shares, new BigDecimal("5"), at(DAY, 10, 0), false, permId);
    }

    /** The version is a number: 10 comes after 9. */
    @Test
    void theHighestVersionWinsWhateverTheOrderOfArrival() {
        Fill nine = f("abc.9", "44", "DFLI", false, 50, 1);
        Fill ten = f("abc.10", "44", "DFLI", false, 30, 1);
        Fill other = f("abd.01", "44", "DFLI", false, 7, 1);
        assertThat(Executions.current(List.of(nine, ten, other))).containsExactly(ten, other);
        assertThat(Executions.current(List.of(ten, nine, nine, other))).containsExactly(ten, other);
    }

    @Test
    void aTradeThatChangesItsOrderIsAnError() {
        Fill first = f("abc.01", "44", "DFLI", false, 50, 1);
        for (Fill second : List.of(f("abc.02", "45", "DFLI", false, 50, 1), f("abc.02", "44", "RGP", false, 50, 1),
                f("abc.02", "44", "DFLI", true, 50, 1), f("abc.02", "44", "DFLI", false, 50, 2))) {
            assertThatThrownBy(() -> Executions.current(List.of(first, second))).isInstanceOf(Executions.Contradiction.class);
        }
        assertThatThrownBy(() -> Executions.current(List.of(first, f("abc.x", "44", "DFLI", false, 50, 1)))).isInstanceOf(Executions.Contradiction.class);
    }
}
