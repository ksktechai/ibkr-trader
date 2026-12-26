package nz.co.ksktech.prices;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;

class MarketAndStoreTest {

    @TempDir
    Path dir;

    @Test
    void tradingDays() {
        assertThat(Market.days(YearMonth.of(2026, 12))).hasSize(22).doesNotContain(LocalDate.parse("2026-12-25"));
        assertThat(Market.days(YearMonth.of(2025, 1))).hasSize(20);
        assertThat(Market.days(LocalDate.parse("2025-01-01"), LocalDate.parse("2025-12-31"))).hasSize(250);
        assertThat(Market.days(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-12-31"))).hasSize(251);
        assertThat(Market.dayBefore(LocalDate.parse("2025-01-02"))).isEqualTo("2024-12-31");
    }

    /** January 2025 also needs 31 December 2024, for yesterday's close. */
    @Test
    void theFirstMonthMovesOn() {
        assertThat(Market.firstMonth(LocalDate.parse("2026-12-26"))).isEqualTo(YearMonth.of(2025, 1));
        assertThat(Market.firstMonth(LocalDate.parse("2026-12-30"))).isEqualTo(YearMonth.of(2025, 1));
        assertThat(Market.firstMonth(LocalDate.parse("2026-12-31"))).isEqualTo(YearMonth.of(2025, 2));
    }

    @Test
    void fourOClockIsNewYorksInSummerAndWinter() {
        assertThat(java.time.Instant.ofEpochMilli(Market.ms(LocalDate.parse("2026-07-01"), LocalTime.of(4, 0)))).hasToString("2026-07-01T08:00:00Z");
        assertThat(java.time.Instant.ofEpochMilli(Market.ms(LocalDate.parse("2026-01-02"), LocalTime.of(4, 0)))).hasToString("2026-01-02T09:00:00Z");
    }

    @Test
    void aFolderInsideAGitRepositoryIsRefused() throws Exception {
        Files.createDirectories(dir.resolve("repo/.git"));
        Path prices = Files.createDirectories(dir.resolve("repo/a/prices"));
        assertThatThrownBy(() -> new Store(prices)).hasMessageContaining("Git");
        Files.createSymbolicLink(dir.resolve("link"), prices);
        assertThatThrownBy(() -> new Store(dir.resolve("link"))).hasMessageContaining("Git");
        assertThatThrownBy(() -> new Store(dir.resolve("nothing"))).hasMessageContaining("missing");
        // a worktree has .git as a file
        Files.createDirectories(dir.resolve("tree/prices"));
        Files.writeString(dir.resolve("tree/.git"), "gitdir: x");
        assertThatThrownBy(() -> new Store(dir.resolve("tree/prices"))).hasMessageContaining("Git");
    }

    @Test
    void stocksThatDifferOnlyInSmallLettersGetDifferentFiles() {
        var names = List.of("BCpA", "BCPA", "BCP.A", "BRK.B", "BC/A", "BC_A", "..", "CON");
        assertThat(names.stream().map(n -> Store.fileName(n).toLowerCase()).distinct()).hasSize(names.size());
        assertThat(names).allSatisfy(n -> assertThat(Store.fileName(n)).doesNotContain("/").doesNotStartWith("."));
    }

    @Test
    void aFileIsCompleteOrNotThere() throws Exception {
        var page = FakeMassive.answer(false).put("price", 0.12345678901234);
        Path f = dir.resolve("a/x.json.gz");
        Store.save(f, List.of(page));
        assertThat(Store.load(f)).containsExactly(page);
        try (var s = Files.list(f.getParent())) {
            assertThat(s).containsExactly(f);
        }
    }

    @Test
    void onlyOneCopyRuns() throws Exception {
        var one = new Store(dir).lock();
        assertThat(one).isNotNull();
        assertThat(new Store(dir).lock()).isNull();
        one.acquiredBy().close();
        assertThat(new Store(dir).lock()).isNotNull();
    }

    @Test
    void whatAGoodAnswerLooksLike() throws Exception {
        Store s = new Store(dir);
        YearMonth nov = YearMonth.of(2026, 11);
        LocalDate d2 = LocalDate.parse("2026-11-02"), d3 = LocalDate.parse("2026-11-03");
        Job j = Job.minutes(s, nov, "ABC", Set.of(d2, d3));
        var good = FakeMassive.minutes("ABC", List.of(d2, d3));
        assertThat(j.check().problem(List.of(good))).isNull();
        assertThat(j.check().problem(List.of(good.deepCopy().put("adjusted", true)))).contains("splits");
        var noWord = good.deepCopy();
        noWord.remove("adjusted");
        assertThat(j.check().problem(List.of(noWord))).contains("splits");
        assertThat(j.check().problem(List.of(good.deepCopy().put("ticker", "ABD")))).contains("another stock");
        assertThat(j.check().problem(List.of(good.deepCopy().put("resultsCount", 9)))).contains("count");
        assertThat(j.check().problem(List.of(good.deepCopy().put("status", "ERROR")))).contains("ERROR");
        assertThat(j.check().problem(List.of(good, good))).contains("order");
        assertThat(j.check().problem(List.of(FakeMassive.minutes("ABC", List.of(d2))))).contains("2026-11-03");
        assertThat(j.check().problem(List.of(FakeMassive.minute(good.deepCopy(), Market.ms(LocalDate.parse("2026-12-01"), LocalTime.of(4, 0)))))).contains("outside");

        Job g = Job.grouped(s, d3);
        assertThat(g.check().problem(List.of(FakeMassive.day(d3)))).isNull();
        assertThat(g.check().problem(List.of(FakeMassive.day(d2)))).contains("another day (2026-11-02)");
        assertThat(g.check().problem(List.of(FakeMassive.answer(true)))).contains("only 0 stocks");
        assertThat(Job.tickers(s, nov).check().problem(List.of(FakeMassive.answer(false)))).contains("only 0");
        var split = FakeMassive.answer(false);
        split.withArray("results").addObject().put("ticker", "A").put("execution_date", "2026-10-01").put("split_from", 1).put("split_to", 2);
        assertThat(Job.splits(s, nov).check().problem(List.of(split))).contains("another month");
    }

    /** Never a date alone, never prices changed for later splits. */
    @Test
    void howWeAsk() throws Exception {
        Store s = new Store(dir);
        assertThat(Job.minutes(s, YearMonth.of(2025, 7), "BRK.B", Set.of()).address())
                .isEqualTo("/v2/aggs/ticker/BRK.B/range/1/minute/1751356800000/1754006399999?adjusted=false&sort=asc&limit=50000");
        assertThat(Job.minutes(s, YearMonth.of(2025, 7), "A/B C", Set.of()).address()).contains("/ticker/A%2FB%20C/");
        assertThat(Job.grouped(s, LocalDate.parse("2025-07-01")).address()).endsWith("/2025-07-01?adjusted=false");
        assertThat(Job.tickers(s, YearMonth.of(2026, 1)).address()).contains("date=2026-01-02&", "active=true");
        assertThat(Job.splits(s, YearMonth.of(2026, 2)).address()).contains("execution_date.gte=2026-02-01&execution_date.lte=2026-02-28");
    }
}
