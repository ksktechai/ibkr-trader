package nz.co.ksktech.trader.smallcap;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.ScanHit;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.engine.TradingEngine;
import nz.co.ksktech.trader.history.BarHistory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.smallcap.SmallCapFixture.GAPR;
import static org.assertj.core.api.Assertions.assertThat;

/** The scan log (every scanner row, with its decision) and the nightly minute-bar history built from it. */
class HistoryCaptureTest {

    @TempDir
    Path dir;

    private final SimulatedBroker broker = new SimulatedBroker();
    private final List<String> messages = new ArrayList<>();
    private static final Instrument SECOND = new Instrument("SECO", "SMART", "NYSE", "USD");
    private static final Instrument FUND = new Instrument("LEVX", "SMART", "ARCA", "USD");
    private static final Instrument OTC = new Instrument("OTCX", "SMART", "PINK", "USD");

    @BeforeEach
    void setUp() {
        broker.connect();
        broker.setDaily(GAPR, List.of(bar(at(DAY.minusDays(1), 9, 30), "4.80", "5.10", "4.70", "5.00", 900_000)));
        broker.setExtended(GAPR, DAY, SmallCapFixture.breakout());
        broker.setStockType(FUND, "ETF");
        broker.setScan(List.of(new ScanHit(OTC, 0), new ScanHit(FUND, 1), new ScanHit(GAPR, 2),
                new ScanHit(SECOND, 3)));
    }

    private TradingEngine engine(Instant now) {
        var cfg = TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap",
                "trader.smallcap.max-watched", "1");
        TradingEngine e = new TradingEngine(cfg, broker, messages::add, Clock.fixed(now, ZoneOffset.UTC));
        e.historyPaceMillis(0);
        return e;
    }

    @Test
    void everyScannerRowIsLoggedWithWhatTheBotDidWithIt() throws Exception {
        engine(at(DAY, 9, 32).plusSeconds(15)).smallCapTick();

        List<String> rows = Files.readAllLines(dir.resolve("scans").resolve(DAY + ".csv"));
        assertThat(rows.getFirst()).isEqualTo("time_ny,purpose,rank,symbol,exchange,currency,stock_type,decision");
        assertThat(rows).hasSize(5);
        assertThat(rows.get(1)).contains("trading,0,OTCX,PINK,USD,,\"dropped: not a US listing in USD\"");
        assertThat(rows.get(2)).contains("LEVX,ARCA,USD,ETF,\"dropped: not ordinary shares\"");
        assertThat(rows.get(3)).contains("GAPR,NASDAQ,USD").endsWith("\"watched\"");
        assertThat(rows.get(4)).contains("SECO,NYSE,USD,,\"not watched: already watching 1\"");
    }

    @Test
    void afterTheCloseMinuteBarsAreSavedForEveryUsStockTheScannerShowedOnce() throws Exception {
        engine(at(DAY, 9, 32).plusSeconds(15)).smallCapTick();
        broker.setExtended(FUND, DAY, SmallCapFixture.breakout());
        // SECO: IBKR returns nothing yet, so it is reported missing and tried again at the next run.

        TradingEngine evening = engine(at(DAY, 16, 30));
        String msg = evening.captureHistory();

        BarHistory h = new BarHistory(dir.resolve("history"), ZoneId.of("America/New_York"));
        assertThat(h.has(DAY, "GAPR")).isTrue();
        assertThat(h.has(DAY, "LEVX")).isTrue();      // a dropped ETF's bars are still kept: useful to compare
        assertThat(h.has(DAY, "OTCX")).isFalse();     // not a US listing: the bot could never trade it
        assertThat(h.has(DAY, "SECO")).isFalse();
        assertThat(h.load(DAY, "GAPR")).isEqualTo(SmallCapFixture.breakout());
        assertThat(Files.readAllLines(h.file(DAY, "GAPR")).getFirst()).isEqualTo(BarHistory.HEADER);
        assertThat(msg).contains("saved 1-min bars for 2 stocks", DAY + " (2)", "1 missing");

        // The virtual-trade file: every candidate the rules could have traded (ETFs and foreign rows left out).
        List<String> virtual = Files.readAllLines(dir.resolve("virtual").resolve(DAY + ".csv"));
        assertThat(virtual.getFirst()).isEqualTo(nz.co.ksktech.trader.history.VirtualLog.HEADER);
        assertThat(virtual).hasSize(2);
        assertThat(virtual.get(1)).startsWith("GAPR,NASDAQ,09:32:15,yes,09:32,6.64,6.30,7.32,");
        assertThat(messages).anyMatch(m -> m.startsWith("Virtual trades " + DAY) && m.contains("1 signal"));

        // Next morning's catch-up only fetches what's still missing.
        broker.setExtended(SECOND, DAY, SmallCapFixture.breakout());
        messages.clear();
        String catchUp = engine(at(DAY.plusDays(1), 8, 0)).captureHistory();
        assertThat(h.has(DAY, "SECO")).isTrue();
        assertThat(catchUp).contains("saved 1-min bars for 1 stock " + DAY + " (1)").doesNotContain("missing");
        // New bars for that day: the virtual trades are worked out again, now with SECO (outside the watch list).
        List<String> again = Files.readAllLines(dir.resolve("virtual").resolve(DAY + ".csv"));
        assertThat(again).hasSize(3);
        assertThat(again.get(2)).startsWith("SECO,NYSE,09:32:15,no,");

        // Nothing left to do: no message at all.
        messages.clear();
        assertThat(engine(at(DAY.plusDays(1), 16, 30)).captureHistory()).isEmpty();
        assertThat(messages).isEmpty();
    }

    /** Night minutes are kept in our history, and the virtual trades don't use them. */
    @Test
    void nightMinutesAreSavedButNotUsed() throws Exception {
        broker.setExtended(GAPR, DAY, SmallCapFixture.withNight(SmallCapFixture.breakout()));
        engine(at(DAY, 9, 32).plusSeconds(15)).smallCapTick();
        engine(at(DAY, 16, 30)).captureHistory();
        BarHistory h = new BarHistory(dir.resolve("history"), ZoneId.of("America/New_York"));
        assertThat(h.load(DAY, "GAPR")).isEqualTo(SmallCapFixture.withNight(SmallCapFixture.breakout()));
        assertThat(Files.readAllLines(dir.resolve("virtual").resolve(DAY + ".csv")).get(1)).startsWith("GAPR,NASDAQ,09:32:15,yes,09:32,6.64,6.30,7.32,");
    }

    @Test
    void theWeeklySummaryIsFollowedByTheWorseFillsReport() throws Exception {
        engine(at(DAY, 9, 32).plusSeconds(15)).smallCapTick();
        engine(at(DAY, 16, 30)).captureHistory();
        int orders = broker.orders().size();
        messages.clear();
        String week = engine(at(DAY, 16, 40)).weeklySummary();
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0)).isEqualTo(week).startsWith("Week ").doesNotContain("worse fills");
        assertThat(messages.get(1)).startsWith("Small caps with worse fills").contains("TOO FEW TO JUDGE");
        var mon = nz.co.ksktech.trader.history.WeeklyReport.monday(DAY);
        assertThat(Files.readString(dir.resolve("weekly").resolve(mon + "-worse-fills.txt")).strip()).isEqualTo(messages.get(1));
        assertThat(broker.orders()).as("a report never orders").hasSize(orders);
    }

    @Test
    void aBrokenFileStopsOnlyTheWorseFillsReport() throws Exception {
        Files.createDirectories(dir.resolve("virtual"));
        Files.writeString(dir.resolve("virtual").resolve("2026-01-05.csv"), "X,NYSE,09:31,no,rubbish\n");
        String week = engine(at(DAY, 16, 40)).weeklySummary();
        assertThat(week).startsWith("Week ");
        assertThat(messages).hasSize(2);
        assertThat(messages.get(1)).startsWith("Worse-fills report failed (the weekly summary is not affected)");
    }

    @Test
    void theOpeningRangeBotSendsNoWorseFillsReport() {
        var cfg = TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "orb");
        new TradingEngine(cfg, broker, messages::add, Clock.fixed(at(DAY, 16, 40), ZoneOffset.UTC)).weeklySummary();
        assertThat(messages).hasSize(1);
    }

    @Test
    void noScansMeansNoHistoryWorkAndNoMessage() {
        assertThat(engine(at(DAY, 16, 30)).captureHistory()).isEmpty();
        assertThat(messages).isEmpty();
    }
}
