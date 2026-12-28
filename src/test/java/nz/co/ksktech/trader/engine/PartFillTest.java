package nz.co.ksktech.trader.engine;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.OrderUpdate;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.core.Instrument;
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
import static org.assertj.core.api.Assertions.assertThat;

/** Orders that are bought in parts: RGP came in three on 24 Dec 2026. What if the rest never comes? */
class PartFillTest {

    private static final Instrument RGP = new Instrument("RGP", "SMART", "NASDAQ", "USD");

    @TempDir
    Path dir;

    private final SimulatedBroker broker = new SimulatedBroker();
    private final List<String> messages = new ArrayList<>();
    private final TestSupport.MutableClock clock = new TestSupport.MutableClock(at(DAY, 9, 32));
    private TradeJournal journal;
    private TradingEngine engine;

    @BeforeEach
    void setUp() {
        journal = new TradeJournal(dir.resolve("journal.jsonl"), ET);
        journal.record(new JournalEvent(at(DAY, 9, 31), JournalEvent.Type.ENTRY_SUBMITTED, "RGP", 461L,
                new BigDecimal("2.83"), new BigDecimal("2.71"), new BigDecimal("3.07"), null, "corr x"));
        engine = new TradingEngine(TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap",
                "trader.risk.max-loss-per-trade-usd", "60.00", "trader.risk.weekly-loss-limit-usd", "160.00"),
                broker, messages::add, clock);
        engine.heartbeat();
        messages.clear();
    }

    private void emit(OrderUpdate.Role role, String id, OrderUpdate.Status status, long qty, String price) {
        broker.emit(new OrderUpdate(id, role, "RGP", status, qty, new BigDecimal(price), ""));
    }

    private void holds(long shares, long stop) {
        broker.setPosition(RGP, shares);
        broker.setWorking("RGP", stop > 0 ? 2 : 0);
        broker.setStopQuantity("RGP", stop);
    }

    @Test
    void theRestExpiresAndTheStopCoversWhatWasBought() {
        emit(OrderUpdate.Role.ENTRY, "1", OrderUpdate.Status.CANCELLED, 300, "2.83");
        holds(300, 300);
        engine.heartbeat();
        assertThat(messages).hasSize(1);
        assertThat(messages.getFirst()).startsWith("Partly filled: bought 300 RGP at 2.83");
        emit(OrderUpdate.Role.STOP_LOSS, "3", OrderUpdate.Status.FILLED, 300, "2.71");
        assertThat(journal.realisedOn(DAY)).isBetween(new BigDecimal("-41"), new BigDecimal("-36"));
        assertThat(journal.filledEntriesOn(DAY)).isEqualTo(1);
    }

    /** 300 bought, the stop sells them while the other 161 are still waiting: the loss must count all the same. */
    @Test
    void aStopBeforeTheBuyIsFinishedStillCountsAsALoss() {
        emit(OrderUpdate.Role.STOP_LOSS, "3", OrderUpdate.Status.FILLED, 300, "2.71");
        assertThat(journal.realisedOn(DAY)).isZero();               // the buying price isn't known yet
        clock.set(at(DAY, 9, 36));
        emit(OrderUpdate.Role.ENTRY, "1", OrderUpdate.Status.CANCELLED, 300, "2.83");
        BigDecimal loss = journal.realisedOn(DAY);
        assertThat(loss).isBetween(new BigDecimal("-41"), new BigDecimal("-36"));
        assertThat(messages.getLast()).contains("bought 300 RGP at 2.83").contains("The earlier sale of 300 at 2.71 made about -$");

        // Told twice: still counted once, and nothing is left to sell at the close.
        emit(OrderUpdate.Role.ENTRY, "1", OrderUpdate.Status.CANCELLED, 300, "2.83");
        assertThat(journal.realisedOn(DAY)).isEqualByComparingTo(loss);
        var trade = nz.co.ksktech.trader.reconcile.PaperDay.from(journal.readAll(), DAY, ET).trades().getFirst();
        assertThat(trade.outcome()).isEqualTo("stop");
        assertThat(trade.estimatedPnl()).isEqualByComparingTo(loss);
    }

    /** The same stock was bought at 9.99 two days before: that price must not be used for today's sale. */
    @Test
    void anOlderTradeInTheSameStockDoesNotSetTheBuyingPrice() throws Exception {
        java.nio.file.Files.delete(dir.resolve("journal.jsonl"));
        journal.record(new JournalEvent(at(DAY.minusDays(2), 9, 40), JournalEvent.Type.ENTRY_FILLED, "RGP", 100L,
                new BigDecimal("9.99"), null, null, null, "order 7"));
        journal.record(new JournalEvent(at(DAY.minusDays(2), 9, 50), JournalEvent.Type.EXITED, "RGP", 100L,
                new BigDecimal("9.50"), null, null, new BigDecimal("-51.00"), "stop-loss order 9"));
        journal.record(new JournalEvent(at(DAY, 9, 31), JournalEvent.Type.ENTRY_SUBMITTED, "RGP", 461L,
                new BigDecimal("2.83"), new BigDecimal("2.71"), new BigDecimal("3.07"), null, "corr x"));
        emit(OrderUpdate.Role.STOP_LOSS, "13", OrderUpdate.Status.FILLED, 300, "2.71");
        assertThat(journal.realisedOn(DAY)).isZero();
        emit(OrderUpdate.Role.ENTRY, "11", OrderUpdate.Status.CANCELLED, 300, "2.83");
        assertThat(journal.realisedOn(DAY)).isBetween(new BigDecimal("-41"), new BigDecimal("-36"));
    }

    @Test
    void noOtherBuyWhileTheRestOfAStoppedBuyIsStillWaiting() {
        Instrument gapr = nz.co.ksktech.trader.smallcap.SmallCapTestData.offerBreakout(broker);
        clock.set(at(DAY, 9, 32).plusSeconds(15));
        emit(OrderUpdate.Role.STOP_LOSS, "3", OrderUpdate.Status.FILLED, 300, "2.71");
        engine.smallCapTick();
        assertThat(broker.orders()).isEmpty();
        emit(OrderUpdate.Role.ENTRY, "1", OrderUpdate.Status.CANCELLED, 300, "2.83");
        engine.smallCapTick();
        assertThat(broker.orders()).singleElement().satisfies(o -> assertThat(o.instrument()).isEqualTo(gapr));
    }

    @Test
    void sharesWithoutAStopAreReportedOnce() {
        emit(OrderUpdate.Role.ENTRY, "1", OrderUpdate.Status.CANCELLED, 300, "2.83");
        holds(300, 0);
        engine.heartbeat();
        engine.heartbeat();
        assertThat(messages.stream().filter(m -> m.startsWith("ALERT NO STOP: the bot holds 300 RGP"))).hasSize(1);
        assertThat(broker.closes()).isEmpty();        // it only tells; the close-out sells as always
    }

    @Test
    void aStopForTheWrongNumberOfSharesIsReported() {
        emit(OrderUpdate.Role.ENTRY, "1", OrderUpdate.Status.CANCELLED, 300, "2.83");
        holds(300, 461);
        engine.heartbeat();
        assertThat(messages).anyMatch(m -> m.startsWith("ALERT WRONG STOP: the bot holds 300 RGP") && m.contains("461"));
    }

    @Test
    void quietWhenNothingIsHeldOrTheSaleBeforeTheCloseIsRunning() {
        emit(OrderUpdate.Role.ENTRY, "1", OrderUpdate.Status.FILLED, 461, "2.83");
        holds(0, 0);
        engine.heartbeat();
        holds(461, 0);
        clock.set(at(DAY, 15, 55));                   // the close-out has cancelled the stop itself
        engine.heartbeat();
        assertThat(messages).noneMatch(m -> m.startsWith("ALERT"));
    }
}
