package nz.co.ksktech.trader.engine;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.Fill;
import nz.co.ksktech.trader.broker.OrderUpdate;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Position;
import nz.co.ksktech.trader.journal.JournalEvent;
import nz.co.ksktech.trader.journal.TradeJournal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * P0-02: the bot stops (crash, restart, lost connection) at every awkward moment of a trade. Afterwards the journal
 * must match what the broker's records say, each fill booked exactly once, and no new order may go out before that.
 */
class RestartRecoveryTest {

    @TempDir
    Path dir;

    private final SimulatedBroker broker = new SimulatedBroker();
    private final List<String> messages = new ArrayList<>();
    private final TestSupport.MutableClock clock = new TestSupport.MutableClock(at(DAY, 9, 20));
    private TraderConfig cfg;
    private TradingEngine engine;

    @BeforeEach
    void setUp() {
        cfg = TestSupport.config("trader.data-dir", dir.toString());
        List<Candle> daily = new ArrayList<>();
        LocalDate d = DAY.minusDays(20);
        while (daily.size() < 14) {
            if (d.getDayOfWeek().getValue() <= 5) {
                daily.add(bar(at(d, 9, 30), "29.00", "30.20", "28.80", "29.50", 5_000_000));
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
        start();
    }

    /** A new process: only the files and the broker remember anything. */
    private void start() {
        broker.disconnect();
        engine = new TradingEngine(cfg, broker, messages::add, clock);
        engine.heartbeat();   // connects, as the start does
    }

    private void buy() {
        clock.set(at(DAY, 9, 50));
        engine.tick();
        assertThat(broker.orders()).hasSize(1);
    }

    private void emit(OrderUpdate.Role role, String id, long qty, String price) {
        broker.emit(new OrderUpdate(id, role, "SOXL", OrderUpdate.Status.FILLED, qty, new BigDecimal(price), ""));
    }

    private static Fill fill(String exec, String order, boolean buy, long qty, String price, Instant t) {
        return new Fill(exec, order, "SOXL", buy, qty, new BigDecimal(price), t, false);
    }

    private List<JournalEvent> events(JournalEvent.Type type) {
        return journal().readAll().stream().filter(e -> e.type() == type).toList();
    }

    private TradeJournal journal() {
        return new TradeJournal(dir.resolve("journal.jsonl"), ET);
    }

    private long held() {
        return broker.positions().stream().filter(p -> p.instrument().symbol().equals("SOXL"))
                .mapToLong(Position::quantity).sum();
    }

    private String target() {
        return broker.orders().getFirst().target().toPlainString();
    }

    private String stop() {
        return broker.orders().getFirst().stop().toPlainString();
    }

    @Test
    void entryFilledWhileTheBotWasDownIsBookedAndSoldAtTheClose() {
        buy();
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 51)));
        clock.set(at(DAY, 10, 5));
        start();
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).singleElement().satisfies(e -> {
            assertThat(e.quantity()).isEqualTo(15);
            assertThat(e.price()).isEqualByComparingTo("31.22");
            assertThat(e.time()).isEqualTo(at(DAY, 9, 51));
        });
        assertThat(messages).anyMatch(m -> m.contains("bought 15 SOXL at 31.22"));
        for (int m = 50; m < 55; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenForClose();
        }
        assertThat(broker.closes()).containsExactly("15 SOXL");
        assertThat(held()).isZero();
    }

    @Test
    void wholeTradeWhileDownIsBookedWithItsResult() {
        buy();
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 51)));
        broker.addFill(fill("e2", "43", false, 15, stop(), at(DAY, 10, 1)));
        broker.stopFilled(SOXL, 15);
        clock.set(at(DAY, 10, 5));
        start();
        assertThat(events(JournalEvent.Type.EXITED)).singleElement().satisfies(e -> {
            assertThat(e.detail()).startsWith("stop-loss");
            assertThat(e.pnl()).isNegative();
        });
        assertThat(journal().realisedOn(DAY)).isNegative();
    }

    @Test
    void targetHitWhileDownIsATarget() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 50)));
        broker.addFill(fill("e2", "42", false, 15, target(), at(DAY, 10, 1)));
        broker.stopFilled(SOXL, 15);
        clock.set(at(DAY, 10, 5));
        start();
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).hasSize(1);
        assertThat(events(JournalEvent.Type.EXITED)).singleElement().satisfies(e -> {
            assertThat(e.detail()).startsWith("take-profit");
            assertThat(e.pnl()).isPositive();
        });
    }

    @Test
    void exitReportedAfterARestartStillHasItsResult() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 50)));
        start();
        emit(OrderUpdate.Role.STOP_LOSS, "43", 15, stop());
        assertThat(events(JournalEvent.Type.EXITED)).singleElement()
                .satisfies(e -> assertThat(e.pnl()).isNotNull().isNegative());
    }

    @Test
    void nothingIsBookedTwiceHoweverOftenAndInWhateverOrderItArrives() {
        buy();
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 51)));
        broker.addFill(fill("e2", "43", false, 15, stop(), at(DAY, 10, 1)));
        broker.stopFilled(SOXL, 15);
        clock.set(at(DAY, 10, 5));
        start();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");      // the late reports of the same fills
        emit(OrderUpdate.Role.STOP_LOSS, "43", 15, stop());
        start();
        engine.heartbeat();
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).hasSize(1);
        assertThat(events(JournalEvent.Type.EXITED)).hasSize(1);
    }

    @Test
    void severalExecutionsOfOneOrderAreOneFillAndCorrectionsReplace() {
        buy();
        broker.addFill(fill("0001.01.01", "41", true, 5, "31.20", at(DAY, 9, 51)));
        broker.addFill(fill("0002.01.01", "41", true, 10, "31.50", at(DAY, 9, 52)));
        broker.addFill(fill("0002.01.02", "41", true, 10, "31.23", at(DAY, 9, 52)));   // corrects the one above
        broker.addFill(fill("0001.01.01", "41", true, 5, "31.20", at(DAY, 9, 51)));    // sent twice
        start();
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).singleElement().satisfies(e -> {
            assertThat(e.quantity()).isEqualTo(15);
            assertThat(e.price()).isEqualByComparingTo("31.22");
        });
    }

    @Test
    void anOrderStillFillingIsLeftToItsNormalReport() {
        buy();
        broker.addFill(new Fill("e1", "41", "SOXL", true, 5, new BigDecimal("31.20"), at(DAY, 9, 51), true));
        start();
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).isEmpty();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).singleElement()
                .satisfies(e -> assertThat(e.quantity()).isEqualTo(15));
    }

    @Test
    void moreOfAnOrderThanWasBookedAddsOnlyTheRestAndCountsAsOneTrade() {
        buy();
        broker.addFill(fill("e1", "41", true, 5, "31.20", at(DAY, 9, 51)));
        start();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).extracting(JournalEvent::quantity).containsExactly(5L, 10L);
        assertThat(journal().filledEntriesOn(DAY)).isEqualTo(1);
    }

    @Test
    void partlyFilledExitIsBooked() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.emit(new OrderUpdate("42", OrderUpdate.Role.TAKE_PROFIT, "SOXL", OrderUpdate.Status.CANCELLED, 6,
                new BigDecimal(target()), ""));
        assertThat(events(JournalEvent.Type.EXITED)).singleElement().satisfies(e -> {
            assertThat(e.quantity()).isEqualTo(6);
            assertThat(e.pnl()).isPositive();
        });
    }

    @Test
    void noNewOrderUntilTheBrokersRecordsWereRead() {
        broker.executionsFail(true);
        start();
        clock.set(at(DAY, 9, 50));
        engine.tick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages).filteredOn(m -> m.startsWith("NO NEW TRADES")).hasSize(1);
        broker.executionsFail(false);
        clock.set(at(DAY, 9, 51));
        engine.tick();
        assertThat(broker.orders()).hasSize(1);
    }

    @Test
    void unreadableRecordsDontStopTheSaleBeforeTheClose() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.executionsFail(true);
        start();
        for (int m = 50; m < 55; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenForClose();
        }
        assertThat(broker.closes()).containsExactly("15 SOXL");
    }

    @Test
    void crashBetweenTheJournalAndTheClosingOrderStillSells() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 50)));
        broker.setWorking("SOXL", 0);
        journal().record(new JournalEvent(at(DAY, 15, 51), JournalEvent.Type.FLATTENED, "SOXL", 15L, null, null, null,
                null, "close order 44 sent before the bell"));    // and the process died here
        clock.set(at(DAY, 15, 54));
        start();
        engine.flattenForClose();
        assertThat(broker.closes()).isEmpty();                       // nothing proves that it wasn't sent
        broker.orderEnded("44");
        engine.flattenForClose();
        assertThat(broker.closes()).containsExactly("15 SOXL");
        assertThat(held()).isZero();
    }

    @Test
    void closeThatFilledWhileDownIsNotSoldAgain() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 50)));
        journal().record(new JournalEvent(at(DAY, 15, 51), JournalEvent.Type.FLATTENED, "SOXL", 15L, null, null, null,
                null, "close order sent before the bell"));
        broker.addFill(fill("e2", "44", false, 15, "31.40", at(DAY, 15, 51)));
        broker.setWorking("SOXL", 0);
        broker.setPosition(SOXL, 20);       // the owner's own 20: bought by hand
        clock.set(at(DAY, 15, 54));
        start();
        assertThat(engine.flattenForClose()).isTrue();
        assertThat(broker.closes()).isEmpty();
        assertThat(events(JournalEvent.Type.EXITED)).singleElement()
                .satisfies(e -> assertThat(e.detail()).startsWith("closing"));
    }

    @Test
    void sharesSoldByHandAreReportedNotGuessed() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 50)));
        broker.setPosition(SOXL, 0);
        broker.setWorking("SOXL", 0);
        clock.set(at(DAY, 10, 5));
        start();
        assertThat(messages).anyMatch(m -> m.startsWith("CHECK SOXL:") && m.contains("15") && m.contains("0"));
        assertThat(events(JournalEvent.Type.EXITED)).isEmpty();
    }

    @Test
    void aFillFromAnEarlierDayCountsForThatDay() {
        buy();
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 51)));
        LocalDate next = DAY.plusDays(1);
        clock.set(at(next, 8, 0));
        start();
        assertThat(journal().filledEntriesOn(DAY)).isEqualTo(1);
        assertThat(journal().filledEntriesOn(next)).isZero();
    }

    // ---- the bot comes back on a later day: IB Gateway only has that day's trades

    private static final LocalDate NEXT = DAY.plusDays(1);

    private void startNextDay() {
        broker.recordsFrom(NEXT.atStartOfDay(ET).toInstant());
        clock.set(at(NEXT, 9, 20));
        messages.clear();
        start();
    }

    private long pauses() {
        return events(JournalEvent.Type.PAUSED).size();
    }

    @Test
    void aPurchaseNobodyCanTellTheBotAboutStopsBuyingUntilTheOwnerHasLooked() {
        buy();
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 51)));
        startNextDay();
        assertThat(messages).anyMatch(m -> m.startsWith("CHECK " + DAY) && m.contains("SOXL: IBKR shows 15 shares now, the bot knows of 0"));
        assertThat(pauses()).isEqualTo(2);     // the day, and its buy order
        assertThat(engine.status()).contains("PAUSED");
        start();                                    // again: said once
        assertThat(pauses()).isEqualTo(2);
        engine.resume();
        messages.clear();
        start();                                    // the owner has looked: not again
        assertThat(messages).noneMatch(m -> m.startsWith("CHECK"));
        assertThat(pauses()).isEqualTo(2);
        assertThat(engine.status()).doesNotContain("PAUSED");
    }

    /** The day it is found is a day like any other for buying: it must not slip through in the same minute. */
    @Test
    void noBuyInTheMinuteItIsFound() {
        buy();
        broker.setPosition(SOXL, 0);                // nothing in the way of a new buy but the open question
        broker.setWorking("SOXL", 0);
        broker.setIntraday(SOXL, NEXT, session(NEXT, "30.10",
                List.<String[]>of(new String[]{"30.85", "31.30", "30.80", "31.20", "120000"})));
        broker.executionsFail(true);
        startNextDay();
        clock.set(at(NEXT, 9, 50));
        broker.executionsFail(false);
        engine.tick();
        assertThat(pauses()).isEqualTo(2);     // the day, and its buy order
        assertThat(broker.orders()).hasSize(1);     // yesterday's
        assertThat(messages).noneMatch(m -> m.startsWith("Skipped"));   // it didn't even get as far as an order
        engine.resume();
        engine.tick();
        assertThat(broker.orders()).hasSize(2);     // there was something to buy
    }

    @Test
    void aSaleOnTheDayItWasOffStopsBuying() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e2", "43", false, 15, stop(), at(DAY, 11, 0)));
        broker.stopFilled(SOXL, 15);
        startNextDay();
        assertThat(messages).filteredOn(m -> m.startsWith("CHECK")).singleElement()
                .satisfies(m -> assertThat(m).contains("SOXL: IBKR shows 0 shares now, the bot knows of 15"));
        assertThat(pauses()).isEqualTo(1);
    }

    /** Held overnight with a normal day result, sold by its stop on a day the bot was off. */
    @Test
    void aSaleOnALaterDayItWasOffStopsBuying() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        journal().record(new JournalEvent(at(DAY, 16, 10), JournalEvent.Type.DAY_SUMMARY, null, null, null, null, null,
                BigDecimal.ZERO, "entries 1"));
        broker.stopFilled(SOXL, 15);
        startNextDay();
        assertThat(messages).anyMatch(m -> m.startsWith("CHECK SOXL:"));
        assertThat(pauses()).isEqualTo(1);
        engine.resume();
        start();
        assertThat(pauses()).isEqualTo(1);
    }

    /** It bought and sold, then went off before the day's result: nothing is unknown, so nothing is paused. */
    @Test
    void aKnownTradeOnlyGetsItsMissingDayResult() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        emit(OrderUpdate.Role.STOP_LOSS, "43", 15, stop());
        broker.stopFilled(SOXL, 15);
        BigDecimal loss = journal().realisedOn(DAY);
        startNextDay();
        start();
        assertThat(pauses()).isZero();
        assertThat(events(JournalEvent.Type.DAY_SUMMARY)).singleElement()
                .satisfies(e -> assertThat(e.pnl()).isEqualByComparingTo(loss).isNegative());
        assertThat(journal().weekRealised(clock.instant())).isEqualByComparingTo(loss);
    }

    @Test
    void anUnfilledOrderAndANormalDayNeedNoCheck() {
        buy();
        broker.emit(new OrderUpdate("41", OrderUpdate.Role.ENTRY, "SOXL", OrderUpdate.Status.CANCELLED, 0, BigDecimal.ZERO, ""));
        broker.setWorking("SOXL", 0);
        broker.setPosition(SOXL, 0);
        startNextDay();
        assertThat(pauses()).isZero();
        assertThat(messages).noneMatch(m -> m.startsWith("CHECK"));
        assertThat(events(JournalEvent.Type.DAY_SUMMARY)).isEmpty();
    }

    /** The process died between writing down the closing order and sending it, and came back a day later. */
    @Test
    void aCloseOrderWithoutAKnownEndStopsBuying() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.setWorking("SOXL", 0);
        journal().record(new JournalEvent(at(DAY, 15, 51), JournalEvent.Type.FLATTENED, "SOXL", 15L, null, null, null,
                null, "close order sent before the bell"));
        startNextDay();
        assertThat(messages).anyMatch(m -> m.startsWith("CHECK") && m.contains("IBKR shows 15 shares now, the bot knows of 0"));
        assertThat(pauses()).isEqualTo(1);
    }

    // ---- a sale before the close whose end isn't known (review of 27 December 2026)

    /** Bought 15; at 15:51 the closing order was written down, and nobody knows yet whether it went out. */
    private void closeWrittenDown() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 50)));
        broker.setWorking("SOXL", 0);
        journal().record(new JournalEvent(at(DAY, 15, 51), JournalEvent.Type.FLATTENED, "SOXL", 15L, null, null, null,
                null, "close order 44 sent before the bell"));
        messages.clear();
        clock.set(at(DAY, 15, 51).plusSeconds(30));
        start();
    }

    private boolean stepAt(int minute) {
        clock.set(at(DAY, 15, minute).plusSeconds(30));
        return engine.flattenForClose();
    }

    private static final String CLOSED = "Closed before the bell";

    @Test
    void restartRightAfterWritingDownTheCloseWaitsForProofAndThenSellsOnce() {
        closeWrittenDown();
        assertThat(stepAt(51)).isFalse();
        assertThat(stepAt(52)).isFalse();
        assertThat(broker.closes()).isEmpty();                       // too fresh to judge
        assertThat(messages).noneMatch(m -> m.startsWith(CLOSED) || m.startsWith("Not selling"));
        for (int m = 53; m < 56; m++) stepAt(m);                     // the same connection
        assertThat(broker.closes()).isEmpty();                       // time alone proves nothing
        broker.orderEnded("44");
        for (int m = 56; m < 59; m++) stepAt(m);
        assertThat(broker.closes()).containsExactly("15 SOXL");
        assertThat(held()).isZero();
        assertThat(messages).filteredOn(m -> m.startsWith(CLOSED)).singleElement()
                .satisfies(m -> assertThat(m).contains("[15 SOXL]"));   // not counted twice
    }

    @Test
    void aCloseThatCouldNotBeSentIsNotCalledSold() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 50)));
        broker.setWorking("SOXL", 0);
        broker.nextCloseFails();
        assertThat(stepAt(50)).isFalse();
        assertThat(stepAt(51)).isFalse();
        assertThat(messages).noneMatch(m -> m.startsWith(CLOSED));
        for (int m = 52; m < 59; m++) stepAt(m);
        assertThat(broker.closes()).containsExactly("15 SOXL");
        assertThat(held()).isZero();
    }

    @Test
    void aCloseStillWorkingIsLeftAloneEvenAfterARestart() {
        closeWrittenDown();
        broker.setWorking("SOXL", 1);
        for (int m = 52; m < 60; m++) assertThat(stepAt(m)).isFalse();
        assertThat(broker.closes()).isEmpty();
        assertThat(broker.cancelRequests()).isEmpty();               // it used to cancel its own sale after a minute
        assertThat(messages).filteredOn(m -> m.startsWith("ALERT: the sale of 15 SOXL is at IBKR")).hasSize(1);
    }

    @Test
    void aCloseReportedLateIsNeverSoldAgain() {
        closeWrittenDown();
        broker.setPosition(SOXL, 20);                                // the owner's own 20; the bot's 15 are sold
        assertThat(stepAt(51)).isFalse();
        broker.addFill(fill("e2", "44", false, 15, "31.40", at(DAY, 15, 51)));
        assertThat(stepAt(54)).isTrue();
        assertThat(broker.closes()).isEmpty();
        assertThat(held()).isEqualTo(20);
    }

    /** The sale fills between the two looks at IBKR's records: the second look must stop the release. */
    @Test
    void aSaleThatHappensWhileTheBotLooksIsNotSoldAgain() {
        closeWrittenDown();
        broker.setPosition(SOXL, 35);
        broker.orderEnded("44");
        broker.fillAfterNextAnswer(fill("e2", "44", false, 15, "31.40", at(DAY, 15, 53)));
        for (int m = 53; m < 59; m++) stepAt(m);
        assertThat(broker.closes()).isEmpty();
        assertThat(held()).isEqualTo(20);
    }

    @Test
    void aPartlyFilledCloseSellsOnlyTheRest() {
        closeWrittenDown();
        broker.setPosition(SOXL, 9);
        broker.addFill(fill("e2", "44", false, 6, "31.40", at(DAY, 15, 51)));
        broker.orderEnded("44");
        for (int m = 53; m < 59; m++) stepAt(m);
        assertThat(broker.closes()).containsExactly("9 SOXL");
        assertThat(held()).isZero();
        assertThat(messages).anyMatch(m -> m.startsWith(CLOSED) && m.contains("[15 SOXL]"));
    }

    @Test
    void withoutProofItAlertsAndDoesNotSellAgain() {
        closeWrittenDown();
        broker.recordsFrom(at(DAY, 12, 0));                          // the purchase isn't in the records it gets
        for (int m = 52; m < 60; m++) assertThat(stepAt(m)).isFalse();
        assertThat(broker.closes()).isEmpty();
        assertThat(messages).filteredOn(m -> m.startsWith("ALERT: the bot doesn't know whether its sale of 15 SOXL")).hasSize(1);
        assertThat(messages).noneMatch(m -> m.startsWith(CLOSED));
        broker.setPosition(SOXL, 0);                                 // sold by hand: nothing left to wait for
        assertThat(engine.flattenForClose()).isTrue();
    }

    @Test
    void noSecondSaleWhileIbkrIsOutOfReachOrItsRecordsCantBeRead() {
        closeWrittenDown();
        broker.loseLink(at(DAY, 15, 51));                            // the gateway may still hold the first order back
        for (int m = 53; m < 56; m++) stepAt(m);
        assertThat(broker.closes()).isEmpty();
        broker.restoreLink();
        broker.orderEnded("44");
        broker.executionsFail(true);
        stepAt(56);
        assertThat(broker.closes()).isEmpty();
        broker.executionsFail(false);
        stepAt(57);
        stepAt(58);
        assertThat(broker.closes()).containsExactly("15 SOXL");
    }

    @Test
    void theNextMorningItAsksInsteadOfSayingNothing() {
        closeWrittenDown();
        broker.recordsFrom(at(DAY, 12, 0));
        for (int m = 52; m < 60; m++) stepAt(m);
        journal().record(new JournalEvent(at(DAY, 16, 10), JournalEvent.Type.DAY_SUMMARY, null, null, null, null, null,
                BigDecimal.ZERO, "entries 1"));
        startNextDay();
        assertThat(messages).filteredOn(m -> m.startsWith("CHECK SOXL")).hasSize(1);
        assertThat(pauses()).isEqualTo(1);
        engine.resume();
        messages.clear();
        start();
        assertThat(messages).noneMatch(m -> m.startsWith("CHECK"));
        assertThat(pauses()).isEqualTo(1);
    }

    /** Given up as unsold, and then the sale turns up after all: the shares are gone and stay gone. */
    @Test
    void aSaleThatTurnsUpAfterItWasGivenUpCounts() {
        closeWrittenDown();
        broker.orderEnded("44");
        clock.set(at(DAY, 15, 54));
        engine.heartbeat();
        assertThat(messages).anyMatch(m -> m.startsWith("The sale of 15 SOXL ended without selling them"));
        broker.setPosition(SOXL, 20);
        broker.addFill(fill("e2", "44", false, 15, "31.40", at(DAY, 15, 54)));
        engine.heartbeat();
        for (int m = 55; m < 59; m++) stepAt(m);
        assertThat(broker.closes()).isEmpty();
        assertThat(held()).isEqualTo(20);
    }

    @Test
    void sharesThatAreGoneAreNotCalledUnsold() {
        closeWrittenDown();
        broker.setPosition(SOXL, 0);                                 // sold, but IBKR's records don't show it yet
        for (int m = 53; m < 56; m++) stepAt(m);
        assertThat(messages).noneMatch(m -> m.contains("ended without selling"));
        assertThat(broker.closes()).isEmpty();
    }

    /** The gateway only has today's records, so a new purchase says nothing about yesterday's sale. */
    @Test
    void yesterdaysSaleIsNotJudgedByTodaysRecords() {
        closeWrittenDown();
        broker.addFill(fill("e9", "51", true, 15, "31.00", at(NEXT, 9, 19)));
        startNextDay();
        assertThat(messages).noneMatch(m -> m.contains("ended without selling"));
        assertThat(pauses()).isEqualTo(1);
    }

    // ---- one order booked in parts: the money must be right too (review of 27 December 2026)

    private BigDecimal money(JournalEvent.Type type) {
        return events(type).stream().map(e -> e.price().multiply(BigDecimal.valueOf(e.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void aBuyBookedInPartsCostsWhatIbkrSays() {
        buy();
        broker.addFill(fill("e1", "41", true, 5, "31.20", at(DAY, 9, 51)));
        start();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");             // reported twice
        start();
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).hasSize(2);
        assertThat(events(JournalEvent.Type.ENTRY_FILLED).getLast().price()).isEqualByComparingTo("31.23");
        assertThat(money(JournalEvent.Type.ENTRY_FILLED)).isEqualByComparingTo("468.30");
        assertThat(nz.co.ksktech.trader.journal.FillRecovery.entryPrice(journal().readAll(), "SOXL")).isEqualByComparingTo("31.22");
        assertThat(journal().filledEntriesOn(DAY)).isEqualTo(1);
        assertThat(messages).anyMatch(m -> m.contains("bought 10 SOXL at 31.23"));
    }

    @Test
    void aSaleBookedInPartsMakesTheSameAsOneBookedAtOnce() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        emit(OrderUpdate.Role.TAKE_PROFIT, "42", 5, "32.00");
        start();
        emit(OrderUpdate.Role.TAKE_PROFIT, "42", 9, "32.04");
        emit(OrderUpdate.Role.TAKE_PROFIT, "42", 15, "32.10");
        emit(OrderUpdate.Role.TAKE_PROFIT, "42", 15, "32.10");
        assertThat(money(JournalEvent.Type.EXITED)).isEqualByComparingTo("481.50");   // 15 x 32.10
        assertThat(events(JournalEvent.Type.EXITED)).hasSize(3);
        assertThat(journal().realisedOn(DAY)).isEqualByComparingTo("11.20");          // 13.20 - one fee of 1.00 each way
    }

    @Test
    void aPartWithTheSameNumberFromAnotherStockIsNotMixedIn() {
        buy();
        journal().record(new JournalEvent(at(DAY, 9, 40), JournalEvent.Type.ENTRY_FILLED, "AAPL", 5L, new BigDecimal("200"),
                null, null, null, "order 41"));
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        assertThat(events(JournalEvent.Type.ENTRY_FILLED).getLast().price()).isEqualByComparingTo("31.22");
    }

    /** 14 at 31.20, then 15 at 20.00 on average: the last share would have cost less than nothing. */
    private void impossibleBuy() {
        buy();
        broker.addFill(fill("e1", "41", true, 14, "31.20", at(DAY, 9, 51)));
        start();
        messages.clear();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "20.00");
    }

    @Test
    void anImpossiblePriceIsAskedAboutAndNotTrusted() {
        impossibleBuy();
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).extracting(JournalEvent::quantity).containsExactly(14L, 1L);
        assertThat(events(JournalEvent.Type.ENTRY_FILLED).getLast().detail()).isEqualTo("order 41, price not certain");
        assertThat(messages).filteredOn(m -> m.startsWith("CHECK SOXL in the IBKR app: IBKR's prices for order 41")).hasSize(1);
        assertThat(engine.status()).contains("PAUSED");
        emit(OrderUpdate.Role.ENTRY, "41", 15, "20.00");             // reported again, and after a restart
        start();
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).hasSize(2);
        assertThat(pauses()).isEqualTo(1);
        engine.resume();                                             // the owner has looked
        start();
        assertThat(pauses()).isEqualTo(1);
        assertThat(engine.status()).doesNotContain("PAUSED");
    }

    @Test
    void theSharesAreStillSoldBeforeTheCloseAndTheResultIsMarked() {
        impossibleBuy();
        broker.setWorking("SOXL", 0);
        for (int m = 50; m < 53; m++) stepAt(m);
        assertThat(broker.closes()).containsExactly("15 SOXL");
        emit(OrderUpdate.Role.CLOSE, "44", 15, "31.40");
        assertThat(events(JournalEvent.Type.EXITED)).singleElement()
                .satisfies(e -> assertThat(e.detail()).isEqualTo("closing order 44, price not certain"));
        assertThat(messages).anyMatch(m -> m.startsWith("Closed at market") && m.contains("(NOT CERTAIN)"));
        clock.set(at(DAY, 16, 10));
        engine.dailySummary();
        assertThat(messages).anyMatch(m -> m.startsWith("Day summary") && m.contains("NOT CERTAIN: the bot's own result of SOXL"));
        var paper = nz.co.ksktech.trader.reconcile.PaperDay.from(journal().readAll(), DAY, ET);
        assertThat(paper.trades()).singleElement().satisfies(t -> assertThat(t.estimatedPnl()).isNull());
    }

    @Test
    void anImpossibleSaleIsAskedAboutToo() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        emit(OrderUpdate.Role.TAKE_PROFIT, "42", 14, "32.00");
        emit(OrderUpdate.Role.TAKE_PROFIT, "42", 15, "20.00");
        assertThat(events(JournalEvent.Type.EXITED)).extracting(JournalEvent::quantity).containsExactly(14L, 1L);
        assertThat(events(JournalEvent.Type.EXITED).getLast().detail()).endsWith(", price not certain");
        assertThat(messages).anyMatch(m -> m.startsWith("CHECK SOXL") && m.contains("order 42"));
        assertThat(pauses()).isEqualTo(1);
    }

    @Test
    void aFillWithoutAPriceIsAskedAbout() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "0");
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).singleElement().satisfies(e -> assertThat(e.quantity()).isEqualTo(15));
        assertThat(messages).anyMatch(m -> m.startsWith("CHECK SOXL"));
        assertThat(pauses()).isEqualTo(1);
    }

    /** An earlier line without an order number: what it cost can't be told apart, so the rest has no known price. */
    @Test
    void aRestThatCantBeWorkedOutIsAskedAbout() {
        buy();
        journal().record(new JournalEvent(at(DAY, 9, 51), JournalEvent.Type.ENTRY_FILLED, "SOXL", 5L, new BigDecimal("31.20"),
                null, null, null, "old line"));
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).extracting(JournalEvent::quantity).containsExactly(5L, 10L);
        assertThat(messages).anyMatch(m -> m.startsWith("CHECK SOXL"));
    }

    /** Sold in parts before the buy was over: the result is added once per order, with one fee. */
    @Test
    void anEarlySaleInPartsGetsOneResult() {
        buy();
        emit(OrderUpdate.Role.STOP_LOSS, "43", 5, "30.00");
        emit(OrderUpdate.Role.STOP_LOSS, "43", 15, "30.00");
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        assertThat(journal().realisedOn(DAY)).isEqualByComparingTo("-20.30");         // -18.30 - 2.00
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        assertThat(journal().realisedOn(DAY)).isEqualByComparingTo("-20.30");
    }

    // ---- review of 0269adf: a sale without a known end is only given up on proof

    private void nothingIsSoldAgain(int from, int to) {
        for (int m = from; m < to; m++) assertThat(stepAt(m)).isFalse();
        assertThat(broker.closes()).isEmpty();
        assertThat(events(JournalEvent.Type.ORDER_REJECTED)).isEmpty();
        assertThat(nz.co.ksktech.trader.journal.FillRecovery.closesWithoutEnd(journal().readAll())).hasSize(1);
    }

    /** IBKR accepted the sale and lists it nowhere: not open, not in the records, the shares still there. */
    @Test
    void anAcceptedSaleThatIsListedNowhereIsNeverSentAgain() {
        closeWrittenDown();
        assertThat(broker.expectedCloses()).containsExactly("15 SOXL order 44");   // the broker is asked for exactly this order
        nothingIsSoldAgain(51, 60);
        assertThat(messages).filteredOn(m -> m.startsWith("ALERT: the bot doesn't know whether its sale of 15 SOXL")).hasSize(1);
    }

    @Test
    void itsExecutionComesLateAndEndsIt() {
        closeWrittenDown();
        nothingIsSoldAgain(51, 57);
        broker.setPosition(SOXL, 0);
        broker.addFill(fill("e2", "44", false, 15, "31.40", at(DAY, 15, 56)));
        assertThat(stepAt(57)).isTrue();
        assertThat(broker.closes()).isEmpty();
        assertThat(events(JournalEvent.Type.EXITED)).singleElement().satisfies(e -> assertThat(e.detail()).startsWith("closing order 44"));
    }

    @Test
    void newConnectionsAndRestartsProveNothing() {
        closeWrittenDown();
        nothingIsSoldAgain(51, 54);
        broker.disconnect();
        nothingIsSoldAgain(54, 56);
        start();
        nothingIsSoldAgain(56, 60);
    }

    /** An older version wrote no number. Then nobody can ask for that order, and it stays open. */
    @Test
    void aSaleWithoutANumberIsNeverGivenUp() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 50)));
        broker.setWorking("SOXL", 0);
        journal().record(new JournalEvent(at(DAY, 15, 51), JournalEvent.Type.FLATTENED, "SOXL", 15L, null, null, null,
                null, "close order sent before the bell"));
        clock.set(at(DAY, 15, 51).plusSeconds(30));
        start();
        nothingIsSoldAgain(52, 60);
    }

    /** The connection breaks while sending: it may have arrived. */
    @Test
    void aSaleWhoseSendingWasInterruptedIsNotSentAgain() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 50)));
        broker.setWorking("SOXL", 0);
        broker.nextCloseId("44");
        broker.closeAnswerLost();
        nothingIsSoldAgain(50, 60);
        assertThat(events(JournalEvent.Type.FLATTENED)).singleElement().satisfies(e -> assertThat(e.detail()).contains("order 44 "));
    }

    /** The broker itself says that it sent nothing: that is proof, and it goes on at once. */
    @Test
    void aSaleThatWasCertainlyNotSentIsSentInTheNextMinute() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1", "41", true, 15, "31.22", at(DAY, 9, 50)));
        broker.setWorking("SOXL", 0);
        broker.nextCloseFails();
        assertThat(stepAt(50)).isFalse();
        assertThat(broker.closes()).isEmpty();
        stepAt(51);
        assertThat(broker.closes()).containsExactly("15 SOXL");
        assertThat(stepAt(52)).isTrue();
    }

    /** IBKR's numbers began again at 1 between 24 and 28 December 2026. The same stock a week later, with the same number. */
    @Test
    void theSameOrderNumberInALaterTradeIsAnotherOrder() {
        journal().record(new JournalEvent(at(DAY.minusDays(7), 9, 50), JournalEvent.Type.ENTRY_SUBMITTED, "SOXL", 15L,
                new BigDecimal("30"), new BigDecimal("29"), new BigDecimal("33"), null, "corr a"));
        journal().record(new JournalEvent(at(DAY.minusDays(7), 9, 51), JournalEvent.Type.ENTRY_FILLED, "SOXL", 15L,
                new BigDecimal("30"), null, null, null, "order 41"));
        journal().record(new JournalEvent(at(DAY.minusDays(7), 10, 51), JournalEvent.Type.EXITED, "SOXL", 15L,
                new BigDecimal("29"), null, null, new BigDecimal("-16.00"), "stop-loss order 43"));
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        assertThat(journal().filledEntriesOn(DAY)).isEqualTo(1);
        assertThat(events(JournalEvent.Type.ENTRY_FILLED).getLast()).satisfies(e -> {
            assertThat(e.price()).isEqualByComparingTo("31.22");
            assertThat(e.detail()).isEqualTo("order 41");                            // nothing uncertain about it
        });
        emit(OrderUpdate.Role.STOP_LOSS, "43", 15, "30.80");
        assertThat(events(JournalEvent.Type.EXITED)).hasSize(2);
        assertThat(journal().realisedOn(DAY)).isNegative();
    }

    // ---- an order that turns up after the bot has finished for the day

    @Test
    void anOrderThatTurnsUpAfterTheCloseOutIsCancelledAndSaid() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        for (int m = 50; m < 53; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenIfDue();
        }
        emit(OrderUpdate.Role.CLOSE, "44", 15, "31.10");
        clock.set(at(DAY, 15, 53));
        engine.flattenIfDue();
        int cancels = broker.cancelRequests().size();
        messages.clear();
        broker.onExecutions(() -> broker.setWorking("SOXL", 1));     // seen only because the bot goes on asking IBKR
        clock.set(at(DAY, 15, 55));
        engine.flattenIfDue();
        broker.onExecutions(() -> { });
        assertThat(messages).filteredOn(m -> m.startsWith("ALERT: an order of SOXL is open again")).hasSize(1);
        assertThat(broker.cancelRequests()).hasSize(cancels + 1);
        for (int m = 56; m < 60; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenIfDue();
        }
        assertThat(messages).filteredOn(m -> m.startsWith("ALERT: an order of SOXL is open again")).hasSize(1);
        assertThat(broker.closes()).containsExactly("15 SOXL");
    }

    /** A late line about an earlier try says nothing about the sale that is on its way now. */
    @Test
    void onlyItsOwnNumberEndsASale() {
        java.util.function.BiFunction<JournalEvent.Type, String, JournalEvent> line = (type, detail) ->
                new JournalEvent(at(DAY, 15, 51), type, "SOXL", 15L, new BigDecimal("31"), null, null, null, detail);
        List<JournalEvent> journal = new ArrayList<>(List.of(line.apply(JournalEvent.Type.FLATTENED, "close order 44 sent before the bell"),
                line.apply(JournalEvent.Type.ORDER_REJECTED, "CLOSE order 44 cancelled"),
                line.apply(JournalEvent.Type.FLATTENED, "close order 45 sent before the bell"),
                line.apply(JournalEvent.Type.EXITED, "closing order 44"), line.apply(JournalEvent.Type.ORDER_REJECTED, "CLOSE order 44: late")));
        assertThat(nz.co.ksktech.trader.journal.FillRecovery.closesWithoutEnd(journal)).singleElement()
                .satisfies(c -> assertThat(c.orderId()).isEqualTo("45")).satisfies(c -> assertThat(c.sold()).isZero());
        journal.add(line.apply(JournalEvent.Type.EXITED, "closing order 45"));
        assertThat(nz.co.ksktech.trader.journal.FillRecovery.closesWithoutEnd(journal)).isEmpty();
    }

    // ---- review of f3925a3

    /** Half of the sale, sent twice by IBKR as a correction. The other half may still be sold by the first order. */
    @Test
    void aCorrectedHalfOfASaleLeavesItOpenThroughRestartAndBell() {
        closeWrittenDown();
        broker.setPosition(SOXL, 7);
        broker.addFill(fill("abc.01", "44", false, 8, "31.40", at(DAY, 15, 51)));
        broker.addFill(fill("abc.02", "44", false, 8, "31.40", at(DAY, 15, 51)));
        for (int m = 53; m < 56; m++) assertThat(stepAt(m)).isFalse();
        start();
        for (int m = 56; m < 60; m++) assertThat(stepAt(m)).isFalse();
        assertThat(broker.closes()).isEmpty();
        assertThat(events(JournalEvent.Type.EXITED)).singleElement().satisfies(e -> assertThat(e.quantity()).isEqualTo(8));
    }

    /** Given proof of its end: between the two looks at the records only a correction arrives, no new sale. */
    @Test
    void aCorrectionBetweenTheTwoLooksIsNotANewSale() {
        closeWrittenDown();
        broker.setPosition(SOXL, 9);
        broker.addFill(fill("abc.01", "44", false, 6, "31.40", at(DAY, 15, 51)));
        broker.orderEnded("44");
        boolean[] sent = {false};
        int before = broker.executionCalls();
        broker.onExecutions(() -> {
            if (sent[0] || broker.executionCalls() < before + 2) return;
            sent[0] = true;
            broker.addFill(fill("abc.02", "44", false, 6, "31.41", at(DAY, 15, 51)));
        });
        clock.set(at(DAY, 15, 54));
        engine.heartbeat();
        assertThat(sent[0]).isTrue();
        assertThat(messages).anyMatch(m -> m.startsWith("The sale of 9 SOXL ended without selling them"));
    }

    /** Records that contradict themselves are worse than none: also before the close nothing is sold on them. */
    @Test
    void contradictingRecordsStopEverySale() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1.01", "41", true, 15, "31.22", at(DAY, 9, 50)));
        broker.addFill(fill("e1.01", "41", true, 5, "31.22", at(DAY, 9, 50)));
        for (int m = 50; m < 58; m++) assertThat(stepAt(m)).isFalse();
        assertThat(broker.cancelRequests()).isEmpty();
        assertThat(broker.closes()).isEmpty();
        assertThat(messages).filteredOn(m -> m.startsWith("ERROR reading IBKR's records") && m.contains("contradict")).hasSize(1);
    }

    /** IBKR lists the sale nowhere: then the message mustn't say that it is at IBKR. */
    @Test
    void aSaleListedNowhereIsCalledUnknown() {
        closeWrittenDown();
        broker.setUnresolved("SOXL", 1);
        for (int m = 52; m < 58; m++) stepAt(m);
        assertThat(messages).noneMatch(m -> m.contains("is at IBKR but hasn't finished"));
        assertThat(messages).filteredOn(m -> m.startsWith("ALERT: the bot doesn't know whether its sale of 15 SOXL")).hasSize(1);
    }

    /** A half day. The bot has sold SOXL; an order of another stock that it didn't trade today is none of its business. */
    @Test
    void onAHalfDayOnlyOrdersOfWhatWasSoldAreCancelled() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.setClose(DAY, java.time.LocalTime.of(13, 0));
        start();
        clock.set(at(DAY, 12, 45));
        engine.flattenIfDue();
        for (int m = 50; m < 53; m++) {
            clock.set(at(DAY, 12, m));
            engine.flattenIfDue();
        }
        emit(OrderUpdate.Role.CLOSE, "44", 15, "31.10");
        clock.set(at(DAY, 12, 53));
        engine.flattenIfDue();
        assertThat(broker.closes()).containsExactly("15 SOXL");
        int cancels = broker.cancelRequests().size();
        broker.setWorking("ZZZZ", 1);
        for (int m = 54; m < 60; m++) {
            clock.set(at(DAY, 12, m));
            engine.flattenIfDue();
        }
        clock.set(at(DAY, 14, 30));
        engine.flattenIfDue();
        assertThat(broker.cancelRequests()).hasSize(cancels);
        assertThat(broker.workingOrders("ZZZZ")).isEqualTo(1);
        broker.setWorking("SOXL", 1);
        clock.set(at(DAY, 14, 31));
        engine.flattenIfDue();
        assertThat(broker.cancelRequests()).hasSize(cancels + 1).last().isEqualTo("SOXL");
    }

    private void soldBeforeTheBellWithReport(boolean reported) {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        for (int m = 50; m < 53; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenIfDue();
        }
        if (reported) emit(OrderUpdate.Role.CLOSE, "44", 15, "31.10");
    }

    /** Sold, and ordered again: the new order is none of the old sale's. */
    @Test
    void anOrderForANewPurchaseIsLeftAlone() {
        soldBeforeTheBellWithReport(true);
        int cancels = broker.cancelRequests().size();
        journal().record(new JournalEvent(at(DAY, 15, 54), JournalEvent.Type.ENTRY_SUBMITTED, "SOXL", 15L, new BigDecimal("31"),
                new BigDecimal("30"), new BigDecimal("33"), null, "corr z"));
        broker.setWorking("SOXL", 1);
        clock.set(at(DAY, 15, 55));
        engine.flattenIfDue();
        assertThat(broker.cancelRequests()).hasSize(cancels);
    }

    /** The shares are gone, the report of the sale isn't there yet: the working order is the sale itself. */
    @Test
    void theSaleItselfIsNotTakenForAnOrderThatTurnedUp() {
        soldBeforeTheBellWithReport(false);
        int cancels = broker.cancelRequests().size();
        broker.setWorking("SOXL", 1);
        clock.set(at(DAY, 15, 55));
        engine.flattenIfDue();
        assertThat(broker.cancelRequests()).hasSize(cancels);
        assertThat(messages).noneMatch(m -> m.startsWith("ALERT: an order of SOXL is open again"));
    }

    // ---- review of e263447, finding 1: a contradiction is remembered until the records are clean

    private void conflict() {
        broker.addFill(fill("bad.01", "99", false, 50, "9.00", at(DAY, 9, 40)));
        broker.addFill(fill("bad.01", "99", false, 60, "9.00", at(DAY, 9, 40)));
    }

    private void cleanAgain() {
        broker.removeFills("bad.01");
    }

    private void boughtWithRecords() {
        buy();
        emit(OrderUpdate.Role.ENTRY, "41", 15, "31.22");
        broker.addFill(fill("e1.01", "41", true, 15, "31.22", at(DAY, 9, 50)));
    }

    @Test
    void afterAContradictionNothingIsBoughtUntilTheRecordsAreClean() {
        start();
        conflict();
        engine.heartbeat();
        clock.set(at(DAY, 9, 50));
        engine.tick();
        assertThat(broker.orders()).isEmpty();
        broker.executionsFail(true);                                 // an ordinary failure doesn't make it forget
        engine.heartbeat();
        clock.set(at(DAY, 9, 51));
        engine.tick();
        start();
        engine.tick();
        assertThat(broker.orders()).isEmpty();
        broker.executionsFail(false);
        cleanAgain();
        clock.set(at(DAY, 9, 52));
        engine.tick();
        assertThat(broker.orders()).hasSize(1);
    }

    /** The decision to sell is made and the stop is cancelled; then a contradiction, then no answer at all, with a restart. */
    @Test
    void anOrdinaryFailureAfterAContradictionDoesNotOpenTheWay() {
        boughtWithRecords();
        stepAt(50);
        assertThat(broker.cancelRequests()).hasSize(1);
        conflict();
        stepAt(51);
        broker.executionsFail(true);
        stepAt(52);
        start();
        for (int m = 53; m < 56; m++) assertThat(stepAt(m)).isFalse();
        assertThat(broker.closes()).isEmpty();
        assertThat(broker.cancelRequests()).hasSize(1);
        broker.executionsFail(false);
        stepAt(56);                                                  // still contradicting
        assertThat(broker.closes()).isEmpty();
        cleanAgain();
        for (int m = 57; m < 60; m++) stepAt(m);
        assertThat(broker.closes()).containsExactly("15 SOXL");
    }

    /** The first look is clean, and the last one just before the sale isn't. */
    @Test
    void aContradictionAtTheLastLookStopsTheSale() {
        boughtWithRecords();
        stepAt(50);
        int before = broker.executionCalls();
        broker.onExecutions(() -> {
            if (broker.executionCalls() == before + 3) conflict();
        });
        assertThat(stepAt(51)).isFalse();
        assertThat(broker.executionCalls()).isGreaterThanOrEqualTo(before + 3);
        assertThat(broker.closes()).isEmpty();
        broker.onExecutions(() -> { });
        broker.executionsFail(true);
        for (int m = 52; m < 56; m++) stepAt(m);
        assertThat(broker.closes()).isEmpty();
    }

    /** Decided, then restarted before anything was cancelled: a contradiction keeps the stop and the target in place. */
    @Test
    void anEarlierDecisionDoesNotCancelTheStopDuringAContradiction() {
        boughtWithRecords();
        journal().record(new nz.co.ksktech.trader.journal.ExitDecision("SOXL", 15, 15, false, at(DAY, 15, 50)).event());
        conflict();
        start();
        for (int m = 50; m < 54; m++) assertThat(stepAt(m)).isFalse();
        broker.executionsFail(true);
        for (int m = 54; m < 57; m++) assertThat(stepAt(m)).isFalse();
        assertThat(broker.cancelRequests()).isEmpty();
        assertThat(broker.closes()).isEmpty();
        assertThat(broker.workingOrders("SOXL")).isEqualTo(2);
        broker.executionsFail(false);
        cleanAgain();
        for (int m = 57; m < 60; m++) stepAt(m);
        assertThat(broker.closes()).containsExactly("15 SOXL");
    }

    /** The same, found by the broker's side itself: it gives no list at all, and that is no ordinary failure. */
    @Test
    void aContradictionFoundByTheBrokersSideStopsTheSaleToo() {
        boughtWithRecords();
        stepAt(50);
        int before = broker.executionCalls();
        broker.onExecutions(() -> broker.executionsContradict(broker.executionCalls() == before + 3));
        assertThat(stepAt(51)).isFalse();
        assertThat(broker.closes()).isEmpty();
        broker.onExecutions(() -> { });
        broker.executionsContradict(false);
        broker.executionsFail(true);
        for (int m = 52; m < 56; m++) stepAt(m);
        assertThat(broker.closes()).isEmpty();
    }

    /** An old order turns up while the records contradict themselves: with shares there it may be theirs, without any it must go. */
    @Test
    void anOrderThatTurnsUpDuringAContradictionIsOnlyCancelledIfNoSharesAreThere() {
        soldBeforeTheBellWithReport(true);
        int cancels = broker.cancelRequests().size();
        conflict();
        broker.setWorking("SOXL", 1);
        broker.setPosition(SOXL, 20);
        clock.set(at(DAY, 15, 55));
        engine.flattenIfDue();
        assertThat(broker.cancelRequests()).hasSize(cancels);
        assertThat(messages).anyMatch(m -> m.startsWith("ALERT: an order of SOXL is open again") && m.contains("the bot leaves it"));
        broker.setPosition(SOXL, 0);
        clock.set(at(DAY, 15, 56));
        engine.flattenIfDue();
        assertThat(broker.cancelRequests()).hasSize(cancels + 1);
    }

    /** Two orders with one number: written down, said once, and told to the broker's side again after a restart. */
    @Test
    void aNumberThatTwoOrdersHaveIsRemembered() {
        boughtWithRecords();
        broker.numberConflict("44", "STP order for OTHER");
        engine.heartbeat();
        engine.heartbeat();
        assertThat(messages).filteredOn(m -> m.startsWith("ALERT: two orders at IBKR have the number 44")).hasSize(1);
        broker.expectedConflicts().clear();
        start();
        broker.disconnect();
        broker.expectedConflicts().clear();
        broker.onConnect(() -> assertThat(broker.expectedConflicts()).contains("44"));   // told before the orders are listed
        engine.heartbeat();
        assertThat(broker.expectedConflicts()).contains("44");
        assertThat(messages).filteredOn(m -> m.startsWith("ALERT: two orders at IBKR have the number 44")).hasSize(1);
        assertThat(journal().readAll()).filteredOn(e -> e.detail() != null && e.detail().startsWith("ORDER NUMBER CONFLICT 44:")).hasSize(1);
    }

    /** The sale 44 was written down, then the process died. IBKR shows a trade with that number that may be another order's. */
    private void aTradeOfUnclearOwner(long lasting) {
        boughtWithRecords();
        journal().record(new JournalEvent(at(DAY, 15, 50), JournalEvent.Type.FLATTENED, "SOXL", 15L, null, null, null,
                null, "close order 44 sent before the bell"));
        broker.othersLastingNumber(lasting);
        broker.addFill(new Fill("x1.01", "44", "SOXL", false, 15, new BigDecimal("31.00"), at(DAY, 15, 50).plusSeconds(5), false, lasting));
        clock.set(at(DAY, 15, 51));
        start();
        for (int m = 52; m < 57; m++) stepAt(m);
    }

    /** It ends nothing, it isn't booked, and the bot neither cancels nor sells on it. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs = {0, 7002})
    void aTradeThatMayBeAnotherOrdersIsNotBooked(long lasting) {
        aTradeOfUnclearOwner(lasting);
        assertThat(events(JournalEvent.Type.EXITED)).isEmpty();
        assertThat(nz.co.ksktech.trader.journal.FillRecovery.closesWithoutEnd(journal().readAll())).hasSize(1);
        assertThat(broker.closes()).isEmpty();
        assertThat(broker.cancelRequests()).isEmpty();
        assertThat(messages).anyMatch(m -> m.startsWith("ERROR") && m.contains("order 44 may be another order's"));
        assertThat(journal().readAll()).anyMatch(e -> e.detail() != null && e.detail().startsWith("IBKR'S RECORDS DON'T FIT"));
    }

    /** The right lasting number: booked once. */
    @Test
    void aTradeThatIsCertainlyTheBotsIsBookedOnce() {
        boughtWithRecords();
        broker.othersLastingNumber(7002);
        journal().record(new JournalEvent(at(DAY, 15, 50), JournalEvent.Type.FLATTENED, "SOXL", 15L, null, null, null,
                null, "close order 44 sent before the bell"));
        broker.addFill(new Fill("x1.01", "44", "SOXL", false, 15, new BigDecimal("31.00"), at(DAY, 15, 50).plusSeconds(5), false, 7001));
        clock.set(at(DAY, 15, 51));
        start();
        engine.heartbeat();
        assertThat(events(JournalEvent.Type.EXITED)).singleElement().satisfies(e -> assertThat(e.quantity()).isEqualTo(15));
    }

    /** What is in the journal already was settled before: an unclear trade with nothing new doesn't stop the bot. */
    @Test
    void anUnclearTradeThatIsBookedAlreadyChangesNothing() {
        boughtWithRecords();
        broker.othersLastingNumber(0);
        start();
        engine.heartbeat();
        assertThat(messages).noneMatch(m -> m.startsWith("ERROR reading"));
        assertThat(events(JournalEvent.Type.ENTRY_FILLED)).hasSize(1);
    }

    /** A week later the conflict of a finished order is history; the one of an order without a known end isn't. */
    @Test
    void theConflictOfAnOpenBuyOrderIsNeverForgotten() {
        var old = at(DAY.minusDays(30), 9, 50);
        journal().record(new JournalEvent(old, JournalEvent.Type.ENTRY_SUBMITTED, "SOXL", 15L, null, null, null, null,
                nz.co.ksktech.trader.journal.OpenEntries.withNumber("corr a | break", "41")));
        journal().record(JournalEvent.of(old, JournalEvent.Type.ERROR, "ORDER NUMBER CONFLICT 41: another"));
        journal().record(JournalEvent.of(old, JournalEvent.Type.ERROR, "ORDER NUMBER CONFLICT 30: another"));
        start();
        assertThat(broker.expectedConflicts()).containsExactly("41");
    }
}
