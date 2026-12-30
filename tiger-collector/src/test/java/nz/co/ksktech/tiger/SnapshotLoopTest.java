package nz.co.ksktech.tiger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The collector's clock. 28 December 2026: the computer had slept over the weekend, 10:30 and 11:00 were lost and 13:00 came at 14:02. */
class SnapshotLoopTest {
    static final ZoneId NY = ZoneId.of("America/New_York");
    @TempDir Path dir;
    Instant now;
    /** The computer sleeps from the first to the second moment: waiting stands still meanwhile, the clock doesn't. */
    final List<Instant[]> asleep = new ArrayList<>();
    final List<String> taken = new ArrayList<>(), told = new ArrayList<>();
    SnapshotLoop loop;
    String breakAt = "";

    static Instant ny(String s) { return ZonedDateTime.of(java.time.LocalDateTime.parse(s), NY).toInstant(); }

    void sleep(long millis) {
        Instant end = now.plusMillis(millis);
        for (Instant[] a : asleep) if (!a[0].isBefore(now) && a[0].isBefore(end)) end = end.plus(Duration.between(a[0], a[1]));
        now = end;
    }

    SnapshotLoop.Runner runner(String kind) {
        return (symbols, planned, at, done) -> {
            for (String s : symbols) {
                String what = at.atZone(NY).toLocalDateTime().withSecond(0).withNano(0) + " " + kind + " " + s;
                if (what.contains(breakAt) && !breakAt.isEmpty()) throw new IllegalStateException("the power went");
                taken.add(what);
                done.accept(new Collector.Result(s, "saved", 1, 1));
            }
        };
    }

    void start(String at) {
        now = ny(at);
        loop = new SnapshotLoop(dir, () -> now, this::sleep, NY, LocalTime.of(15, 30), List.of(LocalTime.of(10, 30), LocalTime.of(11, 0), LocalTime.of(13, 0), LocalTime.of(15, 0)),
                List.of("SPY", "QQQ"), List.of("SPY"), runner("daily"), runner("same-day"), (d, t, daily, s) -> false, told::add, s -> { });
    }

    void until(String at) throws InterruptedException { while (now.isBefore(ny(at))) loop.round(); }

    @Test void aSleepingComputerOverTheWeekendDelaysNothing() throws Exception {
        start("2026-12-25T16:00:00");
        asleep.add(new Instant[]{ny("2026-12-26T01:00:00"), ny("2026-12-26T04:32:00")});    // 3 hours 32 minutes in all, as it was
        until("2026-12-28T15:40:00");
        assertThat(taken).containsExactly("2026-12-28T10:30 same-day SPY", "2026-12-28T11:00 same-day SPY", "2026-12-28T13:00 same-day SPY", "2026-12-28T15:00 same-day SPY",
                "2026-12-28T15:30 daily SPY", "2026-12-28T15:30 daily QQQ");
        assertThat(told).isEmpty();
    }

    @Test void wakingUpALittleLateStillTakesIt() throws Exception {
        start("2026-12-29T09:00:00");
        asleep.add(new Instant[]{ny("2026-12-29T10:00:00"), ny("2026-12-29T10:36:00")});
        until("2026-12-29T10:50:00");
        assertThat(taken).containsExactly("2026-12-29T10:36 same-day SPY");
        assertThat(told).isEmpty();
    }

    @Test void whatWasSleptThroughIsReportedOnceAndNotTakenLate() throws Exception {
        start("2026-12-29T09:00:00");
        asleep.add(new Instant[]{ny("2026-12-29T10:00:00"), ny("2026-12-29T14:02:00")});
        until("2026-12-29T15:20:00");
        assertThat(taken).containsExactly("2026-12-29T15:00 same-day SPY");
        assertThat(told).hasSize(1);
        assertThat(told.getFirst()).contains("WARNING").contains("10:30", "11:00", "13:00").doesNotContain("15:00");
    }

    // written with the new loop

    @Test void aRestartTakesNothingTwiceAndFinishesTheRest() throws Exception {
        start("2026-12-29T15:00:30");
        breakAt = "daily QQQ";                                                // stops between two symbols
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> until("2026-12-29T15:40:00")).hasMessage("the power went");
        breakAt = "";
        start("2026-12-29T15:33:00");
        until("2026-12-29T15:50:00");
        start("2026-12-29T15:51:00");
        until("2026-12-29T23:00:00");
        assertThat(taken).containsExactly("2026-12-29T15:00 same-day SPY", "2026-12-29T15:30 daily SPY", "2026-12-29T15:33 daily QQQ");
        assertThat(told).isEmpty();                                           // the very first run doesn't complain about the hours before it
    }

    @Test void aFailedSymbolIsNotAskedForAgain() throws Exception {
        start("2026-12-29T10:29:00");
        int[] n = {0};
        loop = new SnapshotLoop(dir, () -> now, this::sleep, NY, LocalTime.of(15, 30), List.of(LocalTime.of(10, 30)), List.of("SPY"), List.of("SPY"), (s, p, a, d) -> { },
                (s, p, a, d) -> { n[0]++; d.accept(new Collector.Result("SPY", "failed: rate limit, try\nlater", 0, 0)); }, (d, t, daily, x) -> false, told::add, x -> { });
        until("2026-12-29T10:45:00");
        assertThat(n[0]).isEqualTo(1);
        assertThat(Files.readString(dir.resolve("2026-12-29.csv"))).isEqualTo("10:30,SPY,2026-12-29T10:30,failed: rate limit try later\n");
    }

    @Test void daysOffAreReportedInOneMessageWithoutHolidaysAndWeekends() throws Exception {
        start("2026-12-31T15:00:30");
        until("2026-12-31T15:45:00");
        start("2027-01-05T08:00:00");                                         // off since: Friday is New Year's Day
        until("2027-01-05T08:10:00");
        assertThat(told).hasSize(1);
        assertThat(told.getFirst()).contains("2027-01-04 10:30", "2027-01-04 daily 15:30").doesNotContain("2027-01-01").doesNotContain("2027-01-02").doesNotContain("2027-01-05");
        start("2027-01-05T08:20:00");
        until("2027-01-05T08:30:00");
        assertThat(told).hasSize(1);                                          // once, also after a restart
    }

    @Test void halfDays() throws Exception {
        start("2027-11-26T09:00:00");
        until("2027-11-26T16:30:00");
        assertThat(taken).containsExactly("2027-11-26T10:30 same-day SPY", "2027-11-26T11:00 same-day SPY", "2027-11-26T12:30 daily SPY", "2027-11-26T12:30 daily QQQ");
        assertThat(told).isEmpty();
    }

    @Test void summerTimeAndTheComputersOwnZoneDoNotMatter() throws Exception {
        start("2027-03-15T09:00:00");                                         // the Monday after the clocks change
        until("2027-03-15T10:40:00");
        assertThat(taken).containsExactly("2027-03-15T10:30 same-day SPY");
    }

    @Test void aLineCutOffByACrashIsNotCounted() throws Exception {
        Files.writeString(dir.resolve("2026-12-29.csv"), "daily 15:30,SPY");
        start("2026-12-29T15:31:00");
        until("2026-12-29T15:32:00");
        assertThat(taken).containsExactly("2026-12-29T15:31 daily SPY", "2026-12-29T15:31 daily QQQ");
    }

    // ---- from the independent review of 29 December ----

    /** Asleep from 10:00 to 11:02: 10:30 is too late, 11:00 isn't. The snapshot that is due must not swallow the warning. */
    @Test void aMissedOneIsToldAlsoWhenAnotherIsDueAtOnce() throws Exception {
        start("2026-12-29T09:00:00");
        asleep.add(new Instant[]{ny("2026-12-29T10:00:00"), ny("2026-12-29T11:02:00")});
        until("2026-12-29T11:20:00");
        start("2026-12-29T11:21:00");
        until("2026-12-29T11:40:00");
        assertThat(taken).containsExactly("2026-12-29T11:02 same-day SPY");
        assertThat(told).hasSize(1);
        assertThat(told.getFirst()).contains("10:30").doesNotContain("11:00");
    }

    /** The power goes after "missed" was written down and before the message was out. */
    @Test void aWarningIsNotLostInACrash() throws Exception {
        start("2026-12-29T09:00:00");
        until("2026-12-29T09:01:00");
        Files.writeString(dir.resolve("2026-12-29.csv"), "10:30,SPY,2026-12-29T10:45,missed\n");
        start("2026-12-29T10:46:00");
        until("2026-12-29T10:50:00");
        start("2026-12-29T10:51:00");
        until("2026-12-29T10:55:00");
        assertThat(told).singleElement().asString().contains("10:30");
    }

    /** The files are there, but the power went before that was written down: a minute later nothing is taken a second time, and the first capture stays. */
    @Test void aCrashBetweenTheFileAndTheRecord() throws Exception {
        for (boolean daily : new boolean[]{false, true}) {
            Path options = dir.resolve("options-" + daily);
            Collector c = new Collector(new FakeSource(), new SnapshotWriter(options, NY), new ChainSelection(45, 0.5), NY, told::add);
            boolean[] crash = {true};
            String from = daily ? "2026-12-29T15:31:05" : "2026-12-29T10:31:05";
            for (int run = 0; run < 3; run++) {
                now = ny(from).plusSeconds(60L * run);
                loop = real(c, options, dir.resolve("records-" + daily), crash);
                try {
                    for (int i = 0; i < 3; i++) loop.round();
                } catch (IllegalStateException e) {
                    assertThat(crash[0]).isTrue();
                }
                crash[0] = false;
            }
            List<Path> files;
            try (var w = Files.walk(options)) { files = w.filter(Files::isRegularFile).toList(); }
            assertThat(files).as("daily " + daily).hasSize(1);
            assertThat(Files.readAllLines(files.getFirst()).get(1)).startsWith(from + ",SPY");           // the time it was really taken
            assertThat(Files.readString(dir.resolve("records-" + daily).resolve("2026-12-29.csv")).lines().filter(l -> l.contains(",SPY,") && l.endsWith(",saved"))).hasSize(1);
        }
    }

    SnapshotLoop real(Collector c, Path options, Path records, boolean[] crash) {
        java.util.function.Consumer<Runnable> x = r -> { if (crash[0]) throw new IllegalStateException("the power went"); r.run(); };
        return new SnapshotLoop(records, () -> now, this::sleep, NY, LocalTime.of(15, 30), List.of(LocalTime.of(10, 30)), List.of("SPY"), List.of("SPY"),
                (s, p, a, d) -> c.run(s, a, r -> x.accept(() -> d.accept(r))), (s, p, a, d) -> c.runSameDay(s, p, a, r -> x.accept(() -> d.accept(r))), new SnapshotWriter(options, NY)::has, told::add, m -> { });
    }

    class FakeSource implements OptionSource {
        @Override public Spot spot(String symbol) { return new Spot(symbol, 100, now); }
        @Override public List<String> quotePermissions() { return List.of(); }
        @Override public List<java.time.LocalDate> expirations(String symbol) { return List.of(java.time.LocalDate.of(2026, 12, 29)); }
        @Override public List<OptionQuote> chain(String symbol, List<java.time.LocalDate> e) {
            return List.of(new OptionQuote(symbol, e.getFirst(), new java.math.BigDecimal("100"), "PUT", 1.0, 1.1, 1.0, 1, 1, 0.2, -0.5, 0.1, -0.1, 0.1, 100));
        }
    }

    /** A line cut off by a crash is set aside, so the next line begins cleanly, also after a second restart. */
    @Test void aCutOffLineDoesNotSpoilTheNextOne() throws Exception {
        Files.writeString(dir.resolve("2026-12-29.csv"), "15:00,SPY,2026-12-29T15:00,saved\ndaily 15:30,SPY,2026-12-29T15:3");
        for (String t : List.of("15:31:00", "15:33:00", "15:35:00")) {
            start("2026-12-29T" + t);
            for (int i = 0; i < 3; i++) loop.round();
        }
        assertThat(taken).containsExactly("2026-12-29T15:31 daily SPY", "2026-12-29T15:31 daily QQQ");
        assertThat(Files.readAllLines(dir.resolve("2026-12-29.csv"))).allMatch(l -> l.split(",").length == 4).filteredOn(l -> l.startsWith("daily 15:30,SPY,")).containsExactly("daily 15:30,SPY,2026-12-29T15:31,saved");
    }

    @Test void theCutOffPieceIsKept() throws Exception {
        aCutOffLineDoesNotSpoilTheNextOne();
        assertThat(Files.readString(dir.resolve("2026-12-29.csv.cut-off"))).isEqualTo("daily 15:30,SPY,2026-12-29T15:3\n");
    }

    @Test void thePlanForTheWatcher() throws Exception {
        start("2026-12-29T09:00:00");
        loop.writePlan();
        assertThat(Files.readString(dir.resolve("plan.csv"))).isEqualTo("daily,15:30,SPY QQQ\nsame-day,10:30,SPY\nsame-day,11:00,SPY\nsame-day,13:00,SPY\nsame-day,15:00,SPY\n");
    }
}
