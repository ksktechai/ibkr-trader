package nz.co.ksktech.watcher;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.watcher.WatcherTest.bad;
import static nz.co.ksktech.watcher.WatcherTest.ok;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The findings of the independent review of 29 December 2026. Each failed before the fix. */
class ReviewTest {
    static final Instant T = WatcherTest.T;
    @TempDir Path dir;
    final List<String> sent = new ArrayList<>();
    List<Finding> now = List.of();
    int here;
    Outbox.Answer answer = Outbox.Answer.SENT;
    Watcher w;

    void start(boolean messages) throws Exception {
        w = new Watcher(t -> now, dir.resolve("quiet.csv"), new Own(dir.resolve("own")), messages ? t -> { if (answer == Outbox.Answer.SENT) sent.add(t); return answer; } : null,
                messages ? () -> here++ : null, ZoneOffset.UTC, x -> { });
    }
    void minutes(int from, int to) throws Exception { for (int m = from; m <= to; m++) w.round(T.plusSeconds(60L * m)); }

    // ---- the silent week must not use up real messages ----

    @Test void whatIsStillWrongWhenMessagesAreSwitchedOnIsSentOnce() throws Exception {
        start(false);
        now = List.of(bad("halt", true, 0), bad("a", false, 5), bad("over", true, 0), Finding.event("e", "c2", "an old alert"));
        minutes(0, 0);
        now = List.of(bad("halt", true, 0), bad("a", false, 5), bad("over", true, 0), Finding.event("e2", "c2", "an old alert"));
        minutes(1, 400);
        now = List.of(bad("halt", true, 0), bad("a", false, 5), ok("over"));
        minutes(401, 410);
        start(true);
        minutes(411, 440);
        assertThat(sent).singleElement().asString().contains("URGENT, Tiger trader: halt is wrong.", "WARNING, Tiger trader: a is wrong.").doesNotContain("over", "old alert");
        start(true);
        minutes(441, 460);
        assertThat(sent).hasSize(1);
        now = List.of(ok("halt"), ok("a"));
        minutes(461, 461);
        assertThat(sent).hasSize(2).last().asString().contains("OK again");
    }

    /** With the real rules and the same storage: a trader that halted itself in the silent week. */
    @Test void aHaltFromTheSilentWeek() throws Exception {
        Bots b = new Bots(dir.resolve("bots"));
        for (boolean on : new boolean[]{false, true, true}) {
            w = new Watcher(t -> b.wellAt(t).checks().all(t), dir.resolve("quiet.csv"), new Own(dir.resolve("own")), on ? t -> { sent.add(t); return Outbox.Answer.SENT; } : null, null, ZoneOffset.UTC, x -> { });
            b.write("tiger/HALT", "x");
            int from = sent.isEmpty() && !on ? 0 : sent.isEmpty() ? 31 : 62;
            minutes(from, from + 30);
        }
        assertThat(sent).containsExactly("URGENT, Tiger trader: the trader has HALTED itself and needs you (its own message says why).",
                "STILL URGENT since 29 Dec 16:00, Tiger trader: the trader has HALTED itself and needs you (its own message says why).");
    }

    @Test void neverAllWellWhileSomethingIsWrongOrCantBeSeen() throws Exception {
        start(true);
        minutes(0, 600);
        now = List.of(bad("a", false, 30));
        minutes(601, 616);                                                 // 02:15 UTC: known, but not told yet
        assertThat(sent).singleElement().asString().contains("a is wrong").doesNotContain("All well");
        sent.clear();
        now = List.of(Finding.of("read-c2", "c2", true, false, 5, "the watcher can't read the records"));
        minutes(617, 2055);
        assertThat(sent).last().asString().contains("can't read the records").doesNotContain("All well");
    }

    // ---- a message that isn't delivered ----

    @Test void aRefusedMessageIsKeptAndHealthchecksHearsOfIt() throws Exception {
        start(true);
        minutes(0, 0);
        answer = Outbox.Answer.REFUSED;
        now = List.of(bad("a", true, 0));
        minutes(1, 1);
        int before = here;
        minutes(2, 20);
        assertThat(here).as("I'm here").isEqualTo(before);
        start(true);
        minutes(21, 30);
        assertThat(here).as("I'm here, after a restart").isEqualTo(before);
        assertThat(allFiles()).contains("a is wrong");
        answer = Outbox.Answer.SENT;
        now = List.of(ok("a"));
        minutes(31, 60);
        assertThat(sent.getFirst()).contains("couldn't be delivered");
        assertThat(here).isGreaterThan(before);
    }

    @Test void aRestartDoesNotStartTheFailureTimeAgain() throws Exception {
        start(true);
        minutes(0, 0);
        answer = Outbox.Answer.TRY_AGAIN;
        now = List.of(bad("a", true, 0));
        int before = -1;
        for (int m = 1; m <= 60; m++) {
            if (m % 7 == 0) start(true);
            if (m == 25) before = here;
            minutes(m, m);
        }
        assertThat(here).isEqualTo(before);
    }

    @Test void anAlarmIsNotLostWhenItCantBeWrittenDown() throws Exception {
        for (boolean messages : new boolean[]{true, false}) {
            sent.clear();
            start(messages);
            int base = messages ? 0 : 1000;
            minutes(base, base);
            Path block = dir.resolve(messages ? "own/outbox.tsv.tmp" : "own/log");
            Path aside = dir.resolve("aside" + messages);
            if (Files.exists(block)) Files.move(block, aside);
            if (messages) Files.createDirectories(block.resolve("x")); else Files.writeString(block, "a file where the folder should be");
            now = List.of(bad("new" + messages, true, 0));
            assertThatThrownBy(() -> minutes(base + 1, base + 1)).isInstanceOf(java.io.IOException.class);
            if (messages) { Files.delete(block.resolve("x")); }
            Files.delete(block);
            minutes(base + 2, base + 2);
            if (messages) assertThat(sent).singleElement().asString().contains("URGENT, Tiger trader: newtrue is wrong.");
            else assertThat(allFiles()).contains("WOULD SEND: URGENT, Tiger trader: newfalse is wrong.");
        }
    }

    String allFiles() throws Exception {
        StringBuilder s = new StringBuilder();
        try (var f = Files.walk(dir.resolve("own"))) { for (Path p : f.filter(Files::isRegularFile).toList()) if (!p.endsWith("alarms.tsv")) s.append(Files.readString(p)); }
        return s.toString();
    }

    // ---- snapshots that are only partly there ----

    @Nested class Snapshots {
        static final String DAY = "2026-12-29";
        Bots b;

        @BeforeEach void bots() { b = new Bots(dir.resolve("bots")); }

        List<String> wrong(String time) {
            Instant t = Bots.ny(DAY, time);
            return b.checks().all(t).stream().filter(f -> f.area().equals("collector") && (f.state() == Finding.State.EVENT || f.state() == Finding.State.BAD)).map(Finding::text).toList();
        }

        @Test void oneOfThree() {
            b.write("collector/snapshots/plan.csv", "daily,15:30,SPY QQQ NVDA\nsame-day,10:30,SPY QQQ IWM\n");
            b.write("collector/snapshots/" + DAY + ".csv", "10:30,SPY,x,saved\n10:30,SPY,x,saved\n10:30,SPY,x,saved\n");
            assertThat(wrong("10:50")).singleElement().asString().contains("QQQ, IWM");
            b.write("collector/snapshots/" + DAY + ".csv", "10:30,SPY,x,saved\n10:30,QQQ,x,skipped: no expiry today\n10:30,IWM,x,saved\ndaily 15:30,SPY,x,saved\ndaily 15:30,QQQ,x,failed: x\n");
            assertThat(wrong("10:50")).isEmpty();                              // a reason is a reason
            assertThat(wrong("16:00")).singleElement().asString().contains("QQQ, NVDA");
        }
    }
}
