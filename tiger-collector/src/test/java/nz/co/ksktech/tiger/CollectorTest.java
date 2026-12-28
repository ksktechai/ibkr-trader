package nz.co.ksktech.tiger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class CollectorTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 22);   // a Tuesday

    @TempDir
    Path dir;

    private final List<String> messages = new ArrayList<>();

    private static Instant at(LocalDate d, int h, int m) {
        return ZonedDateTime.of(d.atTime(h, m), NY).toInstant();
    }

    private static OptionQuote q(LocalDate expiry, String strike, String right, Double bid, Double ask) {
        return new OptionQuote("SPY", expiry, new BigDecimal(strike), right, bid, ask, 1.0, 10, 100, 0.2,
                right.equals("CALL") ? 0.5 : -0.5, 0.01, -0.05, 0.1, 100);
    }

    /** A canned source: SPY at 600, traded today unless told otherwise. */
    private static class FakeSource implements OptionSource {
        Instant lastTrade = at(DAY, 15, 44);
        List<LocalDate> requested = new ArrayList<>();

        @Override public Spot spot(String symbol) {
            if (symbol.equals("BAD")) throw new IllegalStateException("unknown symbol");
            return new Spot(symbol, 600.0, lastTrade);
        }

        @Override public List<LocalDate> expirations(String symbol) {
            return List.of(DAY.minusDays(1), DAY, DAY.plusDays(3), DAY.plusDays(45), DAY.plusDays(46), DAY.plusDays(400));
        }

        @Override public List<OptionQuote> chain(String symbol, List<LocalDate> expiries) {
            requested.addAll(expiries);
            List<OptionQuote> out = new ArrayList<>();
            for (LocalDate e : expiries) {
                out.add(q(e, "500", "PUT", 0.5, 0.6));     // 16.7% away: dropped
                out.add(q(e, "560", "PUT", 2.0, 2.2));     // inside 10%
                out.add(q(e, "600", "CALL", 5.0, 5.4));
                out.add(q(e, "660", "CALL", 0.3, 0.35));   // exactly 10%: kept
                out.add(q(e, "661", "CALL", 0.3, 0.35));   // just outside
            }
            return out;
        }

        @Override public List<String> quotePermissions() {
            return List.of("usQuoteBasic", "usOptionQuote");
        }
    }

    private Collector collector(FakeSource s) {
        return new Collector(s, new SnapshotWriter(dir, NY), new ChainSelection(45, 0.10), NY, messages::add);
    }

    @Test
    void keepsExpiriesWithinTheWindowAndStrikesNearTheMoney() throws IOException {
        FakeSource s = new FakeSource();
        var results = collector(s).run(List.of("SPY"), at(DAY, 15, 45));

        assertThat(s.requested).containsExactly(DAY, DAY.plusDays(3), DAY.plusDays(45));
        assertThat(results).singleElement().satisfies(r -> {
            assertThat(r.outcome()).isEqualTo("saved");
            assertThat(r.expiries()).isEqualTo(3);
            assertThat(r.options()).isEqualTo(9);
        });
        List<String> rows = Files.readAllLines(dir.resolve(DAY.toString()).resolve("SPY.csv"));
        assertThat(rows.getFirst()).isEqualTo(SnapshotWriter.HEADER);
        assertThat(rows).hasSize(10);
        assertThat(rows.get(1)).isEqualTo("2026-12-22T15:45,SPY,600,realtime,2026-12-22,0,560,PUT,2,2.2,2.1,1,10,100,0.2,-0.5,0.01,-0.05,0.1,100");
        assertThat(rows.get(4)).startsWith("2026-12-22T15:45,SPY,600,realtime,2026-12-25,3,560,PUT,");
        assertThat(rows).noneMatch(r -> r.contains(",500,") || r.contains(",661,"));
        assertThat(messages).containsExactly("Tiger options 2026-12-22: SPY 9 options, 3 expiries");
    }

    @Test
    void aDayWithoutTradesIsSkippedAndNothingIsWritten() {
        FakeSource s = new FakeSource();
        s.lastTrade = at(DAY.minusDays(1), 15, 59);   // holiday: the last trade is yesterday's
        var results = collector(s).run(List.of("SPY"), at(DAY, 15, 45));
        assertThat(results.getFirst().outcome()).startsWith("skipped: no trade today");
        assertThat(Files.exists(dir.resolve(DAY.toString()))).isFalse();
        assertThat(s.requested).isEmpty();
    }

    @Test
    void oneFailingSymbolDoesNotStopTheOthers() {
        var results = collector(new FakeSource()).run(List.of("BAD", "SPY"), at(DAY, 15, 45));
        assertThat(results.get(0).outcome()).isEqualTo("failed: unknown symbol");
        assertThat(results.get(1).outcome()).isEqualTo("saved");
        assertThat(messages.getFirst()).isEqualTo(
                "WARNING: collector saved 1 of 2 symbols (1 failed). Tiger options 2026-12-22: BAD failed: unknown symbol; SPY 9 options, 3 expiries");
    }

    @Test
    void aDelayedUnderlyingPriceIsMarkedInTheFile() throws IOException {
        FakeSource s = new FakeSource() {
            @Override public Spot spot(String symbol) {
                return new Spot(symbol, 600.0, at(DAY, 15, 30), true);
            }
        };
        collector(s).run(List.of("SPY"), at(DAY, 15, 45));
        List<String> rows = Files.readAllLines(dir.resolve(DAY.toString()).resolve("SPY.csv"));
        assertThat(rows.get(1)).startsWith("2026-12-22T15:45,SPY,600,delayed,2026-12-22,");
    }

    @Test
    void wireLogsEachRequestAndItsAnswerOrFailure() {
        List<String> lines = new ArrayList<>();
        Wire w = new Wire(lines::add);
        assertThat(w.call("optionExpirations SPY", () -> 12, n -> n + " expiries")).isEqualTo(12);
        try {
            w.call("optionChain SPY [2026-12-22]", () -> { throw new IllegalStateException("Tiger 4: permission denied"); },
                    x -> "never");
        } catch (IllegalStateException expected) {
            // rethrown after logging
        }
        assertThat(lines).hasSize(4);
        assertThat(lines.get(0)).isEqualTo(">>> [tiger#1] optionExpirations SPY");
        assertThat(lines.get(1)).startsWith("<<< [tiger#1] 12 expiries (").endsWith(" ms)");
        assertThat(lines.get(2)).isEqualTo(">>> [tiger#2] optionChain SPY [2026-12-22]");
        assertThat(lines.get(3)).startsWith("<<< [tiger#2] FAILED Tiger 4: permission denied (");
    }

    @Test
    void permissionNamesAreReadFromTigersJson() {
        assertThat(TigerSource.names("[{\"name\":\"aStockQuoteLv1\",\"expireAt\":-1},{\"name\": \"usOptionQuote\"}]"))
                .containsExactly("aStockQuoteLv1", "usOptionQuote");
        assertThat(TigerSource.names(null)).isEmpty();
    }

    @Test
    void midNeedsBothSides() {
        assertThat(q(DAY, "600", "CALL", 1.0, 1.2).mid()).isEqualTo(1.1);
        assertThat(q(DAY, "600", "CALL", null, 1.2).mid()).isNull();
        assertThat(q(DAY, "600", "CALL", 0.0, 1.2).mid()).isNull();
    }

    @Test
    void scheduleRunsOnWeekdaysAtTheSnapshotTime() {
        Schedule s = new Schedule(LocalTime.of(15, 45), NY);
        assertThat(s.next(at(DAY, 9, 0))).isEqualTo(at(DAY, 15, 45));
        assertThat(s.next(at(DAY, 15, 45))).isEqualTo(at(DAY.plusDays(1), 15, 45));
        LocalDate friday = LocalDate.of(2026, 12, 25);
        assertThat(s.next(at(friday, 16, 0))).isEqualTo(at(LocalDate.of(2026, 12, 28), 15, 45));   // Monday
    }

    @Test
    void expiryDatesInBothTigerFormatsParse() {
        assertThat(TigerSource.parseDate("2026-12-24")).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(TigerSource.parseDate("20261224")).isEqualTo(LocalDate.of(2026, 12, 24));
    }

    @Test
    void privateKeyIsReadWithoutPemLines() throws IOException {
        Path f = dir.resolve("key.pem");
        Files.writeString(f, "-----BEGIN RSA PRIVATE KEY-----\nMIIabc\ndef==\n-----END RSA PRIVATE KEY-----\n");
        assertThat(Main.readKey(f)).isEqualTo("MIIabcdef==");
    }

    @Test
    void downloadedConfigFileIsCopiedUnderTheNameTheSdkReads() throws IOException {
        Path f = dir.resolve("tiger_openapi_config (1).properties");
        Files.writeString(f, "tiger_id=1\naccount=2\nlicense=TBXX\n");
        Path copy = Main.copyConfig(f, dir.resolve("work"));
        assertThat(copy.getFileName().toString()).isEqualTo("tiger_openapi_config.properties");
        assertThat(Files.readString(copy)).contains("license=TBXX");
    }

    /** This project must stay read-only: no Tiger trade client or order request anywhere in its source. */
    @Test
    void noOrderCodeInThisProject() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String src = Files.readString(f);
                assertThat(src).as(f.toString())
                        .doesNotContain("request.trade")
                        .doesNotContain("TradeOrder")
                        .doesNotContain("PlaceOrder")
                        .doesNotContain("OrderRequest")
                        .doesNotContain("MethodName.PLACE_ORDER");
            }
        }
    }

    @Test
    void sameDaySnapshotKeepsOnlyTodaysExpiryInItsOwnFile() throws IOException {
        FakeSource s = new FakeSource();
        Collector c = new Collector(s, new SnapshotWriter(dir, NY), new ChainSelection(0, 0.10), NY, messages::add);
        var results = c.runSameDay(List.of("SPY"), at(DAY, 10, 30));
        assertThat(s.requested).containsExactly(DAY);
        assertThat(results.getFirst().outcome()).isEqualTo("saved");
        Path f = dir.resolve(DAY.toString()).resolve("intraday").resolve("SPY-1030.csv");
        List<String> rows = Files.readAllLines(f);
        assertThat(rows.getFirst()).isEqualTo(SnapshotWriter.HEADER);
        assertThat(rows).hasSize(4).allMatch(r -> r.equals(SnapshotWriter.HEADER) || r.contains(",2026-12-22,0,"));
        assertThat(Files.exists(dir.resolve(DAY.toString()).resolve("SPY.csv"))).isFalse();   // daily file untouched
        assertThat(messages).isEmpty();   // no Telegram noise
    }

    @Test
    void sameDaySnapshotSkipsDaysWithoutAnExpiryOrTrades() {
        FakeSource s = new FakeSource() {
            @Override public List<LocalDate> expirations(String symbol) {
                return List.of(DAY.plusDays(1));
            }
        };
        Collector c = new Collector(s, new SnapshotWriter(dir, NY), new ChainSelection(0, 0.10), NY, messages::add);
        assertThat(c.runSameDay(List.of("SPY"), at(DAY, 10, 30)).getFirst().outcome()).isEqualTo("skipped: no expiry today");
        assertThat(s.requested).isEmpty();
    }

    @Test
    void earliestOfSeveralTimes() {
        var times = List.of(new Schedule(LocalTime.of(10, 30), NY), new Schedule(LocalTime.of(15, 30), NY));
        assertThat(Schedule.earliest(times, at(DAY, 9, 0))).contains(at(DAY, 10, 30));
        assertThat(Schedule.earliest(times, at(DAY, 11, 0))).contains(at(DAY, 15, 30));
        assertThat(Schedule.earliest(List.of(), at(DAY, 11, 0))).isEmpty();
    }

    @Test
    void aShortfallIsCalledOut() {
        String m = Collector.message(DAY, List.of(new Collector.Result("SPY", "saved", 13, 3000),
                new Collector.Result("AMD", "failed: rate limit", 0, 0)));
        assertThat(m).startsWith("WARNING: collector saved 1 of 2 symbols (1 failed). Tiger options");
        assertThat(Collector.message(DAY, List.of(new Collector.Result("SPY", "saved", 13, 3000))))
                .startsWith("Tiger options");
    }

    @Test
    void sameDayFailureSendsAWarning() {
        FakeSource s = new FakeSource() {
            @Override public List<OptionQuote> chain(String symbol, List<LocalDate> expiries) {
                throw new IllegalStateException("rate limit");
            }
        };
        Collector c = new Collector(s, new SnapshotWriter(dir, NY), new ChainSelection(0, 0.10), NY, messages::add);
        c.runSameDay(List.of("SPY"), at(DAY, 10, 30));
        assertThat(messages).singleElement().asString().startsWith("WARNING: collector same-day snapshot 1030 saved 0 of 1");
    }

    /** 24 Dec 2026 closed at 13:00, but the daily snapshot ran at 15:30, long after the last trade. */
    @Test
    void halfDaySnapshotsRunBeforeTheEarlyClose() {
        LocalDate half = LocalDate.of(2026, 12, 24);
        Schedule daily = new Schedule(LocalTime.of(15, 30), NY, LocalTime.of(12, 30));
        assertThat(daily.next(at(half, 9, 0))).isEqualTo(at(half, 12, 30));
        assertThat(daily.next(at(half, 12, 30))).isEqualTo(at(LocalDate.of(2026, 12, 25), 15, 30));
        assertThat(daily.next(at(LocalDate.of(2026, 12, 28), 9, 0))).isEqualTo(at(LocalDate.of(2026, 12, 28), 15, 30));
    }

    @Test
    void snapshotTimesAfterTheEarlyCloseAreSkippedOnHalfDays() {
        LocalDate half = LocalDate.of(2027, 11, 26);   // the day after Thanksgiving, a Friday
        assertThat(new Schedule(LocalTime.of(11, 0), NY).next(at(half, 9, 0))).isEqualTo(at(half, 11, 0));
        assertThat(new Schedule(LocalTime.of(13, 0), NY).next(at(half, 9, 0))).isEqualTo(at(LocalDate.of(2027, 11, 29), 13, 0));
        assertThat(new Schedule(LocalTime.of(15, 0), NY).next(at(half, 9, 0))).isEqualTo(at(LocalDate.of(2027, 11, 29), 15, 0));
    }
}
