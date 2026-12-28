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
                null, "close order sent before the bell"));    // and the process died here
        clock.set(at(DAY, 15, 54));
        start();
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
        assertThat(pauses()).isEqualTo(1);
        assertThat(engine.status()).contains("PAUSED");
        start();                                    // again: said once
        assertThat(pauses()).isEqualTo(1);
        engine.resume();
        messages.clear();
        start();                                    // the owner has looked: not again
        assertThat(messages).noneMatch(m -> m.startsWith("CHECK"));
        assertThat(pauses()).isEqualTo(1);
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
        assertThat(pauses()).isEqualTo(1);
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
                null, "close order sent before the bell"));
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
    void restartRightAfterWritingDownTheCloseWaitsAndThenSellsOnce() {
        closeWrittenDown();
        assertThat(stepAt(51)).isFalse();
        assertThat(stepAt(52)).isFalse();
        assertThat(broker.closes()).isEmpty();                       // too fresh to judge
        assertThat(messages).noneMatch(m -> m.startsWith(CLOSED) || m.startsWith("Not selling"));
        for (int m = 53; m < 59; m++) stepAt(m);                     // the same connection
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
        clock.set(at(DAY, 15, 54));
        engine.heartbeat();
        assertThat(messages).anyMatch(m -> m.startsWith("The sale of 15 SOXL before the close never happened"));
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
        assertThat(messages).noneMatch(m -> m.contains("never happened"));
        assertThat(broker.closes()).isEmpty();
    }

    /** The gateway only has today's records, so a new purchase says nothing about yesterday's sale. */
    @Test
    void yesterdaysSaleIsNotJudgedByTodaysRecords() {
        closeWrittenDown();
        broker.addFill(fill("e9", "51", true, 15, "31.00", at(NEXT, 9, 19)));
        startNextDay();
        assertThat(messages).noneMatch(m -> m.contains("never happened"));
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
}
