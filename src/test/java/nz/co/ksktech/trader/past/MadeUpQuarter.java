package nz.co.ksktech.trader.past;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.history.BarHistory;
import nz.co.ksktech.trader.history.ScanLog;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;

import static nz.co.ksktech.trader.TestSupport.at;
import static nz.co.ksktech.trader.TestSupport.bar;

/**
 * October to December 2026 with made-up prices: GAPR gaps up and breaks its high every single day, BUSY trades a lot and goes nowhere in November, ten
 * stocks have a split and twenty vanish on 30 October. The bot watched GAPR on every day from 22 December on and saved the same minutes.
 */
final class MadeUpQuarter {

    static final ObjectMapper JSON = new ObjectMapper();
    final Path prices, bot;
    final Map<LocalDate, List<String[]>> tables = new TreeMap<>();   // name, open, high, close, volume

    MadeUpQuarter(Path dir) throws IOException {
        prices = Files.createDirectories(dir.resolve("prices"));
        bot = Files.createDirectories(dir.resolve("bot"));
        List<LocalDate> days = new ArrayList<>(List.of(LocalDate.parse("2026-09-30")));
        for (YearMonth m : CodeCheck.MONTHS) days.addAll(Tables.tradingDays(m));
        for (LocalDate d : days) {
            List<String[]> t = new ArrayList<>();
            t.add(new String[]{"GAPR", "6.40", "7.40", "5.00", "3000000"});
            t.add(new String[]{"BUSY", "5.00", "5.10", "5.00", "900000"});
            t.add(new String[]{"DULL", "9.00", "9.10", "9.00", "1000"});
            boolean before = d.isBefore(LocalDate.parse("2026-10-15"));
            for (int k = 0; k < 10; k++) t.add(before ? new String[]{"SP" + (char) ('A' + k), "0.50", "0.51", "0.50", "1000"} : new String[]{"SP" + (char) ('A' + k), "5.10", "5.20", "5.00", "1000"});
            for (int k = 0; k < 20; k++) if (!d.isAfter(LocalDate.parse("2026-10-30"))) t.add(new String[]{"V" + (char) ('A' + k), "3.00", "3.10", "3.00", "1000"});
            tables.put(d, t);
        }
        saveTables();
        for (YearMonth m : CodeCheck.MONTHS) {
            ObjectNode list = page(), splits = page();
            for (String s : List.of("GAPR", "BUSY", "DULL")) list.withArray("results").addObject().put("ticker", s).put("type", "CS").put("primary_exchange", "XNAS");
            if (m.getMonthValue() == 10) {
                for (int k = 0; k < 10; k++) {
                    splits.withArray("results").addObject().put("ticker", "SP" + (char) ('A' + k)).put("execution_date", "2026-10-15").put("split_from", 10).put("split_to", 1);
                }
            }
            save("tickers/" + m, list);
            save("splits/" + m, splits);
            ObjectNode gapr = page();
            for (LocalDate d : Tables.tradingDays(m)) minutes(gapr, day(d));
            save("minutes/" + m + "/GAPR", gapr);
        }
        ObjectNode busy = page();
        for (LocalDate d : Tables.tradingDays(CodeCheck.NO_SHORTCUT)) minutes(busy, List.of(bar(at(d, 8, 0), "5", "5.05", "5", "5", 700_000), bar(at(d, 9, 30), "5", "5.05", "5", "5", 9_000)));
        save("minutes/2026-11/BUSY", busy);
        ObjectNode gone = page();
        for (int k = 0; k < 20; k++) {
            String t = "V" + (char) ('A' + k);
            gone.withArray("results").addObject().put("ticker", t).put("type", "CS");
            ObjectNode m = page();
            minutes(m, List.of(bar(at(LocalDate.parse("2026-10-30"), 15, 0), "3", "3", "3", "3", 100)));
            save("minutes/2026-10/" + t, m);
        }
        save("tickers/delisted", gone);
        for (LocalDate d : tables.keySet()) details(d, "GAPR", "CS", "XNAS", "0000000001");
        filings("0000000001", "2026-08-01", "2026-08-10", 20_000_000);

        ScanLog scans = new ScanLog(bot.resolve("scans"), PriceFolder.NY);
        BarHistory history = new BarHistory(bot.resolve("history"), PriceFolder.NY);
        for (LocalDate d : botDays()) {
            for (LocalTime t : CodeCheck.SCANS.subList(0, 1)) scans.append(d.atTime(t.plusSeconds(1)).atZone(PriceFolder.NY).toInstant(), "trading",
                    List.of(new ScanLog.Row(0, "GAPR", "NASDAQ", "USD", "COMMON", "watched")));
            history.save(d, "GAPR", day(d));
        }
    }

    static List<LocalDate> botDays() {
        return Tables.tradingDays(YearMonth.of(2026, 12)).stream().filter(d -> !d.isBefore(CodeCheck.FIRST_FULL_DAY)).toList();
    }

    /** Runs to 6.50 on 600,000 shares, breaks it on the 09:31 bar, reaches the target at 09:33. */
    static List<Candle> day(LocalDate d) {
        List<Candle> b = new ArrayList<>();
        b.add(bar(at(d, 7, 0), "5.60", "6.00", "5.50", "5.90", 200_000));
        b.add(bar(at(d, 8, 0), "5.90", "6.50", "5.80", "6.30", 300_000));
        b.add(bar(at(d, 9, 29), "6.30", "6.45", "6.20", "6.40", 100_000));
        b.add(bar(at(d, 9, 30), "6.40", "6.48", "6.30", "6.45", 50_000));
        b.add(bar(at(d, 9, 31), "6.45", "6.62", "6.40", "6.60", 80_000));
        b.add(bar(at(d, 9, 32), "6.62", "6.90", "6.55", "6.85", 90_000));
        b.add(bar(at(d, 9, 33), "6.85", "7.40", "6.80", "7.30", 120_000));
        for (Instant t = at(d, 9, 34); t.isBefore(at(d, 12, 0)); t = t.plusSeconds(60)) b.add(bar(t, "7.00", "7.05", "6.95", "7.00", 10_000));
        return b;
    }

    void saveTables() throws IOException {
        for (var e : tables.entrySet()) {
            ObjectNode p = page();
            for (String[] r : e.getValue()) {
                p.withArray("results").addObject().put("T", r[0]).put("o", Double.parseDouble(r[1])).put("h", Double.parseDouble(r[2])).put("l", 0.4).put("c", Double.parseDouble(r[3]))
                        .put("v", Double.parseDouble(r[4]));
            }
            save("grouped/" + e.getKey(), p);
        }
    }

    static ObjectNode page() {
        ObjectNode n = JSON.createObjectNode().put("status", "OK");
        n.putArray("results");
        return n;
    }

    static void minutes(ObjectNode page, List<Candle> bars) {
        ArrayNode r = page.withArray("results");
        for (Candle c : bars) {
            r.addObject().put("t", c.start().toEpochMilli()).put("o", c.open()).put("h", c.high()).put("l", c.low()).put("c", c.close()).put("v", (double) c.volume());
        }
    }

    void details(LocalDate d, String t, String type, String exchange, String cik) throws IOException {
        ObjectNode n = JSON.createObjectNode().put("status", "OK");
        n.putObject("results").put("ticker", t).put("type", type).put("primary_exchange", exchange).put("cik", cik);
        save("details/" + d + "/" + t, n);
    }

    void filings(String cik, String asOf, String filed, long shares) throws IOException {
        ObjectNode n = JSON.createObjectNode();
        n.putObject("units").putArray("shares").addObject().put("end", asOf).put("filed", filed).put("val", shares);
        save("sec/" + cik, n);
    }

    void save(String name, ObjectNode page) throws IOException {
        Path f = prices.resolve(name + ".json.gz");
        Files.createDirectories(f.getParent());
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(f))) {
            out.write(JSON.writeValueAsBytes(page));
            out.write('\n');
        }
    }
}
