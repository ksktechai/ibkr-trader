package nz.co.ksktech.trader.past;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import nz.co.ksktech.trader.core.Candle;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/** Reads what price-download/ saved (docs/PRICE-DOWNLOAD.md): one page of Massive's answer a line, packed. Never writes. */
public final class PriceFolder {

    static final ZoneId NY = ZoneId.of("America/New_York");
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final Map<String, String> EXCHANGES = Map.of("XNAS", "NASDAQ", "XNYS", "NYSE", "ARCX", "ARCA");

    /** One stock in a day's table. */
    public record DayRow(String ticker, BigDecimal open, BigDecimal high, BigDecimal close, BigDecimal volume) {
    }

    /** From {@code from} old shares to {@code to} new ones, on that morning. */
    public record Split(String ticker, LocalDate day, BigDecimal from, BigDecimal to) {
    }

    /** Type, exchange ("NASDAQ", "NYSE", "ARCA" or Massive's own code) and company number; each empty if unknown. */
    public record Listing(String type, String exchange, String cik) {
    }

    /** A number of shares from a company's filing: counted on {@code asOf}, public since {@code filed}. */
    public record Filing(LocalDate asOf, LocalDate filed, BigDecimal shares) {
    }

    private final Path root;

    public PriceFolder(Path root) {
        this.root = root;
    }

    private Path minutesFile(YearMonth m, String ticker) {
        return root.resolve("minutes").resolve(m.toString()).resolve(fileName(ticker) + ".json.gz");
    }

    /** The same names as the download's Store.fileName. */
    static String fileName(String ticker) {
        StringBuilder sb = new StringBuilder();
        for (char c : ticker.toCharArray()) {
            if (c >= 'a' && c <= 'z') sb.append('_').append(c);
            else if (c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '.' && !sb.isEmpty()) sb.append(c);
            else sb.append('%').append(String.format("%04X", (int) c));
        }
        return sb.toString();
    }

    private static void rows(Path f, Consumer<JsonNode> each) throws IOException {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(f)), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) JSON.readTree(line).path("results").forEach(each);
        }
    }

    public List<LocalDate> tables() throws IOException {
        Path d = root.resolve("grouped");
        if (!Files.isDirectory(d)) return List.of();
        try (Stream<Path> s = Files.list(d)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.matches("\\d{4}-\\d\\d-\\d\\d\\.json\\.gz")).map(n -> LocalDate.parse(n.substring(0, 10))).sorted().toList();
        }
    }

    public List<DayRow> table(LocalDate day) throws IOException {
        List<DayRow> out = new ArrayList<>();
        rows(root.resolve("grouped").resolve(day + ".json.gz"), r -> out.add(new DayRow(r.path("T").asText(), r.path("o").decimalValue(), r.path("h").decimalValue(),
                r.path("c").decimalValue(), r.path("v").decimalValue())));
        return out;
    }

    public Map<String, List<Split>> splits() throws IOException {
        Map<String, List<Split>> out = new HashMap<>();
        Path d = root.resolve("splits");
        if (!Files.isDirectory(d)) return out;
        List<Path> files;
        try (Stream<Path> s = Files.list(d)) {
            files = s.filter(p -> p.toString().endsWith(".json.gz")).sorted().toList();
        }
        for (Path f : files) {
            rows(f, r -> out.computeIfAbsent(r.path("ticker").asText(), k -> new ArrayList<>()).add(new Split(r.path("ticker").asText(),
                    LocalDate.parse(r.path("execution_date").asText()), r.path("split_from").decimalValue(), r.path("split_to").decimalValue())));
        }
        return out;
    }

    public boolean hasSplits(YearMonth m) {
        return Files.exists(root.resolve("splits").resolve(m + ".json.gz"));
    }

    private static Listing listing(JsonNode r) {
        String x = r.path("primary_exchange").asText("");
        return new Listing(r.path("type").asText(""), EXCHANGES.getOrDefault(x, x), r.path("cik").asText(""));
    }

    /** Null: the month's list isn't there. */
    public Map<String, Listing> list(YearMonth m) throws IOException {
        Path f = root.resolve("tickers").resolve(m + ".json.gz");
        if (!Files.exists(f)) return null;
        Map<String, Listing> out = new HashMap<>();
        rows(f, r -> out.put(r.path("ticker").asText(), listing(r)));
        return out;
    }

    /** Type and exchange on the exact day. Null: not asked yet. Massive knowing nothing gives an empty listing. */
    public Listing details(LocalDate day, String ticker) throws IOException {
        Path f = root.resolve("details").resolve(day.toString()).resolve(fileName(ticker) + ".json.gz");
        if (!Files.exists(f)) return null;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(f)), StandardCharsets.UTF_8))) {
            return listing(JSON.readTree(r.readLine()).path("results"));
        }
    }

    /** Null: not asked yet. Empty: the SEC has none in this form. */
    public List<Filing> filings(String cik) throws IOException {
        Path f = root.resolve("sec").resolve(cik + ".json.gz");
        if (!Files.exists(f)) return null;
        List<Filing> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(f)), StandardCharsets.UTF_8))) {
            JSON.readTree(r.readLine()).path("units").path("shares").forEach(x ->
                    out.add(new Filing(LocalDate.parse(x.path("end").asText()), LocalDate.parse(x.path("filed").asText()), x.path("val").decimalValue())));
        }
        return out;
    }

    /** Ordinary shares on the list of delisted stocks. Null: not asked yet. */
    public List<String> delistedShares() throws IOException {
        Path f = root.resolve("tickers").resolve("delisted.json.gz");
        if (!Files.exists(f)) return null;
        List<String> out = new ArrayList<>();
        rows(f, r -> {
            if (Sizes.ORDINARY.contains(r.path("type").asText())) out.add(r.path("ticker").asText());
        });
        return out;
    }

    public boolean hasMinutes(YearMonth m, String ticker) {
        return Files.exists(minutesFile(m, ticker));
    }

    /** A month of one stock, by day, from 04:00 to 20:00 New York. Night minutes are left out, whatever the year. */
    public Map<LocalDate, List<Candle>> minutes(YearMonth m, String ticker) throws IOException {
        Map<LocalDate, List<Candle>> out = new TreeMap<>();
        if (!hasMinutes(m, ticker)) return out;
        rows(minutesFile(m, ticker), r -> {
            Instant at = Instant.ofEpochMilli(r.path("t").asLong());
            var ny = at.atZone(NY);
            if (!day(ny.toLocalTime())) return;
            out.computeIfAbsent(ny.toLocalDate(), k -> new ArrayList<>()).add(new Candle(at, r.path("o").decimalValue(), r.path("h").decimalValue(), r.path("l").decimalValue(),
                    r.path("c").decimalValue(), r.path("v").decimalValue().setScale(0, RoundingMode.HALF_UP).longValue()));
        });
        return out;
    }

    static boolean day(LocalTime t) {
        return !t.isBefore(LocalTime.of(4, 0)) && t.isBefore(LocalTime.of(20, 0));
    }
}
