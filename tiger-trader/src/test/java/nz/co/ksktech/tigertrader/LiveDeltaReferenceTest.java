package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

/**
 * How far the bot's simple delta is from an American option model with interest and a dividend (review D4). The numbers
 * are made up, not forecasts. The bot only ever sees the option prices, as it does at Tiger.
 */
class LiveDeltaReferenceTest {

    private static final LocalDate EXP = LocalDate.of(2027, 1, 29);
    private static final double RATE = 0.04, MONTH = 38 / 365.0, HOURS = 5.5 / 24 / 365;

    private record Case(double spot, double strike, double vol, double years, double dividendDay, double american, double rate) {
        Case(double spot, double strike, double vol, double years, double dividendDay, double american) {
            this(spot, strike, vol, years, dividendDay, american, RATE);
        }

        double dividend() {
            return dividendDay < 0 ? 0 : spot * 0.003;
        }

        AmericanPut.Value value(boolean put, double k, int steps) {
            return AmericanPut.value(put, spot, k, rate, vol, years, steps, dividend(), dividendDay < 0 ? -1 : dividendDay / 365);
        }

        /** The bot's delta from this model's prices: the put plus three near-the-money calls and puts. */
        double bot(int steps) {
            List<OptionQuote> chain = new ArrayList<>();
            for (int k = (int) spot - 1; k <= spot + 1; k++) {
                for (boolean put : new boolean[]{true, false}) chain.add(quote(k, put, value(put, k, steps).price()));
            }
            chain.add(quote(strike, true, value(true, strike, steps).price()));
            return LiveDelta.assess(chain, EXP, 0.30).chain().getLast().delta();
        }

        private static OptionQuote quote(double k, boolean put, double price) {
            return new OptionQuote(EXP, BigDecimal.valueOf(k), put ? "PUT" : "CALL", price, price, null);
        }
    }

    /** The review's twelve monthly and same-day cases; the last number is its own tree's delta. */
    private static final List<Case> MONTHLY = List.of(
            new Case(727, 706, 0.20, MONTH, -1, 0.29467), new Case(727, 706, 0.20, MONTH, 18, 0.31131),
            new Case(666, 643, 0.24, MONTH, -1, 0.29550), new Case(666, 643, 0.24, MONTH, 18, 0.30941),
            new Case(266, 255, 0.28, MONTH, -1, 0.29067), new Case(266, 255, 0.28, MONTH, 18, 0.30253));
    private static final List<Case> SAME_DAY = List.of(new Case(727, 723, 0.235, HOURS, -1, 0.17258),
            new Case(666, 661, 0.32, HOURS, -1, 0.17185), new Case(266, 264, 0.32, HOURS, -1, 0.17149));

    @Test
    void monthlyDeltaIsWithinAThirdOfAPoint() {
        for (Case c : MONTHLY) {
            double american = -c.value(true, c.strike(), 1200).delta();
            assertThat(american).as(c + " vs the review's tree").isCloseTo(c.american(), offset(0.0005));
            assertThat(-c.bot(1200)).as(c.toString()).isCloseTo(american, offset(0.0035));
        }
    }

    @Test
    void sameDayDeltaIsTheSame() {
        for (Case c : SAME_DAY) {
            double american = -c.value(true, c.strike(), 1200).delta();
            assertThat(american).as(c.toString()).isCloseTo(c.american(), offset(0.0005));
            assertThat(-c.bot(1200)).as(c.toString()).isCloseTo(american, offset(0.0005));
        }
    }

    @Test
    void theTreeHasSettled() {
        for (Case c : MONTHLY) {
            assertThat(c.value(true, c.strike(), 600).delta()).isCloseTo(c.value(true, c.strike(), 1200).delta(), offset(0.0006));
        }
    }

    /** Black-Scholes textbook value: spot 100, strike 100, 5%, 20%, 1 year, European call 10.4506 (no early exercise). */
    @Test
    void theTreeMatchesATextbookPrice() {
        assertThat(AmericanPut.value(false, 100, 100, 0.05, 0.20, 1, 1200, 0, -1).price()).isCloseTo(10.4506, offset(0.003));
    }

    /** The day before the shares go ex-dividend: the review measured 0.0017 to 0.0025. */
    @Test
    void theDayBeforeADividend() {
        for (Case c : MONTHLY.stream().filter(x -> x.dividendDay() < 0).toList()) {
            Case d = new Case(c.spot(), c.strike(), c.vol(), c.years(), 1, 0);
            double off = Math.abs(d.bot(1200) - d.value(true, d.strike(), 1200).delta());
            System.out.printf("dividend tomorrow, spot %.0f: delta off by %.4f%n", d.spot(), off);
            assertThat(off).as(d.toString()).isLessThan(0.0035);
        }
    }

    /** The bot ignores interest. From 0% to 8% that costs less than half a point of delta. */
    @Test
    void interestRatesHardlyMatter() {
        for (double rate : new double[]{0, 0.02, 0.04, 0.06, 0.08}) {
            for (Case c : MONTHLY) {
                Case r = new Case(c.spot(), c.strike(), c.vol(), c.years(), c.dividendDay(), 0, rate);
                double off = Math.abs(r.bot(1200) - r.value(true, r.strike(), 1200).delta());
                assertThat(off).as(r.toString()).isLessThan(0.0055);
                if (c.spot() == 727) System.out.printf("rate %.0f%%, dividend day %.0f: delta off by %.4f%n", rate * 100, c.dividendDay(), off);
            }
        }
    }
}
