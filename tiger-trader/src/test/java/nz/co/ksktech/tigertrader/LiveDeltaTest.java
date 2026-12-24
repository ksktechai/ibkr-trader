package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

/** Deltas come from the option prices, not from Tiger's figure, which stays the same all day. */
class LiveDeltaTest {

    private static final LocalDate EXP = LocalDate.of(2027, 1, 29);
    private static final double FROZEN = -0.17;

    /** Made-up chain around {@code price}: every put and call priced with one volatility, all carrying Tiger's frozen delta. */
    private static List<OptionQuote> chain(double price, double totalVol) {
        List<OptionQuote> out = new ArrayList<>();
        for (int k = 640; k <= 760; k++) {
            double put = LiveDelta.putPrice(price, k, totalVol);
            out.add(quote(k, "PUT", put));
            out.add(quote(k, "CALL", put + price - k));
        }
        return out;
    }

    private static OptionQuote quote(int strike, String right, double mid) {
        return new OptionQuote(EXP, BigDecimal.valueOf(strike), right, Math.max(mid - 0.005, 0), mid + 0.005, FROZEN);
    }

    private static Double delta(List<OptionQuote> chain, int strike) {
        return chain.stream().filter(q -> "PUT".equals(q.right()) && q.strike().intValue() == strike)
                .findFirst().orElseThrow().delta();
    }

    @Test
    void knownValues() {
        assertThat(LiveDelta.cdf(0)).isCloseTo(0.5, offset(1e-6));
        assertThat(LiveDelta.cdf(-1.96)).isCloseTo(0.0249979, offset(1e-6));
        // at the money: delta = -N(-vol/2)
        double p = LiveDelta.putPrice(700, 700, 0.05);
        assertThat(LiveDelta.putDelta(700, 700, p).orElseThrow()).isCloseTo(-0.490028, offset(1e-5));
    }

    @Test
    void readsTheSharePriceFromTheOptions() {
        assertThat(LiveDelta.impliedForward(chain(703.4, 0.05)).orElseThrow()).isCloseTo(703.4, offset(0.01));
    }

    @Test
    void deltaFollowsThePriceThroughTheDay() {
        List<OptionQuote> morning = LiveDelta.apply(chain(705, 0.006));
        List<OptionQuote> later = LiveDelta.apply(chain(698, 0.006));
        assertThat(delta(morning, 700)).isBetween(-0.15, -0.09);
        assertThat(delta(later, 700)).isLessThan(-0.60);   // now in the money: Tiger would still say -0.17
        assertThat(delta(later, 690)).isGreaterThan(-0.10);
    }

    @Test
    void thePickerGetsAStrikeNearTheTargetDelta() {
        var r = new SpreadPicker(Rules.defaults()).pick(LiveDelta.apply(chain(700, 0.055)), EXP);
        var c = r.candidate().orElseThrow();
        assertThat(c.shortPut().delta()).isCloseTo(-0.30, offset(0.02));
        assertThat(c.shortStrike()).isLessThan(new BigDecimal("700"));
    }

    @Test
    void noDeltaWithoutAMarketOrWithoutCalls() {
        List<OptionQuote> far = LiveDelta.apply(chain(700, 0.004));
        assertThat(delta(far, 640)).isNull();   // no bid
        List<OptionQuote> putsOnly = chain(700, 0.05).stream().filter(q -> "PUT".equals(q.right())).toList();
        assertThat(LiveDelta.apply(putsOnly)).allMatch(q -> q.delta() == null);
        assertThat(new SpreadPicker(Rules.defaults()).pick(LiveDelta.apply(putsOnly), EXP).candidate()).isEmpty();
    }

    @Test
    void belowExerciseValueHasNoDelta() {
        assertThat(LiveDelta.putDelta(700, 710, 9.99)).isEmpty();
        assertThat(LiveDelta.putDelta(700, 710, 10.50)).isPresent();
    }
}
