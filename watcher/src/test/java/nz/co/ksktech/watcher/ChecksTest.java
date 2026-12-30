package nz.co.ksktech.watcher;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static nz.co.ksktech.watcher.Bots.event;
import static nz.co.ksktech.watcher.Bots.ny;
import static org.assertj.core.api.Assertions.assertThat;

class ChecksTest {
    static final String TUE = "2026-12-29", HOLIDAY = "2026-12-25", HALF = "2026-12-24", SAT = "2027-01-02";
    @TempDir Path dir;
    Bots b;

    @BeforeEach void bots() { b = new Bots(dir); }

    /** Ids of everything wrong, urgent ones with a "!". */
    List<String> wrong(Instant now) {
        return b.checks().all(now).stream().filter(f -> f.state() == Finding.State.BAD || f.state() == Finding.State.EVENT).map(f -> f.id() + (f.urgent() ? "!" : "")).toList();
    }
    String text(Instant now, String id) { return b.checks().all(now).stream().filter(f -> f.id().equals(id)).findFirst().orElseThrow().text(); }

    @Test void nothingIsWrongAllDayWhenAllIsWell() {
        for (String day : List.of(TUE, HALF, HOLIDAY, SAT)) {
            for (Instant t = ny(day, "00:01"); t.isBefore(ny(day, "23:59")); t = t.plusSeconds(600)) {
                b.wellAt(t);
                assertThat(wrong(t)).as(day + " " + t).isEmpty();
            }
        }
    }

    @Test void theIbkrBotDoesNotAnswer() {
        b.wellAt(ny(TUE, "09:00")).health = 0;
        assertThat(wrong(ny(TUE, "09:00"))).containsExactly("ibkr-health!");
        assertThat(text(ny(TUE, "09:00"), "ibkr-health")).contains("doesn't answer");
        b.health = 503;
        assertThat(text(ny(TUE, "09:00"), "ibkr-health")).contains("isn't connected");
        assertThat(wrong(ny(TUE, "17:01"))).doesNotContain("ibkr-health!");
        b.wellAt(ny(HOLIDAY, "09:00"));
        assertThat(wrong(ny(HOLIDAY, "09:00"))).isEmpty();
    }

    @Test void theScanStopsOrNeverStarts() {
        Instant now = ny(TUE, "09:55");
        b.wellAt(ny(TUE, "09:44"));
        b.heartbeat(now, now, now, now, "0", "no");
        b.write("c2/alive", now.toString());
        b.write("trader/journal.jsonl", "");
        assertThat(wrong(now)).containsExactly("ibkr-scan");
        b.write("trader/journal.jsonl", event(ny(TUE, "09:40"), "PAUSED", null, 0));
        assertThat(wrong(now)).isEmpty();                                    // paused by the owner
        b.add("trader/journal.jsonl", event(ny(TUE, "09:41"), "RESUMED", null, 0));
        assertThat(wrong(now)).containsExactly("ibkr-scan");
        b.add("trader/journal.jsonl", event(ny(TUE, "09:42"), "ENTRY_SUBMITTED", "ABCD", 10));
        assertThat(wrong(now)).isEmpty();                                    // an order: the bot may stop looking
        b.write("trader/journal.jsonl", "");
        b.write("trader/scans/" + TUE + ".csv", "");
        b.write("trader/smallcap/" + TUE + ".csv", "");
        assertThat(text(now, "ibkr-scan")).startsWith("no scan of small caps today");
    }

    @Test void nothingOnTheListAfterTheLastScanIsFine() {
        Instant now = ny(TUE, "10:20");
        b.wellAt(now);
        b.write("trader/smallcap/" + TUE + ".csv", "");
        b.write("trader/scans/" + TUE + ".csv", "09:58:00,trading,0,ABCD,NASDAQ,USD,COMMON,\"not watched: already watching 5\"\n");
        assertThat(wrong(now)).isEmpty();
        b.write("trader/scans/" + TUE + ".csv", "09:58:00,trading,0,ABCD,NASDAQ,USD,COMMON,\"watched\"\n");
        assertThat(wrong(now)).containsExactly("ibkr-scan");
    }

    @Test void latePrices() {
        Instant now = ny(TUE, "09:50");
        b.wellAt(now);
        String late = ":15,ABCD,NASDAQ,\"skip: market data is 15 minutes behind (delayed data)\"\n", good = ":15,EFGH,NASDAQ,\"waiting\"\n";
        b.write("trader/smallcap/" + TUE + ".csv", "09:47" + late + "09:48" + late + "09:49" + late);
        assertThat(wrong(now)).containsExactly("ibkr-prices");
        b.write("trader/smallcap/" + TUE + ".csv", "09:47" + late + "09:48" + late + "09:49" + late + "09:49" + good);
        assertThat(wrong(now)).isEmpty();                                    // one stock with good prices: the feed works
    }

    @Test void sharesLeftAfterTheClose() {
        String bought = event(ny(TUE, "09:40"), "ENTRY_FILLED", "ABCD", 100), part = event(ny(TUE, "09:50"), "EXITED", "ABCD", 60), rest = event(ny(TUE, "15:50"), "EXITED", "ABCD", 40), day = event(ny(TUE, "16:10"), "DAY_SUMMARY", null, 0);
        b.wellAt(ny(TUE, "15:00")).write("trader/journal.jsonl", bought + part);
        assertThat(wrong(ny(TUE, "15:00"))).isEmpty();
        b.wellAt(ny(TUE, "16:40")).write("trader/journal.jsonl", bought + part + day);
        assertThat(wrong(ny(TUE, "16:40"))).containsExactly("ibkr-held!");
        assertThat(text(ny(TUE, "16:40"), "ibkr-held")).contains("ABCD").doesNotContain("40");
        b.write("trader/journal.jsonl", bought + part + rest + day);
        assertThat(wrong(ny(TUE, "16:40"))).isEmpty();
        b.write("trader/journal.jsonl", event(ny(HALF, "10:00"), "ENTRY_FILLED", "ABCD", 1));
        b.wellAt(ny(HALF, "13:06")).write("trader/journal.jsonl", event(ny(HALF, "10:00"), "ENTRY_FILLED", "ABCD", 1));
        assertThat(wrong(ny(HALF, "13:06"))).containsExactly("ibkr-held!");   // the half day closes at 13:00
    }

    @Test void endOfTheDay() throws Exception {
        Instant now = ny(TUE, "18:05");
        b.wellAt(now).write("trader/journal.jsonl", "");
        Files.delete(dir.resolve("trader/history/" + TUE + "/ABCD.csv"));
        assertThat(wrong(now)).containsExactly("ibkr-day", "ibkr-bars");
        assertThat(wrong(ny(TUE, "16:20"))).doesNotContain("ibkr-day", "ibkr-bars");
    }

    @Test void tigerSilentHaltedOrStuck() {
        Instant now = ny(TUE, "11:00"), old = now.minusSeconds(1000);
        b.wellAt(now).heartbeat(old, old, old, old, "1 QQQ:2027-01-29", "no");
        assertThat(wrong(now)).containsExactly("tiger-alive!");               // one message, not three
        assertThat(text(now, "tiger-alive")).contains("a spread is open (QQQ:2027-01-29)");
        b.heartbeat(old, old, old, old, "0", "no");
        assertThat(wrong(now)).containsExactly("tiger-alive");                // quiet or stuck can be told apart with nothing open too, but it isn't urgent
        b.heartbeat(old, old, old, old, "unknown", "no");
        assertThat(wrong(now)).containsExactly("tiger-alive!");
        b.heartbeat(now, old, now, now, "1 QQQ:2027-01-29", "no");
        assertThat(wrong(now)).containsExactly("tiger-check!");               // alive, but every check fails
        b.heartbeat(now, old, now, now, "0", "no");
        assertThat(wrong(now)).containsExactly("tiger-check");
        b.heartbeat(now, now, now, now, "0", "no");
        b.write("tiger/HALT", "reason with an account 123");
        assertThat(wrong(now)).containsExactly("tiger-halt!");
        assertThat(text(now, "tiger-halt")).doesNotContain("123");
    }

    @Test void tigerJustAfterTheOpeningAndAtNight() {
        Instant now = ny(TUE, "09:50"), night = ny(TUE, "02:00");
        b.wellAt(now).heartbeat(now, ny(TUE, "09:30"), night, night, "1 QQQ:2027-01-29", "no");
        assertThat(wrong(now)).isEmpty();
        b.wellAt(night).heartbeat(night.minusSeconds(700), night, night, night, "1 QQQ:2027-01-29", "no");
        assertThat(wrong(night)).containsExactly("tiger-alive");              // the market is closed: not urgent
    }

    @Test void tigerPrices() {
        Instant now = ny(TUE, "11:00");
        b.wellAt(now).heartbeat(now, now, now.minusSeconds(1000), now.minusSeconds(1000), "1 QQQ:2027-01-29", "no");      // it asks and gets answers, but none for this spread
        assertThat(text(now, "tiger-prices")).startsWith("the open spread QQQ:2027-01-29 has had no usable bid and ask for over 15 minutes");
        b.heartbeat(now, now, now, now.minusSeconds(1700), "1 QQQ:2027-01-29", "no");
        assertThat(wrong(now)).isEmpty();
        b.heartbeat(now, now, now, now.minusSeconds(1900), "1 QQQ:2027-01-29", "no");
        assertThat(text(now, "tiger-prices")).contains("haven't changed for over 30 minutes", "how old isn't known");
        b.heartbeat(now, now, null, null, "1 QQQ:2027-01-29", "no");
        assertThat(wrong(now)).containsExactly("tiger-prices");               // never since the start
        b.add("tiger/heartbeat.txt", "program_started=" + now.minusSeconds(600) + "\n");
        assertThat(wrong(now)).isEmpty();                                     // it began 10 minutes ago: give it time
        b.heartbeat(now, now, null, null, "0", "no");
        assertThat(wrong(now)).isEmpty();                                     // nothing open: it doesn't ask
    }

    @Test void onlyWhatIsPlannedIsExpected() throws Exception {
        Instant now = ny(TUE, "16:05");
        b.wellAt(now).write("collector/snapshots/plan.csv", "daily,14:00,SPY\n");   // same-day snapshots switched off, another daily time
        b.write("collector/snapshots/" + TUE + ".csv", "daily 14:00,SPY,x,saved\n");
        assertThat(wrong(now)).isEmpty();
        b.write("collector/snapshots/" + TUE + ".csv", "daily 14:00,SPY,x,skipped: no trade today (market closed?)\ndaily 14:00,*,x,told\n");
        assertThat(text(now, "collector " + TUE + " daily 14:00")).contains("Is the exchange closed?");
        Files.delete(dir.resolve("collector/snapshots/plan.csv"));
        assertThat(wrong(now)).containsExactly("collector-plan");
    }

    @Test void collector() {
        Instant now = ny(TUE, "15:59");
        b.wellAt(now).write("collector/snapshots/" + TUE + ".csv", "10:30,SPY,x,saved\n10:30,QQQ,x,failed: x\n11:00,SPY,x,missed\n13:00,SPY,x,saved\n13:00,QQQ,x,skipped: no expiry today\n");
        b.write("collector/snapshots/plan.csv", "daily,15:30,SPY QQQ\nsame-day,10:30,SPY QQQ\nsame-day,11:00,SPY QQQ\nsame-day,13:00,SPY QQQ\nsame-day,15:00,SPY QQQ\n");
        assertThat(wrong(now)).containsExactly("collector " + TUE + " 10:30", "collector " + TUE + " 11:00", "collector " + TUE + " 15:00");
        assertThat(wrong(ny(TUE, "16:00"))).contains("collector " + TUE + " daily 15:30");
        assertThat(wrong(ny(TUE, "10:44"))).doesNotContain("collector " + TUE + " 10:30");
        Instant half = ny(HALF, "13:30");
        b.wellAt(half).write("collector/snapshots/" + HALF + ".csv", "10:30,SPY,x,saved\n11:00,SPY,x,saved\n");
        assertThat(wrong(half)).containsExactly("collector " + HALF + " daily 12:30");
    }

    @Test void c2() {
        Instant now = Instant.parse("2027-01-02T01:31:00Z");
        b.wellAt(now).write("c2/alive", now.minusSeconds(700).toString());
        assertThat(wrong(now)).containsExactly("c2-alive");                   // weekends too
        b.wellAt(now).write("c2/journal.jsonl", Bots.decided("KRAKEN", "2027-01-02") + Bots.decided("BINANCE", "2027-01-01"));
        assertThat(text(now, "c2-decision")).endsWith("for Binance");
        assertThat(wrong(now.minusSeconds(120))).isEmpty();
        b.wellAt(now).add("c2/journal.jsonl", "{\"id\":\"ALERT|x\",\"type\":\"ALERT\",\"recorded\":\"r\",\"data\":{\"text\":\"no answer from Kraken\"}}\n{\"id\":\"ALERT|y\",\"type\":\"ALERT\",\"recorded\":\"r\",\"data\":{\"text\":\"no ans");
        assertThat(wrong(now)).containsExactly("c2 ALERT|x");                 // the line being written isn't read yet
    }

    @Test void aStorageThatIsNotThereOrBrokenHidesNoOther() throws Exception {
        Instant now = ny(TUE, "11:00");
        b.wellAt(now).write("tiger/heartbeat.txt", "round_started=nonsense 555\n");
        Files.delete(dir.resolve("collector/snapshots/" + TUE + ".csv"));
        Files.delete(dir.resolve("collector/snapshots/plan.csv"));
        Files.delete(dir.resolve("collector/snapshots"));
        Files.delete(dir.resolve("collector"));
        b.disk = 1;
        assertThat(wrong(now)).containsExactly("read-tiger", "read-collector", "disk");
        assertThat(text(now, "read-tiger")).doesNotContain("555");
    }
}
