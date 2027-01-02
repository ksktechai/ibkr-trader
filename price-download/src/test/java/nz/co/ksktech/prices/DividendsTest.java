package nz.co.ksktech.prices;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.*;

/** The dividends of 21 months against made-up answers, each of three pages. */
class DividendsTest {

    @TempDir
    Path dir;
    private FakeMassive massive;

    @BeforeEach
    void setUp() {
        massive = new FakeMassive("2026-12-31");
        for (YearMonth m = YearMonth.of(2025, 1); !m.isAfter(YearMonth.of(2026, 9)); m = m.plusMonths(1)) {
            massive.http.stubFor(FakeMassive.give("/stocks/v1/dividends").withQueryParam("ex_dividend_date.gte", equalTo(m + "-01")).willReturn(okJson(page(m, 1, m + "b").toString())));
            next(m + "b", page(m, 2, m + "c"));
            next(m + "c", page(m, 3, null));
        }
    }

    @AfterEach
    void tearDown() {
        massive.close();
    }

    private void next(String cursor, ObjectNode page) {
        massive.http.stubFor(FakeMassive.give("/stocks/v1/dividends").withQueryParam("cursor", equalTo(cursor)).willReturn(okJson(page.toString())));
    }

    private ObjectNode page(YearMonth m, int n, String cursor) {
        ObjectNode p = FakeMassive.answer(false);
        for (int k = 0; k < 60; k++) p.withArray("results").addObject().put("ticker", "T" + k).put("ex_dividend_date", m + "-10").put("cash_amount", 0.1).put("currency", "USD").put("id", m + "-" + n + "-" + k);
        return cursor == null ? p : p.put("next_url", massive.http.baseUrl() + "/stocks/v1/dividends?cursor=" + cursor);
    }

    private List<JsonNode> saved(String m) throws Exception {
        return Store.load(dir.resolve("dividends/" + m + ".json.gz"));
    }

    @Test
    void eachPageHoldsItsQuestionAndNeverTheKey() throws Exception {
        assertThat(massive.download(dir).dividends()).isTrue();
        assertThat(massive.asked()).isEqualTo(63);
        assertThat(massive.asked("(grouped|splits|tickers|aggs)")).isEmpty();
        List<JsonNode> p = saved("2025-01");
        assertThat(p).hasSize(3);
        assertThat(p.getFirst().path("asked").asText()).isEqualTo("/stocks/v1/dividends?ex_dividend_date.gte=2025-01-01&ex_dividend_date.lte=2025-01-31&limit=5000&sort=ex_dividend_date.asc");
        for (int i = 1; i < 3; i++) assertThat(p.get(i).path("asked").asText()).isEqualTo(p.get(i - 1).path("next_url").asText()).isNotEmpty();
        assertThat(p.toString()).doesNotContain(FakeMassive.KEY).doesNotContainIgnoringCase("apikey");
        assertThat(massive.download(dir).dividends()).isTrue();
        assertThat(massive.asked()).as("nothing is asked twice").isEqualTo(63);
        assertThat(dir.resolve("first-month.txt")).as("the small-cap test's own files").doesNotExist();
    }

    /** Stopped after the second page: goes on with the third, and the file only appears when it is whole. */
    @Test
    void aRestartKeepsTheChain() throws Exception {
        massive.http.stubFor(FakeMassive.give("/stocks/v1/dividends").withQueryParam("cursor", equalTo("2025-01c")).willReturn(status(403).withBody("{}")));
        assertThatThrownBy(() -> massive.download(dir).dividends()).isInstanceOf(Massive.Refused.class);
        assertThat(dir.resolve("dividends/2025-01.json.gz")).doesNotExist();
        next("2025-01c", page(YearMonth.of(2025, 1), 3, null));
        assertThat(massive.download(dir).dividends()).isTrue();
        assertThat(massive.asked("gte=2025-01-01")).hasSize(1);
        assertThat(saved("2025-01")).hasSize(3);
    }

    /** The middle page lost, a page twice, pages in the wrong order, the end lost. More than 100 dividends are left each time. */
    @Test
    void aBrokenChainIsNamed() throws Exception {
        massive.download(dir).dividends();
        Job job = Job.dividends(new Store(dir), YearMonth.of(2025, 1));
        List<JsonNode> p = saved("2025-01");
        JsonNode a = p.get(0), b = p.get(1), c = p.get(2);
        assertThat(job.check().problem(p)).isNull();
        for (List<JsonNode> bad : List.of(List.of(a, c), List.of(a, a, b, c), List.of(a, b, b, c), List.of(a, c, b), List.of(b, c), List.of(a, b, c, c))) {
            assertThat(job.check().problem(bad)).isEqualTo("a page is missing, twice or in the wrong place");
        }
        assertThat(job.check().problem(List.of(a, b))).isEqualTo("the last pages are missing");
        assertThat(job.check().problem(List.of())).isNotNull();
        assertThat(Job.dividends(new Store(dir), YearMonth.of(2025, 2)).check().problem(p)).as("another month's file").isNotNull();
    }

    @Test
    void aBadMonthIsntSaved() throws Exception {
        next("2025-03c", page(YearMonth.of(2025, 4), 3, null));
        assertThat(massive.download(dir).dividends()).isFalse();
        assertThat(dir.resolve("dividends/2025-03.json.gz")).doesNotExist();
        assertThat(dir.resolve("dividends/2025-04.json.gz")).exists();
        assertThat(Files.readString(dir.resolve("failed.txt"))).contains("dividends in 2025-03: a dividend of another month");
    }

    /** From 1 January 2027 on the free plan doesn't hold January 2025 any more. What is there stays good. */
    @Test
    void tooLateIsSaidBeforeAnythingIsAsked() throws Exception {
        massive.now = massive.now.plus(java.time.Duration.ofDays(1));
        assertThat(massive.download(dir).dividends()).isFalse();
        assertThat(massive.asked()).isZero();
        massive.now = massive.now.minus(java.time.Duration.ofDays(1));
        assertThat(massive.download(dir).dividends()).isTrue();
        massive.now = massive.now.plus(java.time.Duration.ofDays(30));
        assertThat(massive.download(dir).dividends()).isTrue();
    }
}
