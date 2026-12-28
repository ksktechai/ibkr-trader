package nz.co.ksktech.prices;

import com.github.tomakehurst.wiremock.http.Fault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.*;

/** One request: where the key goes, how fast we ask, and that nothing is repeated behind our back. */
class MassiveTest {

    @TempDir
    Path dir;
    private FakeMassive ib;
    private Massive massive;

    @BeforeEach
    void setUp() {
        ib = new FakeMassive("2026-12-28");
        massive = new Massive(URI.create(ib.http.baseUrl()), FakeMassive.KEY, ib.gate(dir), Duration.ofSeconds(2));
    }

    @AfterEach
    void tearDown() {
        ib.close();
    }

    @Test
    void theKeyIsInTheHeaderOnly() throws Exception {
        ib.give("/a", FakeMassive.answer(false));
        massive.get("/a?x=1");
        var rq = ib.asked("/a").getFirst();
        assertThat(rq.getHeader("Authorization")).isEqualTo("Bearer " + FakeMassive.KEY);
        assertThat(rq.getUrl()).isEqualTo("/a?x=1");
    }

    @Test
    void theKeyNeverGoesToAnotherSiteOrIntoAnAddress() {
        assertThatThrownBy(() -> massive.get("https://example.com/next?cursor=1")).hasMessageContaining("another site");
        assertThatThrownBy(() -> massive.get("https://" + URI.create(ib.http.baseUrl()).getAuthority() + "/a")).hasMessageContaining("another site");
        assertThatThrownBy(() -> massive.get("http://localhost:1/a")).hasMessageContaining("another site");
        assertThatThrownBy(() -> massive.get("/a?apiKey=abc")).hasMessageContaining("holds a key");
        assertThat(ib.asked()).isZero();
    }

    @Test
    void aRedirectIsNotFollowed() {
        ib.http.stubFor(get("/a").willReturn(temporaryRedirect(ib.http.baseUrl() + "/b")));
        assertThatThrownBy(() -> massive.get("/a")).hasMessageContaining("302");
        assertThat(ib.asked("/b")).isEmpty();
    }

    @Test
    void neitherTheLogNorAnErrorShowsTheKey() {
        ib.http.stubFor(get("/a").willReturn(status(401).withBody("{\"error\":\"Unknown API Key " + FakeMassive.KEY + "\"}")));
        PrintStream old = System.out;
        var out = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out));
        try {
            assertThatThrownBy(() -> massive.get("/a")).isInstanceOf(Massive.Refused.class).hasMessageContaining("Unknown API Key").hasMessageNotContaining(FakeMassive.KEY);
        } finally {
            System.setOut(old);
        }
        assertThat(out.toString()).contains(">>> [1] GET /a", "<<< [1] 401").doesNotContain(FakeMassive.KEY);
    }

    @Test
    void neverMoreThanFiveInAnySixtySeconds() throws Exception {
        ib.give("/a", FakeMassive.answer(false));
        for (int k = 0; k < 12; k++) massive.get("/a");
        for (int k = 5; k < 12; k++) assertThat(Duration.between(ib.sentAt.get(k - 5), ib.sentAt.get(k))).isGreaterThan(Duration.ofSeconds(60));
        for (int k = 1; k < 12; k++) assertThat(Duration.between(ib.sentAt.get(k - 1), ib.sentAt.get(k))).isGreaterThanOrEqualTo(Gate.GAP);
    }

    @Test
    void aRestartOrAClockSetBackCausesNoBurst() throws Exception {
        ib.give("/a", FakeMassive.answer(false));
        massive.get("/a");
        ib.now = ib.now.plusSeconds(3);
        new Massive(URI.create(ib.http.baseUrl()), FakeMassive.KEY, ib.gate(dir), Duration.ofSeconds(2)).get("/a");
        assertThat(ib.waits).containsExactly(Duration.ofSeconds(10));
        ib.now = ib.now.minusSeconds(3600);
        massive.get("/a");
        assertThat(ib.waits.getLast()).isEqualTo(Gate.GAP);
        Files.writeString(dir.resolve("last-request.txt"), "broken");
        massive.get("/a");
        assertThat(ib.waits.getLast()).isEqualTo(Gate.GAP);
    }

    /** Also a request that fails has gone out, so it counts. */
    @Test
    void aFailedRequestCountsToo() throws Exception {
        ib.http.stubFor(get("/a").willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));
        assertThatThrownBy(() -> massive.get("/a")).isInstanceOf(Massive.Failed.class);
        assertThatThrownBy(() -> massive.get("/a")).isInstanceOf(Massive.Failed.class);
        assertThat(ib.waits).containsExactly(Gate.GAP);
    }

    /** Java's own HTTP client may repeat a GET by itself; that would break the limit without anybody seeing it. */
    @Test
    void aDroppedConnectionIsNotRepeatedByJava() throws Exception {
        AtomicInteger connections = new AtomicInteger();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        try (var s = server.accept()) {
                            connections.incrementAndGet();
                            s.getInputStream().read(new byte[4096]);
                        }
                    }
                } catch (java.io.IOException e) {
                    // closed: the test is over
                }
            });
            t.start();
            var m = new Massive(URI.create("http://localhost:" + server.getLocalPort()), FakeMassive.KEY, ib.gate(dir), Duration.ofSeconds(2));
            for (int k = 1; k <= 3; k++) {
                assertThatThrownBy(() -> m.get("/a")).isInstanceOf(Massive.Failed.class);
                Thread.sleep(300);
                assertThat(connections.get()).isEqualTo(k);
            }
        }
    }

    @Test
    void theWaitIsAsLongAsMassiveSays() {
        assertThat(Massive.retryAfter("90")).isEqualTo(Duration.ofSeconds(90));
        assertThat(Massive.retryAfter("1")).isEqualTo(Gate.GAP);
        assertThat(Massive.retryAfter("")).isEqualTo(Duration.ofSeconds(60));
        assertThat(Massive.retryAfter("Mon, 28 Dec")).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void noNetworkIsNotAFailedQuestion() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        var m = new Massive(URI.create("http://localhost:" + port), FakeMassive.KEY, ib.gate(dir), Duration.ofSeconds(2));
        assertThatThrownBy(() -> m.get("/a")).isInstanceOf(Massive.Offline.class);
    }
}
