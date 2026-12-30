package nz.co.ksktech.watcher;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Minute by minute with an invented clock, through the watcher itself. */
class WatcherTest {
    static final Instant T = Bots.ny("2026-12-29", "11:00");           // a Tuesday, 16:00 UTC
    @TempDir Path dir;
    final List<String> sent = new ArrayList<>(), log = new ArrayList<>();
    List<Finding> now = List.of();
    int here;
    Outbox.Answer answer = Outbox.Answer.SENT;
    Watcher w;

    static Finding bad(String id, boolean urgent, int hold) { return Finding.of(id, "tiger", true, urgent, hold, id + " is wrong"); }
    static Finding ok(String id) { return Finding.of(id, "tiger", false, false, 0, ""); }

    @BeforeEach void start() throws Exception { again(true); }

    void again(boolean messages) throws Exception {
        w = new Watcher(t -> now, dir.resolve("quiet.csv"), new Own(dir.resolve("own")), messages ? t -> { if (answer == Outbox.Answer.SENT) sent.add(t); return answer; } : null,
                messages ? () -> here++ : null, ZoneOffset.UTC, log::add);
    }
    void minutes(int from, int to) throws Exception { for (int m = from; m <= to; m++) w.round(T.plusSeconds(60L * m)); }
    List<String> take() { List<String> s = List.copyOf(sent); sent.clear(); return s; }

    @Test void oneMessageWhenItStartsAndOneWhenItIsOver() throws Exception {
        now = List.of(bad("a", false, 5));
        minutes(0, 4);
        assertThat(take()).isEmpty();
        minutes(5, 120);
        assertThat(take()).containsExactly("WARNING, Tiger trader: a is wrong.");
        now = List.of(ok("a"));
        minutes(121, 200);
        assertThat(take()).containsExactly("OK again, Tiger trader: \"a is wrong\" is over. It began at 29 Dec 16:00.");
    }

    @Test void aShortHiccupIsNotTold() throws Exception {
        now = List.of(bad("a", true, 5)); minutes(0, 4);
        now = List.of(ok("a")); minutes(5, 6);
        now = List.of(bad("a", true, 5)); minutes(7, 11);
        assertThat(take()).isEmpty();
    }

    @Test void urgentIsRepeatedEveryHourSixTimes() throws Exception {
        now = List.of(bad("a", true, 0));
        minutes(0, 59);
        assertThat(take()).containsExactly("URGENT, Tiger trader: a is wrong.");
        minutes(60, 60);
        assertThat(take()).containsExactly("STILL URGENT since 29 Dec 16:00, Tiger trader: a is wrong.");
        minutes(61, 580);
        assertThat(take()).hasSize(5).last().asString().endsWith("This was the last reminder.");
    }

    @Test void aWarningThatBecomesUrgentIsToldAgain() throws Exception {
        now = List.of(bad("a", false, 0)); minutes(0, 5);
        now = List.of(bad("a", true, 0)); minutes(6, 10);
        assertThat(take()).containsExactly("WARNING, Tiger trader: a is wrong.", "URGENT, Tiger trader: a is wrong.");
    }

    @Test void comingAndGoingDoesNotFlood() throws Exception {
        for (int m = 0; m < 240; m++) { now = List.of(m % 2 == 0 ? bad("a", false, 0) : ok("a")); minutes(m, m); }
        assertThat(take()).filteredOn(s -> s.startsWith("WARNING")).hasSize(4);
    }

    @Test void somethingThatHappenedIsToldOnceAlsoAfterARestart() throws Exception {
        minutes(0, 0);
        now = List.of(Finding.event("e1", "collector", "the 10:30 snapshot isn't there"));
        minutes(1, 3); again(true); minutes(4, 6);
        assertThat(take()).containsExactly("WARNING, Tiger collector: the 10:30 snapshot isn't there.");
    }

    @Test void whatHappenedBeforeTheFirstStartIsNoNews() throws Exception {
        now = List.of(Finding.event("old", "c2", "old alert"));
        minutes(0, 5);
        assertThat(take()).isEmpty();
    }

    @Test void aRestartForgetsNothingAndRepeatsNothing() throws Exception {
        now = List.of(bad("a", true, 0));
        minutes(0, 30); again(true); minutes(31, 59);
        assertThat(take()).hasSize(1);
        minutes(60, 60);
        assertThat(take()).singleElement().asString().startsWith("STILL URGENT since 29 Dec 16:00");
        again(true); now = List.of(ok("a")); minutes(61, 61);
        assertThat(take()).singleElement().asString().startsWith("OK again");
    }

    @Test void afterASleepOneMessageAndTheBotsGetTheirTimeBack() throws Exception {
        now = List.of(ok("a")); minutes(0, 10);
        now = List.of(bad("a", true, 5)); minutes(100, 104);               // the Mac slept from minute 10 to 100; the files are old at first
        now = List.of(ok("a")); minutes(105, 110);
        assertThat(take()).containsExactly("WARNING, Watcher: the Mac or the watcher stood still from 29 Dec 16:10 to 29 Dec 17:40. Nothing was watched then.");
        now = List.of(bad("a", true, 5)); minutes(111, 111); minutes(200, 205);   // half-counted before the sleep: counted again after it
        assertThat(take()).hasSize(2).last().isEqualTo("URGENT, Tiger trader: a is wrong.");
    }

    @Test void quietHoldsBackAndTellsAfterwards() throws Exception {
        minutes(0, 0);
        Files.writeString(dir.resolve("quiet.csv"), "# comment\n2026-12-29T16:01:00Z,2026-12-29T17:00:00+00:00,tiger,moving house\n");
        now = List.of(bad("a", true, 0), Finding.of("b", "ibkr", true, true, 0, "b is wrong"), Finding.event("e", "tiger", "an event"));
        minutes(1, 59);
        assertThat(take()).containsExactly("Quiet time for tiger until 29 Dec 17:00 (moving house). Urgent messages are quiet too.\n\nURGENT, IBKR: b is wrong.");
        minutes(60, 60);
        assertThat(take()).singleElement().asString().contains("URGENT, Tiger trader: a is wrong.", "WARNING, Tiger trader: an event.");
    }

    @Test void quietEndsByItselfAndABrokenLineIsNotQuiet() throws Exception {
        Files.writeString(dir.resolve("quiet.csv"), "2026-12-29T00:00:00Z,2030-01-01T00:00:00Z,all,forgotten\n");
        Quiet q = Quiet.read(dir.resolve("quiet.csv"));
        assertThat(q.covers("ibkr", Instant.parse("2026-12-31T23:59:00Z"))).isTrue();
        assertThat(q.covers("ibkr", Instant.parse("2027-01-01T00:00:00Z"))).isFalse();          // three days at most
        for (String l : List.of("2026-12-29T00:00:00Z,2026-12-30,all,x", "2026-12-29T00:00:00Z,2026-12-28T00:00:00Z,all,x", "2026-12-29T00:00:00Z,2026-12-30T00:00:00Z,everything,x", "nonsense")) {
            Files.writeString(dir.resolve("quiet.csv"), l + "\n");
            assertThat(Quiet.read(dir.resolve("quiet.csv"))).as(l).isEqualTo(new Quiet(List.of(), 1));
        }
        now = List.of(bad("a", true, 0));
        minutes(0, 0);
        assertThat(take()).singleElement().asString().contains("can't be read, so it makes nothing quiet", "URGENT");
    }

    @Test void aJourneyWithTheMacOffIsNoNews() throws Exception {
        minutes(0, 1);
        Files.writeString(dir.resolve("quiet.csv"), "2026-12-29T16:02:00Z,2026-12-30T16:00:00Z,all,journey\n");
        minutes(2, 3);
        assertThat(take()).hasSize(1);
        minutes(1000, 1001);
        assertThat(take()).noneMatch(s -> s.contains("stood still"));
    }

    @Test void messagesWaitForTelegramAndSayFromWhenTheyAre() throws Exception {
        answer = Outbox.Answer.TRY_AGAIN;
        now = List.of(bad("a", true, 0));
        minutes(0, 30);
        int before = here;
        minutes(31, 40);
        assertThat(here).isEqualTo(before);                                                       // no "I'm here" any more: Healthchecks.io warns instead
        again(true);
        answer = Outbox.Answer.SENT;
        minutes(41, 60);
        assertThat(take()).startsWith("[late, from 29 Dec 16:00]\nURGENT, Tiger trader: a is wrong.").hasSize(2);
        assertThat(here).isGreaterThan(before);
        assertThat(Files.readString(dir.resolve("own/outbox.tsv"))).isEmpty();
    }

    @Test void aRefusedTextDoesNotBlockTheNext() throws Exception {
        answer = Outbox.Answer.REFUSED;
        now = List.of(bad("a", true, 0)); minutes(0, 0);
        answer = Outbox.Answer.SENT;
        now = List.of(bad("a", true, 0), bad("b", true, 0)); minutes(1, 1);
        assertThat(take()).containsExactly(Outbox.NOTICE, "URGENT, Tiger trader: b is wrong.");
        assertThat(Files.readString(dir.resolve("own/refused.txt"))).contains("URGENT, Tiger trader: a is wrong.");
    }

    @Test void aFullOutboxKeepsTheUrgentOnes() throws Exception {
        Outbox o = new Outbox(new Own(dir.resolve("own2")), Instant::toString);
        o.add(List.of(new Alarms.Message("important", true)), T);
        for (int i = 0; i < 300; i++) o.add(List.of(new Alarms.Message("m" + i, false)), T.plusSeconds(i));
        o.send(sent2 -> { sent.add(sent2); return Outbox.Answer.SENT; }, T.plusSeconds(300));
        assertThat(sent).hasSizeLessThanOrEqualTo(201).first().asString().contains("101 of them couldn't be kept, 0 urgent");
        assertThat(sent.get(1)).contains("important");
        assertThat(sent.getLast()).endsWith("m299");
        assertThat(Files.readAllLines(dir.resolve("own2/log/dropped.txt"))).hasSize(101);
    }

    /** Second review of 29 December: 200 urgent ones wait, and one more comes. */
    @Test void anOverflowIsToldAlsoAfterARestart() throws Exception {
        Own own = new Own(dir.resolve("own4"));
        Outbox o = new Outbox(own, Instant::toString);
        for (int i = 0; i < 201; i++) o.add(List.of(new Alarms.Message("urgent " + i, true)), T.plusSeconds(i));
        assertThat(o.failing(T.plusSeconds(201))).as("no more I'm here").isTrue();
        o = new Outbox(own, Instant::toString);                                                    // a restart
        assertThat(o.failing(T.plusSeconds(202))).as("after a restart").isTrue();
        o.send(x -> Outbox.Answer.TRY_AGAIN, T.plusSeconds(203));
        assertThat(o.failing(T.plusSeconds(204))).isTrue();
        o = new Outbox(own, Instant::toString);
        o.send(x -> { sent.add(x); return Outbox.Answer.SENT; }, T.plusSeconds(600));
        assertThat(sent.getFirst()).contains("URGENT, Watcher: too many messages were waiting", "1 of them couldn't be kept, 1 urgent");
        assertThat(sent.getLast()).endsWith("urgent 200");                                         // the newest is the one that is still there
        assertThat(sent).hasSize(201).noneMatch(x -> x.endsWith("urgent 0"));
        assertThat(Files.readAllLines(dir.resolve("own4/log/dropped.txt"))).singleElement().asString().endsWith("urgent 0");
        assertThat(o.failing(T.plusSeconds(601))).isFalse();
        assertThat(new Outbox(own, Instant::toString).failing(T.plusSeconds(601))).isFalse();
    }

    /** The whole watcher: 201 alarms while Telegram is away. Once it is back, everything that is still wrong is told again, so none stays marked as told that wasn't. */
    @Test void afterAnOverflowWhatIsStillWrongIsToldAgain() throws Exception {
        answer = Outbox.Answer.TRY_AGAIN;
        List<Finding> many = java.util.stream.IntStream.range(0, 201).mapToObj(i -> bad("p%03d".formatted(i), true, 0)).toList();
        now = many.subList(0, 120); minutes(0, 0);
        now = many; minutes(1, 2);
        int before = here;
        minutes(3, 9);
        assertThat(here).isEqualTo(before);
        again(true);
        answer = Outbox.Answer.SENT;
        minutes(10, 20);
        String all = String.join("\n", sent);
        assertThat(all).contains("too many messages were waiting");
        for (Finding f : now) assertThat(all).contains(f.id() + " is wrong");
        int told = sent.size();
        minutes(21, 40);
        assertThat(sent).hasSize(told);                                                              // once
        assertThat(here).isGreaterThan(before);
    }

    @Test void oneLineADayAndWhatIsOpenIsInIt() throws Exception {
        now = List.of(ok("a")); minutes(0, 614);                          // until 02:14 UTC
        assertThat(take()).isEmpty();
        minutes(615, 700);
        assertThat(take()).containsExactly("All well: IBKR, Tiger trader, collector, C2.");
        now = List.of(bad("a", false, 0)); minutes(701, 2055);
        assertThat(take()).containsExactly("WARNING, Tiger trader: a is wrong.", "Open now: Tiger trader: a is wrong.");
    }

    /** The week without messages: everything is written down, nothing is sent, nobody is told "I'm here". */
    @Test void silentMode() throws Exception {
        again(false);
        now = List.of(bad("a", true, 0));
        minutes(0, 60);
        assertThat(sent).isEmpty();
        assertThat(here).isZero();
        assertThat(log).containsExactly("29 Dec 16:00 WOULD SEND: URGENT, Tiger trader: a is wrong.", "29 Dec 17:00 WOULD SEND: STILL URGENT since 29 Dec 16:00, Tiger trader: a is wrong.");
        assertThat(Files.readAllLines(dir.resolve("own/log/2026-12-29.txt"))).isEqualTo(log);
        again(true); minutes(61, 62);                                      // switched on: what is still wrong is told for real, once
        assertThat(take()).containsExactly("URGENT, Tiger trader: a is wrong.");
    }

    @Test void healthy() throws Exception {
        assertThat(Watcher.healthy(dir.resolve("own"), T)).isFalse();
        minutes(0, 0);
        assertThat(Watcher.healthy(dir.resolve("own"), T.plusSeconds(299))).isTrue();
        assertThat(Watcher.healthy(dir.resolve("own"), T.plusSeconds(301))).isFalse();
    }

    /** The real rules through the real loop: a trader that stops at 11:00 with a spread open is told at 11:15, and nothing else is. */
    @Test void theWholeWay() throws Exception {
        Bots b = new Bots(dir.resolve("bots"));
        w = new Watcher(b.checks()::all, dir.resolve("quiet.csv"), new Own(dir.resolve("own3")), t -> { sent.add(t); return Outbox.Answer.SENT; }, null, ZoneOffset.UTC, log::add);
        for (int m = -30; m <= 20; m++) {
            Instant t = T.plusSeconds(60L * m), tiger = m < 0 ? t : T;
            b.wellAt(t).heartbeat(tiger, tiger, tiger, tiger, "1 QQQ:2027-01-29", "no");
            w.round(t);
            if (m == 14) assertThat(sent).isEmpty();
        }
        assertThat(sent).containsExactly("URGENT, Tiger trader: no sign of life since 2026-12-29T11:00 New York; a spread is open (QQQ:2027-01-29).");
        assertThat(log.stream().collect(Collectors.joining())).contains("16:16");
    }
}
