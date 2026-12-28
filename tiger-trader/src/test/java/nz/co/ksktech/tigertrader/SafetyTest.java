package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Guards on the source itself, so a later edit can't quietly remove them. */
class SafetyTest {

    private static final Path MAIN = Path.of("src/main/java/nz/co/ksktech/tigertrader");

    private static String read(String file) throws IOException {
        return Files.readString(MAIN.resolve(file));
    }

    @Test
    void noMarketOrdersAndNoAiAnywhere() throws IOException {
        try (Stream<Path> files = Files.list(MAIN)) {
            for (Path f : files.toList()) {
                String s = Files.readString(f);
                assertThat(s).as(f.toString()).doesNotContain("buildMarketOrder", "OrderType.MKT", "anthropic", "openai");
            }
        }
    }

    @Test
    void startsOnlyAfterThePaperCheck() throws IOException {
        String main = read("Main.java");
        assertThat(main.indexOf("trader.paperProblem()")).isPositive().isLessThan(main.indexOf("while (true)"));
        assertThat(read("SmokeTest.java")).contains("PaperCheck.problem(").contains("outsideMarketHours(now, zone)");
    }

    @Test
    void multiLegOrdersOnlyInTheSmokeTest() throws IOException {
        assertThat(read("Trader.java")).doesNotContain("placeVerticalForSmokeTest");
        assertThat(read("Executor.java")).doesNotContain("placeVerticalForSmokeTest");
        assertThat(read("Main.java")).doesNotContain("placeVerticalForSmokeTest");
    }

    @Test
    void sameDaySellsTheShortOnlyAfterTheLongIsHeld() throws IOException {
        String sd = read("SameDayTrader.java");
        int guard = sd.indexOf("short put without the long put");
        int sell = sd.indexOf("executor.work(new Broker.Put(u, today, s.strike()), false");
        assertThat(guard).isPositive().isLessThan(sell);
        assertThat(sd.indexOf("executor.work(longPut, true")).isLessThan(sell);
    }

    @Test
    void putsAreSoldToOpenOnlyThroughTheGuardedMethod() throws IOException {
        String trader = read("Trader.java");
        // executor.work(..., false, ...) to open happens only inside openShort, which checks the long put is held
        int openShort = trader.indexOf("private Executor.Fill openShort");
        assertThat(openShort).isPositive();
        assertThat(trader.substring(openShort)).contains("status() != Position.Status.LONG_ONLY");
    }
}
