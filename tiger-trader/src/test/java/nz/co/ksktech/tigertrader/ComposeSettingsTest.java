package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The live-size paper settings registered for the scorecard, as docker-compose.yml sets them without an override in
 * .env. Skipped inside the Docker build, which only sees this module.
 */
@EnabledIf("composeIsHere")
class ComposeSettingsTest {

    private static final Path COMPOSE = Path.of("..", "docker-compose.yml");

    static boolean composeIsHere() {
        return Files.exists(COMPOSE);
    }

    private static String fallback(String name) throws IOException {
        Matcher m = Pattern.compile(name + ": \\$\\{" + name + ":-([^}]*)}").matcher(Files.readString(COMPOSE));
        assertThat(m.find()).as(name).isTrue();
        return m.group(1);
    }

    @Test
    void registeredSettings() throws IOException {
        assertThat(fallback("TIGER_SCORECARD_CAPITAL_USD")).isEqualTo("10000");
        assertThat(fallback("TIGER_SCORECARD_STRESS")).isEqualTo("0.03");
        assertThat(fallback("TIGER_TRADER_MAX_OPEN")).isEqualTo("1");
        assertThat(fallback("TIGER_TRADER_WIDTHS")).isEqualTo("SPY:3,QQQ:3,IWM:3");
        assertThat(fallback("TIGER_TRADER_MAX_LOSS_USD")).isEqualTo("250");
        assertThat(fallback("TIGER_TRADER_WEEKLY_LOSS_USD")).isEqualTo("250");
        assertThat(fallback("TIGER_SAMEDAY_ENABLED")).isEqualTo("false");
    }
}
