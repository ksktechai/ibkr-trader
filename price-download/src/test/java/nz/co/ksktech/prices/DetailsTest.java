package nz.co.ksktech.prices;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.*;

/** Step 6: what a stock was on the exact day, and how many shares its company had told the SEC about. */
class DetailsTest {

    private static final String CONTACT = "Test Person test@example.com";
    @TempDir
    Path dir;
    private FakeMassive massive, sec;

    @BeforeEach
    void setUp() throws Exception {
        massive = new FakeMassive("2027-01-05");
        sec = new FakeMassive("2027-01-05");
        Files.createDirectories(dir.resolve("wanted"));
        Files.writeString(dir.resolve("wanted/stocks.csv"), "2026-12-22,ABC\n2026-12-23,ABC\n2026-12-23,FUND\n2026-12-23,GONE\n");
        massive.give("/v3/reference/tickers", FakeMassive.list());
        for (String t : new String[]{"ABC", "FUND"}) massive.give("/v3/reference/tickers/" + t, details(t, t.equals("ABC") ? "CS" : "ETF", t.equals("ABC") ? "0000000042" : "0000000043"));
        massive.http.stubFor(get(urlPathEqualTo("/v3/reference/tickers/GONE")).willReturn(status(404).withBody("{\"status\":\"NOT_FOUND\"}")));
        sec.give("/api/xbrl/companyconcept/CIK0000000042/dei/EntityCommonStockSharesOutstanding.json", filing(42));
    }

    @AfterEach
    void tearDown() {
        massive.close();
        sec.close();
    }

    private static ObjectNode details(String t, String type, String cik) {
        ObjectNode n = Massive.JSON.createObjectNode().put("status", "OK");
        n.putObject("results").put("ticker", t).put("type", type).put("primary_exchange", "XNAS").put("cik", cik);
        return n;
    }

    private static ObjectNode filing(int cik) {
        ObjectNode n = Massive.JSON.createObjectNode().put("cik", cik);
        n.putObject("units").putArray("shares").addObject().put("end", "2026-10-31").put("filed", "2026-11-12").put("val", 12_000_000);
        return n;
    }

    private boolean run() throws Exception {
        Gate slow = new Gate(dir.resolve("last-request-sec.txt"), sec.clock, d -> {
            sec.waits.add(d);
            sec.now = sec.now.plus(d);
        }, Duration.ofMillis(500));
        return new Details(new Store(dir), massive.download(dir), Massive.sec(URI.create(sec.http.baseUrl()), CONTACT, slow, Duration.ofSeconds(5)), slow).run();
    }

    @Test
    void asksForWhatIsWantedOnce() throws Exception {
        assertThat(run()).isTrue();
        assertThat(massive.asked("ABC\\?date=2026-12-2")).hasSize(2);
        assertThat(massive.asked("active=false")).hasSize(1);
        assertThat(sec.asked()).isEqualTo(1);   // not for the fund, not for the unknown one
        assertThat(Store.load(dir.resolve("details/2026-12-23/GONE.json.gz")).getFirst().path("status").asText()).isEqualTo("NOT_FOUND");
        int m = massive.asked();
        assertThat(run()).isTrue();
        assertThat(massive.asked()).isEqualTo(m);
        assertThat(sec.asked()).isEqualTo(1);
    }

    /** Massive's key stays with Massive, the e-mail address with the SEC. */
    @Test
    void eachSiteGetsOnlyItsOwn() throws Exception {
        run();
        var s = sec.asked("CIK").getFirst();
        assertThat(s.getHeader("User-Agent")).isEqualTo(CONTACT);
        assertThat(s.containsHeader("Authorization")).isFalse();
        assertThat(massive.http.getAllServeEvents()).allSatisfy(e -> assertThat(e.getRequest().getHeader("User-Agent")).doesNotContain("example.com"));
    }

    /** An answer fetched before the wanted day may miss a filing published since. */
    @Test
    void anOldAnswerFromTheSecIsAskedAgain() throws Exception {
        run();
        Path f = dir.resolve("sec/0000000042.json.gz");
        Files.setLastModifiedTime(f, FileTime.from(Instant.parse("2026-12-23T18:00:00Z")));
        run();
        assertThat(sec.asked()).isEqualTo(2);
        Files.setLastModifiedTime(f, FileTime.from(Instant.parse("2026-12-24T18:00:00Z")));
        run();
        assertThat(sec.asked()).isEqualTo(2);
    }

    @Test
    void aCompanyWithoutFilingsIsAnAnswer() throws Exception {
        sec.http.stubFor(get(urlPathMatching("/api/.*")).willReturn(status(404).withBody("<xml/>")));
        assertThat(run()).isTrue();
        assertThat(Store.load(dir.resolve("sec/0000000042.json.gz")).getFirst().path("status").asText()).isEqualTo("NOT_FOUND");
    }

    @Test
    void wrongAnswersAreNotSaved() throws Exception {
        sec.give("/api/.*", filing(41));
        assertThat(run()).isFalse();
        assertThat(dir.resolve("sec/0000000042.json.gz")).doesNotExist();
        massive.give("/v3/reference/tickers/ABC", details("XYZ", "CS", "1"));
        Files.delete(dir.resolve("details/2026-12-22/ABC.json.gz"));
        assertThat(run()).isFalse();
        assertThat(dir.resolve("details/2026-12-22/ABC.json.gz")).doesNotExist();
    }

    @Test
    void nothingWantedNothingAsked() throws Exception {
        Files.delete(dir.resolve("wanted/stocks.csv"));
        assertThat(run()).isFalse();
        assertThat(massive.asked()).isZero();
        Files.writeString(dir.resolve("wanted/stocks.csv"), "../x\n");
        assertThatThrownBy(this::run).hasMessageContaining("date,stock");
    }

    @Test
    void theContactIsANameAndAnAddress() throws Exception {
        Path f = dir.resolve("c");
        assertThatThrownBy(() -> Main.contact(f)).hasMessageContaining("sec_contact.txt");
        Files.writeString(f, "nobody");
        assertThatThrownBy(() -> Main.contact(f)).hasMessageContaining("e-mail");
        Files.writeString(f, CONTACT + "\nX-Other: 1");
        assertThatThrownBy(() -> Main.contact(f)).hasMessageContaining("one line");
        Files.writeString(f, CONTACT + "\n");
        assertThat(Main.contact(f)).isEqualTo(CONTACT);
    }
}
