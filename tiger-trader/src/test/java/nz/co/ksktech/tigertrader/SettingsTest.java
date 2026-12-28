package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SettingsTest {

    private static final Map<String, String> COMPOSE = Map.of("TIGER_TRADER_UNDERLYINGS", "SPY,QQQ,IWM",
            "TIGER_TRADER_WIDTHS", "SPY:3,QQQ:3,IWM:3", "TIGER_TRADER_MAX_LOSS_USD", "250", "TIGER_TRADER_WEEKLY_LOSS_USD", "250");

    private static Settings settings(Map<String, String> env, int maxOpen, double capital) {
        List<Rules> rules = Rules.perSymbol(env);
        return new Settings(true, rules, maxOpen, capital, 0.03, false, 10_000, RulesVersion.monthly(rules), "v-same");
    }

    @Test
    void showsEverythingTheReviewAskedFor() {
        String s = String.join("\n", settings(COMPOSE, 1, 10000).lines());
        assertThat(s).contains("account mode: PAPER", "SPY 3 wide, credit >= 0.60", "QQQ 3 wide", "IWM 3 wide", "at most 1 open",
                "max loss USD 250 a spread", "weekly loss limit USD 250", "USD 10000 capital, drawdown at most 8% = USD 800",
                "USD 0.03 per share per executed order", "same-day strategy: off", "delta: worked out from live option prices",
                "rules: monthly v", RulesVersion.REVISION, "option quote age: UNVERIFIED");
        assertThat(settings(COMPOSE, 1, 10000).surprises()).isEmpty();
    }

    @Test
    void neverAnAccountNumber() {
        assertThat(String.join("\n", settings(COMPOSE, 1, 10000).lines())).doesNotContainPattern("\\d{9,}");
    }

    @Test
    void saysWhatDiffersFromTheRegisteredTest() {
        Map<String, String> env = new HashMap<>(COMPOSE);
        env.put("TIGER_TRADER_WIDTHS", "SPY:5,QQQ:3,IWM:3");
        env.remove("TIGER_TRADER_WEEKLY_LOSS_USD");
        assertThat(settings(env, 3, 20_000).surprises()).containsExactly("scorecard capital USD 20000, registered 10000",
                "at most 3 open spreads, registered 1", "SPY 5 wide, registered 3", "SPY credit >= 1.00, registered 0.60",
                "weekly loss limit USD 500, registered 250");
    }

    @Test
    void aLiveAccountIsNamedAsSuch() {
        List<Rules> rules = Rules.perSymbol(COMPOSE);
        assertThat(new Settings(false, rules, 1, 10000, 0.03, true, 10_000, "a", "b").lines().getFirst()).contains("NOT PAPER");
    }
}
