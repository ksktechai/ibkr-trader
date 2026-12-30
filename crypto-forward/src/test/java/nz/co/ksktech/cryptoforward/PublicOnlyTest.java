package nz.co.ksktech.cryptoforward;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** No order can leave this program, and the public answers are read exactly. */
class PublicOnlyTest {
    @TempDir Path dir;
    HttpServer server;
    final List<String> asked = new ArrayList<>();
    final Map<String, String> answers = new HashMap<>();
    int status = 200;
    String age, location;
    PublicMarket market;

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            asked.add(x.getRequestMethod() + " " + x.getRequestURI() + " " + x.getRequestHeaders().keySet());
            byte[] b = answers.getOrDefault(x.getRequestURI().getPath(), "{}").getBytes(StandardCharsets.UTF_8);
            if (age != null) x.getResponseHeaders().add("Age", age);
            if (location != null) x.getResponseHeaders().add("Location", location);
            x.sendResponseHeaders(status, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        String here = "http://127.0.0.1:" + server.getAddress().getPort();
        market = new PublicMarket(new PublicHttp(dir, Clock.systemUTC(), Map.of(PublicHttp.KRAKEN, here, PublicHttp.BINANCE, here), Duration.ZERO));
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void orderAddressesAreRefusedBeforeAnythingIsSent() {
        PublicHttp http = new PublicHttp(dir, Clock.systemUTC());
        for (String[] a : List.of(new String[]{PublicHttp.KRAKEN, "/0/private/AddOrder"}, new String[]{PublicHttp.KRAKEN, "/0/private/AddOrderBatch"}, new String[]{PublicHttp.KRAKEN, "/0/private/CancelOrder"},
                new String[]{PublicHttp.KRAKEN, "/0/private/Withdraw"}, new String[]{PublicHttp.KRAKEN, "/0/private/Balance"}, new String[]{PublicHttp.KRAKEN, "/0/public/../private/AddOrder"},
                new String[]{PublicHttp.BINANCE, "/api/v3/order"}, new String[]{PublicHttp.BINANCE, "/api/v3/order/test"}, new String[]{PublicHttp.BINANCE, "/api/v3/orderList/opoco"}, new String[]{PublicHttp.BINANCE, "/api/v3/account"},
                new String[]{"https://api.binance.com", "/api/v3/depth"}, new String[]{"https://openapi.tigerfintech.com", "/gateway"}, new String[]{"http://ib-gateway:4004", "/"}))
            assertThatThrownBy(() -> http.get(a[0], a[1], "x=1")).as(a[0] + a[1]).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> http.get(PublicHttp.KRAKEN, "/0/public/OHLC", "pair=XBTUSD#/../../private")).isInstanceOf(SecurityException.class);
        assertThat(PublicHttp.ALLOWED.values().stream().mapToInt(java.util.Set::size).sum()).isEqualTo(6);
        assertThat(PublicHttp.ALLOWED.toString()).doesNotContain("private").doesNotContain("order");
    }

    /** One connection in the whole program, only GET, no key, no secret, no bot and no message sender. */
    @Test void theSourceHasNoOtherWayOut() throws IOException {
        try (Stream<Path> s = Files.walk(Path.of("src/main/java"))) {
            Map<String, String> files = s.filter(p -> p.toString().endsWith(".java")).collect(Collectors.toMap(p -> p.getFileName().toString(), p -> { try { return Files.readString(p); } catch (IOException e) { throw new java.io.UncheckedIOException(e); } }));
            files.forEach((name, code) -> {
                if (!name.equals("PublicHttp.java")) assertThat(code).as(name).doesNotContain("java.net", "HttpClient", "Socket", "URI.create", "ProcessBuilder", "Runtime.getRuntime");
                assertThat(code).as(name).doesNotContain(".POST(", ".PUT(", ".DELETE(", ".method(", ".header(", "API-Key", "API-Sign", "X-MBX", "signature", "secrets/", "sendMessage", "api.telegram", "tigerbrokers", "com.ib.");
            });
            assertThat(files.get("PublicHttp.java").split("client\\.send\\(", -1)).hasSize(2);
            assertThat(String.join("", files.values()).split("getenv", -1)).hasSize(2);   // only the approval
        }
        String compose = Files.readString(Path.of("docker-compose.yml"));
        assertThat(compose).doesNotContain("secrets:", "env_file", "docker.sock", "ibkr-trader", "tiger", "trader-data", "ports:");
    }

    @Test void itDoesNotStartWithoutApproval() { assertThatThrownBy(() -> Main.run(dir.resolve("x"), false)).hasMessageContaining("approval"); assertThat(dir.resolve("x")).doesNotExist(); }

    @Test void krakenCandlesWithTheirNumberOfTrades() throws IOException {
        answers.put("/0/public/OHLC", """
                {"error":[],"result":{"XXBTZUSD":[[1798761600,"100.1","102","99","101.5","100","3.2",40],[1798765200,"101.5","101.5","101.5","101.5","0","0",0]],"last":1798761600}}""");
        var c = market.candles(Settings.Venue.KRAKEN, "BTC", Market.Size.HOUR, Instant.ofEpochSecond(1798761600));
        assertThat(c.candles()).containsExactly(new Market.Candle(1798761600, 100.1, 101.5, 40), new Market.Candle(1798765200, 101.5, 101.5, 0));
        assertThat(asked.getFirst()).startsWith("GET /0/public/OHLC?pair=XBTUSD&interval=60&since=1798761599 ").doesNotContainIgnoringCase("key").doesNotContainIgnoringCase("auth");
        assertThat(Files.readString(dir.resolve(c.raw()))).contains("XXBTZUSD");
        assertThat(Files.readString(dir.resolve(c.raw().replace(".json", ".times.txt")))).contains("asked ", "answered ", "status 200", "date ", "age ");
    }

    /** A full disk is not a market that didn't answer: it must stop the program. */
    @Test void aDiskThatCannotBeWrittenIsNotMarketTrouble() throws IOException {
        answers.put("/0/public/OHLC", "{\"error\":[],\"result\":{\"X\":[]}}");
        LocalFile.block(dir);
        assertThatThrownBy(() -> market.candles(Settings.Venue.KRAKEN, "BTC", Market.Size.HOUR, Instant.ofEpochSecond(1798761600))).isInstanceOf(java.io.UncheckedIOException.class).hasMessageContaining("can't be saved");
    }

    private static final class LocalFile {
        static void block(Path folder) throws IOException { Files.writeString(folder.resolve(java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString()), "a file where a folder is needed"); }
    }

    @Test void binanceCandlesInMilliseconds() throws IOException {
        answers.put("/api/v3/klines", """
                [[1798761600000,"100.1","102","99","101.5","3.2",1798847999999,"320",77,"1","100","0"]]""");
        assertThat(market.candles(Settings.Venue.BINANCE, "ETH", Market.Size.DAY, Instant.ofEpochSecond(1798761600)).candles()).containsExactly(new Market.Candle(1798761600, 100.1, 101.5, 77));
        assertThat(asked.getFirst()).startsWith("GET /api/v3/klines?symbol=ETHUSDT&interval=1d&startTime=1798761600000&limit=1000 ");
    }

    @Test void quotesFromBothMarkets() throws IOException {
        long now = Instant.now().getEpochSecond();
        answers.put("/0/public/Depth", "{\"error\":[],\"result\":{\"XETHZUSD\":{\"asks\":[[\"2001.5\",\"3\"," + (now - 500) + "],[\"2002\",\"1\"," + (now - 4) + "]],\"bids\":[[\"2000.5\",\"7\"," + (now - 9) + "]]}}}");
        var q = market.quote(Settings.Venue.KRAKEN, "ETH");
        assertThat(List.of(q.bid(), q.bidSize(), q.ask(), q.askSize())).containsExactly(2000.5, 7.0, 2001.5, 3.0);
        assertThat(q.newest()).isEqualTo(Instant.ofEpochSecond(now - 4));
        assertThat(Engine.problem(q, Instant.EPOCH, Instant.MAX)).isNull();
        answers.put("/api/v3/depth", "{\"lastUpdateId\":1,\"bids\":[],\"asks\":[[\"5\",\"6\"]]}");
        var b = market.quote(Settings.Venue.BINANCE, "BTC");
        assertThat(b.bid()).isNull();
        assertThat(Engine.problem(b, Instant.EPOCH, Instant.MAX)).contains("one side");
        age = "7";
        assertThat(Engine.problem(market.quote(Settings.Venue.KRAKEN, "ETH"), Instant.EPOCH, Instant.MAX)).contains("cache");
    }

    @Test void orderLimits() throws IOException {
        answers.put("/0/public/AssetPairs", "{\"error\":[],\"result\":{\"XXBTZUSD\":{\"lot_decimals\":8,\"ordermin\":\"0.00006\",\"costmin\":\"0.5\",\"status\":\"online\",\"fees\":[]}}}");
        assertThat(market.limits(Settings.Venue.KRAKEN, "BTC")).extracting(Market.Limits::open, Market.Limits::coinStep, Market.Limits::minCoins, Market.Limits::minValue).containsExactly(true, "0.00000001", 0.00006, 0.5);
        answers.put("/api/v3/exchangeInfo", "{\"symbols\":[{\"status\":\"HALT\",\"filters\":[{\"filterType\":\"LOT_SIZE\",\"minQty\":\"0.00001000\",\"stepSize\":\"0.00001000\"},{\"filterType\":\"NOTIONAL\",\"minNotional\":\"5.00000000\"}]}]}");
        assertThat(market.limits(Settings.Venue.BINANCE, "BTC")).extracting(Market.Limits::open, Market.Limits::coinStep, Market.Limits::minCoins, Market.Limits::minValue).containsExactly(false, "0.00001", 0.00001, 5.0);
    }

    @Test void wrongAnswersAreErrorsAndRedirectsAreNotFollowed() {
        answers.put("/0/public/Depth", "{\"error\":[\"EGeneral:Too many requests\"]}");
        assertThatThrownBy(() -> market.quote(Settings.Venue.KRAKEN, "BTC")).isInstanceOf(IOException.class).hasMessageContaining("Too many requests");
        for (String bad : List.of("<html>", "{}", "{\"error\":[],\"result\":{}}", "{\"error\":[],\"result\":{\"X\":{\"asks\":[[\"abc\",\"1\",1]],\"bids\":[[\"1\",\"1\",1]]}}}")) {
            answers.put("/0/public/Depth", bad);
            assertThatThrownBy(() -> market.quote(Settings.Venue.KRAKEN, "BTC")).as(bad).isInstanceOf(IOException.class);
        }
        status = 302;
        location = "http://127.0.0.1:" + server.getAddress().getPort() + "/0/private/AddOrder";
        asked.clear();
        assertThatThrownBy(() -> market.quote(Settings.Venue.KRAKEN, "BTC")).isInstanceOf(IOException.class).hasMessageContaining("302");
        assertThat(asked).hasSize(1);
    }

    @Test void messagesAreOnlyPreviews() throws IOException {
        Messages m = new Messages(dir.resolve("m"));
        m.event(Event.of("2027-01-01T00:00:00Z", "ALERT", new String[]{"a"}, "text", "something"));
        assertThat(Files.readString(dir.resolve("m/alerts.txt"))).startsWith("PREVIEW, NOT SENT").contains("something");
    }
}
