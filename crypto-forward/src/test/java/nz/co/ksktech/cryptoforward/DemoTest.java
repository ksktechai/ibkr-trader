package nz.co.ksktech.cryptoforward;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Twelve invented days through the whole program: real connections to a pretend exchange on this computer, saved answers, journal, a restart,
 * an outage, bad quotes, tables and message previews. Everything is left in target/demo for a look. ALL PRICES ARE INVENTED.
 */
class DemoTest {
    static final LocalDate S = LocalDate.of(2027, 1, 1);

    static final class PretendClock extends Clock {
        volatile Instant now;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId z) { return this; }
        @Override public Instant instant() { return now; }
    }

    static double close(int coin, LocalDate d) {
        long i = d.toEpochDay() - S.toEpochDay();
        double wave = Math.sin(i * 1.3 + coin) * 0.004;
        if (coin == 0) return Math.round((i < 1 ? 60_000 : i < 7 ? 63_000 + 500 * i : 58_000) * (1 + wave) * 10) / 10.0;
        return Math.round((i < 4 ? 3_000 : 3_200 + 20 * i) * (1 + wave) * 100) / 100.0;
    }

    static String answer(String path, String query, Instant now) {
        boolean kraken = path.startsWith("/0/");
        int coin = query.contains("ETH") ? 1 : 0;
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        if (path.endsWith("AssetPairs")) return "{\"error\":[],\"result\":{\"P\":{\"lot_decimals\":8,\"ordermin\":\"" + (coin == 0 ? "0.0001" : "0.002") + "\",\"costmin\":\"0.5\",\"status\":\"online\",\"fees\":[]}}}";
        if (path.endsWith("exchangeInfo")) return "{\"symbols\":[{\"status\":\"TRADING\",\"filters\":[{\"filterType\":\"LOT_SIZE\",\"minQty\":\"0.00001\",\"stepSize\":\"0.00001\"},{\"filterType\":\"NOTIONAL\",\"minNotional\":\"5\"}]}]}";
        double p = close(coin, today) * (kraken ? 1 : 1.0004);
        if (path.endsWith("epth")) {
            double half = kraken ? 0.0002 : 0.0001, bid = p * (1 - half), ask = p * (1 + half);
            String at = now.toString();
            if (kraken && at.startsWith("2027-01-06T01:00:0")) { double x = bid; bid = ask; ask = x; }                 // crossed
            if (kraken && at.startsWith("2027-01-06T01:00:3")) return book(kraken, bid, null, now);                      // one side only
            if (kraken && coin == 0 && (at.startsWith("2027-01-03T01:00:0") || at.startsWith("2027-01-03T01:00:3")))                                       // too few coins at the best price
                return book(true, bid, ask, now).replace("\"asks\":[[\"" + ask + "\",\"5\"", "\"asks\":[[\"" + ask + "\",\"0.001\"," + (now.getEpochSecond() - 2) + "],[\"" + ask * 1.0003 + "\",\"5\"");
            return book(kraken, bid, ask, now);
        }
        boolean day = query.contains("interval=1440") || query.contains("interval=1d");
        Matcher m = Pattern.compile("(since|startTime)=(\\d+)").matcher(query);
        if (!m.find()) throw new IllegalStateException(query);
        long from = kraken ? Long.parseLong(m.group(2)) + 1 : Long.parseLong(m.group(2)) / 1000, size = day ? 86_400 : 3_600;
        List<String> rows = new ArrayList<>();
        for (long t = from; t <= now.getEpochSecond(); t += size) {
            Instant start = Instant.ofEpochSecond(t);
            double c = close(coin, start.atZone(ZoneOffset.UTC).toLocalDate()) * (kraken ? 1 : 1.0004), o = day ? c : c * (1 + 0.0001 * start.atZone(ZoneOffset.UTC).getHour());
            int trades = !day && start.toString().equals("2027-01-02T01:00:00Z") ? 0 : 9;                                 // an hour without trades
            rows.add(kraken ? String.format("[%d,\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"1\",%d]", t, o, Math.max(o, c), Math.min(o, c), c, c, trades)
                    : String.format("[%d,\"%s\",\"%s\",\"%s\",\"%s\",\"1\",%d,\"1\",%d,\"1\",\"1\",\"0\"]", t * 1000, o, Math.max(o, c), Math.min(o, c), c, (t + size) * 1000 - 1, trades));
        }
        return kraken ? "{\"error\":[],\"result\":{\"P\":[" + String.join(",", rows) + "],\"last\":1}}" : "[" + String.join(",", rows) + "]";
    }

    private static String book(boolean kraken, double bid, Double ask, Instant now) {
        String t = kraken ? "," + (now.getEpochSecond() - 2) : "", b = "[[\"" + bid + "\",\"5\"" + t + "]]", a = ask == null ? "[]" : "[[\"" + ask + "\",\"5\"" + t + "]]";
        return kraken ? "{\"error\":[],\"result\":{\"P\":{\"asks\":" + a + ",\"bids\":" + b + "}}}" : "{\"lastUpdateId\":1,\"bids\":" + b + ",\"asks\":" + a + "}";
    }

    @Test void twelveInventedDays() throws Exception {
        Path out = Path.of("target/demo/run-" + System.nanoTime());
        PretendClock clock = new PretendClock();
        clock.now = Instant.parse("2026-12-31T12:00:00Z");
        boolean[] down = {false};
        try (ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                while (!server.isClosed()) try (Socket s = server.accept()) {
                    StringBuilder head = new StringBuilder();
                    int c;
                    while (head.indexOf("\r\n\r\n") < 0 && (c = s.getInputStream().read()) >= 0) head.append((char) c);
                    if (down[0]) continue;                                                                                 // closes without an answer
                    String[] what = head.toString().split(" ")[1].split("\\?");
                    byte[] body = answer(what[0], what[1], clock.now).getBytes(StandardCharsets.UTF_8);
                    s.getOutputStream().write(("HTTP/1.1 200 OK\r\nDate: " + DateTimeFormatter.RFC_1123_DATE_TIME.format(clock.now.atZone(ZoneOffset.UTC)) + "\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    s.getOutputStream().write(body);
                    s.getOutputStream().flush();
                } catch (IOException e) { /* the next one */ }
            });
            t.setDaemon(true);
            t.start();
            String here = "http://127.0.0.1:" + server.getLocalPort();
            PublicMarket market = new PublicMarket(new PublicHttp(out.resolve("raw"), clock, Map.of(PublicHttp.KRAKEN, here, PublicHttp.BINANCE, here), Duration.ZERO));
            Messages messages = new Messages(out.resolve("messages"));
            Journal journal = null;
            Engine engine = null;
            for (LocalDate d = S; !d.isAfter(S.plusDays(11)); d = d.plusDays(1)) {
                for (String time : List.of("00:00:00", "00:02:00", "01:00:00", "01:00:30", "01:01:00", "02:02:30", "03:03:00", "12:00:00", "23:59:30")) {
                    if (journal == null || d.equals(S.plusDays(5)) && time.equals("01:00:30")) {                           // a restart, with an order waiting
                        if (journal != null) journal.close();
                        journal = new Journal(out.resolve("journal.jsonl"), true);
                        engine = new Engine(journal, market, List.of(Settings.Venue.values()), List.of(Settings.Model.values()), S, clock.now, messages::event);
                    }
                    clock.now = Instant.parse(d + "T" + time + "Z");
                    down[0] = d.equals(S.plusDays(8)) && time.compareTo("01") >= 0;                                        // the 9th: no answers from 01:00 on
                    engine.tick(clock.now);
                }
                messages.day(engine.ledger(), journal.events(), d.minusDays(1));
            }
            List<Event> all = journal.events();
            journal.close();
            Report.write(all, out.resolve("tables"));
            SmallOffers.write(all, out.resolve("raw"), out.resolve("small-offers"));
            assertThat(Audit.of(all).problems()).isEmpty();
            assertThat(all.stream().filter(e -> e.type().equals("DECIDED"))).hasSize(24);
            assertThat(all.stream().filter(e -> e.type().equals("QUOTE")).map(e -> e.text("reason"))).contains("crossed or equal prices", "only one side");
            assertThat(journalEvent(all, "FILL|KRAKEN.QUOTE.C2-15|ETH|2027-01-06").data().get("delaySeconds")).isEqualTo(60L);
            assertThat(journalEvent(all, "FILL|KRAKEN.PAST.C2-15|BTC|2027-01-03")).isNotNull();
            assertThat(journalEvent(all, "MISS|KRAKEN.QUOTE.C2-15|BTC|2027-01-09").text("reason")).isEqualTo("no quote was read that day");
            assertThat(journalEvent(all, "FILL|KRAKEN.QUOTE.C2-15|BTC|2027-01-10").text("side")).isEqualTo("SELL");
            for (Event e : all) if (e.text("raw") != null) assertThat(out.resolve("raw").resolve(e.text("raw"))).exists();
            // a table made in the middle of the 10th: its sale is there, but the figures stop at the last finished day, the 9th
            List<Event> midday = all.subList(0, all.indexOf(journalEvent(all, "FILL|KRAKEN.QUOTE.C2-15|BTC|2027-01-10")) + 1);
            Report.Line line = Report.lines(midday).stream().filter(l -> l.book().id.equals("KRAKEN.QUOTE.C2-15")).findFirst().orElseThrow();
            assertThat(line.through()).isEqualTo(LocalDate.of(2027, 1, 9));
            assertThat(line.trips()).isZero();
            assertThat(line.equity()).isEqualTo(journalEvent(all, "DAY|KRAKEN.QUOTE.C2-15|2027-01-09").number("equity"));
            assertThat(SmallOffers.orders(all, out.resolve("raw"))).hasSize(8).allMatch(o -> o.rejections() == 2 && o.waited() == 60 && o.outcome().equals("filled later") && o.effect() < 0);
            assertThat(Files.readString(out.resolve("messages/alerts.txt"))).contains("order of 2027-01-09 missed");
            Files.writeString(out.resolve("INVENTED-PRICES.txt"), "Every price in this folder is invented. It shows how the program works, not how the strategy does.\n");
        }
    }

    private static Event journalEvent(List<Event> all, String id) { return all.stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow(() -> new AssertionError("missing " + id)); }
}
