package nz.co.ksktech.tiger;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Daily option-chain snapshots from Tiger Brokers, read-only. Settings come from the environment; the private key
 * and Telegram token are read from files and never printed.
 *
 * <pre>
 * TIGER_CONFIG_FILE: the tiger_openapi_config.properties file from Tiger's developer page (Demo account), or else
 * TIGER_ID, TIGER_LICENSE, TIGER_ACCOUNT (paper account) and TIGER_PRIVATE_KEY_FILE
 * TIGER_SYMBOLS=SPY,QQQ,...  TIGER_MAX_DAYS=45  TIGER_STRIKE_RANGE=0.10  TIGER_SNAPSHOT_TIME=15:30 (New York)
 * TIGER_SAMEDAY_SYMBOLS=SPY,QQQ,IWM  TIGER_SAMEDAY_TIMES=10:30,11:00,13:00,15:00 (New York; options expiring
 * today only, to DATE/intraday/; blank TIMES turns it off)
 * TIGER_DATA_DIR=/app/data/options  CHECK_ONLY=true (connection check, then exit)
 * TELEGRAM_TOKEN_FILE, TELEGRAM_CHAT_ID (optional)
 * </pre>
 */
public final class Main {

    private static final ZoneId NY = ZoneId.of("America/New_York");

    public static void main(String[] args) throws Exception {
        long pace = Long.parseLong(env("TIGER_PACE_MILLIS", "1500"));
        Path configFile = Path.of(env("TIGER_CONFIG_FILE", "/run/keys/tiger_openapi_config.properties"));
        TigerSource source;
        if (Files.isRegularFile(configFile)) {
            // The downloaded file is mounted read-only; the SDK may write a token next to it, so work on a copy.
            Path dir = Path.of(env("TIGER_WORK_DIR", "/tmp/tiger-config"));
            copyConfig(configFile, dir);
            source = new TigerSource(dir, NY, pace);
            log("Tiger settings from " + configFile.getFileName());
        } else {
            String key = readKey(Path.of(env("TIGER_PRIVATE_KEY_FILE", "/run/keys/tiger_private_key.pem")));
            source = new TigerSource(required("TIGER_ID"), env("TIGER_LICENSE", "TBNZ"), required("TIGER_ACCOUNT"),
                    key, NY, pace);
        }
        List<String> symbols = Arrays.stream(env("TIGER_SYMBOLS", "SPY,QQQ,IWM,NVDA,TSLA,AAPL,MU,AMD,AMZN,MSFT,INTC,SOXL,NBIS").split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
        ChainSelection selection = new ChainSelection(Integer.parseInt(env("TIGER_MAX_DAYS", "45")),
                Double.parseDouble(env("TIGER_STRIKE_RANGE", "0.10")));
        Consumer<String> notifier = telegram();

        if (Boolean.parseBoolean(env("CHECK_ONLY", "false"))) {
            check(source, symbols, selection);
            return;
        }
        Collector collector = new Collector(source, new SnapshotWriter(Path.of(env("TIGER_DATA_DIR", "/app/data/options")), NY),
                selection, NY, notifier);
        LocalTime dailyTime = LocalTime.parse(env("TIGER_SNAPSHOT_TIME", "15:30"));
        Schedule schedule = new Schedule(dailyTime, NY,
                EarlyClose.CLOSE.minusMinutes(30));   // half days: 12:30, still half an hour before the close
        List<String> sameDaySymbols = Arrays.stream(env("TIGER_SAMEDAY_SYMBOLS", "SPY,QQQ,IWM").split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
        String timesEnv = System.getenv("TIGER_SAMEDAY_TIMES");
        List<LocalTime> sameDay = Arrays.stream((timesEnv == null ? "10:30,11:00,13:00,15:00" : timesEnv).split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).map(LocalTime::parse).toList();
        Collector sameDayCollector = new Collector(source,
                new SnapshotWriter(Path.of(env("TIGER_DATA_DIR", "/app/data/options")), NY),
                new ChainSelection(0, 0.05), NY, notifier);
        log("tiger-collector started (read-only). Symbols " + symbols + ", next snapshot " + schedule.next(Instant.now())
                + "; same-day snapshots of " + sameDaySymbols + " at " + (timesEnv == null ? "10:30,11:00,13:00,15:00" : timesEnv));
        notifier.accept("Tiger options collector started (read-only): " + String.join(", ", symbols)
                + (sameDay.isEmpty() ? "" : "; same-day chains of " + String.join(", ", sameDaySymbols) + " during the day"));
        SnapshotLoop loop = new SnapshotLoop(Path.of(env("TIGER_DATA_DIR", "/app/data/options")).resolveSibling("snapshots"), Instant::now, Thread::sleep, NY,
                dailyTime, sameDay, symbols, sameDaySymbols, (open, planned, now, done) -> {
                    try {
                        source.grabQuotePermission();
                    } catch (RuntimeException e) {
                        log("quote permission: " + e.getMessage());
                    }
                    for (Collector.Result r : collector.run(open, now, done)) {
                        log(r.symbol() + ": " + r.outcome() + " (" + r.options() + " options, " + r.expiries() + " expiries)");
                    }
                }, (open, planned, now, done) -> {
                    for (Collector.Result r : sameDayCollector.runSameDay(open, planned, now, done)) {
                        log("same-day " + r.symbol() + ": " + r.outcome() + " (" + r.options() + " options)");
                    }
                }, new SnapshotWriter(Path.of(env("TIGER_DATA_DIR", "/app/data/options")), NY)::has, notifier, Main::log);
        loop.writePlan();
        while (true) loop.round();
    }

    /** Read-only connection check: permissions, one price, expiries and one chain. Never touches orders. */
    static void check(TigerSource source, List<String> symbols, ChainSelection selection) {
        try {
            source.grabQuotePermission();
            log("[check] quote permissions: " + source.quotePermissions());
            String s = symbols.getFirst();
            OptionSource.Spot spot = source.spot(s);
            log("[check] " + s + " last " + spot.price() + (spot.delayed() ? " (delayed quote: no Nasdaq Basic, fine)" : "")
                    + " at " + (spot.time() == null ? "?" : spot.time().atZone(NY)));
            var expiries = selection.expiries(source.expirations(s), Instant.now().atZone(NY).toLocalDate());
            log("[check] " + s + " expiries within " + selection.maxDays() + " days: " + expiries);
            if (!expiries.isEmpty()) {
                var chain = source.chain(s, List.of(expiries.getFirst()));
                var near = selection.strikes(chain, spot.price());
                log("[check] " + s + " " + expiries.getFirst() + ": " + chain.size() + " options, " + near.size()
                        + " near the money" + (near.isEmpty() ? "" : ", e.g. " + near.getFirst()));
            }
            log("[check] CHECK OK");
        } catch (RuntimeException e) {
            log("[check] FAILED: " + e.getMessage());
            System.exit(1);
        }
    }

    /** Copies the downloaded configuration file into a writable folder under the name the SDK looks for. */
    static Path copyConfig(Path file, Path dir) throws IOException {
        Files.createDirectories(dir);
        Path target = dir.resolve("tiger_openapi_config.properties");
        Files.copy(file, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.setPosixFilePermissions(target, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // not a POSIX file system
        }
        return target;
    }

    /** The key file's body without PEM header and footer lines, as Tiger's SDK expects. */
    static String readKey(Path file) throws IOException {
        if (!Files.exists(file)) {
            throw new IllegalStateException("Tiger private key not found at " + file
                    + ": save it as secrets/tiger_private_key.pem (see docs/TIGER.md)");
        }
        StringBuilder sb = new StringBuilder();
        for (String line : Files.readAllLines(file)) {
            if (!line.startsWith("-----")) sb.append(line.trim());
        }
        if (sb.isEmpty()) throw new IllegalStateException("private key file is empty: " + file);
        return sb.toString();
    }

    private static Consumer<String> telegram() {
        String chat = System.getenv("TELEGRAM_CHAT_ID");
        String tokenFile = System.getenv("TELEGRAM_TOKEN_FILE");
        if (chat == null || chat.isBlank() || tokenFile == null || !Files.exists(Path.of(tokenFile))) return Main::log;
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        return text -> {
            log(text);
            try {
                String token = Files.readString(Path.of(tokenFile)).trim();
                String body = "chat_id=" + URLEncoder.encode(chat, StandardCharsets.UTF_8)
                        + "&text=" + URLEncoder.encode(text, StandardCharsets.UTF_8);
                HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + token + "/sendMessage"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .timeout(Duration.ofSeconds(15)).POST(HttpRequest.BodyPublishers.ofString(body)).build();
                HttpResponse<Void> r = http.send(req, HttpResponse.BodyHandlers.discarding());
                if (r.statusCode() != 200) log("telegram sendMessage HTTP " + r.statusCode());
            } catch (IOException e) {
                log("telegram: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v.trim();
    }

    private static String required(String name) {
        String v = System.getenv(name);
        if (v == null || v.isBlank()) throw new IllegalStateException(name + " is not set (see docs/TIGER.md)");
        return v.trim();
    }

    private static void log(String s) {
        System.out.println(Instant.now().atZone(NY).toLocalDateTime().withNano(0) + " " + s);
    }
}
