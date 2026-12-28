package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RulesTest {

    /** 17 digits like a paper account, but nobody's number. */
    private static final String INVENTED = "1".repeat(13) + "2121";

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 22);
    private final Rules rules = Rules.defaults();

    @Test
    void defaultsAreTheAgreedPlan() {
        assertThat(rules.underlying()).isEqualTo("SPY");
        assertThat(rules.targetDelta()).isEqualTo(0.30);
        assertThat(rules.width()).isEqualTo(5.0);
        assertThat(rules.takeProfit()).isEqualTo(0.5);
        assertThat(rules.stopMultiple()).isEqualTo(2.0);
        assertThat(rules.exitDays()).isEqualTo(21);
        assertThat(rules.contracts()).isEqualTo(1);
        assertThat(rules.describe()).contains("SPY put credit spread", "max loss USD 500");
    }

    @Test
    void envOverridesButKeepsTheLimits() {
        Rules r = Rules.fromEnv(Map.of("TIGER_TRADER_UNDERLYING", "qqq", "TIGER_TRADER_MAX_LOSS_USD", "300"));
        assertThat(r.underlying()).isEqualTo("QQQ");
        assertThat(r.maxLossUsd()).isEqualTo(300);
        assertThat(r.contracts()).isEqualTo(1);
        assertThatThrownBy(() -> Rules.fromEnv(Map.of("TIGER_TRADER_UNDERLYING", "TSLA")))
                .hasMessageContaining("only SPY, QQQ or IWM");
        assertThatThrownBy(() -> Rules.fromEnv(Map.of("TIGER_TRADER_MIN_CREDIT", "6")))
                .hasMessageContaining("bad width/credit");
    }

    @Test
    void expiryWithinWindowNearestTarget() {
        SpreadPicker p = new SpreadPicker(rules);
        List<LocalDate> exp = List.of(TODAY.plusDays(10), TODAY.plusDays(29), TODAY.plusDays(32), TODAY.plusDays(39),
                TODAY.plusDays(46));
        assertThat(p.expiry(exp, TODAY)).contains(TODAY.plusDays(39));
        assertThat(p.expiry(List.of(TODAY.plusDays(20), TODAY.plusDays(50)), TODAY)).isEmpty();
    }

    @Test
    void picksThirtyDeltaAndFiveLower() {
        LocalDate e = TODAY.plusDays(38);
        List<OptionQuote> chain = List.of(
                FakeBroker.put(e, 700, 6.00, 6.10, -0.40),
                FakeBroker.put(e, 690, 4.00, 4.10, -0.31),
                FakeBroker.put(e, 685, 2.90, 3.00, -0.25),
                FakeBroker.put(e, 680, 2.10, 2.20, -0.20));
        SpreadPicker.Result r = new SpreadPicker(rules).pick(chain, e);
        assertThat(r.candidate()).isPresent();
        SpreadPicker.Candidate c = r.candidate().get();
        assertThat(c.shortStrike()).isEqualByComparingTo("690");
        assertThat(c.longStrike()).isEqualByComparingTo("685");
        assertThat(c.midCredit()).isEqualTo(1.10);
        assertThat(c.maxLossUsd()).isEqualTo(390);
    }

    @Test
    void refusesThinCreditWideQuotesAndMissingStrikes() {
        LocalDate e = TODAY.plusDays(38);
        SpreadPicker p = new SpreadPicker(rules);
        assertThat(p.pick(List.of(FakeBroker.put(e, 690, 4.00, 4.10, -0.30), FakeBroker.put(e, 685, 3.40, 3.50, -0.26)), e)
                .reason()).contains("below the minimum");
        assertThat(p.pick(List.of(FakeBroker.put(e, 690, 3.50, 4.50, -0.30), FakeBroker.put(e, 685, 2.40, 2.50, -0.26)), e)
                .reason()).contains("too wide");
        assertThat(p.pick(List.of(FakeBroker.put(e, 690, 4.00, 4.10, -0.30)), e).reason()).contains("no 685");
        assertThat(p.pick(List.of(FakeBroker.put(e, 690, 4.00, 4.10, -0.50)), e).reason()).contains("too far");
    }

    @Test
    void exitRules() {
        ExitRule x = new ExitRule(rules);
        LocalDate exp = TODAY.plusDays(35);
        assertThat(x.decide(1.20, 0.90, exp, TODAY)).isEqualTo(ExitRule.Exit.HOLD);
        assertThat(x.decide(1.20, 0.60, exp, TODAY)).isEqualTo(ExitRule.Exit.TAKE_PROFIT);
        assertThat(x.decide(1.20, 3.60, exp, TODAY)).isEqualTo(ExitRule.Exit.STOP_LOSS);
        assertThat(x.decide(1.20, 3.50, exp, TODAY)).isEqualTo(ExitRule.Exit.HOLD);
        assertThat(x.decide(1.20, 0.90, TODAY.plusDays(21), TODAY)).isEqualTo(ExitRule.Exit.TIME);
    }

    @Test
    void ladderStepsFromMidToTheFarSideWithinTheLimit() {
        assertThat(Prices.ladder(1.00, 1.20, true, 4, null)).containsExactly(1.10, 1.13, 1.15, 1.18, 1.20);
        assertThat(Prices.ladder(1.00, 1.20, false, 4, null)).containsExactly(1.10, 1.08, 1.05, 1.03, 1.00);
        assertThat(Prices.ladder(1.00, 1.20, false, 4, 1.06)).containsExactly(1.10, 1.08);
        assertThat(Prices.ladder(1.00, 1.20, true, 4, 1.05)).isEmpty();
    }

    @Test
    void paperOnly() {
        String paper = "{\"items\":[{\"account\":\"" + INVENTED + "\",\"accountType\":\"PAPER\"},"
                + "{\"account\":\"12345678\",\"accountType\":\"STANDARD\"}]}";
        assertThat(PaperCheck.problem(INVENTED, paper)).isEmpty();
        assertThat(PaperCheck.problem("12345678", paper)).get().asString().contains("17 digits");
        assertThat(PaperCheck.problem("U1234567", paper)).isPresent();
        assertThat(PaperCheck.problem("1".repeat(13) + "2999", paper)).get().asString().contains("not in Tiger's account list");
        assertThat(PaperCheck.problem(INVENTED,
                "{\"items\":[{\"account\":\"" + INVENTED + "\",\"accountType\":\"STANDARD\"}]}")).isPresent();
        assertThat(PaperCheck.problem("", paper)).isPresent();
        assertThat(PaperCheck.problem(INVENTED, null)).isPresent();
        assertThat(PaperCheck.mask(INVENTED)).isEqualTo("***2121");
    }

    @Test
    void smokeTestOnlyOutsideMarketHours() {
        ZoneId ny = ZoneId.of("America/New_York");
        assertThat(SmokeTest.outsideMarketHours(ZonedDateTime.of(2026, 12, 22, 3, 0, 0, 0, ny), ny)).isTrue();
        assertThat(SmokeTest.outsideMarketHours(ZonedDateTime.of(2026, 12, 22, 9, 26, 0, 0, ny), ny)).isFalse();
        assertThat(SmokeTest.outsideMarketHours(ZonedDateTime.of(2026, 12, 22, 15, 59, 0, 0, ny), ny)).isFalse();
        assertThat(SmokeTest.outsideMarketHours(ZonedDateTime.of(2026, 12, 22, 16, 10, 0, 0, ny), ny)).isTrue();
        assertThat(SmokeTest.outsideMarketHours(ZonedDateTime.of(2026, 12, 26, 12, 0, 0, 0, ny), ny)).isTrue();
    }

    @Test
    void parsesTigerOrderAndPositions() {
        Broker.OrderState s = TigerApi.parseOrder(7, "{\"id\":7,\"status\":\"Filled\",\"filledQuantity\":1,"
                + "\"avgFillPrice\":1.23,\"commission\":0.65}");
        assertThat(s.proof(7, 1)).isEqualTo(Broker.OrderState.Proof.FILLED);
        assertThat(s.avgPrice()).isEqualTo(1.23);
        assertThat(s.knownFee()).hasValue(0.65);
        // no commission, or zero as Tiger shows on unfilled orders: unknown, not free
        assertThat(TigerApi.parseOrder(7, "{\"status\":\"Filled\",\"filledQuantity\":1}").knownFee()).isEmpty();
        assertThat(TigerApi.parseOrder(7, "{\"status\":\"Filled\",\"commission\":0}").knownFee()).isEmpty();
        assertThat(TigerApi.parseOrder(7, "{\"status\":\"Filled\",\"commission\":0}").zeroFee()).isTrue();
        // the order in the answer must be the one asked about
        assertThat(TigerApi.parseOrder(7, "{\"id\":8,\"status\":\"Filled\",\"filledQuantity\":1,\"commission\":3.02}").proof(7, 1))
                .isEqualTo(Broker.OrderState.Proof.UNCLEAR);
        assertThat(TigerApi.parseOrder(7, "{\"id\":8,\"status\":\"Filled\"}").id()).isEqualTo(8);
        assertThat(TigerApi.parseOrder(7, "{\"status\":\"Filled\"}").id()).isEqualTo(-1);
        assertThat(TigerApi.parseOrder(7, "{\"items\":[{\"status\":\"Cancelled\",\"filledQuantity\":0}]}").done()).isTrue();
        assertThat(TigerApi.parseOrder(7, "{\"status\":\"Submitted\"}").done()).isFalse();
        assertThat(TigerApi.parseOrder(7, null).status()).isEqualTo("Unknown");

        var p = TigerApi.parsePositions("{\"items\":[{\"symbol\":\"SPY\",\"secType\":\"OPT\",\"expiry\":\"20270129\","
                + "\"strike\":\"640.0\",\"right\":\"PUT\",\"position\":-1},"
                + "{\"symbol\":\"SPY\",\"secType\":\"OPT\",\"identifier\":\"SPY   270129P00635000\",\"positionQty\":1.0},"
                + "{\"symbol\":\"AAPL\",\"secType\":\"OPT\",\"expiry\":\"20270129\",\"strike\":\"200\",\"right\":\"CALL\",\"position\":1}]}", "SPY");
        assertThat(p).containsExactly(
                new Broker.OptionPosition(LocalDate.of(2027, 1, 29), new BigDecimal("640"), "PUT", -1),
                new Broker.OptionPosition(LocalDate.of(2027, 1, 29), new BigDecimal("635"), "PUT", 1));
    }

    /** The live-size settings in docker-compose.yml (owner 2026-12-23): 3-wide spreads for a small account. */
    @org.junit.jupiter.api.Test
    void liveSizeSettingsGiveThreeWideSpreadsWithinTheLossCap() {
        var rules = Rules.perSymbol(java.util.Map.of("TIGER_TRADER_UNDERLYINGS", "SPY,QQQ,IWM",
                "TIGER_TRADER_WIDTHS", "SPY:3,QQQ:3,IWM:3", "TIGER_TRADER_MAX_LOSS_USD", "250",
                "TIGER_TRADER_WEEKLY_LOSS_USD", "250"));
        org.assertj.core.api.Assertions.assertThat(rules).hasSize(3);
        for (Rules r : rules) {
            org.assertj.core.api.Assertions.assertThat(r.width()).isEqualTo(3.0);
            org.assertj.core.api.Assertions.assertThat(r.minCredit()).isEqualTo(0.60);
            org.assertj.core.api.Assertions.assertThat((r.width() - r.minCredit()) * 100).isLessThanOrEqualTo(r.maxLossUsd());
            org.assertj.core.api.Assertions.assertThat(r.weeklyLossUsd()).isEqualTo(250);
        }
    }

    private static SpreadPicker.Result pick(double sBid, double sAsk, double lBid, double lAsk) {
        Rules threeWide = Rules.perSymbol(java.util.Map.of("TIGER_TRADER_WIDTHS", "SPY:3", "TIGER_TRADER_MAX_LOSS_USD", "250")).getFirst();
        java.time.LocalDate exp = java.time.LocalDate.of(2027, 1, 29);
        return new SpreadPicker(threeWide).pick(List.of(FakeBroker.put(exp, 712, sBid, sAsk, -0.30),
                FakeBroker.put(exp, 709, lBid, lAsk, -0.27)), exp);
    }

    /** Review D8: rounding each leg first turned .300 into .31. */
    @Test
    void spreadCreditIsExactToTheHalfCent() {
        java.time.LocalDate exp = java.time.LocalDate.of(2026, 12, 22);
        OptionQuote s = FakeBroker.put(exp, 664, 0.38, 0.39, 0), l = FakeBroker.put(exp, 659, 0.08, 0.09, 0);
        assertThat(Prices.midCredit(s, l)).isEqualTo(0.30);
        assertThat(Prices.round(s.mid() - l.mid())).isEqualTo(0.31);   // the old way, still used only to value open spreads
        assertThat(Prices.text(0.605)).isEqualTo("0.605");
        assertThat(Prices.text(0.61)).isEqualTo("0.61");
    }

    @Test
    void monthlyMinimumCreditAtTheHalfCent() {
        assertThat(pick(4.00, 4.01, 3.40, 3.42).reason()).startsWith("credit 0.595 below the minimum 0.60");
        var exact = pick(4.00, 4.02, 3.40, 3.42);
        assertThat(exact.candidate().orElseThrow().midCredit()).isEqualTo(0.60);
        assertThat(exact.candidate().orElseThrow().maxLossUsd()).isEqualTo(240.0);   // USD 252 with about USD 12 of fees
        assertThat(pick(4.00, 4.03, 3.40, 3.42).candidate().orElseThrow().describe()).contains("credit about 0.605");
    }
}
