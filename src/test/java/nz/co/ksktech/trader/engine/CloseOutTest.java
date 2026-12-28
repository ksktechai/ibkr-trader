package nz.co.ksktech.trader.engine;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.OrderUpdate;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.core.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The selling-before-the-close routine and the account check, against the review's acceptance cases
 * (P0-01, P0-03, P0-04): disconnects, a stop filling during the cancel, someone else's holdings, rejected and
 * slow closes, wrong or several accounts.
 */
class CloseOutTest {

    @TempDir
    Path dir;

    private final SimulatedBroker broker = new SimulatedBroker();
    private final List<String> messages = new ArrayList<>();
    private final TestSupport.MutableClock clock = new TestSupport.MutableClock(at(DAY, 9, 20));
    private TraderConfig cfg;
    private TradingEngine engine;
    private static final Instrument AAPL = new Instrument("AAPL", "SMART", "NASDAQ", "USD");

    @BeforeEach
    void setUp() {
        cfg = TestSupport.config("trader.data-dir", dir.toString());
        broker.connect();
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
        engine = new TradingEngine(cfg, broker, messages::add, clock);
    }

    /** The morning: one bracket for 15 SOXL, filled. */
    private void buyAndFill() {
        clock.set(at(DAY, 9, 50));
        engine.tick();
        assertThat(broker.orders()).hasSize(1);
        broker.emit(new OrderUpdate("41", OrderUpdate.Role.ENTRY, "SOXL", OrderUpdate.Status.FILLED, 15,
                new BigDecimal("31.22"), ""));
    }

    private boolean stepAt(int hour, int minute) {
        clock.set(at(DAY, hour, minute));
        return engine.flattenForClose();
    }

    private long held(String symbol) {
        return broker.positions().stream().filter(p -> p.instrument().symbol().equals(symbol))
                .mapToLong(Position::quantity).sum();
    }

    @Test
    void disconnectAtFlattenTimeIsRetriedUntilItWorks() {
        buyAndFill();
        broker.disconnect();
        broker.refuseConnect(true);
        assertThat(stepAt(15, 50)).isFalse();
        assertThat(stepAt(15, 51)).isFalse();
        assertThat(messages.stream().filter(m -> m.startsWith("WARNING: cannot reach IBKR to sell"))).hasSize(1);
        broker.refuseConnect(false);
        stepAt(15, 52);                      // cancels stop + target
        stepAt(15, 53);                      // sells
        assertThat(stepAt(15, 54)).isTrue();
        assertThat(held("SOXL")).isZero();
        assertThat(messages).anyMatch(m -> m.startsWith("Closed before the bell: [15 SOXL]"));
    }

    @Test
    void stopFillingDuringTheCancelIsNeverFollowedByASale() {
        buyAndFill();
        broker.cancelsConfirmAtOnce(false);
        stepAt(15, 50);                      // cancel requested, not yet confirmed
        assertThat(broker.closes()).isEmpty();
        broker.stopFilled(SOXL, 15);         // the stop fills first; its fill report is even lost
        assertThat(stepAt(15, 51)).isTrue();
        assertThat(broker.closes()).isEmpty();      // nothing sold: no accidental short
        assertThat(held("SOXL")).isZero();
    }

    @Test
    void noSaleUntilIbkrConfirmsTheCancel() {
        buyAndFill();
        broker.cancelsConfirmAtOnce(false);
        stepAt(15, 50);
        stepAt(15, 51);
        stepAt(15, 52);
        assertThat(broker.closes()).isEmpty();
        stepAt(15, 53);
        assertThat(messages).anyMatch(m -> m.contains("IBKR hasn't confirmed cancelling the stop and target for SOXL"));
        broker.confirmCancels();
        stepAt(15, 54);
        assertThat(broker.closes()).containsExactly("15 SOXL");
    }

    @Test
    void otherHoldingsAndExtraSharesAreNotTheBotsToSell() {
        buyAndFill();
        broker.setPosition(AAPL, 50);        // bought by hand
        broker.setPosition(SOXL, 25);        // 15 from the bot + 10 bought by hand
        stepAt(15, 50);
        stepAt(15, 51);
        assertThat(broker.closes()).containsExactly("15 SOXL");
        assertThat(held("SOXL")).isEqualTo(10);
        assertThat(held("AAPL")).isEqualTo(50);
        assertThat(broker.cancelRequests()).containsExactly("SOXL");   // never a global cancel
        assertThat(messages).anyMatch(m -> m.startsWith("Not selling 50 AAPL: the bot didn't buy it"));
        assertThat(messages).anyMatch(m -> m.startsWith("Selling only the bot's 15 SOXL; the other 10"));
        assertThat(stepAt(15, 52)).isFalse();     // 10 are left: only IBKR's report tells that the bot's 15 were sold
        broker.emit(new OrderUpdate("44", OrderUpdate.Role.CLOSE, "SOXL", OrderUpdate.Status.FILLED, 15, new BigDecimal("31.40"), ""));
        assertThat(stepAt(15, 53)).isTrue();
        assertThat(broker.closes()).containsExactly("15 SOXL");
    }

    @Test
    void aSlowCloseIsNotSentTwice() {
        buyAndFill();
        broker.closesFillAtOnce(false);
        stepAt(15, 50);
        stepAt(15, 51);
        stepAt(15, 52);
        stepAt(15, 53);
        assertThat(broker.closes()).containsExactly("15 SOXL");
        broker.finishClose(SOXL, 15);
        assertThat(stepAt(15, 54)).isTrue();
    }

    @Test
    void aRejectedCloseIsRetriedThreeTimesThenEscalated() {
        buyAndFill();
        broker.closesFillAtOnce(false);
        stepAt(15, 50);                                   // cancel
        for (int m = 51; m <= 56; m++) {
            int before = broker.closes().size();
            stepAt(15, m);                                // close sent, then seen ended next minute
            if (broker.closes().size() > before) {        // IBKR rejects the close: nothing sold
                broker.finishClose(SOXL, 0);
                broker.emit(new OrderUpdate("9" + m, OrderUpdate.Role.CLOSE, "SOXL", OrderUpdate.Status.REJECTED, 0,
                        BigDecimal.ZERO, "rejected"));
            }
        }
        assertThat(broker.closes()).hasSize(3);
        assertThat(messages).anyMatch(m -> m.startsWith("ALERT: could not sell 15 SOXL after 3 tries"));
        assertThat(stepAt(16, 0)).isFalse();
        assertThat(messages).anyMatch(m -> m.startsWith("ALERT: the bot still holds shares after the close"));
    }

    @Test
    void aLostCloseFillReportNeverLeadsToSellingSomeoneElsesShares() {
        buyAndFill();
        broker.setPosition(SOXL, 25);        // 15 the bot's, 10 bought by hand
        stepAt(15, 50);
        stepAt(15, 51);                      // sells 15; IBKR's fill report never arrives
        for (int m = 52; m <= 58; m++) stepAt(15, m);
        assertThat(broker.closes()).containsExactly("15 SOXL");
        assertThat(held("SOXL")).isEqualTo(10);
    }

    @Test
    void aPartlyFilledThenCancelledCloseSellsOnlyTheRest() {
        buyAndFill();
        broker.closesFillAtOnce(false);
        stepAt(15, 50);
        stepAt(15, 51);                                   // close 15 sent
        broker.finishClose(SOXL, 5);                      // 5 sold, the rest cancelled
        broker.emit(new OrderUpdate("90", OrderUpdate.Role.CLOSE, "SOXL", OrderUpdate.Status.CANCELLED, 5,
                new BigDecimal("31.00"), ""));
        broker.closesFillAtOnce(true);
        stepAt(15, 52);                                   // close ended: try again next minute
        stepAt(15, 53);
        assertThat(broker.closes()).containsExactly("15 SOXL", "10 SOXL");
        assertThat(held("SOXL")).isZero();
    }

    @Test
    void nothingBoughtMeansNothingToDo() {
        broker.setPosition(AAPL, 50);
        assertThat(stepAt(15, 50)).isTrue();
        assertThat(broker.closes()).isEmpty();
        assertThat(broker.cancelRequests()).isEmpty();
        assertThat(held("AAPL")).isEqualTo(50);
    }

    @Test
    void unknownTradingHoursAssumeAnEarlyClose() {
        buyAndFill();
        broker.closeLookupFails(true);
        clock.set(at(DAY.plusDays(1), 12, 50));           // next day: hours not known yet, lookup fails
        TradingEngine next = new TradingEngine(cfg, broker, messages::add, clock);
        assertThat(next.flattenTime()).isEqualTo(java.time.LocalTime.of(15, 50));
        next.flattenIfDue();
        assertThat(next.flattenTime()).isEqualTo(java.time.LocalTime.of(12, 50));
        assertThat(messages).anyMatch(m -> m.contains("assuming a 13:00 close"));
    }

    // ---- P0-04: which account

    @Test
    void liveAccountIdOnAPaperSetupSendsNothing() {
        broker.setAccounts(List.of("U1234567"));
        clock.set(at(DAY, 9, 50));
        engine.tick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages).anyMatch(m -> m.startsWith("NO TRADES: mode PAPER but account U1***67 is a live account ID"));
    }

    @Test
    void severalAccountsNeedAnAllowList() {
        broker.setAccounts(List.of("DU0000001", "DU0000002"));
        clock.set(at(DAY, 9, 50));
        engine.tick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages).anyMatch(m -> m.contains("several accounts"));

        TraderConfig withList = TestSupport.config("trader.data-dir", dir.resolve("b").toString(),
                "trader.gateway.allowed-accounts", "DU0000002");
        new TradingEngine(withList, broker, messages::add, clock).tick();
        assertThat(broker.orders()).hasSize(1);
        assertThat(broker.usedAccount()).isEqualTo("DU0000002");
    }

    // ---- the bot was offline at the close (Mac asleep, power or internet out)

    private static final LocalDate NEXT = DAY.plusDays(1);

    private TradingEngine nextMorning() {
        clock.set(at(NEXT, 9, 20));
        TradingEngine e = new TradingEngine(cfg, broker, messages::add, clock);
        e.prepareDay();
        return e;
    }

    @Test
    void positionCarriedOvernightIsReportedAndSoldAtTheNextClose() {
        buyAndFill();                         // ... and the bot is off at 15:50: no close-out
        TradingEngine e = nextMorning();
        assertThat(messages).anyMatch(m -> m.startsWith("CARRIED OVERNIGHT: the bot still holds 15 SOXL"));
        assertThat(broker.cancelRequests()).isEmpty();          // its stop and target stay in place
        for (int m = 50; m <= 53; m++) {
            clock.set(at(NEXT, 15, m));
            e.flattenIfDue();
        }
        assertThat(broker.closes()).containsExactly("15 SOXL");
        assertThat(held("SOXL")).isZero();
    }

    @Test
    void leftoverOrdersForSharesNoLongerHeldAreCancelledInTheMorning() {
        broker.setWorking("ZZZZ", 2);         // e.g. a stop and target left after the shares were sold by hand
        nextMorning();
        assertThat(broker.cancelRequests()).containsExactly("ZZZZ");
        assertThat(messages).anyMatch(m -> m.startsWith("Cancelled 2 leftover bot order(s) for ZZZZ"));
    }

    @Test
    void stopThatFilledWhileOfflineLeavesNothingToDo() {
        buyAndFill();
        broker.stopFilled(SOXL, 15);          // the good-till-cancelled stop sold at the next open; report missed
        TradingEngine e = nextMorning();
        assertThat(messages).noneMatch(m -> m.startsWith("CARRIED OVERNIGHT"));
        clock.set(at(NEXT, 15, 50));
        assertThat(e.flattenForClose()).isTrue();
        assertThat(broker.closes()).isEmpty();
    }

    @Test
    void holdingsThatArentTheBotsAreLeftAloneInTheMorning() {
        broker.setPosition(AAPL, 50);
        nextMorning();
        assertThat(messages).noneMatch(m -> m.startsWith("CARRIED OVERNIGHT") || m.startsWith("Cancelled"));
        assertThat(held("AAPL")).isEqualTo(50);
    }
}
