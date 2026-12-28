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

    private static final double WIDE = 0.30;

    private static List<OptionQuote> apply(List<OptionQuote> chain) {
        return LiveDelta.assess(chain, EXP, WIDE).chain();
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
        assertThat(LiveDelta.assess(chain(703.4, 0.05), EXP, WIDE).forward()).isCloseTo(703.4, offset(0.01));
    }

    @Test
    void deltaFollowsThePriceThroughTheDay() {
        List<OptionQuote> morning = apply(chain(705, 0.006));
        List<OptionQuote> later = apply(chain(698, 0.006));
        assertThat(delta(morning, 700)).isBetween(-0.15, -0.09);
        assertThat(delta(later, 700)).isLessThan(-0.60);   // now in the money: Tiger would still say -0.17
        assertThat(delta(later, 690)).isGreaterThan(-0.10);
    }

    @Test
    void thePickerGetsAStrikeNearTheTargetDelta() {
        var r = new SpreadPicker(Rules.defaults()).pick(apply(chain(700, 0.055)), EXP);
        var c = r.candidate().orElseThrow();
        assertThat(c.shortPut().delta()).isCloseTo(-0.30, offset(0.02));
        assertThat(c.shortStrike()).isLessThan(new BigDecimal("700"));
    }

    @Test
    void noDeltaWithoutAMarketOrWithoutCalls() {
        List<OptionQuote> far = apply(chain(700, 0.004));
        assertThat(delta(far, 640)).isNull();   // no bid
        List<OptionQuote> putsOnly = chain(700, 0.05).stream().filter(q -> "PUT".equals(q.right())).toList();
        assertThat(apply(putsOnly)).allMatch(q -> q.delta() == null);
        assertThat(new SpreadPicker(Rules.defaults()).pick(apply(putsOnly), EXP).candidate()).isEmpty();
    }

    @Test
    void belowExerciseValueHasNoDelta() {
        assertThat(LiveDelta.putDelta(700, 710, 9.99)).isEmpty();
        assertThat(LiveDelta.putDelta(700, 710, 10.50)).isPresent();
    }

    // ---- chains that must not be trusted (review D5, D7) ---------------------------------------------------

    private static OptionQuote q(LocalDate exp, double strike, String right, Double bid, Double ask) {
        return new OptionQuote(exp, BigDecimal.valueOf(strike), right, bid, ask, FROZEN);
    }

    /** Clean pairs at 699, 700, 701, 702 for a price of 700; {@code callShift} moves one strike's call. */
    private static List<OptionQuote> pairs(double... callShift) {
        List<OptionQuote> out = new ArrayList<>();
        for (int i = 0; i < callShift.length; i++) {
            double k = 699 + i, put = LiveDelta.putPrice(700, k, 0.05), call = put + 700 - k + callShift[i];
            out.add(q(EXP, k, "PUT", put - 0.01, put + 0.01));
            out.add(q(EXP, k, "CALL", call - 0.01, call + 0.01));
        }
        return out;
    }

    private static void refused(List<OptionQuote> chain, String why) {
        LiveDelta.Check c = LiveDelta.assess(chain, EXP, WIDE);
        assertThat(c.ok()).isFalse();
        assertThat(c.problem()).contains(why);
        assertThat(c.chain()).hasSameSizeAs(chain).allMatch(x -> x.delta() == null);   // never Tiger's figure
        assertThat(c.chain().stream().map(OptionQuote::bid).toList()).isEqualTo(chain.stream().map(OptionQuote::bid).toList());
    }

    @Test
    void needsThreeCleanStrikes() {
        refused(List.of(), "only 0 strikes");
        refused(pairs(0), "only 1 strikes");
        refused(pairs(0, 0), "only 2 strikes");
        assertThat(LiveDelta.assess(pairs(0, 0, 0), EXP, WIDE).ok()).isTrue();
    }

    @Test
    void aStrikeListedTwiceIsRefusedEvenAsADifferentlyWrittenNumber() {
        List<OptionQuote> c = pairs(0, 0, 0);
        c.add(new OptionQuote(EXP, new BigDecimal("700.00"), "PUT", 5.0, 5.1, FROZEN));
        refused(c, "700 put twice");
    }

    @Test
    void otherExpiriesNeverCount() {
        List<OptionQuote> c = pairs(0, 0);
        LocalDate other = EXP.plusDays(7);
        for (int k = 698; k <= 702; k++) {
            c.add(q(other, k, "PUT", 9.0, 9.1));
            c.add(q(other, k, "CALL", 9.0, 9.1));
        }
        refused(c, "only 2 strikes");
        c.addAll(pairs(0, 0, 0).subList(4, 6));   // the third clean strike of the right expiry
        LiveDelta.Check ok = LiveDelta.assess(c, EXP, WIDE);
        assertThat(ok.forward()).isCloseTo(700, offset(0.001));
        assertThat(ok.chain()).filteredOn(x -> x.expiry().equals(other)).allMatch(x -> x.delta() == null);
    }

    @Test
    void aWideQuoteDoesNotHelpSetThePrice() {
        List<OptionQuote> c = pairs(0, 0, 0, 0);
        c.set(3, q(EXP, 700, "CALL", 10.0, 20.0));   // the 700 call: far too wide
        LiveDelta.Check k = LiveDelta.assess(c, EXP, WIDE);
        assertThat(k.ok()).isTrue();
        assertThat(k.anchors()).extracting(BigDecimal::intValue).containsExactlyInAnyOrder(699, 701, 702);
        assertThat(k.forward()).isCloseTo(700, offset(0.001));
    }

    @Test
    void oldQuotesAtSomeStrikesAreRefused() {
        refused(pairs(0, 1, 1), "disagree across strikes by 0.9");   // two stale strikes would win the median
        refused(pairs(0, 0, 1), "disagree across strikes");
        LiveDelta.Check small = LiveDelta.assess(pairs(0, 0, 0.05), EXP, WIDE);   // one slightly late quote: the median holds
        assertThat(small.ok()).isTrue();
        assertThat(small.forward()).isCloseTo(700, offset(0.001));
        assertThat(small.high() - small.low()).isGreaterThan(0.05);
    }

    @Test
    void brokenNumbersGiveNoDelta() {
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0, -1}) {
            assertThat(LiveDelta.putDelta(bad, 700, 5)).as("forward " + bad).isEmpty();
            assertThat(LiveDelta.putDelta(700, bad, 5)).as("strike " + bad).isEmpty();
            assertThat(LiveDelta.putDelta(700, 700, bad)).as("price " + bad).isEmpty();
        }
        assertThat(LiveDelta.putDelta(700, 700, 700)).isEmpty();      // a put can't cost its strike
        assertThat(LiveDelta.putDelta(700, 710, 10)).isEmpty();       // exactly exercise value
        assertThat(LiveDelta.putDelta(700, 699, 0.005)).isPresent();  // minutes from expiry
        Double[][] markets = {{null, 1.0}, {1.0, null}, {null, null}, {2.0, 1.0}, {0.0, 1.0}, {-1.0, 1.0},
                {Double.NaN, 1.0}, {1.0, Double.NaN}, {1.0, Double.POSITIVE_INFINITY}};
        for (Double[] m : markets) {
            List<OptionQuote> c = pairs(0, 0, 0);
            c.add(q(EXP, 690, "PUT", m[0], m[1]));
            LiveDelta.Check k = LiveDelta.assess(c, EXP, WIDE);
            assertThat(k.ok()).isTrue();
            assertThat(k.chain().getLast().delta()).as(m[0] + "/" + m[1]).isNull();
        }
    }

    @Test
    void aWhollyFrozenChainAgreesWithItselfSoOnlyMovementShowsIt() {
        List<OptionQuote> c = chain(700, 0.05);
        assertThat(LiveDelta.assess(c, EXP, WIDE).ok()).isTrue();
        assertThat(ChainMoves.moved(c, chain(700, 0.05))).isFalse();
        assertThat(ChainMoves.moved(c, chain(700.05, 0.05))).isTrue();
        assertThat(ChainMoves.moved(List.of(), c)).isFalse();
    }

    @Test
    void saysHowSureTheStrikeIs() {
        LiveDelta.Check k = LiveDelta.assess(chain(700, 0.055), EXP, WIDE);
        OptionQuote s = new SpreadPicker(Rules.defaults()).pick(k.chain(), EXP).candidate().orElseThrow().shortPut();
        assertThat(k.describe(s, 0.30)).contains("estimated forward 700.00 (699.99 to 700.01", "short delta -0.", "stable");
    }
}
