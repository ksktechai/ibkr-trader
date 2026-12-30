package nz.co.ksktech.watcher;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The trader's own Heartbeat class writes, the watcher's own Checks read. The class is compiled here from ../tiger-trader, so a change on either side that the other
 * doesn't know breaks this test. Left out only where that folder isn't there (inside the watcher's own Docker build).
 */
class RealHeartbeatTest {
    static final Path TRADER = Path.of("../tiger-trader/src/main/java");
    /** Writes one round as the trader does: {@code spreads} are "STATUS SYMBOL EXPIRY"; the monthly ones got prices at {@code priced} (null: never). */
    static final String WRITER = """
            package nz.co.ksktech.tigertrader;
            import java.math.BigDecimal;
            import java.time.*;
            import java.util.*;
            public class Writer {
                public static void write(java.nio.file.Path dir, Instant started, Instant priced, Instant now, List<String> spreads) {
                    Heartbeat h = new Heartbeat(dir, started, x -> { throw new IllegalStateException(x); });
                    List<Position> open = new ArrayList<>();
                    for (String s : spreads) {
                        String[] f = s.split(" ");
                        open.add(new Position(f[1], LocalDate.parse(f[2]), new BigDecimal("657"), new BigDecimal("652"), 1, Position.Status.valueOf(f[0]), 5.0, 6.47, null, 6, LocalDate.of(2026, 12, 22)));
                    }
                    if (priced != null) for (Position p : open) {
                        List<QuoteLook.Timed> o = new ArrayList<>();
                        for (String k : List.of("657", "652")) o.add(new QuoteLook.Timed(new OptionQuote(p.expiry(), new BigDecimal(k), "PUT", 5.0, 5.1, null), null, null, null, null));
                        h.prices(new QuoteLook.Look(p.underlying(), p.expiry(), priced, o), open, false);
                    }
                    h.checkOk(now);
                    h.started(now, open, false);
                    h.finished(now, open, false);
                }
            }
            """;
    static final Instant NOW = Bots.ny("2026-12-29", "10:20"), START = Bots.ny("2026-12-29", "08:00");
    @TempDir Path dir;
    Bots b;

    @BeforeEach void bots() {
        Assumptions.assumeTrue(Files.isDirectory(TRADER));
        b = new Bots(dir.resolve("bots")).wellAt(NOW);
    }

    /** What the watcher finds wrong at 10:20 after the trader wrote its file. */
    List<String> wrong(Instant priced, String... spreads) throws Exception {
        Path src = Files.createDirectories(dir.resolve("src/nz/co/ksktech/tigertrader")).resolve("Writer.java"), out = Files.createDirectories(dir.resolve("classes"));
        Files.writeString(src, WRITER);
        List<String> args = new ArrayList<>(List.of("-proc:none", "-d", out.toString(), "-sourcepath", TRADER + File.pathSeparator + dir.resolve("src"), src.toString()));
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new))).isZero();
        try (var loader = new URLClassLoader(new URL[]{out.toUri().toURL()}, null)) {
            loader.loadClass("nz.co.ksktech.tigertrader.Writer").getMethod("write", Path.class, Instant.class, Instant.class, Instant.class, List.class).invoke(null, b.root.resolve("tiger"), START, priced, NOW, List.of(spreads));
        }
        return b.checks().all(NOW).stream().filter(f -> f.state() == Finding.State.BAD || f.state() == Finding.State.EVENT).map(f -> f.id() + ": " + f.text()).toList();
    }

    @Test void aSpreadThatIsOnlyBeingEndedIsNoPriceWarning() throws Exception {
        assertThat(wrong(null, "SETTLING QQQ 2027-01-29")).isEmpty();
        assertThat(wrong(null, "PENDING_EXPIRY SPY 2026-12-28")).isEmpty();
    }

    @Test void anOpenOneBesideItWithOldPricesIs() throws Exception {
        assertThat(wrong(Bots.ny("2026-12-29", "10:00"), "SETTLING QQQ 2027-01-29", "OPEN SPY 2027-01-29"))
                .containsExactly("tiger-prices: the open spread SPY:2027-01-29 has had no usable bid and ask for over 15 minutes");
        assertThat(wrong(Bots.ny("2026-12-29", "10:15"), "SETTLING QQQ 2027-01-29", "OPEN SPY 2027-01-29")).isEmpty();
    }
}
