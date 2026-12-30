package nz.co.ksktech.watcher;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/** Invented files of four healthy bots, which a test then spoils. Times are New York's. */
final class Bots {
    final Path root;
    int health = 200;
    long disk = 50_000_000_000L;

    Bots(Path root) {
        this.root = root;
        for (String d : new String[]{"trader", "tiger", "collector", "c2"}) dir(d);
    }

    Checks checks() { return new Checks(new Checks.Places(root.resolve("trader"), root.resolve("tiger"), root.resolve("collector"), root.resolve("c2"), () -> health, () -> disk)); }

    static Instant ny(String day, String time) { return LocalDate.parse(day).atTime(LocalTime.parse(time)).atZone(Checks.NY).toInstant(); }

    /** Everything as it should be at that moment. */
    Bots wellAt(Instant now) {
        var t = now.atZone(Checks.NY);
        String day = t.toLocalDate().toString();
        heartbeat(now, now, now, now, "0", "no");
        write("c2/alive", now.toString());
        String utc = now.toString().substring(0, 10);
        write("c2/journal.jsonl", decided("KRAKEN", utc) + decided("BINANCE", utc));
        StringBuilder snaps = new StringBuilder();
        for (String s : new String[]{"10:30", "11:00", "13:00", "15:00", "daily 15:30", "daily 12:30"}) snaps.append(s).append(",SPY,x,saved\n");
        write("collector/snapshots/" + day + ".csv", snaps.toString());
        write("collector/snapshots/plan.csv", "daily,15:30,SPY\nsame-day,10:30,SPY\nsame-day,11:00,SPY\nsame-day,13:00,SPY\nsame-day,15:00,SPY\n");
        write("trader/scans/" + day + ".csv", "time_ny,purpose,rank,symbol,exchange,currency,stock_type,decision\n" + t.toLocalTime().minusMinutes(3).withNano(0) + ",trading,0,ABCD,NASDAQ,USD,COMMON,\"watched\"\n");
        write("trader/smallcap/" + day + ".csv", "time_ny,symbol\n" + t.toLocalTime().minusMinutes(1).withNano(0) + ",ABCD,NASDAQ,\"waiting\"\n");
        write("trader/history/" + day + "/ABCD.csv", "x\n");
        write("trader/journal.jsonl", event(ny(day, "16:10"), "DAY_SUMMARY", null, 0));
        return this;
    }

    private static String spread(String open, Instant t) { return open.contains(" ") ? open.substring(open.indexOf(' ') + 1) + "=" + (t == null ? "never" : t) : ""; }

    /** {@code prices}: the open spread's own; {@code newest}: when they last changed. */
    void heartbeat(Instant round, Instant check, Instant prices, Instant newest, String open, String halted) {
        write("tiger/heartbeat.txt", "round_started=" + round + "\nround_finished=" + round + "\ncheck_ok=" + check + "\nlast_answer=" + check + "\nopen=" + open + "\nopen_prices=" + spread(open, prices) + "\nopen_moved=" + spread(open, newest) + "\nquote_age=unknown\nhalted=" + halted + "\n");
    }

    static String event(Instant at, String type, String symbol, long q) {
        return "{\"time\":\"" + at + "\",\"type\":\"" + type + "\"" + (symbol == null ? "" : ",\"symbol\":\"" + symbol + "\",\"quantity\":" + q + ",\"price\":2.50") + ",\"detail\":\"x \\\"type\\\":\\\"PAUSED\\\"\"}\n";
    }

    static String decided(String venue, String day) {
        return "{\"id\":\"DECIDED|" + venue + "|" + day + "\",\"type\":\"DECIDED\",\"recorded\":\"" + day + "T00:55:00Z\",\"data\":{\"venue\":\"" + venue + "\",\"day\":\"" + day + "\"}}\n";
    }

    void write(String file, String text) {
        try {
            Files.createDirectories(root.resolve(file).getParent());
            Files.writeString(root.resolve(file), text);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    void add(String file, String text) {
        try {
            write(file, (Files.exists(root.resolve(file)) ? Files.readString(root.resolve(file)) : "") + text);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private void dir(String d) {
        try { Files.createDirectories(root.resolve(d)); } catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
