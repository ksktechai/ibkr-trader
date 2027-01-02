package nz.co.ksktech.trader.engine;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.OrderUpdate;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.core.Position;
import nz.co.ksktech.trader.journal.JournalEvent;
import nz.co.ksktech.trader.journal.TradeJournal;
import nz.co.ksktech.trader.reconcile.PaperDay;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 31 December 2026, DFLI: IBKR listed the stop at 5.21 all day as waiting, the price was below it almost all day, and
 * IBKR never sold. The bot must notice, and sell once itself, without ever selling twice.
 */
class StopNotWorkingTest {

    private static final Instrument DFLI = new Instrument("DFLI", "SMART", "NASDAQ", "USD");
    @TempDir
    Path dir;

    private final SimulatedBroker broker = new SimulatedBroker();
    private final List<String> messages = new ArrayList<>();
    private final TestSupport.MutableClock clock = new TestSupport.MutableClock(at(DAY, 9, 31));
    private final List<Candle> bars = new ArrayList<>();
    private TradeJournal journal;
    private TradingEngine engine;

    @BeforeEach
    void setUp() {
        journal = new TradeJournal(dir.resolve("journal.jsonl"), ET);
        journal.record(new JournalEvent(at(DAY, 9, 31), JournalEvent.Type.ENTRY_SUBMITTED, "DFLI", 187L,
                new BigDecimal("5.52"), new BigDecimal("5.21"), new BigDecimal("6.14"), null, "corr x"));
        engine = newEngine();
        engine.heartbeat();
        clock.set(at(DAY, 9, 31).plusSeconds(29));
        broker.setPosition(DFLI, 187);
        broker.setWorking("DFLI", 2);
        broker.setStopQuantity("DFLI", 187);
        broker.addFill(new nz.co.ksktech.trader.broker.Fill("x.10.01", "10", "DFLI", true, 187, new BigDecimal("5.27"),
                clock.instant(), false));
        broker.emit(new OrderUpdate("10", OrderUpdate.Role.ENTRY, "DFLI", OrderUpdate.Status.FILLED, 187,
                new BigDecimal("5.27"), ""));
        minute(9, 30, "5.40", "5.10", "5.15");      // before the purchase: says nothing about the stop
        minute(9, 31, "5.51", "5.02", "5.10");      // the minute of the purchase: partly before it
        messages.clear();
    }

    private TradingEngine newEngine() {
        return new TradingEngine(TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap",
                "trader.risk.max-loss-per-trade-usd", "60.00", "trader.risk.weekly-loss-limit-usd", "160.00"),
                broker, messages::add, clock);
    }

    private void minute(int h, int m, String high, String low, String close) {
        bars.add(bar(at(DAY, h, m), close, high, low, close, 10_000));
        broker.setExtended(DFLI, DAY, bars);
    }

    private void watchAt(int h, int m) {
        clock.set(at(DAY, h, m).plusSeconds(40));
        engine.watchStops();
    }

    private long held() {
        return broker.positions().stream().filter(p -> p.instrument().symbol().equals("DFLI")).mapToLong(Position::quantity).sum();
    }

    private long messagesWith(String start) {
        return messages.stream().filter(m -> m.startsWith(start)).count();
    }

    /** 09:33 closes below the stop, 09:34 trades on, the shares are still there. */
    private void stopFails() {
        minute(9, 32, "5.45", "5.30", "5.40");
        minute(9, 33, "5.40", "5.08", "5.12");
        minute(9, 34, "5.18", "5.05", "5.11");
    }

    private void saleReported(long shares) {
        broker.emit(new OrderUpdate("13", OrderUpdate.Role.CLOSE, "DFLI", OrderUpdate.Status.FILLED, shares, new BigDecimal("5.10"), ""));
    }

    @Test
    void theStopNeverSellsSoTheBotDoesItOnce() {
        stopFails();
        watchAt(9, 35);
        assertThat(messagesWith("ALERT STOP NOT WORKING: DFLI")).isEqualTo(1);
        assertThat(broker.cancelRequests()).containsExactly("DFLI");
        assertThat(broker.closes()).isEmpty();              // first the cancel, then the sale
        watchAt(9, 36);
        assertThat(broker.closes()).containsExactly("187 DFLI");
        assertThat(held()).isZero();
        saleReported(187);
        assertThat(journal.realisedOn(DAY)).isBetween(new BigDecimal("-35"), new BigDecimal("-31"));
        for (int m = 37; m < 45; m++) watchAt(9, m);
        clock.set(at(DAY, 15, 50));
        assertThat(engine.flattenForClose()).isTrue();
        assertThat(broker.closes()).containsExactly("187 DFLI");
        assertThat(messagesWith("ALERT STOP NOT WORKING")).isEqualTo(1);
        assertThat(messagesWith("Closed before the bell")).isZero();     // it wasn't sold then
        var trade = PaperDay.from(journal.readAll(), DAY, ET).trades().getFirst();
        assertThat(trade.outcome()).isEqualTo("close");
    }

    @Test
    void thePriceOfTheMinuteOfThePurchaseDoesNotCount() {
        minute(9, 32, "5.45", "5.30", "5.40");
        minute(9, 33, "5.45", "5.30", "5.40");
        watchAt(9, 34);
        assertThat(messages).isEmpty();
        assertThat(broker.cancelRequests()).isEmpty();
    }

    @Test
    void aShortDipWithTheMinuteEndingAboveTheStopIsLeftToIbkr() {
        minute(9, 32, "5.45", "5.19", "5.40");
        minute(9, 33, "5.45", "5.30", "5.40");
        watchAt(9, 34);
        assertThat(messages).isEmpty();
    }

    /** After the minute below the stop nothing trades: a halt. The stop may have been triggered and be waiting. */
    @Test
    void withoutATradeAfterwardsTheBotWaits() {
        minute(9, 32, "5.45", "5.30", "5.40");
        minute(9, 33, "5.40", "5.08", "5.12");
        watchAt(9, 34);
        watchAt(9, 38);
        assertThat(messages).isEmpty();
        assertThat(broker.cancelRequests()).isEmpty();
        minute(9, 39, "5.00", "4.80", "4.90");
        watchAt(9, 40);
        assertThat(messagesWith("ALERT STOP NOT WORKING")).isEqualTo(1);
    }

    @Test
    void aStopThatWorksIsNeverFollowedByASale() {
        stopFails();
        broker.stopFilled(DFLI, 187);                       // even if its report got lost
        for (int m = 35; m < 40; m++) watchAt(9, m);
        assertThat(messages).isEmpty();
        assertThat(broker.closes()).isEmpty();
    }

    @Test
    void theStopSellsAfterAllWhileItIsBeingCancelled() {
        stopFails();
        broker.cancelsConfirmAtOnce(false);
        watchAt(9, 35);
        broker.stopFilled(DFLI, 187);
        for (int m = 36; m < 42; m++) watchAt(9, m);
        assertThat(broker.closes()).isEmpty();
        assertThat(held()).isZero();
    }

    /** The stop sells between the look at the holdings and the sale. */
    @Test
    void theHoldingsAreReadAgainJustBeforeTheSale() {
        stopFails();
        broker.cancelsConfirmAtOnce(false);
        watchAt(9, 35);
        broker.stopFillsWhenWorkingOrdersAreAsked(DFLI, 187);
        watchAt(9, 36);
        watchAt(9, 37);
        assertThat(broker.closes()).isEmpty();
        assertThat(held()).isZero();
    }

    @Test
    void noSaleUntilTheCancelIsConfirmed() {
        stopFails();
        broker.cancelsConfirmAtOnce(false);
        for (int m = 35; m < 39; m++) watchAt(9, m);
        assertThat(broker.closes()).isEmpty();
        assertThat(broker.cancelRequests()).hasSize(2);     // asked again after two minutes
        assertThat(messages).anyMatch(m -> m.contains("hasn't confirmed cancelling"));
        broker.confirmCancels();
        watchAt(9, 39);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    @Test
    void aSlowSaleIsNotSentTwiceNotEvenAtTheClose() {
        stopFails();
        broker.closesFillAtOnce(false);
        for (int m = 35; m < 50; m++) watchAt(9, m);
        for (int m = 50; m < 59; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenForClose();
        }
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    /** The sale itself is held or the stock is halted: say so, also if the bot was restarted meanwhile. */
    @Test
    void aSaleThatDoesNotFinishIsSaid() {
        stopFails();
        broker.closesFillAtOnce(false);
        watchAt(9, 35);
        watchAt(9, 36);
        engine = newEngine();
        for (int m = 37; m < 42; m++) watchAt(9, m);
        assertThat(messagesWith("ALERT: the sale of 187 DFLI is at IBKR but hasn't finished")).isEqualTo(1);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    @Test
    void afterARestartInBetweenItIsStillSoldOnce() {
        stopFails();
        watchAt(9, 35);                                     // cancelled, and then the bot restarts
        engine = newEngine();
        watchAt(9, 36);
        assertThat(broker.closes()).containsExactly("187 DFLI");
        engine = newEngine();                               // and again, before the report of the sale
        for (int m = 37; m < 42; m++) watchAt(9, m);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    @Test
    void threeRefusedSalesAreSaidAndTheCloseOutTriesAgain() {
        stopFails();
        broker.closesFillAtOnce(false);
        int sent = 0;
        for (int m = 35; m < 59; m++) {
            watchAt(9, m);
            if (broker.closes().size() > sent) {
                sent++;
                broker.finishClose(DFLI, 0);
                broker.emit(new OrderUpdate("9" + m, OrderUpdate.Role.CLOSE, "DFLI", OrderUpdate.Status.REJECTED, 0, BigDecimal.ZERO, "no"));
            }
        }
        assertThat(sent).isEqualTo(3);
        assertThat(messagesWith("ALERT: could not sell 187 DFLI")).isEqualTo(1);
        broker.closesFillAtOnce(true);
        for (int m = 50; m < 54; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenForClose();
        }
        assertThat(held()).isZero();
        assertThat(broker.closes()).hasSize(4);
    }

    @Test
    void onlyTheBotsOwnSharesAreSold() {
        stopFails();
        broker.setPosition(DFLI, 200);                      // 13 bought by hand
        watchAt(9, 35);
        watchAt(9, 36);
        assertThat(broker.closes()).containsExactly("187 DFLI");
        assertThat(held()).isEqualTo(13);
    }

    @Test
    void sharesTheBotDidNotBuyAreNeverLookedAt() {
        Instrument aapl = new Instrument("AAPL", "SMART", "NASDAQ", "USD");
        broker.setPosition(DFLI, 0);
        broker.setWorking("DFLI", 0);
        broker.setPosition(aapl, 50);
        watchAt(9, 40);
        assertThat(messages).isEmpty();
        assertThat(broker.closes()).isEmpty();
    }

    @Test
    void withoutALineToIbkrNothingIsStarted() {
        stopFails();
        broker.loseLink(at(DAY, 9, 34));
        watchAt(9, 35);
        assertThat(broker.cancelRequests()).isEmpty();
        broker.restoreLink();
        watchAt(9, 36);
        assertThat(broker.cancelRequests()).containsExactly("DFLI");
    }

    @Test
    void ibkrsRecordsMustBeReadableBeforeAnythingIsCancelled() {
        stopFails();
        broker.executionsFail(true);
        watchAt(9, 35);
        assertThat(broker.cancelRequests()).isEmpty();
        assertThat(messagesWith("ALERT STOP NOT WORKING")).isZero();
        broker.executionsFail(false);
        watchAt(9, 36);
        assertThat(broker.cancelRequests()).containsExactly("DFLI");
    }

    @Test
    void aPauseStopsBuyingNotThisSale() {
        engine.pause("test");
        stopFails();
        watchAt(9, 35);
        watchAt(9, 36);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    @Test
    void fromTheCloseOutTimeOnOnlyTheCloseOutSells() {
        stopFails();
        minute(15, 48, "5.20", "5.00", "5.10");             // fresh prices: only the time holds it back
        minute(15, 49, "5.20", "5.00", "5.10");
        watchAt(15, 50);
        assertThat(broker.cancelRequests()).isEmpty();
    }

    @Test
    void theMissingStopIsNotReportedWhileTheBotItselfIsSelling() {
        stopFails();
        watchAt(9, 35);
        engine.heartbeat();
        assertThat(messagesWith("ALERT NO STOP")).isZero();
    }

    /** What IBKR said about DFLI's target. */
    @Test
    void anOrderOnHoldIsReportedOnce() {
        broker.setOnHold("DFLI", "take-profit order 11: 404: Order held while securities are located.");
        watchAt(9, 33);
        watchAt(9, 34);
        assertThat(messages).hasSize(1);
        assertThat(messages.getFirst()).startsWith("WARNING: IBKR has put an order for DFLI on hold").contains("404");
        assertThat(broker.cancelRequests()).isEmpty();      // a message only
    }

    @Test
    void withNothingHeldTheBrokerIsNotAsked() {
        broker.stopFilled(DFLI, 187);
        broker.emit(new OrderUpdate("12", OrderUpdate.Role.STOP_LOSS, "DFLI", OrderUpdate.Status.FILLED, 187, new BigDecimal("5.20"), ""));
        int before = broker.executionCalls();
        broker.disconnect();
        broker.refuseConnect(true);
        messages.clear();
        watchAt(9, 40);
        assertThat(messages).isEmpty();
        assertThat(broker.executionCalls()).isEqualTo(before);
    }

    // ---- review of b5782b6, finding 1: whose shares are left?

    private void fillInRecords(int order, long shares) {
        broker.addFill(new nz.co.ksktech.trader.broker.Fill("x." + order + ".01", "" + order, "DFLI", false, shares,
                new BigDecimal("5.20"), at(DAY, 9, 35).plusSeconds(50), false));
    }

    @Test
    void stopWinsDuringCancelAndManualSharesSurvive() {
        stopFails();
        broker.setPosition(DFLI, 200);
        broker.cancelsConfirmAtOnce(false);
        watchAt(9, 35);
        broker.stopFillsWhenWorkingOrdersAreAsked(DFLI, 187);
        for (int m = 36; m < 42; m++) watchAt(9, m);
        assertThat(broker.closes()).isEmpty();
        assertThat(held()).isEqualTo(13);
    }

    /** 100 sold by the stop during the cancel, and IBKR's records have it: only the other 87 are the bot's. */
    @Test
    void afterAPartOfTheStopOnlyTheRestIsSold() {
        stopFails();
        broker.setPosition(DFLI, 200);
        broker.cancelsConfirmAtOnce(false);
        watchAt(9, 35);
        broker.stopFilled(DFLI, 100);
        fillInRecords(12, 100);
        watchAt(9, 36);
        watchAt(9, 37);
        assertThat(broker.closes()).containsExactly("87 DFLI");
        assertThat(held()).isEqualTo(13);
    }

    /** The same, but nobody reports the 100 yet: wait, say so, and sell the right number once it is known. */
    @Test
    void aFillReportedLateIsWaitedFor() {
        stopFails();
        broker.setPosition(DFLI, 200);
        broker.cancelsConfirmAtOnce(false);
        watchAt(9, 35);
        broker.stopFilled(DFLI, 100);
        for (int m = 36; m < 40; m++) watchAt(9, m);
        assertThat(broker.closes()).isEmpty();
        assertThat(messagesWith("CHECK DFLI in the IBKR app: its shares went from 200 to 100")).isEqualTo(1);
        fillInRecords(12, 100);
        watchAt(9, 40);
        watchAt(9, 41);
        assertThat(broker.closes()).containsExactly("87 DFLI");
        assertThat(held()).isEqualTo(13);
    }

    @Test
    void theCloseOutWaitsForTheSameProof() {
        broker.setPosition(DFLI, 200);
        broker.cancelsConfirmAtOnce(false);
        clock.set(at(DAY, 15, 50));
        engine.flattenForClose();
        broker.stopFillsWhenWorkingOrdersAreAsked(DFLI, 187);
        for (int m = 51; m < 56; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenForClose();
        }
        assertThat(broker.closes()).isEmpty();
        assertThat(held()).isEqualTo(13);
    }

    @Test
    void theHandOverToTheCloseOutKeepsTheNumberOfOtherShares() {
        stopFails();
        broker.setPosition(DFLI, 200);
        broker.cancelsConfirmAtOnce(false);
        watchAt(15, 49);                                    // old bars: nothing begins
        minute(15, 47, "5.20", "5.00", "5.10");
        minute(15, 48, "5.20", "5.00", "5.10");
        watchAt(15, 49);
        assertThat(broker.cancelRequests()).hasSize(1);
        broker.stopFilled(DFLI, 187);
        engine = newEngine();
        for (int m = 50; m < 55; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenForClose();
        }
        assertThat(broker.closes()).isEmpty();
        assertThat(held()).isEqualTo(13);
    }

    @Test
    void recordsThatCannotBeReadNeverLeadToASale() {
        stopFails();
        broker.setPosition(DFLI, 200);
        watchAt(9, 35);
        broker.executionsFail(true);
        for (int m = 36; m < 41; m++) watchAt(9, m);
        assertThat(broker.closes()).isEmpty();
        broker.executionsFail(false);
        watchAt(9, 41);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    /** The report of the fill is on its way to the journal (another thread): wait for it. */
    @Test
    void aReportThatIsStillBeingWrittenIsWaitedFor() {
        List<Runnable> waiting = new ArrayList<>();
        boolean[] hold = {false};
        engine = new TradingEngine(TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap",
                "trader.risk.max-loss-per-trade-usd", "60.00", "trader.risk.weekly-loss-limit-usd", "160.00"),
                broker, messages::add, clock, r -> {
            if (hold[0]) waiting.add(r);
            else r.run();
        });
        stopFails();
        broker.cancelsConfirmAtOnce(false);
        watchAt(9, 35);
        hold[0] = true;
        broker.confirmCancels();                            // the holdings at IBKR aren't up to date yet: still 187
        broker.emit(new OrderUpdate("12", OrderUpdate.Role.STOP_LOSS, "DFLI", OrderUpdate.Status.FILLED, 187, new BigDecimal("5.20"), ""));
        watchAt(9, 36);
        assertThat(broker.closes()).isEmpty();
        waiting.forEach(Runnable::run);
        waiting.clear();
        watchAt(9, 37);
        assertThat(broker.closes()).isEmpty();
    }

    /** A sale of an earlier day without a known end blocks the check, as it blocks the close-out. */
    @Test
    void anOpenSaleOfAnEarlierDayIsNotForgotten() throws Exception {
        java.nio.file.Files.delete(dir.resolve("journal.jsonl"));
        broker.recordsFrom(at(DAY, 9, 32));                 // today's purchase isn't part of this test
        journal.record(new JournalEvent(at(DAY.minusDays(1), 9, 31), JournalEvent.Type.ENTRY_SUBMITTED, "DFLI", 187L,
                new BigDecimal("5.52"), new BigDecimal("5.21"), new BigDecimal("6.14"), null, "corr x"));
        journal.record(new JournalEvent(at(DAY.minusDays(1), 9, 32), JournalEvent.Type.ENTRY_FILLED, "DFLI", 187L,
                new BigDecimal("5.27"), null, null, null, "order 1"));
        journal.record(new JournalEvent(at(DAY.minusDays(1), 15, 51), JournalEvent.Type.FLATTENED, "DFLI", 100L,
                null, null, null, null, "close order sent before the bell"));
        stopFails();
        for (int m = 35; m < 40; m++) watchAt(9, m);
        assertThat(broker.cancelRequests()).isEmpty();
        assertThat(broker.closes()).isEmpty();
        assertThat(messagesWith("ALERT STOP NOT WORKING")).isZero();   // it starts nothing, so it announces nothing
    }

    /** The stop has sold 100 and still works: the journal hears of that only at its end, IBKR's records have it now. */
    @Test
    void aPartSoldBeforeTheDecisionIsCounted() {
        stopFails();
        broker.setPosition(DFLI, 100);                      // 87 of the bot, 13 bought by hand
        broker.setStopQuantity("DFLI", 87);
        broker.addFill(new nz.co.ksktech.trader.broker.Fill("x.12.01", "12", "DFLI", false, 100, new BigDecimal("5.20"),
                at(DAY, 9, 34), true));
        watchAt(9, 35);
        assertThat(journal.readAll()).anyMatch(e -> e.detail() != null && e.detail().endsWith("87 of the bot, 100 held"));
        broker.emit(new OrderUpdate("12", OrderUpdate.Role.STOP_LOSS, "DFLI", OrderUpdate.Status.CANCELLED, 100, new BigDecimal("5.20"), ""));
        watchAt(9, 36);
        assertThat(broker.closes()).containsExactly("87 DFLI");
        assertThat(held()).isEqualTo(13);
    }

    /** Bought yesterday, and fewer are left: IBKR's records of today can't say whose they are. */
    @Test
    void unexplainedSharesOfAnEarlierDayAreNotTouched() throws Exception {
        java.nio.file.Files.delete(dir.resolve("journal.jsonl"));
        broker.recordsFrom(at(DAY, 9, 32));                 // today's purchase isn't part of this test
        journal.record(new JournalEvent(at(DAY.minusDays(1), 9, 31), JournalEvent.Type.ENTRY_SUBMITTED, "DFLI", 187L,
                new BigDecimal("5.52"), new BigDecimal("5.21"), new BigDecimal("6.14"), null, "corr x"));
        journal.record(new JournalEvent(at(DAY.minusDays(1), 9, 32), JournalEvent.Type.ENTRY_FILLED, "DFLI", 187L,
                new BigDecimal("5.27"), null, null, null, "order 1"));
        broker.setPosition(DFLI, 13);
        stopFails();
        for (int m = 35; m < 40; m++) watchAt(9, m);
        for (int m = 50; m < 54; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenForClose();
        }
        assertThat(broker.cancelRequests()).isEmpty();
        assertThat(broker.closes()).isEmpty();
        assertThat(messagesWith("CHECK DFLI in the IBKR app: IBKR shows 13 shares, the bot knows of 187")).isEqualTo(1);
    }

    /** The close-out may go on without IBKR's records only if all the shares are the bot's. */
    @Test
    void withoutRecordsAndWithOtherSharesTheCloseOutWaits() {
        broker.setPosition(DFLI, 200);
        broker.executionsFail(true);
        for (int m = 50; m < 54; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenForClose();
        }
        assertThat(broker.cancelRequests()).isEmpty();      // the stop stays where it is
        assertThat(broker.closes()).isEmpty();
        broker.executionsFail(false);
        for (int m = 54; m < 57; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenForClose();
        }
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    /** Reading the records also reads the open orders: one of them can turn out to be open after all. */
    @Test
    void anOrderThatReappearsAtTheLastMomentStopsTheSale() {
        stopFails();
        watchAt(9, 35);
        int before = broker.executionCalls();
        broker.onExecutions(() -> {                         // only at the last look, just before the sale
            if (broker.executionCalls() == before + 3) broker.setWorking("DFLI", 1);
        });
        watchAt(9, 36);
        assertThat(broker.workingOrders("DFLI")).isEqualTo(1);
        assertThat(broker.closes()).isEmpty();
        broker.onExecutions(() -> { });
        watchAt(9, 37);
        watchAt(9, 38);
        watchAt(9, 39);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    /** An order whose end isn't known may still sell. */
    @Test
    void anUnresolvedOrderBlocksTheSale() {
        stopFails();
        watchAt(9, 35);
        broker.setUnresolved("DFLI", 1);
        for (int m = 36; m < 40; m++) watchAt(9, m);
        assertThat(broker.closes()).isEmpty();
        assertThat(messages).anyMatch(m -> m.contains("hasn't confirmed cancelling"));
        broker.setUnresolved("DFLI", 0);
        watchAt(9, 40);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    // ---- finding 3: the decision to sell survives a restart

    @Test
    void afterARestartWithoutBarsTheSaleGoesOn() {
        stopFails();
        watchAt(9, 35);
        broker.setExtended(DFLI, DAY, List.of());
        engine = newEngine();
        watchAt(9, 36);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    @Test
    void afterARestartWithFailingBarsTheSaleGoesOn() {
        stopFails();
        watchAt(9, 35);
        broker.barsFail(true);
        engine = newEngine();
        watchAt(9, 36);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    @Test
    void afterARestartATargetThatIsStillWorkingIsCancelledFirst() {
        stopFails();
        watchAt(9, 35);
        broker.setWorking("DFLI", 1);                       // the target is still there, the stop is gone
        broker.setExtended(DFLI, DAY, List.of());
        engine = newEngine();
        watchAt(9, 36);
        assertThat(broker.cancelRequests()).hasSize(2);
        assertThat(broker.closes()).isEmpty();
        watchAt(9, 37);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    @Test
    void aStopThatFilledDuringTheRestartIsNotFollowedByASale() {
        stopFails();
        broker.setPosition(DFLI, 200);
        broker.cancelsConfirmAtOnce(false);
        watchAt(9, 35);
        broker.stopFilled(DFLI, 187);                       // the bot is off; no report, and it isn't in the records
        broker.setExtended(DFLI, DAY, List.of());
        engine = newEngine();
        for (int m = 36; m < 42; m++) watchAt(9, m);
        assertThat(broker.closes()).isEmpty();
        assertThat(held()).isEqualTo(13);
        assertThat(messagesWith("CHECK DFLI in the IBKR app: its shares went from 200 to 13")).isEqualTo(1);
    }

    /** Written down before the cancel, with the shares that aren't the bot's. */
    @Test
    void theDecisionIsInTheJournalBeforeTheCancel() {
        stopFails();
        broker.setPosition(DFLI, 200);
        List<Boolean> known = new ArrayList<>();
        broker.onCancel(() -> known.add(journal.readAll().stream().anyMatch(e -> "DFLI".equals(e.symbol())
                && e.detail() != null && e.detail().startsWith("EXIT DECIDED") && e.detail().contains("200 held"))));
        watchAt(9, 35);
        assertThat(known).containsExactly(true);
    }

    @Test
    void sharesWithoutAStopAreReportedWhenTheSaleTakesTooLong() {
        stopFails();
        watchAt(9, 35);
        broker.setUnresolved("DFLI", 1);
        clock.set(at(DAY, 9, 40).plusSeconds(30));
        engine.heartbeat();
        assertThat(messagesWith("ALERT NO STOP: the bot holds 187 DFLI")).isEqualTo(1);
    }

    // ---- finding 4: are the prices of now?

    @Test
    void oldPricesDoNotStartASale() {
        stopFails();                                        // the last trade was in the minute 09:34
        watchAt(9, 45);
        assertThat(broker.cancelRequests()).isEmpty();
        assertThat(messagesWith("WARNING: DFLI was at 5.12 at the end of the minute 09:33")).isEqualTo(1);
        watchAt(9, 46);
        assertThat(messages).hasSize(1);
        minute(9, 47, "5.00", "4.80", "4.90");              // trading goes on
        watchAt(9, 48);
        assertThat(broker.cancelRequests()).containsExactly("DFLI");
    }

    @Test
    void onceBegunTheSaleNeedsNoNewPrices() {
        stopFails();
        watchAt(9, 35);
        watchAt(9, 45);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    // ---- review of ed55803, finding 1: a difference before the decision, on the day of the purchase

    private void bell(int from, int to) {
        for (int m = from; m < to; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenForClose();
        }
    }

    private void nothingWasTouched() {
        assertThat(broker.cancelRequests()).isEmpty();
        assertThat(broker.closes()).isEmpty();
        assertThat(messages.stream().filter(m -> m.startsWith("CHECK DFLI in the IBKR app: IBKR shows"))).hasSize(1);
        assertThat(journal.readAll()).noneMatch(e -> e.detail() != null && e.detail().startsWith("EXIT DECIDED"));
    }

    /** The stop sold all 187, IBKR's records don't have it, and 13 were bought by hand. */
    @Test
    void aMissingSaleBeforeTheDecisionNeverSellsManualShares() {
        stopFails();
        broker.setPosition(DFLI, 13);
        for (int m = 35; m < 41; m++) watchAt(9, m);
        nothingWasTouched();
    }

    @Test
    void theSameForAPartOfTheStop() {
        stopFails();
        broker.setPosition(DFLI, 100);
        for (int m = 35; m < 41; m++) watchAt(9, m);
        nothingWasTouched();
    }

    @Test
    void theSameBeforeTheClose() {
        for (long left : new long[]{13, 100}) {
            broker.setPosition(DFLI, left);
            bell(50, 56);
            nothingWasTouched();
        }
    }

    /** 100 sold by the stop, reported four minutes late: then the other 87 are sold, and only those. */
    @Test
    void aSaleReportedLateBeforeTheDecisionIsWaitedFor() {
        stopFails();
        broker.setPosition(DFLI, 100);
        broker.setStopQuantity("DFLI", 87);
        for (int m = 35; m < 39; m++) watchAt(9, m);
        nothingWasTouched();
        broker.addFill(new nz.co.ksktech.trader.broker.Fill("x.12.01", "12", "DFLI", false, 100, new BigDecimal("5.20"),
                at(DAY, 9, 34), true));
        watchAt(9, 39);
        broker.emit(new OrderUpdate("12", OrderUpdate.Role.STOP_LOSS, "DFLI", OrderUpdate.Status.CANCELLED, 100, new BigDecimal("5.20"), ""));
        watchAt(9, 40);
        assertThat(broker.closes()).containsExactly("87 DFLI");
        assertThat(held()).isEqualTo(13);
    }

    @Test
    void theSameLateReportBeforeTheClose() {
        broker.setPosition(DFLI, 100);
        broker.setStopQuantity("DFLI", 87);
        bell(50, 53);
        nothingWasTouched();
        broker.addFill(new nz.co.ksktech.trader.broker.Fill("x.12.01", "12", "DFLI", false, 100, new BigDecimal("5.20"),
                at(DAY, 15, 49), true));
        bell(53, 54);
        broker.emit(new OrderUpdate("12", OrderUpdate.Role.STOP_LOSS, "DFLI", OrderUpdate.Status.CANCELLED, 100, new BigDecimal("5.20"), ""));
        bell(54, 56);
        assertThat(broker.closes()).containsExactly("87 DFLI");
        assertThat(held()).isEqualTo(13);
    }

    /** More shares than the bot bought can hide the same gap: 300 held, 100 sold by the stop. The stop itself tells: 87 left. */
    @Test
    void manyManualSharesDoNotHideAMissingSale() {
        stopFails();
        broker.setPosition(DFLI, 200);
        broker.setStopQuantity("DFLI", 87);
        for (int m = 35; m < 41; m++) watchAt(9, m);
        bell(50, 54);
        nothingWasTouched();
    }

    // ---- finding 2: an order that changes its state while it is being looked at

    private void atTheLastLook(Runnable before, Runnable whileAsked) {
        int calls = broker.executionCalls();
        boolean[] armed = {false};
        broker.onExecutions(() -> {
            if (broker.executionCalls() == calls + 3) {
                before.run();
                armed[0] = true;
            }
        });
        broker.onOrdersAsked(() -> {
            if (!armed[0]) return;
            armed[0] = false;
            whileAsked.run();
        });
    }

    /** Unresolved when the working orders are counted, working when the unresolved ones are: it was counted in neither. */
    @Test
    void anOrderCannotSlipBetweenTheTwoCounts() {
        stopFails();
        watchAt(9, 35);
        atTheLastLook(() -> broker.setUnresolved("DFLI", 1), () -> {
            broker.setWorking("DFLI", 1);
            broker.setUnresolved("DFLI", 0);
        });
        watchAt(9, 36);
        assertThat(broker.workingOrders("DFLI")).isEqualTo(1);
        assertThat(broker.closes()).isEmpty();
    }

    /** Open again just after the last look: the broker itself refuses to send the sale, and the bot tries again later. */
    @Test
    void anOrderThatReappearsAfterTheLastLookStopsTheSale() {
        stopFails();
        watchAt(9, 35);
        atTheLastLook(() -> { }, () -> broker.setWorking("DFLI", 1));
        watchAt(9, 36);
        assertThat(broker.workingOrders("DFLI")).isEqualTo(1);
        assertThat(broker.closes()).isEmpty();
        for (int m = 37; m < 41; m++) watchAt(9, m);
        assertThat(broker.closes()).containsExactly("187 DFLI");
        assertThat(held()).isZero();
    }

    /** It comes back after the bot has sold: it must go, or it sells shares that aren't there. */
    @Test
    void anOrderThatReappearsAfterTheSaleIsCancelled() {
        stopFails();
        watchAt(9, 35);
        watchAt(9, 36);
        saleReported(187);
        broker.onExecutions(() -> broker.setWorking("DFLI", 1));     // seen only because the bot goes on asking IBKR
        watchAt(9, 37);
        broker.onExecutions(() -> { });
        assertThat(messagesWith("ALERT: an order of DFLI is open again")).isEqualTo(1);
        assertThat(broker.cancelRequests()).hasSize(2);
        assertThat(broker.workingOrders("DFLI")).isZero();
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    /** After a restart IBKR lists no stop and no target. They may still be alive: no sale without proof, by either way. */
    @Test
    void afterARestartOrdersThatAreNotListedBlockTheSale() {
        for (boolean close : new boolean[]{false, true}) {
            broker.setWorking("DFLI", 0);
            broker.exitsNotListed();
            engine = newEngine();
            if (close) bell(50, 54);
            else {
                stopFails();
                for (int m = 35; m < 39; m++) watchAt(9, m);
            }
            assertThat(broker.closes()).isEmpty();
            assertThat(messages).anyMatch(m -> m.contains("doesn't say what became of them"));
        }
        broker.setUnresolved("DFLI", 0);                    // proof has come
        bell(54, 56);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }

    /** The sale was sent, isn't open any more, and IBKR's records say nothing: said, and never sent again. */
    @Test
    void aSaleWithoutAnyTraceIsSaid() {
        stopFails();
        broker.closesFillAtOnce(false);
        watchAt(9, 35);
        watchAt(9, 36);
        broker.finishClose(DFLI, 0);
        broker.recordsFrom(at(DAY, 9, 35));                 // not even the purchase: these records prove nothing
        engine = newEngine();
        for (int m = 37; m < 42; m++) watchAt(9, m);
        assertThat(messagesWith("ALERT: the bot doesn't know whether its sale of 187 DFLI happened")).isEqualTo(1);
        assertThat(broker.closes()).containsExactly("187 DFLI");
    }
}
