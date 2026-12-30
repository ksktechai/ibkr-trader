package nz.co.ksktech.cryptoforward;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Set;

/**
 * The only place that opens a connection. It can send GET to six public price addresses and nothing else: no other address, no other
 * method, no redirect, no header of ours. Every answer is saved before it is used.
 */
public final class PublicHttp {

    static final String KRAKEN = "https://api.kraken.com", BINANCE = "https://data-api.binance.vision";

    static final Map<String, Set<String>> ALLOWED = Map.of(
            KRAKEN, Set.of("/0/public/OHLC", "/0/public/Depth", "/0/public/AssetPairs"),
            BINANCE, Set.of("/api/v3/klines", "/api/v3/depth", "/api/v3/exchangeInfo"));

    public record Reply(byte[] body, Instant asked, Instant answered, Instant serverTime, boolean fromCache, String raw) {}

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Settings.TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
    private final Map<String, String> address;
    private final Path rawFolder;
    private final Clock clock;
    private final Duration gap;
    private Instant last = Instant.EPOCH;

    public PublicHttp(Path rawFolder, Clock clock) { this(rawFolder, clock, Map.of(KRAKEN, KRAKEN, BINANCE, BINANCE), Duration.ofMillis(1100)); }

    /** For tests: the same checks, but answered by a pretend market on this computer. */
    PublicHttp(Path rawFolder, Clock clock, Map<String, String> address, Duration gap) {
        this.rawFolder = rawFolder;
        this.clock = clock;
        this.address = address;
        this.gap = gap;
    }

    static void check(String host, String path, String query) {
        if (!ALLOWED.getOrDefault(host, Set.of()).contains(path)) throw new SecurityException("not a public price address: " + host + path);
        if (!query.matches("[A-Za-z0-9=&]*")) throw new SecurityException("unexpected characters in the question");
    }

    public synchronized Reply get(String host, String path, String query) throws IOException {
        check(host, path, query);
        try {
            long wait = Duration.between(clock.instant(), last.plus(gap)).toMillis();   // Kraken allows about one question a second
            if (wait > 0) Thread.sleep(Math.min(wait, gap.toMillis()));
            HttpRequest request = HttpRequest.newBuilder(URI.create(address.get(host) + path + "?" + query)).timeout(Settings.TIMEOUT).GET().build();
            Instant asked = clock.instant();
            last = asked;
            HttpResponse<byte[]> r = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            Instant answered = clock.instant();
            if (r.statusCode() != 200) throw new IOException(host + path + " answered " + r.statusCode());
            String date = r.headers().firstValue("date").orElseThrow(() -> new IOException(host + path + ": no server time"));
            Instant server;
            try {
                server = ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            } catch (java.time.format.DateTimeParseException e) {
                throw new IOException(host + path + ": unreadable server time");
            }
            boolean cached = !r.headers().firstValue("age").orElse("0").trim().equals("0");
            return new Reply(r.body(), asked, answered, server, cached, save(host, path, query, asked, answered, r));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    /** A disk that can't be written stops the program: that is never a market that didn't answer. */
    private String save(String host, String path, String query, Instant asked, Instant answered, HttpResponse<byte[]> r) {
        byte[] body = r.body();
        String day = asked.atZone(ZoneOffset.UTC).toLocalDate().toString();
        String name = asked.toString().substring(11).replaceAll("[:.Z]", "") + "-" + (host.equals(KRAKEN) ? "kraken" : "binance") + path.substring(path.lastIndexOf('/')).replace('/', '-')
                + "-" + query.replaceAll("[^A-Za-z0-9]", "_") + "-" + Settings.sha256(body).substring(0, 12) + ".json";
        try {
            Files.createDirectories(rawFolder.resolve(day));
            Files.write(rawFolder.resolve(day).resolve(name), body);
            Files.writeString(rawFolder.resolve(day).resolve(name.replace(".json", ".times.txt")), "asked " + asked + "\nanswered " + answered + "\nstatus " + r.statusCode()
                    + "\ndate " + r.headers().firstValue("date").orElse("-") + "\nage " + r.headers().firstValue("age").orElse("-") + "\n");
        } catch (IOException e) {
            throw new UncheckedIOException("the answers can't be saved", e);
        }
        return day + "/" + name;
    }
}
