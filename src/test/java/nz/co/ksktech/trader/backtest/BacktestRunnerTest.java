package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class BacktestRunnerTest {

    @Test
    void downloadsOnceCachesAndWritesReport(@TempDir Path dir) throws Exception {
        TraderConfig cfg = TestSupport.config("trader.data-dir", dir.toString());
        SimulatedBroker broker = new SimulatedBroker();
        List<Candle> daily = new ArrayList<>();
        LocalDate d = DAY.minusDays(30);
        while (!d.isAfter(DAY)) {
            if (d.getDayOfWeek().getValue() <= 5) {
                daily.add(bar(at(d, 9, 30), "29", "30.2", "28.8", "29.5", 1_000_000));
                broker.setIntraday(SOXL, d, List.of(
                        bar(at(d, 9, 30), "29", "29.5", "28.9", "29.2", 50_000),
                        bar(at(d, 15, 55), "29.4", "30.2", "28.8", "29.5", 80_000)));
            }
            d = d.plusDays(1);
        }
        broker.setDaily(SOXL, daily);
        List<String> sent = new ArrayList<>();
        BacktestRunner runner = new BacktestRunner(true, 10, 0, new BigDecimal("1000"), cfg, null, sent::add,
                Clock.fixed(at(DAY.plusDays(1), 20, 0), ZoneOffset.UTC));

        BacktestResult first = runner.run(broker);

        assertThat(first.daysTested()).isPositive();
        assertThat(Files.list(dir.resolve("backtest-cache/SOXL"))).isNotEmpty();
        assertThat(Files.list(dir.resolve("backtest"))).anyMatch(p -> p.getFileName().toString().startsWith("report-"));
        String text = Files.readString(Files.list(dir.resolve("backtest"))
                .filter(p -> p.getFileName().toString().startsWith("report-")).findFirst().orElseThrow());
        if (first.trades().isEmpty()) assertThat(text).doesNotContain("Honesty checks");
        else assertThat(text).contains("Honesty checks", "Monte Carlo", "SPY");
        assertThat(sent).anyMatch(m -> m.startsWith("Backtest started"));
        assertThat(sent).anyMatch(m -> m.startsWith("Backtest finished"));

        // Second run: everything comes from the cache.
        broker.reset();
        broker.setDaily(SOXL, daily);
        sent.clear();
        runner.run(broker);
        assertThat(sent).anyMatch(m -> m.contains("0 sessions to download"));
    }

    @Test
    void unknownSymbolIsSkippedAndReported(@TempDir Path dir) throws Exception {
        TraderConfig cfg = TestSupport.config("trader.data-dir", dir.toString(),
                "trader.instruments[2].symbol", "NOPE", "trader.instruments[2].primary-exchange", "NASDAQ",
                "trader.instruments[2].currency", "USD", "trader.instruments[2].live", "false");
        SimulatedBroker broker = new SimulatedBroker() {
            @Override
            public List<Candle> dailyBars(nz.co.ksktech.trader.core.Instrument i, int days) {
                if (i.symbol().equals("NOPE")) throw new IllegalStateException("No security definition (200)");
                return super.dailyBars(i, days);
            }
        };
        List<Candle> daily = new ArrayList<>();
        LocalDate d = DAY.minusDays(30);
        while (!d.isAfter(DAY)) {
            if (d.getDayOfWeek().getValue() <= 5) {
                daily.add(bar(at(d, 9, 30), "29", "30.2", "28.8", "29.5", 1_000_000));
                broker.setIntraday(SOXL, d, List.of(bar(at(d, 9, 30), "29", "29.5", "28.9", "29.2", 50_000)));
            }
            d = d.plusDays(1);
        }
        broker.setDaily(SOXL, daily);
        List<String> sent = new ArrayList<>();
        new BacktestRunner(true, 10, 0, new BigDecimal("1000"), cfg, null, sent::add,
                Clock.fixed(at(DAY.plusDays(1), 20, 0), ZoneOffset.UTC)).run(broker);

        assertThat(sent).anyMatch(m -> m.startsWith("Backtest finished") && m.contains("1 download problem"));
        Path report = Files.list(dir.resolve("backtest")).filter(p -> p.getFileName().toString().startsWith("report-"))
                .findFirst().orElseThrow();
        assertThat(Files.readString(report)).contains("NOPE skipped: No security definition (200)")
                .contains("Each symbol on its own");
    }

    /** Broker whose connection drops after a number of history requests; reconnecting may or may not work. */
    static class DroppingBroker extends SimulatedBroker {
        int requests;
        final int dropAfter;
        final boolean reconnectWorks;
        boolean down;
        int reconnects;

        DroppingBroker(int dropAfter, boolean reconnectWorks) {
            this.dropAfter = dropAfter;
            this.reconnectWorks = reconnectWorks;
        }

        @Override
        public List<Candle> intradayBars(nz.co.ksktech.trader.core.Instrument i, LocalDate d) {
            if (++requests == dropAfter) down = true;
            if (down) throw new IllegalStateException("504 Not connected");
            return super.intradayBars(i, d);
        }

        @Override
        public boolean isConnected() {
            return !down;
        }

        @Override
        public void connect() {
            reconnects++;
            if (reconnectWorks) down = false;
        }
    }

    private static List<Candle> fillSoxl(SimulatedBroker broker) {
        List<Candle> daily = new ArrayList<>();
        LocalDate d = DAY.minusDays(30);
        while (!d.isAfter(DAY)) {
            if (d.getDayOfWeek().getValue() <= 5) {
                daily.add(bar(at(d, 9, 30), "29", "30.2", "28.8", "29.5", 1_000_000));
                broker.setIntraday(SOXL, d, List.of(bar(at(d, 9, 30), "29", "29.5", "28.9", "29.2", 50_000)));
            }
            d = d.plusDays(1);
        }
        broker.setDaily(SOXL, daily);
        return daily;
    }

    @Test
    void reconnectsAfterTheConnectionDrops(@TempDir Path dir) throws Exception {
        TraderConfig cfg = TestSupport.config("trader.data-dir", dir.toString());
        DroppingBroker broker = new DroppingBroker(5, true);
        fillSoxl(broker);
        BacktestRunner runner = new BacktestRunner(true, 10, 0, new BigDecimal("1000"), cfg, null, m -> { },
                Clock.fixed(at(DAY.plusDays(1), 20, 0), ZoneOffset.UTC));
        runner.retryWaitMillis = 0;
        runner.run(broker);

        assertThat(broker.reconnects).isPositive();
        long cached;
        try (var files = Files.list(dir.resolve("backtest-cache/SOXL"))) {
            cached = files.count();
        }
        assertThat(cached).isGreaterThanOrEqualTo(10);   // every day downloaded despite the drop
    }

    @Test
    void stopsDownloadingWhenIbkrStaysUnreachable(@TempDir Path dir) throws Exception {
        TraderConfig cfg = TestSupport.config("trader.data-dir", dir.toString());
        DroppingBroker broker = new DroppingBroker(3, false);
        fillSoxl(broker);
        List<String> sent = new ArrayList<>();
        BacktestRunner runner = new BacktestRunner(true, 20, 0, new BigDecimal("1000"), cfg, null, sent::add,
                Clock.fixed(at(DAY.plusDays(1), 20, 0), ZoneOffset.UTC));
        runner.retryWaitMillis = 0;
        runner.run(broker);

        // 2 good days, then exactly MAX_CONSECUTIVE_FAILURES failed days (2 attempts each), then it stops
        assertThat(broker.requests).isEqualTo(2 + 2 * BacktestRunner.MAX_CONSECUTIVE_FAILURES);
        assertThat(sent).anyMatch(m -> m.startsWith("Backtest: Download stopped"));
        assertThat(sent).anyMatch(m -> m.startsWith("Backtest finished"));
    }

    @Test
    void downloadsSeveralDaysPerRequestWhenTheBrokerCan(@TempDir Path dir) throws Exception {
        TraderConfig cfg = TestSupport.config("trader.data-dir", dir.toString());
        List<LocalDate> tradingDays = new ArrayList<>();
        int[] rangeCalls = {0}, dayCalls = {0};
        SimulatedBroker broker = new SimulatedBroker() {
            @Override
            public Map<LocalDate, List<Candle>> intradayBarsRange(nz.co.ksktech.trader.core.Instrument i,
                                                                 LocalDate lastDay, int n) {
                rangeCalls[0]++;
                int end = tradingDays.indexOf(lastDay);
                Map<LocalDate, List<Candle>> m = new java.util.TreeMap<>();
                for (LocalDate d : tradingDays.subList(end - n + 1, end + 1)) m.put(d, super.intradayBars(i, d));
                return m;
            }

            @Override
            public List<Candle> intradayBars(nz.co.ksktech.trader.core.Instrument i, LocalDate d) {
                dayCalls[0]++;
                return super.intradayBars(i, d);
            }
        };
        fillSoxl(broker).forEach(c -> tradingDays.add(c.start().atZone(ZoneOffset.UTC).toLocalDate()));
        BacktestRunner runner = new BacktestRunner(true, 10, 0, new BigDecimal("1000"), cfg, null, m -> { },
                Clock.fixed(at(DAY.plusDays(1), 20, 0), ZoneOffset.UTC));
        runner.run(broker);

        long cached;
        try (var files = Files.list(dir.resolve("backtest-cache/SOXL"))) {
            cached = files.count();
        }
        assertThat(cached).isGreaterThanOrEqualTo(10);
        assertThat(rangeCalls[0]).isEqualTo((int) Math.ceil(cached / 10.0));   // 10 sessions per request
        assertThat(dayCalls[0]).isZero();
    }

    @Test
    void daysWithoutIbkrDataAreSkippedNotCountedAsFailures(@TempDir Path dir) throws Exception {
        TraderConfig cfg = TestSupport.config("trader.data-dir", dir.toString());
        SimulatedBroker broker = new SimulatedBroker() {
            @Override
            public List<Candle> intradayBars(nz.co.ksktech.trader.core.Instrument i, LocalDate d) {
                if (d.isBefore(DAY.minusDays(7))) {   // "not listed yet"
                    throw new IllegalStateException("IB 162: Historical Market Data Service error message:"
                            + "HMDS query returned no data: SOXL@SMART Trades");
                }
                return super.intradayBars(i, d);
            }
        };
        fillSoxl(broker);
        List<String> sent = new ArrayList<>();
        BacktestRunner runner = new BacktestRunner(true, 20, 0, new BigDecimal("1000"), cfg, null, sent::add,
                Clock.fixed(at(DAY.plusDays(1), 20, 0), ZoneOffset.UTC));
        runner.retryWaitMillis = 0;
        runner.run(broker);

        assertThat(sent).noneMatch(m -> m.contains("Download stopped"));
        Path report;
        try (var files = Files.list(dir.resolve("backtest"))) {
            report = files.filter(p -> p.getFileName().toString().startsWith("report-")).findFirst().orElseThrow();
        }
        assertThat(Files.readString(report)).containsPattern("SOXL: \\d+ day\\(s\\) with no IBKR intraday data");
        assertThat(BacktestRunner.isNoData(new RuntimeException("x", new IllegalStateException(
                "HMDS query returned no data")))).isTrue();
    }

    @Test
    void rangeStudyDownloadsTheStudySymbolsAndWritesItsOwnReport(@TempDir Path dir) throws Exception {
        TraderConfig cfg = TestSupport.config("trader.data-dir", dir.toString());
        SimulatedBroker broker = new SimulatedBroker();
        nz.co.ksktech.trader.core.Instrument iwm = BacktestRunner.etf("IWM");
        List<Candle> daily = new ArrayList<>();
        LocalDate d = DAY.minusDays(30);
        while (!d.isAfter(DAY)) {
            if (d.getDayOfWeek().getValue() <= 5) {
                daily.add(bar(at(d, 9, 30), "200", "203", "199", "202", 1_000_000));
                broker.setIntraday(iwm, d, List.of(
                        bar(at(d, 9, 30), "200", "201", "199.5", "200.5", 50_000),
                        bar(at(d, 9, 35), "200.5", "200.8", "199", "199.5", 50_000),
                        bar(at(d, 9, 40), "199.5", "200.6", "199.2", "200", 50_000),
                        bar(at(d, 9, 45), "200.9", "201.3", "200.9", "201.2", 50_000),
                        bar(at(d, 9, 50), "201.2", "202.8", "201.1", "202.7", 50_000),
                        bar(at(d, 15, 45), "202.7", "202.9", "202.5", "202.8", 50_000)));
            }
            d = d.plusDays(1);
        }
        broker.setDaily(iwm, daily);
        List<String> sent = new ArrayList<>();
        BacktestRunner runner = new BacktestRunner(true, 10, 0, new BigDecimal("1000"), cfg, null, sent::add,
                Clock.fixed(at(DAY.plusDays(1), 20, 0), ZoneOffset.UTC));
        runner.study = "range";
        runner.studySymbols = "IWM";

        assertThat(runner.run(broker)).isNull();

        assertThat(Files.list(dir.resolve("backtest-cache/IWM"))).isNotEmpty();
        Path report = Files.list(dir.resolve("backtest"))
                .filter(p -> p.getFileName().toString().startsWith("range-study-")).findFirst().orElseThrow();
        assertThat(Files.readString(report)).contains("=== IWM ===", "his rules", "chart exit");
        assertThat(Files.list(dir.resolve("backtest")))
                .anyMatch(p -> p.getFileName().toString().startsWith("range-trades-"));
        assertThat(sent).anyMatch(m -> m.startsWith("Range study started"));
        assertThat(sent).anyMatch(m -> m.startsWith("Range study finished"));
    }
}
