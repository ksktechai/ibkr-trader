package nz.co.ksktech.trader.smallcap;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.Fill;
import nz.co.ksktech.trader.broker.OrderUpdate;
import nz.co.ksktech.trader.broker.ScanHit;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.engine.TradingEngine;
import nz.co.ksktech.trader.journal.JournalEvent;
import nz.co.ksktech.trader.journal.TradeJournal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.smallcap.SmallCapFixture.GAPR;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * One position at a time also means: no second buy order while the first can still buy. That time has passed proves nothing
 * (review of e3a47c1, finding 2). GAPR is ordered at 09:32:15 as number 41 and never heard of; NEXT gives a valid signal later.
 */
class EntryGateTest {

    private static final Instrument NEXT = new Instrument("NEXT", "SMART", "NASDAQ", "USD");
    @TempDir
    Path dir;

    private final SimulatedBroker broker = new SimulatedBroker();
    private final List<String> messages = new ArrayList<>();
    private final TestSupport.MutableClock clock = new TestSupport.MutableClock(at(DAY, 9, 32).plusSeconds(15));
    private TradingEngine engine;

    @BeforeEach
    void setUp() {
        broker.connect();
        broker.setDaily(GAPR, List.of(bar(at(DAY.minusDays(1), 9, 30), "4.80", "5.10", "4.70", "5.00", 900_000)));
        broker.setExtended(GAPR, DAY, SmallCapFixture.breakout());
        broker.setDaily(NEXT, List.of(bar(at(DAY.minusDays(1), 9, 30), "2.30", "2.50", "2.20", "2.40", 900_000)));
        broker.setScan(List.of(new ScanHit(GAPR, 0), new ScanHit(NEXT, 1)));
        start();
        broker.nextEntryId("41");
        engine.smallCapTick();
        assertThat(broker.orders()).hasSize(1);
        broker.clearPositions();                                // the simulator books a position on order; IBKR only on a fill
        messages.clear();
    }

    private void start() {
        engine = new TradingEngine(TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap"),
                broker, messages::add, clock);
    }

    /** NEXT breaks its premarket high of 3.20 in the minute before h:m, and the bot looks at h:m:15. */
    private void nextSignalsAt(int h, int m) {
        nextSignalsAt(DAY, h, m);
    }

    private void nextSignalsAt(java.time.LocalDate day, int h, int m) {
        List<Candle> bars = new ArrayList<>(List.of(bar(at(day, 8, 0), "2.60", "3.20", "2.55", "3.00", 700_000)));
        var end = at(day, h, m).minusSeconds(60);
        for (var t = at(day, 9, 30); t.isBefore(end); t = t.plusSeconds(60)) bars.add(bar(t, "3.10", "3.15", "3.02", "3.10", 50_000));
        bars.add(bar(end, "3.10", "3.30", "3.08", "3.28", 90_000));
        broker.setExtended(NEXT, day, bars);
        clock.set(at(day, h, m).plusSeconds(15));
        engine.smallCapTick();
    }

    private void entry(OrderUpdate.Status status, long filled, String price) {
        broker.emit(new OrderUpdate("41", OrderUpdate.Role.ENTRY, "GAPR", status, filled, new BigDecimal(price), ""));
    }

    private void onlyOneOrder() {
        assertThat(broker.orders()).hasSize(1);
    }

    private void nextIsBought() {
        assertThat(broker.orders()).hasSize(2);
        assertThat(broker.orders().getLast().instrument()).isEqualTo(NEXT);
    }

    private long alerts() {
        return messages.stream().filter(m -> m.startsWith("NO NEW TRADES: nobody knows whether the buy order of GAPR")).count();
    }

    @Test
    void timeAloneNeverOpensTheWay() {
        nextSignalsAt(9, 37);
        onlyOneOrder();
        assertThat(alerts()).isZero();                          // it may still wait for its price
        for (int m = 38; m < 50; m++) nextSignalsAt(9, m);
        onlyOneOrder();
        assertThat(alerts()).isEqualTo(1);
        assertThat(broker.entryCancels()).isPositive();         // its time is over: cancelled, and that isn't its end either
    }

    /** The order was given at the end of the buying time: the message comes with the 5-minute check. */
    @Test
    void itIsSaidAfterTheBuyingTimeToo() {
        clock.set(at(DAY, 11, 0));
        engine.heartbeat();
        engine.heartbeat();
        assertThat(alerts()).isEqualTo(1);
    }

    /** IBKR reports the end while the bot asks: known at once, no alarm. */
    @Test
    void anEndFoundWhenTheTimeIsOverIsNoAlarm() {
        broker.orderEnded("41");
        nextSignalsAt(9, 39);
        nextSignalsAt(9, 41);
        nextIsBought();
        assertThat(alerts()).isZero();
        assertThat(broker.entryCancels()).isZero();
    }

    @Test
    void aNewConnectionOrARestartDoesNotOpenTheWay() {
        broker.disconnect();
        nextSignalsAt(9, 39);
        onlyOneOrder();
        start();
        nextSignalsAt(9, 41);
        onlyOneOrder();
        assertThat(broker.expectedEntries()).containsExactly("38 GAPR order 41");   // the broker is asked for exactly this order
    }

    /** IBKR refuses the target. The buy order itself is still there. */
    @Test
    void aRefusedTargetOrStopIsNotTheEndOfTheBuyOrder() {
        broker.emit(new OrderUpdate("42", OrderUpdate.Role.TAKE_PROFIT, "GAPR", OrderUpdate.Status.REJECTED, 0, BigDecimal.ZERO, "no"));
        broker.emit(new OrderUpdate("43", OrderUpdate.Role.STOP_LOSS, "GAPR", OrderUpdate.Status.REJECTED, 0, BigDecimal.ZERO, "no"));
        nextSignalsAt(9, 34);
        nextSignalsAt(9, 39);
        onlyOneOrder();
    }

    /** IBKR's records show 10 of 38 bought and sold again; what became of the other 28 isn't known. */
    @Test
    void aPartIsNotTheEndOfTheBuyOrder() {
        broker.addFill(new Fill("a.01", "41", "GAPR", true, 10, new BigDecimal("6.60"), at(DAY, 9, 33), false));
        broker.addFill(new Fill("b.01", "43", "GAPR", false, 10, new BigDecimal("6.30"), at(DAY, 9, 34), false));
        engine.heartbeat();
        nextSignalsAt(9, 39);
        onlyOneOrder();
        entry(OrderUpdate.Status.CANCELLED, 10, "6.60");        // now it is: nothing new was bought
        nextSignalsAt(9, 41);
        nextIsBought();
    }

    @Test
    void theBrokersSideAloneKeepsTheWayClosed() {
        entry(OrderUpdate.Status.CANCELLED, 0, "0");
        broker.setEntriesNotEnded(1);                           // and then IBKR lists it as open after all
        nextSignalsAt(9, 39);
        onlyOneOrder();
        broker.setEntriesNotEnded(0);
        nextSignalsAt(9, 41);
        nextIsBought();
    }

    @Test
    void aConfirmedCancelOpensTheWayAtOnce() {
        entry(OrderUpdate.Status.CANCELLED, 0, "0");
        nextSignalsAt(9, 34);
        nextIsBought();
    }

    @Test
    void aRefusalOfTheBuyOrderItselfOpensTheWay() {
        entry(OrderUpdate.Status.REJECTED, 0, "0");
        nextSignalsAt(9, 34);
        nextIsBought();
    }

    @Test
    void aFinishedTradeOpensTheWay() {
        entry(OrderUpdate.Status.FILLED, 38, "6.60");
        broker.emit(new OrderUpdate("42", OrderUpdate.Role.TAKE_PROFIT, "GAPR", OrderUpdate.Status.FILLED, 38, new BigDecimal("7.32"), ""));
        nextSignalsAt(9, 39);
        nextIsBought();
    }

    /** After a restart nobody reports the end any more, but IBKR's list of finished orders proves it. */
    @Test
    void proofAfterARestartOpensTheWay() {
        start();
        nextSignalsAt(9, 39);
        onlyOneOrder();
        broker.orderEnded("41");
        nextSignalsAt(9, 40);
        nextSignalsAt(9, 41);
        nextIsBought();
        assertThat(new TradeJournal(dir.resolve("journal.jsonl"), ET).readAll())
                .filteredOn(e -> e.type() == JournalEvent.Type.ENTRY_EXPIRED).singleElement()
                .satisfies(e -> assertThat(e.orderNumber()).isEqualTo("41"));
    }

    /** No connection when it was about to be sent: certain, so it doesn't block the next one. */
    @Test
    void anOrderThatWasCertainlyNotSentDoesNotBlock() {
        entry(OrderUpdate.Status.CANCELLED, 0, "0");
        broker.nextEntryFails();
        broker.nextEntryId("44");
        nextSignalsAt(9, 34);
        onlyOneOrder();
        Instrument third = new Instrument("THIR", "SMART", "NASDAQ", "USD");
        broker.setDaily(third, List.of(bar(at(DAY.minusDays(1), 9, 30), "4.80", "5.10", "4.70", "5.00", 900_000)));
        broker.setExtended(third, DAY, SmallCapFixture.breakout());
        assertThat(new TradeJournal(dir.resolve("journal.jsonl"), ET).readAll()).filteredOn(e -> e.type() == JournalEvent.Type.ORDER_REJECTED)
                .singleElement().satisfies(e -> assertThat(e.detail()).startsWith("ENTRY order 44 not sent"));
        nextSignalsAt(9, 39);
        assertThat(alerts()).isZero();
        assertThat(messages).noneMatch(m -> m.startsWith("NO NEW TRADES: nobody knows"));
    }

    // ---- review of f074d7b, finding 2: the day ends, and the bot starts again

    private static final java.time.LocalDate NEXT_DAY = DAY.plusDays(1);

    private List<JournalEvent> journal() {
        return new TradeJournal(dir.resolve("journal.jsonl"), ET).readAll();
    }

    private void dayEnds(boolean summary) {
        clock.set(at(DAY, 16, 10));
        if (summary) engine.dailySummary();
        assertThat(journal().stream().anyMatch(e -> e.type() == JournalEvent.Type.DAY_SUMMARY)).isEqualTo(summary);
    }

    /** A new process with an empty memory on the broker's side too, and no proof anywhere. */
    private void nextMorning() {
        broker.disconnect();
        broker.setExtended(GAPR, NEXT_DAY, List.of());
        broker.setDaily(NEXT, List.of(bar(at(DAY, 9, 30), "2.30", "2.50", "2.20", "2.40", 900_000)));
        clock.set(at(NEXT_DAY, 9, 20));
        start();
        engine.heartbeat();
    }

    private long checks() {
        return messages.stream().filter(m -> m.startsWith("CHECK GAPR in the IBKR app: nobody knows how the buy order 41")).count();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void aDaySummaryAndARestartDoNotOpenTheWay(boolean summary) {
        dayEnds(summary);
        nextMorning();
        for (int m = 32; m < 45; m += 3) nextSignalsAt(NEXT_DAY, 9, m);
        onlyOneOrder();
        assertThat(checks()).as("summary " + summary).isEqualTo(1);
        start();                                            // and again: still waiting for the owner, said once
        nextSignalsAt(NEXT_DAY, 9, 50);
        onlyOneOrder();
        assertThat(checks()).isEqualTo(1);
        assertThat(broker.expectedEntries()).containsExactly("38 GAPR order 41");
    }

    /** No restart at all: the same process goes on the next day. */
    @Test
    void theNextDayAloneDoesNotOpenTheWay() {
        dayEnds(true);
        clock.set(at(NEXT_DAY, 9, 20));
        engine.heartbeat();
        nextSignalsAt(NEXT_DAY, 9, 35);
        onlyOneOrder();
        assertThat(checks()).isEqualTo(1);
    }

    @Test
    void aPartOfYesterdayIsNoEnd() {
        broker.addFill(new Fill("a.01", "41", "GAPR", true, 10, new BigDecimal("6.60"), at(DAY, 9, 33), false));
        broker.addFill(new Fill("b.01", "43", "GAPR", false, 10, new BigDecimal("6.30"), at(DAY, 9, 34), false));
        engine.heartbeat();
        dayEnds(true);
        nextMorning();
        nextSignalsAt(NEXT_DAY, 9, 35);
        onlyOneOrder();
        assertThat(checks()).isEqualTo(1);
    }

    /** The owner has looked at IBKR and says so with /resume. An earlier /resume, before the question, doesn't count. */
    @Test
    void theOwnersAnswerOpensTheWay() {
        dayEnds(true);
        engine.pause("by hand");
        engine.resume();
        nextMorning();
        nextSignalsAt(NEXT_DAY, 9, 35);
        onlyOneOrder();
        messages.clear();
        engine.resume();
        assertThat(messages).anyMatch(m -> m.startsWith("Resumed.") && m.contains("buy order 41 of GAPR"));
        assertThat(broker.endedByOwner()).containsExactly("41");
        nextSignalsAt(NEXT_DAY, 9, 38);
        nextIsBought();
        start();
        engine.heartbeat();
        assertThat(checks()).isZero();                          // answered once and for all
    }

    /** And even then not while IBKR lists the order as open. */
    @Test
    void theOwnersAnswerDoesNotOutweighAnOpenOrder() {
        dayEnds(true);
        nextMorning();
        engine.resume();
        broker.setEntriesNotEnded(1);
        nextSignalsAt(NEXT_DAY, 9, 38);
        onlyOneOrder();
    }

    /** IBKR still lists the order, or can't be asked: /resume changes nothing, also after a restart. Later it does. */
    @Test
    void theOwnersAnswerIsRefusedWhileTheOrderIsListed() {
        dayEnds(true);
        nextMorning();
        broker.listEntry("41", true);
        engine.resume();
        assertThat(messages).anyMatch(m -> m.startsWith("NOT RESUMED") && m.contains("buy order 41 of GAPR"));
        broker.listEntry("41", false);
        broker.noList(true);
        engine.resume();
        assertThat(journal()).noneMatch(e -> e.type() == JournalEvent.Type.RESUMED);
        assertThat(broker.endedByOwner()).isEmpty();
        start();
        nextSignalsAt(NEXT_DAY, 9, 35);
        onlyOneOrder();
        broker.noList(false);
        engine.resume();
        nextSignalsAt(NEXT_DAY, 9, 38);
        nextIsBought();
    }

    /** Settled, and then it turns up in IBKR's list: open again in the journal too, asked again, and a new answer counts. */
    @Test
    void anOrderThatTurnsUpAfterTheAnswerIsOpenAgain() {
        dayEnds(true);
        nextMorning();
        engine.resume();
        broker.listEntry("41", true);
        engine.heartbeat();
        assertThat(checks()).isEqualTo(2);
        broker.listEntry("41", false);                          // gone again: that is no proof
        start();
        engine.heartbeat();
        nextSignalsAt(NEXT_DAY, 9, 38);
        onlyOneOrder();
        assertThat(checks()).isEqualTo(2);
        engine.resume();
        nextSignalsAt(NEXT_DAY, 9, 41);
        nextIsBought();
    }

    /** IBKR reports the end only the next day, before the bot has to ask. */
    @Test
    void yesterdaysEndReportedLaterOpensTheWay() {
        dayEnds(true);
        clock.set(at(NEXT_DAY, 8, 0));
        entry(OrderUpdate.Status.CANCELLED, 0, "0");
        nextMorning();
        nextSignalsAt(NEXT_DAY, 9, 35);
        nextIsBought();
        assertThat(checks()).isZero();
    }

    @Test
    void proofFromIbkrTheNextDayOpensTheWay() {
        dayEnds(true);
        broker.orderEnded("41");
        nextMorning();
        nextSignalsAt(NEXT_DAY, 9, 35);
        nextIsBought();
        assertThat(checks()).isZero();
    }

    /** Ordinary days: cancelled, or bought and sold. Nothing is asked. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void anOrdinaryEndIsForgottenTheNextDay(boolean bought) {
        if (bought) {
            entry(OrderUpdate.Status.FILLED, 38, "6.60");
            broker.emit(new OrderUpdate("42", OrderUpdate.Role.TAKE_PROFIT, "GAPR", OrderUpdate.Status.FILLED, 38, new BigDecimal("7.32"), ""));
        } else {
            entry(OrderUpdate.Status.CANCELLED, 0, "0");
        }
        dayEnds(true);
        nextMorning();
        nextSignalsAt(NEXT_DAY, 9, 35);
        nextIsBought();
        assertThat(checks()).isZero();
    }
}
