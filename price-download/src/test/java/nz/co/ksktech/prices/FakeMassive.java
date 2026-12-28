package nz.co.ksktech.prices;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;

/** Made-up prices only, on this machine only. Its clock moves when the program waits. */
final class FakeMassive implements AutoCloseable {

    static final String KEY = "TESTKEY_0123456789abcdef";
    final WireMockServer http = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    final List<Instant> sentAt = new ArrayList<>();
    final List<Duration> waits = new ArrayList<>();
    Instant now;

    FakeMassive(String today) {
        now = LocalDate.parse(today).atTime(12, 0).atZone(Market.NY).toInstant();
        http.start();
        http.addMockServiceRequestListener((rq, rs) -> {
            synchronized (sentAt) {
                sentAt.add(now);
            }
        });
    }

    final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId z) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };

    Gate gate(Path folder) {
        return new Gate(folder.resolve("last-request.txt"), clock, d -> {
            waits.add(d);
            now = now.plus(d);
        });
    }

    Download download(Path folder) throws IOException {
        Gate gate = gate(folder);
        return new Download(new Store(folder), new Massive(URI.create(http.baseUrl()), KEY, gate, Duration.ofSeconds(5)), gate, clock);
    }

    List<LoggedRequest> asked(String pathPart) {
        return http.findAll(getRequestedFor(urlMatching(".*" + pathPart + ".*")));
    }

    int asked() {
        return http.getAllServeEvents().size();
    }

    static ObjectNode answer(boolean price) {
        ObjectNode n = Massive.JSON.createObjectNode().put("status", "OK").put("request_id", "x");
        if (price) n.put("adjusted", false).put("resultsCount", 0);
        n.putArray("results");
        return n;
    }

    void give(String pathRegex, ObjectNode body) {
        http.stubFor(give(pathRegex).willReturn(okJson(body.toString())));
    }

    static MappingBuilder give(String pathRegex) {
        return get(urlPathMatching(pathRegex));
    }

    /** A day with 1,000 dull stocks and the given ones: "NAME high close volume". */
    static ObjectNode day(LocalDate day, String... stocks) {
        ObjectNode n = answer(true);
        ArrayNode r = n.withArray("results");
        for (int k = 0; k < Job.LEAST_STOCKS_A_DAY; k++) stock(r, day, "DULL" + k, 10.1, 10, 1000);
        for (String s : stocks) {
            String[] f = s.split(" ");
            stock(r, day, f[0], Double.parseDouble(f[1]), Double.parseDouble(f[2]), Double.parseDouble(f[3]));
        }
        return n.put("resultsCount", r.size());
    }

    private static void stock(ArrayNode r, LocalDate day, String name, double high, double close, double volume) {
        r.addObject().put("T", name).put("o", close).put("h", high).put("l", close / 2).put("c", close).put("v", volume).put("t", Market.ms(day, LocalTime.of(16, 0)));
    }

    static ObjectNode list(String... nameAndType) {
        ObjectNode n = answer(false);
        for (int k = 0; k < Job.LEAST_STOCKS_A_DAY; k++) n.withArray("results").addObject().put("ticker", "DULL" + k).put("type", "CS");
        for (String s : nameAndType) {
            String[] f = s.split(" ");
            ObjectNode o = n.withArray("results").addObject().put("ticker", f[0]);
            if (f.length > 1) o.put("type", f[1]);
        }
        return n;
    }

    static ObjectNode minutes(String ticker, List<LocalDate> days) {
        ObjectNode n = answer(true).put("ticker", ticker);
        for (LocalDate d : days) minute(n, Market.ms(d, LocalTime.of(9, 30)));
        return n;
    }

    static ObjectNode minute(ObjectNode n, long at) {
        n.withArray("results").addObject().put("t", at).put("o", 5).put("h", 5.2).put("l", 4.9).put("c", 5.1).put("v", 1000.5);
        return n.put("resultsCount", n.path("results").size());
    }

    /** Every trading day answers, with nothing special; lists and splits too. */
    void quiet(YearMonth first, LocalDate last) {
        for (LocalDate d : Market.days(Market.dayBefore(first.atDay(1)), last)) give("/v2/aggs/grouped/.*/" + d, day(d));
        give("/stocks/v1/splits", answer(false));
        give("/v3/reference/tickers", list());
    }

    @Override
    public void close() {
        http.stop();
    }
}
