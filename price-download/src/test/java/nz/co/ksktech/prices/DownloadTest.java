package nz.co.ksktech.prices;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.*;

/** The whole download against made-up answers. It starts in October 2026 here, to keep it short. */
class DownloadTest {

    private static final YearMonth OCT = YearMonth.of(2026, 10), NOV = YearMonth.of(2026, 11);
    @TempDir
    Path dir;
    private FakeMassive ib;

    @BeforeEach
    void setUp() throws Exception {
        ib = new FakeMassive("2026-12-28");
        Files.writeString(dir.resolve("first-month.txt"), "2026-10\n");
        ib.quiet(OCT, LocalDate.parse("2026-12-24"));
        // 1 October: GAP jumps 15%; NEAR 9%; THIN 40% on few shares; FUND 40%; ODD 40% and nobody knows its type; NEW has no yesterday
        day("2026-09-30", "GAP 5 5 900000", "NEAR 5 5 900000", "THIN 5 5 900000", "FUND 5 5 900000", "ODD 5 5 900000", "SPLT 0.5 0.5 900000", "HALT 5 5 900000");
        day("2026-10-01", "GAP 5.75 5.2 600000", "NEAR 5.45 5.4 600000", "THIN 7 7 499999", "FUND 7 7 600000", "ODD 7 7 600000", "NEW 7 7 600000", "SPLT 5.2 5.1 600000");
        // 2 October: HALT didn't trade on the 1st; its last close is the one of 30 September
        day("2026-10-02", "HALT 5.5 5.4 500000", "GAP 5.3 5.3 600000");
        day("2026-11-03", "BUSY 5 5 800000");
        ib.give("/v3/reference/tickers", FakeMassive.list("GAP CS", "NEAR CS", "THIN CS", "FUND ETF", "ODD", "SPLT CS", "HALT ADRC", "BUSY CS"));
        ObjectNode split = FakeMassive.answer(false);
        split.withArray("results").addObject().put("ticker", "SPLT").put("execution_date", "2026-10-01").put("split_from", 10).put("split_to", 1);
        ib.http.stubFor(FakeMassive.give("/stocks/v1/splits").withQueryParam("execution_date.gte", equalTo("2026-10-01")).willReturn(okJson(split.toString())));
        for (String t : List.of("GAP", "ODD", "NEW")) ib.give("/v2/aggs/ticker/" + t + "/.*", FakeMassive.minutes(t, List.of(LocalDate.parse("2026-10-01"))));
        ib.give("/v2/aggs/ticker/HALT/.*", FakeMassive.minutes("HALT", List.of(LocalDate.parse("2026-10-02"))));
        ib.give("/v2/aggs/ticker/BUSY/.*", FakeMassive.minutes("BUSY", List.of(LocalDate.parse("2026-11-03"))));
    }

    private void day(String day, String... stocks) {
        LocalDate d = LocalDate.parse(day);
        ib.give("/v2/aggs/grouped/.*/" + day, FakeMassive.day(d, stocks));
    }

    @AfterEach
    void tearDown() {
        ib.close();
    }

    private List<String> minutesThere(YearMonth m) throws Exception {
        Path d = dir.resolve("minutes/" + m);
        if (!Files.exists(d)) return List.of();
        try (var s = Files.list(d)) {
            return s.map(p -> p.getFileName().toString().replace(".json.gz", "")).sorted().toList();
        }
    }

    @Test
    void countsFirstAndWaitsForTheGo() throws Exception {
        assertThat(ib.download(dir).run(false)).isTrue();
        assertThat(ib.asked("/v2/aggs/ticker/")).isEmpty();
        assertThat(ib.asked("grouped")).hasSize(Market.days(LocalDate.parse("2026-09-30"), LocalDate.parse("2026-12-24")).size());
        assertThat(Files.readString(dir.resolve("count-shown.txt"))).isEqualTo("5\n");
    }

    @Test
    void aGoWithoutASeenNumberOnlyCounts() throws Exception {
        ib.download(dir).run(true);
        assertThat(ib.asked("/v2/aggs/ticker/")).isEmpty();
        ib.download(dir).run(true);
        assertThat(ib.asked("/v2/aggs/ticker/")).hasSize(5);
    }

    @Test
    void moreWorkThanSeenNeedsANewGo() throws Exception {
        ib.download(dir).run(false);
        Files.writeString(dir.resolve("count-shown.txt"), "4\n");
        ib.download(dir).run(true);
        assertThat(ib.asked("/v2/aggs/ticker/")).isEmpty();
    }

    @Test
    void tooMuchWorkIsAStopEvenWithAGo() throws Exception {
        ib.download(dir).run(false);
        Download d = ib.download(dir);
        d.limit = 80;   // 60 days, 2 lists of splits, 2 of stocks with 11 more pages each, 5 stocks: 91
        assertThat(d.run(true)).isFalse();
        assertThat(ib.asked("/v2/aggs/ticker/")).isEmpty();
        assertThat(Download.TOO_MANY_REQUESTS).isEqualTo(40_000);
    }

    @Test
    void picksWhatCouldPassAndWhateverIsUnclear() throws Exception {
        ib.download(dir).run(false);
        assertThat(ib.download(dir).run(true)).isTrue();
        // Not NEAR (9%), THIN (499,999 shares), FUND (an ETF), SPLT (10 old shares became 1: from 5.00 to 5.20)
        assertThat(minutesThere(OCT)).containsExactly("GAP", "HALT", "NEW", "ODD");
        assertThat(minutesThere(NOV)).containsExactly("BUSY");   // the month without the 10% shortcut
        assertThat(ib.asked("/v2/aggs/")).isNotEmpty().allSatisfy(r -> assertThat(r.getUrl()).contains("adjusted=false"));
        assertThat(ib.http.getAllServeEvents()).allSatisfy(e -> assertThat(e.getRequest().getUrl()).doesNotContain(FakeMassive.KEY));
    }

    @Test
    void nothingIsAskedTwice() throws Exception {
        ib.download(dir).run(false);
        int first = ib.asked();
        ib.download(dir).run(false);
        assertThat(ib.asked()).isEqualTo(first);
        ib.download(dir).run(true);
        assertThat(ib.asked()).isEqualTo(first + 5);
        assertThat(ib.download(dir).run(true)).isTrue();
        assertThat(ib.asked()).isEqualTo(first + 5);
    }

    /** Stopped in the middle of a list of many pages: goes on with the next page, not with the first. */
    @Test
    void aRestartGoesOnWithTheNextPage() throws Exception {
        ObjectNode one = FakeMassive.list("FUND ETF").put("next_url", ib.http.baseUrl() + "/v3/reference/tickers?cursor=two");
        ib.give("/v3/reference/tickers", one);
        ib.http.stubFor(FakeMassive.give("/v3/reference/tickers").withQueryParam("cursor", equalTo("two")).willReturn(status(403).withBody("{}")));
        assertThatThrownBy(() -> ib.download(dir).run(false)).isInstanceOf(Massive.Refused.class);
        assertThat(ib.asked("reference/tickers\\?market")).hasSize(1);
        assertThat(dir.resolve("tickers/2026-10.json.gz")).doesNotExist();

        ib.http.stubFor(FakeMassive.give("/v3/reference/tickers").withQueryParam("cursor", equalTo("two")).willReturn(okJson(FakeMassive.list("GAP CS").toString())));
        assertThat(ib.download(dir).run(false)).isTrue();
        assertThat(ib.asked("reference/tickers\\?market")).hasSize(2);   // October once, November once
        assertThat(Store.load(dir.resolve("tickers/2026-10.json.gz"))).hasSize(2);
        assertThat(dir.resolve("tickers/2026-10.json.gz.part")).doesNotExist();
    }

    @Test
    void aBadAnswerIsTriedFiveTimesThenListedAndTheRestGoesOn() throws Exception {
        ib.give("/v2/aggs/ticker/HALT/.*", FakeMassive.minutes("HALT", List.of()));   // "nothing traded", but the day's table says it did
        ib.download(dir).run(false);
        assertThat(ib.download(dir).run(true)).isFalse();
        assertThat(ib.asked("ticker/HALT")).hasSize(5);
        assertThat(minutesThere(OCT)).containsExactly("GAP", "NEW", "ODD");
        assertThat(Files.readString(dir.resolve("failed.txt"))).contains("minutes of HALT in 2026-10: no minutes on 2026-10-02").doesNotContain("GAP");
        ib.give("/v2/aggs/ticker/HALT/.*", FakeMassive.minutes("HALT", List.of(LocalDate.parse("2026-10-02"))));
        assertThat(ib.download(dir).run(true)).isTrue();
        assertThat(Files.readString(dir.resolve("failed.txt"))).isBlank();
    }

    @Test
    void aShortOutageIsWaitedOut() throws Exception {
        String g = "/v2/aggs/grouped/.*/2026-10-05";
        ib.http.stubFor(FakeMassive.give(g).inScenario("x").whenScenarioStateIs(Scenario.STARTED).willReturn(serverError()).willSetStateTo("2"));
        ib.http.stubFor(FakeMassive.give(g).inScenario("x").whenScenarioStateIs("2").willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)).willSetStateTo("3"));
        ib.http.stubFor(FakeMassive.give(g).inScenario("x").whenScenarioStateIs("3").willReturn(okJson(FakeMassive.day(LocalDate.parse("2026-10-05")).toString())));
        assertThat(ib.download(dir).run(false)).isTrue();
        assertThat(ib.waits).contains(Duration.ofMinutes(1), Duration.ofMinutes(2));
    }

    @Test
    void threeInARowMeansStop() throws Exception {
        ib.http.stubFor(FakeMassive.give("/v2/aggs/grouped/.*").atPriority(1).willReturn(status(404)));
        assertThat(ib.download(dir).run(false)).isFalse();
        assertThat(ib.asked()).isEqualTo(3 * Download.TRIES);
    }

    @Test
    void aWrongKeyStopsAtOnce() {
        ib.http.stubFor(any(anyUrl()).atPriority(1).willReturn(status(401).withBody("{\"error\":\"Unknown API Key\"}")));
        assertThatThrownBy(() -> ib.download(dir).run(false)).isInstanceOf(Massive.Refused.class).hasMessageContaining("Unknown API Key");
        assertThat(ib.asked()).isEqualTo(1);
    }

    @Test
    void tooManyRequestsIsWaitedOutAndIsNoFailure() throws Exception {
        String g = "/v2/aggs/grouped/.*/2026-10-05";
        ib.http.stubFor(FakeMassive.give(g).inScenario("x").whenScenarioStateIs(Scenario.STARTED).willReturn(status(429).withHeader("Retry-After", "77")).willSetStateTo("2"));
        ib.http.stubFor(FakeMassive.give(g).inScenario("x").whenScenarioStateIs("2").willReturn(okJson(FakeMassive.day(LocalDate.parse("2026-10-05")).toString())));
        assertThat(ib.download(dir).run(false)).isTrue();
        assertThat(ib.waits).contains(Duration.ofSeconds(77));
        ib.http.stubFor(any(anyUrl()).atPriority(1).willReturn(status(429)));
        Files.delete(dir.resolve("grouped/2026-10-06.json.gz"));
        int before = ib.asked();
        assertThatThrownBy(() -> ib.download(dir).run(false)).hasMessageContaining("somewhere else");
        assertThat(ib.asked() - before).isEqualTo(11);
    }

    /** The free plan loses its oldest day every day. A month it can't complete is dropped, and the program says so. */
    @Test
    void anOldMonthThatDroppedOutIsLeftOut() throws Exception {
        ib.download(dir).run(false);
        ib.now = LocalDate.parse("2028-10-10").atTime(12, 0).atZone(Market.NY).toInstant();
        LocalDate nov1 = LocalDate.parse("2026-12-01");
        for (LocalDate d : Market.days(nov1, LocalDate.parse("2026-12-31"))) ib.give("/v2/aggs/grouped/.*/" + d, FakeMassive.day(d));
        ib.download(dir).run(false);
        assertThat(ib.download(dir).run(true)).isTrue();
        assertThat(Files.readString(dir.resolve("first-month.txt"))).isEqualTo("2026-11\n");
        assertThat(minutesThere(OCT)).isEmpty();
        assertThat(minutesThere(NOV)).containsExactly("BUSY");
    }

    @Test
    void decemberWaitsUntilItIsOver() throws Exception {
        day("2026-12-02", "LATE 7 7 900000");
        ib.give("/v2/aggs/ticker/LATE/.*", FakeMassive.minutes("LATE", List.of(LocalDate.parse("2026-12-02"))));
        ib.download(dir).run(false);
        ib.download(dir).run(true);
        assertThat(ib.asked("ticker/LATE")).isEmpty();
        ib.now = LocalDate.parse("2027-01-04").atTime(12, 0).atZone(Market.NY).toInstant();
        for (LocalDate d : Market.days(LocalDate.parse("2026-12-28"), LocalDate.parse("2026-12-31"))) ib.give("/v2/aggs/grouped/.*/" + d, FakeMassive.day(d));
        ib.download(dir).run(true);   // one more than seen: counts again
        assertThat(ib.asked("ticker/LATE")).isEmpty();
        assertThat(ib.download(dir).run(true)).isTrue();
        assertThat(ib.asked("ticker/LATE")).hasSize(1);
    }

    @Test
    void theDeleteCommandNeedsTheWordAndTakesOnlyThePrices() throws Exception {
        ib.download(dir).run(false);
        Files.writeString(dir.resolve("mine.txt"), "keep");
        assertThat(delete("yes\n")).isEqualTo(1);
        assertThat(delete("")).isEqualTo(1);
        assertThat(dir.resolve("grouped/2026-10-01.json.gz")).exists();
        assertThat(delete("delete\n")).isZero();
        for (String f : Store.PRICE_FOLDERS) assertThat(dir.resolve(f)).doesNotExist();
        assertThat(dir.resolve("mine.txt")).exists();
        assertThat(dir.resolve("last-request.txt")).exists();
    }

    @Test
    void deleteLeavesAFolderBehindALinkAlone() throws Exception {
        Path other = Files.createDirectories(dir.resolve("other"));
        Files.writeString(other.resolve("x"), "keep");
        Files.createSymbolicLink(dir.resolve("minutes"), other);
        assertThat(delete("delete\n")).isZero();
        assertThat(other.resolve("x")).exists();
    }

    private int delete(String typed) {
        return Main.run(new String[]{"delete"}, dir, dir.resolve("no-key"), new BufferedReader(new StringReader(typed)));
    }

    @Test
    void theKeyFileMustHoldAKeyAndNothingElse() throws Exception {
        Path f = dir.resolve("key");
        assertThatThrownBy(() -> Main.key(f)).hasMessageContaining("massive_api_key.txt");
        Files.writeString(f, "my key: abc");
        assertThatThrownBy(() -> Main.key(f)).hasMessageNotContaining("abc");
        Files.writeString(f, FakeMassive.KEY + "\n");
        assertThat(Main.key(f)).isEqualTo(FakeMassive.KEY);
        assertThat(Main.run(new String[]{"count"}, dir, dir.resolve("no-key"), null)).isEqualTo(1);
        assertThat(Main.run(new String[]{}, dir, f, null)).isEqualTo(2);
    }
}
