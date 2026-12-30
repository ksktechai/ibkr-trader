package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HeartbeatTest {
    static final Instant T = Instant.parse("2026-12-30T15:00:01Z");
    @TempDir Path dir;
    final List<String> log = new ArrayList<>();

    Position spread() {
        return new Position("QQQ", LocalDate.of(2027, 1, 29), new BigDecimal("657"), new BigDecimal("652"), 1, Position.Status.OPEN, 5.0, 6.47, null, 6, LocalDate.of(2026, 12, 22));
    }

    @Test void saysItIsHereWithNothingOpen() throws Exception {
        Heartbeat h = new Heartbeat(dir, T.minusSeconds(9), log::add);
        h.started(T, List.of(), false);
        assertThat(Files.readString(dir.resolve("heartbeat.txt"))).isEqualTo("""
                program_started=2026-12-30T14:59:52Z
                round_started=2026-12-30T15:00:01Z
                round_finished=
                check_ok=
                last_answer=
                open=0
                ending=0
                open_prices=
                open_moved=
                quote_age=unknown
                halted=no
                """);
        h.finished(T.plusSeconds(2), List.of(), false);
        assertThat(Files.readString(dir.resolve("heartbeat.txt"))).contains("round_finished=2026-12-30T15:00:03Z");
        h.finished(T.plusSeconds(3), null, false);                       // records not readable: never "nothing open"
        assertThat(Files.readString(dir.resolve("heartbeat.txt"))).contains("open=unknown");
    }

    static final LocalDate E = LocalDate.of(2027, 1, 29);

    QuoteLook.Look look(String symbol, int seconds, Object... strikeBidAsk) {
        List<QuoteLook.Timed> o = new ArrayList<>();
        for (int i = 0; i < strikeBidAsk.length; i += 3) {
            o.add(new QuoteLook.Timed(new OptionQuote(E, new BigDecimal(strikeBidAsk[i].toString()), "PUT", (Double) strikeBidAsk[i + 1], (Double) strikeBidAsk[i + 2], null), null, null, null, null));
        }
        return new QuoteLook.Look(symbol, E, T.plusSeconds(seconds), o);
    }

    String text(Heartbeat h) throws Exception {
        h.finished(T, List.of(spread()), false);
        return Files.readString(dir.resolve("heartbeat.txt"));
    }

    @Test void theOpenSpreadsOwnPrices() throws Exception {
        Heartbeat h = new Heartbeat(dir, T, log::add);
        h.checkOk(T);
        assertThat(text(h)).contains("check_ok=2026-12-30T15:00:01Z", "open=1 QQQ:2027-01-29\n", "open_prices=QQQ:2027-01-29=never\n");
        h.prices(look("QQQ", 60, "657", 5.0, 5.1, "652", 4.0, 4.1), List.of(spread()), false);
        assertThat(text(h)).contains("open_prices=QQQ:2027-01-29=2026-12-30T15:01:01Z\nopen_moved=QQQ:2027-01-29=2026-12-30T15:01:01Z\nquote_age=unknown")
                .doesNotContain("657", "652", "5.1");
        h.prices(look("QQQ", 360, "657", 5.0, 5.1, "652", 4.0, 4.1), List.of(spread()), false);          // the same prices again
        assertThat(text(h)).contains("open_prices=QQQ:2027-01-29=2026-12-30T15:06:01Z\nopen_moved=QQQ:2027-01-29=2026-12-30T15:01:01Z");
        h.prices(look("QQQ", 660, "657", 5.0, 5.2, "652", 4.0, 4.1), List.of(spread()), false);
        assertThat(text(h)).contains("open_moved=QQQ:2027-01-29=2026-12-30T15:11:01Z");
    }

    /** From the independent review of 29 December. */
    @Test void emptyAnswersStudiesAndOtherOptionsAreNoPriceOfTheOpenSpread() throws Exception {
        Heartbeat h = new Heartbeat(dir, T, log::add);
        List<Position> open = List.of(spread());
        h.prices(look("QQQ", 60, "657", 5.0, 5.1, "652", 4.0, 4.1), open, false);
        for (int i = 2; i <= 6; i++) h.prices(look("QQQ", 300 * i), open, false);                          // empty
        h.prices(look("SPY", 1900, "657", 5.0, 5.1, "652", 4.0, 4.1), open, false);                       // another stock
        h.prices(look("QQQ", 1910, "657", 5.0, 5.1, "652", 4.0, 4.1), open, true);                        // the studies' look
        h.prices(look("QQQ", 1920, "657", 5.0, 5.1), open, false);                                         // half of it
        h.prices(look("QQQ", 1930, "657", 5.0, null, "652", 4.0, 4.1), open, false);                      // nobody sells
        h.prices(look("QQQ", 1940, "657", 5.0, 4.0, "652", 4.0, 4.1), open, false);                       // crossed
        assertThat(text(h)).contains("open_prices=QQQ:2027-01-29=2026-12-30T15:01:01Z", "last_answer=2026-12-30T15:32:21Z");
        h.prices(look("QQQ", 1950, "657", 5.0, 5.1, "652", 0.0, 0.05), open, false);                      // no bid for the far one: usable
        assertThat(text(h)).contains("open_prices=QQQ:2027-01-29=2026-12-30T15:32:31Z");
        h.prices(look("QQQ", 1960), null, false);                                                           // the records can't be read: nothing breaks
    }

    /** Second review of 29 December: one list of spreads that need a price, the same in both lines. What is only being ended has a line of its own. */
    @Test void aSpreadThatIsOnlyBeingEndedNeedsNoPrice() throws Exception {
        for (Position.Status s : List.of(Position.Status.SETTLING, Position.Status.PENDING_EXPIRY)) {
            Heartbeat h = new Heartbeat(dir, T, log::add);
            Position ending = new Position("SPY", E, new BigDecimal("715"), new BigDecimal("710"), 1, s, 5.0, 6.35, null, 6, LocalDate.of(2026, 12, 22));
            h.finished(T, List.of(ending), false);
            assertThat(Files.readString(dir.resolve("heartbeat.txt"))).as(s.name()).contains("open=0\nending=1 SPY:2027-01-29\nopen_prices=\nopen_moved=\n");
            h.finished(T, List.of(ending, spread()), false);
            assertThat(Files.readString(dir.resolve("heartbeat.txt"))).as(s.name()).contains("open=1 QQQ:2027-01-29\nending=1 SPY:2027-01-29\nopen_prices=QQQ:2027-01-29=never\nopen_moved=QQQ:2027-01-29=never\n");
        }
    }

    @Test void aFileThatCantBeWrittenStopsNothingAndIsSaidOnce() throws Exception {
        Path notAFolder = Files.writeString(dir.resolve("file"), "x");
        Heartbeat h = new Heartbeat(notAFolder, T, log::add);
        h.started(T, List.of(), false);
        h.finished(T, List.of(), false);
        assertThat(log).singleElement().asString().startsWith("heartbeat not written (trading is not affected)");
        Files.delete(notAFolder);
        h.started(T, List.of(), false);
        assertThat(log).hasSize(2);
        assertThat(Files.list(notAFolder)).extracting(p -> p.getFileName().toString()).containsExactly("heartbeat.txt");
    }

    /** The rules of the strategy, and so the trades that count, are the same as before. */
    @Test void theRulesVersionStays() {
        assertThat(RulesVersion.REVISION).isEqualTo("2026-12-24b option quotes checked (3 clean strikes that agree, prices moving), exact mid credit");
    }
}
