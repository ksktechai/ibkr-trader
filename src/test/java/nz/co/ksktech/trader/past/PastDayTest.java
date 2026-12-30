package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static nz.co.ksktech.trader.TestSupport.at;
import static nz.co.ksktech.trader.TestSupport.bar;
import static org.assertj.core.api.Assertions.assertThat;

/** One old morning: what a scan may know, and how the walk through the day follows the live bot. */
class PastDayTest {

    private static final LocalDate DAY = LocalDate.parse("2026-10-06");
    private TraderConfig cfg;
    private PastScan scan;

    @BeforeEach
    void setUp() throws Exception {
        cfg = RegisteredRules.load();
        scan = new PastScan(cfg);
    }

    /** The settings of 26 December 2026 as the plan names them. A change in application.yaml must not slip into the test. */
    @Test
    void theRegisteredSettings() {
        var s = cfg.smallcap();
        assertThat(List.of(s.minGapPct(), s.minPrice(), s.maxPrice(), s.maxStopPct(), s.rewardToRisk(), s.entryLimitBufferPct(), s.dailyLossLimitUsd()))
                .usingElementComparator(java.util.Comparator.naturalOrder())
                .containsExactly(d("0.20"), d("2"), d("20"), d("0.06"), d("2"), d("0.005"), d("120"));
        assertThat(List.of(s.minPremarketVolume(), s.maxMarketCapUsd())).containsExactly(500_000L, 2_000_000_000L);
        assertThat(List.of(s.maxWatched(), s.entryExpiryMinutes(), s.maxTradesPerDay(), s.maxOrdersPerDay())).containsExactly(5, 5, 10, 20);
        assertThat(List.of(s.entryStart(), s.rescanUntil(), s.entryEnd(), cfg.schedule().flattenAt())).containsExactly(LocalTime.of(9, 31), LocalTime.of(10, 0), LocalTime.of(10, 30), LocalTime.of(15, 50));
        assertThat(cfg.risk().maxLossPerTradeUsd()).isEqualByComparingTo("60");
        assertThat(cfg.risk().maxPositionUsd()).isEqualByComparingTo("3000");
        assertThat(cfg.risk().weeklyLossLimitUsd()).isEqualByComparingTo("160");
        assertThat(cfg.strategy().kind()).isEqualTo("smallcap");
    }

    private static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    @Test
    void onlyFinishedMinutesCount() {
        List<Candle> b = MadeUpQuarter.day(DAY);
        var x = PastScan.see("GAPR", d("5.00"), b, at(DAY, 9, 31).plusSeconds(15));
        assertThat(x.last()).isEqualByComparingTo("6.45");   // the 09:30 bar; the 09:31 one isn't finished
        assertThat(x.volume()).isEqualTo(650_000);
        assertThat(x.rise()).isEqualByComparingTo("0.29");
        assertThat(PastScan.see("GAPR", d("5.00"), b, at(DAY, 7, 0)).last()).isNull();
    }

    private final Map<String, PriceFolder.Listing> listings = new java.util.HashMap<>();
    private final Map<String, Optional<BigDecimal>> shares = new java.util.HashMap<>();

    private PastScan.Result result(PastScan.Seen... rows) throws Exception {
        return scan.scan(List.of(rows), new PastScan.Facts() {
            @Override
            public PriceFolder.Listing listing(String t) {
                return listings.containsKey(t) ? listings.get(t) : new PriceFolder.Listing("CS", "NASDAQ", "1");
            }

            @Override
            public Optional<BigDecimal> shares(PriceFolder.Listing l, String t) {
                return shares.containsKey(t) ? shares.get(t) : Optional.of(d("1000000"));
            }
        });
    }

    private static PastScan.Seen row(String t, String last, String rise, long volume) {
        return new PastScan.Seen(t, d(last), rise == null ? null : d(rise), volume);
    }

    private static List<String> names(PastScan.Result r) {
        return r.watched().stream().map(Instrument::symbol).toList();
    }

    @Test
    void theFiveThatAreUpMost() throws Exception {
        var r = result(row("A", "5", "0.2", 600_000), row("B", "5", "0.9", 600_000), row("C", "5", "0.3", 600_000), row("D", "5", "0.4", 600_000), row("E", "5", "0.5", 600_000),
                row("F", "5", "0.6", 600_000), row("G", "5", "0.6", 600_000));
        assertThat(names(r)).containsExactly("B", "F", "G", "E", "D");
        assertThat(r.why()).containsEntry("C", "five others were up more");
    }

    @Test
    void whoIsLeftOut() throws Exception {
        listings.put("FUND", new PriceFolder.Listing("ETF", "ARCA", ""));
        listings.put("RCPT", new PriceFolder.Listing("ADRC", "NASDAQ", ""));
        listings.put("AMEX", new PriceFolder.Listing("CS", "XASE", ""));
        listings.put("KIND", new PriceFolder.Listing("", "NYSE", ""));
        shares.put("BIG", Optional.of(d("400000000")));      // x 5 = exactly 2 billion
        shares.put("SMAL", Optional.of(d("399999999")));
        shares.put("SIZE", Optional.empty());
        var r = result(row("FUND", "5", "0.9", 600_000), row("RCPT", "5", "0.9", 600_000), row("AMEX", "5", "0.9", 600_000), row("KIND", "5", "0.8", 600_000), row("BIG", "5", "0.7", 600_000),
                row("SMAL", "5", "0.6", 600_000), row("SIZE", "5", "0.5", 600_000), row("LOW", "1.99", "0.9", 600_000), row("HIGH", "20.01", "0.9", 600_000), row("THIN", "5", "0.9", 500_000),
                row("FLAT", "5", "0.0999", 600_000), row("NEW", "5", null, 600_000));
        assertThat(names(r)).containsExactly("KIND", "SMAL", "SIZE");
        assertThat(r.unknownSize()).containsExactly("SIZE");
        assertThat(r.why()).containsOnlyKeys("FUND", "RCPT", "AMEX", "BIG", "LOW", "HIGH", "THIN", "FLAT", "NEW");
    }

    /** Without the facts nobody is watched on a guess; the scan says what it needs, and a few more below in case some are funds. */
    @Test
    void missingFactsAreNeverGuessed() throws Exception {
        List<PastScan.Seen> rows = new ArrayList<>();
        for (int k = 0; k < 12; k++) {
            String t = "S" + (char) ('A' + k);
            rows.add(row(t, "5", "0." + (90 - k), 600_000));
            listings.put(t, null);
        }
        var r = result(rows.toArray(PastScan.Seen[]::new));
        assertThat(r.watched()).isEmpty();
        assertThat(r.wanted()).hasSize(8).startsWith("SA", "SB");
        listings.clear();
        shares.put("SA", null);
        assertThat(result(rows.toArray(PastScan.Seen[]::new)).wanted()).containsExactly("SA");
    }

    /** Only filings already public, in the shares of that day. */
    @Test
    void theCompanysSizeAsItWasKnownThen() {
        var f = List.of(new PriceFolder.Filing(LocalDate.parse("2026-06-30"), LocalDate.parse("2026-08-10"), d("50000000")),
                new PriceFolder.Filing(LocalDate.parse("2026-09-30"), LocalDate.parse("2026-10-06"), d("90000000")));
        assertThat(Sizes.shares(f, DAY, List.of())).hasValueSatisfying(n -> assertThat(n).isEqualByComparingTo("50000000"));   // the other comes out that very day
        assertThat(Sizes.shares(f, DAY.plusDays(1), List.of())).hasValueSatisfying(n -> assertThat(n).isEqualByComparingTo("90000000"));
        assertThat(Sizes.shares(f, LocalDate.parse("2026-08-10"), List.of())).isEmpty();
        var split = new PriceFolder.Split("X", LocalDate.parse("2026-09-01"), d("10"), d("1"));
        assertThat(Sizes.shares(f, DAY, List.of(split))).hasValueSatisfying(n -> assertThat(n).isEqualByComparingTo("5000000"));
        assertThat(Sizes.price(d("0.50"), LocalDate.parse("2026-08-31"), LocalDate.parse("2026-09-01"), List.of(split))).isEqualByComparingTo("5.00");
        assertThat(Sizes.price(d("0.50"), LocalDate.parse("2026-09-01"), LocalDate.parse("2026-09-02"), List.of(split))).isEqualByComparingTo("0.50");
        assertThat(Sizes.price(d("0.50"), LocalDate.parse("2026-08-30"), LocalDate.parse("2026-08-31"), List.of(split))).isEqualByComparingTo("0.50");
    }

    private static Instrument stock(String t) {
        return new Instrument(t, "SMART", "NASDAQ", "USD");
    }

    private final List<LocalTime> scans = new ArrayList<>();

    private List<PastDay.Order> run(Map<String, List<Candle>> bars, java.util.function.Function<LocalTime, List<String>> watch, String week) throws Exception {
        scans.clear();
        return new PastDay(cfg).run(DAY, (t, now) -> {
            scans.add(t);
            return watch.apply(t).stream().map(PastDayTest::stock).toList();
        }, false, new PastDay.Prices() {
            @Override
            public List<Candle> minutes(Instrument i) {
                return bars.getOrDefault(i.symbol(), List.of());
            }

            @Override
            public BigDecimal previousClose(Instrument i) {
                return d("5.00");
            }
        }, d("6000"), d(week), LocalTime.of(16, 0));
    }

    @Test
    void aQuietMorningHasTheSixScans() throws Exception {
        run(Map.of(), t -> List.of(), "0");
        assertThat(scans).hasToString("[09:31, 09:36, 09:41, 09:46, 09:51, 09:56]");
    }

    /** GAPR's order goes out at 09:32:15; it is bought at 09:33 and sold at 09:34: the scan due at 09:36 runs then. A stock that broke out while it wasn't watched is not chased. */
    @Test
    void theOrderAndTheScansAfterIt() throws Exception {
        List<Candle> gapr = after("6.70 6.90 6.66 6.85", "6.60 6.90 6.55 6.85", "6.90 7.40 6.80 7.30", "7.00 7.05 6.95 7.00");
        var o = run(Map.of("GAPR", gapr), t -> List.of("GAPR"), "0");
        assertThat(o).hasSize(1);
        assertThat(o.getFirst().sentAt()).isEqualTo(at(DAY, 9, 32).plusSeconds(15));
        assertThat(o.getFirst().order().entryLimit()).isEqualByComparingTo("6.64");
        assertThat(o.getFirst().trade().entryTime()).isEqualTo(at(DAY, 9, 33));
        assertThat(o.getFirst().trade().exitReason()).isEqualTo("target");
        assertThat(scans).startsWith(LocalTime.of(9, 31), LocalTime.of(9, 36));
        assertThat(run(Map.of("GAPR", gapr), t -> t.isBefore(LocalTime.of(9, 36)) ? List.of() : List.of("GAPR"), "0")).isEmpty();
    }

    /** The entry waits from 09:32 to 09:37 and is cancelled: no scan at 09:36, the next one at 09:38. */
    @Test
    void noScanWhileAnOrderWaits() throws Exception {
        List<Candle> b = new ArrayList<>(MadeUpQuarter.day(DAY).subList(0, 5));
        for (Instant t = at(DAY, 9, 32); t.isBefore(at(DAY, 16, 0)); t = t.plusSeconds(60)) b.add(bar(t, "8.00", "8.05", "7.95", "8.00", 10_000));
        var o = run(Map.of("GAPR", b), t -> List.of("GAPR"), "0");
        assertThat(o).hasSize(1);
        assertThat(o.getFirst().trade()).isNull();
        assertThat(scans).startsWith(LocalTime.of(9, 31), LocalTime.of(9, 38), LocalTime.of(9, 43));
    }

    /** Late mover: breaks out at 09:40. Dropped by the 09:36 scan, it is no longer watched. */
    @Test
    void aStockThatDropsOutIsNoLongerWatched() throws Exception {
        List<Candle> b = new ArrayList<>(MadeUpQuarter.day(DAY).subList(0, 3));
        for (Instant t = at(DAY, 9, 30); t.isBefore(at(DAY, 9, 40)); t = t.plusSeconds(60)) b.add(bar(t, "6.40", "6.45", "6.35", "6.40", 50_000));
        b.add(bar(at(DAY, 9, 40), "6.45", "6.62", "6.40", "6.60", 80_000));
        for (Instant t = at(DAY, 9, 41); t.isBefore(at(DAY, 16, 0)); t = t.plusSeconds(60)) b.add(bar(t, "6.60", "6.62", "6.55", "6.60", 10_000));
        assertThat(run(Map.of("LATE", b), t -> List.of("LATE"), "0")).hasSize(1);
        assertThat(run(Map.of("LATE", b), t -> t.equals(LocalTime.of(9, 31)) ? List.of("LATE") : List.of(), "0")).isEmpty();
    }

    // ---- amendment 1 of the registered tests, 29 December 2026 (docs/STUDY-AMENDMENT-1.md) ----

    /** GAPR until its signal at 09:32, then the given minutes from 09:32 on; the last one goes on to the close. */
    private static List<Candle> after(String... ohlc) {
        List<Candle> b = new ArrayList<>(MadeUpQuarter.day(DAY).subList(0, 5));
        int k = 0;
        for (Instant t = at(DAY, 9, 32); t.isBefore(at(DAY, 16, 0)); t = t.plusSeconds(60)) {
            String[] x = ohlc[Math.min(k++, ohlc.length - 1)].split(" ");
            b.add(bar(t, x[0], x[1], x[2], x[3], 10_000));
        }
        return b;
    }

    /** The order goes out at 09:32:15. A price of the minute that began at 09:32:00 doesn't fill it, and so uses no cash and no trade of the day; the bot is busy until the order expires. */
    @Test
    void aPriceFromBeforeTheOrderFillsNothing() throws Exception {
        var o = run(Map.of("GAPR", after("6.60 6.90 6.60 6.85", "8.00 8.05 7.95 8.00")), t -> List.of("GAPR"), "0");
        assertThat(o).singleElement().satisfies(x -> {
            assertThat(x.trade()).isNull();
            assertThat(x.edgeTouched()).isTrue();
        });
        assertThat(scans).startsWith(LocalTime.of(9, 31), LocalTime.of(9, 38));
    }

    /** Bought at 5.00, far below the stop: sold there too, at a loss and not at the stop with a gain. The bot is free again the minute after. */
    @Test
    void aGapBelowTheStopIsALossThatTheDayCounts() throws Exception {
        var o = run(Map.of("GAPR", after("6.70 6.90 6.66 6.85", "5.00 5.10 4.90 5.00"), "NEXT", late()), t -> List.of("GAPR", "NEXT"), "0");
        assertThat(o).hasSize(2);
        assertThat(o.getFirst().trade().entryPrice()).isEqualByComparingTo("5.00");
        assertThat(o.getFirst().trade().exitPrice()).isEqualByComparingTo("4.99");
        assertThat(o.getFirst().trade().pnl()).isNegative();
        assertThat(o.getLast().order().instrument().symbol()).isEqualTo("NEXT");
    }

    private static List<Candle> late() {
        List<Candle> b = new ArrayList<>(MadeUpQuarter.day(DAY).subList(0, 3));
        for (Instant t = at(DAY, 9, 30); t.isBefore(at(DAY, 9, 40)); t = t.plusSeconds(60)) b.add(bar(t, "6.40", "6.45", "6.35", "6.40", 50_000));
        b.add(bar(at(DAY, 9, 40), "6.45", "6.62", "6.40", "6.60", 80_000));
        for (Instant t = at(DAY, 9, 41); t.isBefore(at(DAY, 16, 0)); t = t.plusSeconds(60)) b.add(bar(t, "6.60", "6.62", "6.55", "6.60", 10_000));
        return b;
    }

    /** Prices that end at 11:00: how the trade ended isn't known, so neither is the cash nor whether the bot was free. Nothing more is played that day. */
    @Test
    void afterAnOrderWithoutAnAnswerTheDayStops() throws Exception {
        List<Candle> cut = after("6.70 6.90 6.66 6.85", "6.60 6.70 6.50 6.65").stream().filter(b -> b.start().isBefore(at(DAY, 11, 0))).toList();
        var o = run(Map.of("GAPR", cut, "NEXT", late()), t -> List.of("GAPR", "NEXT"), "0");
        assertThat(o).singleElement().satisfies(x -> {
            assertThat(x.outcome()).isEqualTo(nz.co.ksktech.trader.backtest.LaterFills.Outcome.INCOMPLETE);
            assertThat(x.trade()).isNull();
        });
    }

    @Test
    void theWeeklyLimitStopsTheNextDays() throws Exception {
        assertThat(run(Map.of("GAPR", MadeUpQuarter.day(DAY)), t -> List.of("GAPR"), "-159.99")).hasSize(1);
        assertThat(run(Map.of("GAPR", MadeUpQuarter.day(DAY)), t -> List.of("GAPR"), "-160")).isEmpty();
    }

    /** The same file names as price-download's Store.fileName. */
    @Test
    void fileNamesAsTheDownloadWritesThem() {
        assertThat(List.of("BCpA", "BRK.B", "A/B").stream().map(PriceFolder::fileName)).containsExactly("BC_pA", "BRK.B", "A%002FB");
    }
}
