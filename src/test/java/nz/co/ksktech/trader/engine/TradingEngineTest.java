package nz.co.ksktech.trader.engine;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.notify.Notifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import nz.co.ksktech.trader.broker.OrderUpdate;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class TradingEngineTest {

    @TempDir
    Path dir;

    private final SimulatedBroker broker = new SimulatedBroker();
    private final List<String> messages = new ArrayList<>();
    private final Notifier notifier = messages::add;
    private TraderConfig cfg;

    @BeforeEach
    void setUp() {
        cfg = TestSupport.config("trader.data-dir", dir.toString());
        broker.connect();
        // Daily history: 14 past sessions, the last one with high 30.20 and close 29.50.
        List<Candle> daily = new ArrayList<>();
        LocalDate d = DAY.minusDays(20);
        while (daily.size() < 14) {
            if (d.getDayOfWeek().getValue() <= 5) {
                daily.add(bar(at(d, 9, 30), "29.00", "30.20", "28.80", "29.50", 5_000_000));
                // each past session had a quiet 150k opening range
                broker.setIntraday(SOXL, d, List.of(
                        bar(at(d, 9, 30), "29", "29.5", "28.9", "29.2", 50_000),
                        bar(at(d, 9, 35), "29.2", "29.4", "29.0", "29.1", 50_000),
                        bar(at(d, 9, 40), "29.1", "29.3", "29.0", "29.2", 50_000)));
            }
            d = d.plusDays(1);
        }
        broker.setDaily(SOXL, daily);
        broker.setIntraday(SOXL, DAY, session(DAY, "30.10",
                List.<String[]>of(new String[]{"30.85", "31.30", "30.80", "31.20", "120000"})));
    }

    private TradingEngine engineAt(Instant now) {
        return new TradingEngine(cfg, broker, notifier, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void fullDaySendsOneBracketFlattensAndReports() {
        engineAt(at(DAY, 9, 20)).prepareDay();

        TradingEngine morning = engineAt(at(DAY, 9, 50));
        morning.tick();
        assertThat(broker.orders()).hasSize(1);
        assertThat(broker.orders().getFirst().quantity()).isEqualTo(15);
        assertThat(messages).anyMatch(m -> m.startsWith("BUY 15 SOXL"));

        engineAt(at(DAY, 9, 51)).tick();  // new instance = restart; journal still says one trade today
        assertThat(broker.orders()).hasSize(1);

        broker.emit(update(OrderUpdate.Role.ENTRY, OrderUpdate.Status.FILLED, 15, "31.22", ""));
        assertThat(engineAt(at(DAY, 15, 50)).flattenForClose()).isFalse();   // cancels the stop and target first
        assertThat(broker.cancelRequests()).containsExactly("SOXL");
        assertThat(broker.closes()).isEmpty();
        assertThat(engineAt(at(DAY, 15, 51)).flattenForClose()).isFalse();   // cancels confirmed: sell
        assertThat(broker.closes()).containsExactly("15 SOXL");
        assertThat(broker.positions()).isEmpty();
        assertThat(engineAt(at(DAY, 15, 52)).flattenForClose()).isTrue();    // IBKR shows nothing left
        assertThat(messages).anyMatch(m -> m.startsWith("Closed before the bell: [15 SOXL]"));

        broker.setRealisedToday(new BigDecimal("-14.60"));
        engineAt(at(DAY, 16, 10)).dailySummary();
        assertThat(messages).anyMatch(m -> m.contains("realised -14.60"));
    }

    /** Also outside small-cap mode: no buy order while an earlier one may still buy. */
    @Test
    void noOrderWhileAnEarlierOneMayStillBuy() {
        broker.setEntriesNotEnded(1);
        engineAt(at(DAY, 9, 50)).tick();
        assertThat(broker.orders()).isEmpty();
        broker.setEntriesNotEnded(0);
        engineAt(at(DAY, 9, 51)).tick();
        assertThat(broker.orders()).hasSize(1);
    }

    @Test
    void noTradeWhilePaused() {
        TradingEngine e = engineAt(at(DAY, 9, 50));
        e.pause("test");
        e.tick();
        assertThat(broker.orders()).isEmpty();
        assertThat(e.status()).contains("PAUSED: test");
    }

    @Test
    void weeklyLossLimitPausesTheBot() {
        TradingEngine e = engineAt(at(DAY, 16, 10));
        broker.setRealisedToday(new BigDecimal("-41.00"));
        e.dailySummary();
        assertThat(messages).anyMatch(m -> m.startsWith("PAUSED: weekly loss limit"));

        engineAt(at(DAY.plusDays(1), 9, 50)).tick();
        assertThat(broker.orders()).isEmpty();
    }

    /** Without IBKR's day result (no answer, or no exchange rate) the loss must still count for the week. */
    @Test
    void daySummaryUsesTheBotsOwnFigureWhenIbkrHasNone() {
        SimulatedBroker silent = new SimulatedBroker() {
            @Override
            public BigDecimal realisedPnlToday() {
                throw new IllegalStateException("no USD exchange rate");
            }
        };
        silent.connect();
        var journal = new nz.co.ksktech.trader.journal.TradeJournal(dir.resolve("journal.jsonl"), ET);
        journal.record(new nz.co.ksktech.trader.journal.JournalEvent(at(DAY, 10, 0),
                nz.co.ksktech.trader.journal.JournalEvent.Type.EXITED, "SOXL", 15L, BigDecimal.ONE, null, null,
                new BigDecimal("-41.00"), "stop-loss order 3"));
        var cfg = TestSupport.config("trader.data-dir", dir.toString());
        new TradingEngine(cfg, silent, messages::add, java.time.Clock.fixed(at(DAY, 16, 10), java.time.ZoneOffset.UTC))
                .dailySummary();
        assertThat(messages).anyMatch(m -> m.startsWith("Day summary") && m.contains("realised -41.00 USD")
                && m.contains("the bot's own figure"));
        assertThat(messages).anyMatch(m -> m.startsWith("PAUSED: weekly loss limit"));
    }

    @Test
    void skipsWhenCashIsTooLow() {
        broker.setAccount(new nz.co.ksktech.trader.core.AccountState(new BigDecimal("20"), new BigDecimal("20")));
        engineAt(at(DAY, 9, 50)).tick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages).anyMatch(m -> m.startsWith("Skipped SOXL"));
    }

    @Test
    void statusStillAnswersWhenTheBrokerFails() {
        SimulatedBroker failing = new SimulatedBroker() {
            @Override
            public java.util.List<nz.co.ksktech.trader.core.Position> positions() {
                throw new IllegalStateException("IB request failed: positions");
            }
        };
        failing.connect();
        TradingEngine e = new TradingEngine(cfg, failing, notifier, Clock.fixed(at(DAY, 9, 50), ZoneOffset.UTC));
        assertThat(e.status()).contains("positions ? (IB request failed: positions)");
    }

    @Test
    void noOrderIsSentWhenTheJournalCannotBeWritten() throws Exception {
        Path blocked = dir.resolve("blocked");
        java.nio.file.Files.writeString(blocked, "a file where the data folder should be");
        TraderConfig broken = TestSupport.config("trader.data-dir", blocked.toString());
        TradingEngine e = new TradingEngine(broken, broker, notifier, Clock.fixed(at(DAY, 9, 50), ZoneOffset.UTC));
        e.prepareDay();
        e.tick();
        assertThat(broker.orders()).isEmpty();
    }

    @Test
    void morningMessageShowsLevelsAndCash() {
        engineAt(at(DAY, 9, 20)).prepareDay();
        String ready = messages.stream().filter(m -> m.startsWith("Ready for 2026-12-16")).findFirst().orElseThrow();
        assertThat(ready).contains("SOXL: prev high 30.20, close 29.50, avg opening volume 150000");
        assertThat(ready).contains("SOXS: NO DATA, will not trade");
        assertThat(ready).contains("USD cash: 1000.00 | OK: up to 600.00 USD per trade");
    }

    @Test
    void backtestOnlySymbolsAreIgnoredByTheLiveBot() {
        cfg = TestSupport.config("trader.data-dir", dir.toString(),
                "trader.instruments[2].symbol", "NVDA", "trader.instruments[2].primary-exchange", "NASDAQ",
                "trader.instruments[2].currency", "USD", "trader.instruments[2].live", "false");
        engineAt(at(DAY, 9, 20)).prepareDay();
        String ready = messages.stream().filter(m -> m.startsWith("Ready for")).findFirst().orElseThrow();
        assertThat(ready).contains("SOXL:").doesNotContain("NVDA");
    }

    @Test
    void cashAndStatusReconnectWhenTheGatewayCameUpAfterTheBot() {
        TradingEngine engine = engineAt(at(DAY, 21, 0));    // evening: no heartbeat runs
        broker.disconnect();
        assertThat(engine.cash()).startsWith("USD cash: 1000.00");
        broker.disconnect();
        assertThat(engine.status()).doesNotContain("broker disconnected");
    }

    @Test
    void cashSaysDisconnectedWhenTheGatewayIsReallyDown() {
        TradingEngine engine = engineAt(at(DAY, 21, 0));
        broker.disconnect();
        broker.refuseConnect(true);
        assertThat(engine.cash()).isEqualTo("USD cash: ? (broker disconnected)");
    }

    @Test
    void cashWarnsWhenThereIsNoUsd() {
        broker.setAccount(new nz.co.ksktech.trader.core.AccountState(BigDecimal.ZERO, BigDecimal.ZERO));
        assertThat(engineAt(at(DAY, 9, 20)).cash()).startsWith("USD cash: 0 | WARNING: not enough USD");
    }

    @Test
    void cashShowsOtherCurrenciesToConvert() {
        broker.setAccount(new nz.co.ksktech.trader.core.AccountState(BigDecimal.ZERO, BigDecimal.ZERO,
                java.util.Map.of("NZD", new BigDecimal("1000000"))));
        assertThat(engineAt(at(DAY, 9, 20)).cash())
                .startsWith("USD cash: 0 | WARNING")
                .endsWith("other cash: NZD 1000000.00");
    }

    private static OrderUpdate update(OrderUpdate.Role role, OrderUpdate.Status status, long qty, String price, String msg) {
        return new OrderUpdate("41", role, "SOXL", status, qty, new BigDecimal(price), msg);
    }

    @Test
    void entryExpiresAtTheEndOfTheEntryWindow() {
        engineAt(at(DAY, 9, 50)).tick();
        assertThat(broker.expiries()).containsExactly(at(DAY, 11, 30));
    }

    @Test
    void fillThenTargetIsReportedWithResultAfterFees() {
        TradingEngine e = engineAt(at(DAY, 10, 0));
        broker.emit(update(OrderUpdate.Role.ENTRY, OrderUpdate.Status.FILLED, 15, "31.22", ""));
        broker.emit(update(OrderUpdate.Role.TAKE_PROFIT, OrderUpdate.Status.FILLED, 15, "32.92", ""));
        // (32.92 - 31.22) x 15 = 25.50, minus 2 x $1 commission
        assertThat(messages).contains("Filled: bought 15 SOXL at 31.22",
                "Target hit: sold 15 SOXL at 32.92, about +$23.50 after fees");
    }

    @Test
    void stopOutIsReportedAsALoss() {
        engineAt(at(DAY, 10, 0));
        broker.emit(update(OrderUpdate.Role.ENTRY, OrderUpdate.Status.FILLED, 15, "31.22", ""));
        broker.emit(update(OrderUpdate.Role.STOP_LOSS, OrderUpdate.Status.FILLED, 15, "30.38", ""));
        // (30.38 - 31.22) x 15 = -12.60, minus 2.00 fees
        assertThat(messages).contains("Stopped out: sold 15 SOXL at 30.38, about -$14.60 after fees");
    }

    @Test
    void rejectionIsReportedWithIbkrReason() {
        engineAt(at(DAY, 10, 0));
        broker.emit(update(OrderUpdate.Role.ENTRY, OrderUpdate.Status.REJECTED, 0, "0",
                "201: Order rejected - reason: insufficient funds"));
        assertThat(messages).contains(
                "REJECTED by IBKR: SOXL entry order 41: 201: Order rejected - reason: insufficient funds");
    }

    @Test
    void unfilledEntryAtWindowEndIsReportedOnce_siblingCancelsAreSilent() {
        engineAt(at(DAY, 11, 30));
        broker.emit(update(OrderUpdate.Role.ENTRY, OrderUpdate.Status.CANCELLED, 0, "0", ""));
        broker.emit(update(OrderUpdate.Role.TAKE_PROFIT, OrderUpdate.Status.CANCELLED, 0, "0", ""));
        assertThat(messages).containsExactly(
                "No fill: the SOXL entry was not filled by 11:30 NY and has been cancelled.");
    }

    @Test
    void partialFillKeepsTheBoughtShares() {
        engineAt(at(DAY, 11, 30));
        broker.emit(update(OrderUpdate.Role.ENTRY, OrderUpdate.Status.CANCELLED, 6, "31.24", ""));
        broker.emit(update(OrderUpdate.Role.CLOSE, OrderUpdate.Status.FILLED, 6, "31.50", ""));
        assertThat(messages).contains("Partly filled: bought 6 SOXL at 31.24; the rest was cancelled by 11:30 NY.",
                "Closed at market: sold 6 SOXL at 31.50, about -$0.44 after fees");
    }

    @Test
    void staleEntriesAreCancelledAfterTheWindow() {
        engineAt(at(DAY, 9, 50)).tick();
        assertThat(broker.openEntries()).hasSize(1);
        engineAt(at(DAY, 11, 31)).cancelStaleEntries();
        assertThat(broker.openEntries()).isEmpty();
    }

    @Test
    void lostConnectionIsAlertedOnceThenRestored() {
        TradingEngine e = engineAt(at(DAY, 10, 0));
        broker.disconnect();
        broker.refuseConnect(true);
        e.heartbeat();
        e.heartbeat();
        assertThat(messages.stream().filter(m -> m.startsWith("WARNING: IBKR connection LOST"))).hasSize(1);
        broker.refuseConnect(false);
        e.heartbeat();
        assertThat(messages).contains("IBKR connection restored.");
        assertThat(broker.isConnected()).isTrue();
    }

    @Test
    void tickReconnectsAfterAGatewayRestart() {
        engineAt(at(DAY, 9, 20)).prepareDay();
        broker.disconnect();
        engineAt(at(DAY, 9, 50)).tick();
        assertThat(broker.isConnected()).isTrue();
        assertThat(broker.orders()).hasSize(1);
    }

    @Test
    void halfDayFlattensTenMinutesBeforeTheEarlyCloseOnce() {
        broker.setClose(DAY, java.time.LocalTime.of(13, 0));
        TestSupport.MutableClock clock = new TestSupport.MutableClock(at(DAY, 9, 20));
        TradingEngine e = new TradingEngine(cfg, broker, notifier, clock);
        e.prepareDay();
        assertThat(messages).anyMatch(m -> m.contains("HALF DAY: market closes 13:00 NY, anything open is sold at 12:50 NY"));
        clock.set(at(DAY, 9, 50));
        e.tick();
        broker.emit(update(OrderUpdate.Role.ENTRY, OrderUpdate.Status.FILLED, 15, "31.22", ""));
        clock.set(at(DAY, 12, 49));
        e.flattenIfDue();
        assertThat(broker.flattenCalls()).isZero();
        for (int m = 50; m <= 55; m++) {
            clock.set(at(DAY, 12, m));
            e.flattenIfDue();
        }
        assertThat(broker.flattenCalls()).isEqualTo(1);
        assertThat(broker.closes()).containsExactly("15 SOXL");
    }

    @Test
    void normalDayFlattensAt1550() {
        TestSupport.MutableClock clock = new TestSupport.MutableClock(at(DAY, 9, 50));
        TradingEngine e = new TradingEngine(cfg, broker, notifier, clock);
        e.tick();
        broker.emit(update(OrderUpdate.Role.ENTRY, OrderUpdate.Status.FILLED, 15, "31.22", ""));
        clock.set(at(DAY, 15, 49));
        e.flattenIfDue();
        assertThat(broker.flattenCalls()).isZero();
        clock.set(at(DAY, 15, 50));
        e.flattenIfDue();
        assertThat(broker.flattenCalls()).isEqualTo(1);
    }

    @Test
    void holidayMeansNoTrading() {
        broker.setClose(DAY, null);
        TradingEngine e = engineAt(at(DAY, 9, 50));
        e.tick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages).contains("Market closed today (2026-12-16): no trading.");
    }

    @Test
    void endOfDayComparisonReplaysTheOpeningRangeDay() {
        engineAt(at(DAY, 9, 20)).prepareDay();
        engineAt(at(DAY, 9, 50)).tick();
        assertThat(broker.orders()).hasSize(1);

        String msg = engineAt(at(DAY, 16, 20)).reconcileDay();

        assertThat(msg).contains("(orb)", "Backtest: BUY 15 SOXL", "Paper:    BUY 15 SOXL", "OK, same trade");
        assertThat(dir.resolve("reconcile").resolve("reconcile.csv")).exists();
        assertThat(broker.orders()).hasSize(1);
    }

    @Test
    void forwardRecordReadsSpyBarsAndPlacesNoOrders() throws Exception {
        var spy = nz.co.ksktech.trader.backtest.BacktestRunner.etf("SPY");
        LocalDate d = LocalDate.of(2026, 12, 23);   // after the study's data, so it may be recorded
        List<Candle> bars = new ArrayList<>();
        String[][] first = {{"100", "101", "99.5", "100.5"}, {"100.5", "100.8", "99", "99.5"}, {"99.5", "100.6", "99.2", "100"},
                {"100.9", "101.3", "100.9", "101.2"}, {"101.2", "103.1", "101.1", "103"}};
        java.time.LocalTime t = java.time.LocalTime.of(9, 30);
        for (int k = 0; t.isBefore(java.time.LocalTime.of(16, 0)); k++, t = t.plusMinutes(5)) {
            String[] b = k < first.length ? first[k] : new String[]{"103", "103", "103", "103"};
            bars.add(bar(at(d, t.getHour(), t.getMinute()), b[0], b[1], b[2], b[3], 1000));
        }
        broker.setIntraday(spy, d, bars);

        TradingEngine before = engineAt(at(d, 15, 0));
        assertThat(before.recordForward()).isTrue();
        Path csv = dir.resolve("forward").resolve("spy-chart-exit.csv");
        assertThat(java.nio.file.Files.exists(csv)).isFalse();   // today isn't finished yet

        TradingEngine after = engineAt(at(d, 16, 25));
        assertThat(after.recordForward()).isTrue();
        assertThat(java.nio.file.Files.readString(csv)).contains(d + ",spy-chart-exit-v1,long");
        assertThat(after.recordForward()).isTrue();
        assertThat(java.nio.file.Files.readAllLines(csv)).hasSize(2);   // header + one day, not repeated
        assertThat(broker.orders()).isEmpty();
        assertThat(after.forwardRecordLine()).contains("1 trade(s)");
    }

    private static final nz.co.ksktech.trader.core.Instrument SPY = nz.co.ksktech.trader.backtest.BacktestRunner.etf("SPY");
    private static final LocalDate EVE = LocalDate.of(2026, 12, 24), HOLIDAY = LocalDate.of(2026, 12, 25);

    /** A quiet day, 9:30 to 13:00. */
    private static List<Candle> quietDay(LocalDate d) {
        List<Candle> bars = new ArrayList<>();
        for (java.time.LocalTime t = java.time.LocalTime.of(9, 30); t.isBefore(java.time.LocalTime.of(13, 0)); t = t.plusMinutes(5)) {
            bars.add(bar(at(d, t.getHour(), t.getMinute()), "100", "101", "99", "100", 1000));
        }
        return bars;
    }

    private String forwardRows() throws Exception {
        Path csv = dir.resolve("forward").resolve("spy-chart-exit.csv");
        return java.nio.file.Files.exists(csv) ? java.nio.file.Files.readString(csv) : "";
    }

    /** What the real gateway did on 25 December 2026: the day before's bars, whatever holiday it is asked for. */
    @Test
    void forwardRecordSkipsAHolidayAndLaterDaysAreStillRecorded() throws Exception {
        broker.setIntraday(SPY, EVE, quietDay(EVE));
        broker.setIntraday(SPY, HOLIDAY, quietDay(EVE));
        broker.setClose(HOLIDAY, null);
        assertThat(engineAt(at(HOLIDAY, 16, 25)).recordForward()).as("a holiday is not a failure").isTrue();
        assertThat(forwardRows()).contains(EVE + ",").doesNotContain(HOLIDAY + ",");

        LocalDate monday = LocalDate.of(2026, 12, 28);   // IBKR no longer lists the holiday's hours: the bars' dates decide
        broker.setIntraday(SPY, monday, quietDay(monday));
        assertThat(engineAt(at(monday, 16, 25)).recordForward()).isTrue();
        assertThat(forwardRows()).contains(monday + ",").doesNotContain(HOLIDAY + ",");
        assertThat(messages).noneMatch(m -> m.startsWith("ERROR"));
    }

    /** Closed means closed, even if bars with that date turn up. */
    @Test
    void forwardRecordTrustsIbkrsHoursForToday() throws Exception {
        broker.setIntraday(SPY, HOLIDAY, quietDay(HOLIDAY));
        broker.setClose(HOLIDAY, null);
        assertThat(engineAt(at(HOLIDAY, 16, 25)).recordForward()).isTrue();
        assertThat(forwardRows()).doesNotContain(HOLIDAY + ",");
    }

    @Test
    void forwardRecordWorksWithoutTradingHours() throws Exception {
        broker.closeLookupFails(true);
        broker.setIntraday(SPY, EVE, quietDay(EVE));
        assertThat(engineAt(at(EVE, 16, 25)).recordForward()).isTrue();
        assertThat(forwardRows()).contains(EVE + ",");
        broker.setIntraday(SPY, HOLIDAY, quietDay(EVE));
        assertThat(engineAt(at(HOLIDAY, 16, 25)).recordForward()).isTrue();
        assertThat(forwardRows()).doesNotContain(HOLIDAY + ",");
    }

    /** The market was open but the answer is another day's: say so, write nothing, and try again at the next run. */
    @Test
    void forwardRecordReportsWrongBarsOnAnOpenDay() throws Exception {
        broker.setIntraday(SPY, EVE, quietDay(EVE.minusDays(1)));
        assertThat(engineAt(at(EVE, 16, 25)).recordForward()).isFalse();
        assertThat(forwardRows()).doesNotContain(EVE + ",");
        assertThat(messages).anyMatch(m -> m.contains("forward record " + EVE) && m.contains("another day"));
        broker.setIntraday(SPY, EVE, quietDay(EVE));
        assertThat(engineAt(at(HOLIDAY, 8, 5)).recordForward()).isTrue();
        assertThat(forwardRows()).contains(EVE + ",");
    }

    /** Characterisation (2026-12-23, before the BrokerGateway split): the exact ORB bracket and expiry. */
    @Test
    void characterisationOrbBracketIsUnchanged() {
        engineAt(at(DAY, 9, 20)).prepareDay();
        engineAt(at(DAY, 9, 50)).tick();
        assertThat(broker.orders()).hasSize(1);
        assertThat(broker.orders().getFirst().toString() + " expires " + broker.expiries().getFirst()).isEqualTo(
                "BracketOrder[instrument=Instrument[symbol=SOXL, exchange=SMART, primaryExchange=ARCA, currency=USD], quantity=15, entryLimit=31.24, stop=30.40, target=32.92] expires 2026-12-16T16:30:00Z");
    }
}
