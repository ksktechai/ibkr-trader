package nz.co.ksktech.trader.engine;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.OrderUpdate;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.core.Candle;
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

/** The gateway answers, but has lost its own line to IBKR: no buying, one clear message, and selling still tried. */
class LinkLostTest {

    @TempDir
    Path dir;

    /** Breaks the link at the first thing asked for an order. */
    private boolean breakBeforeOrder;
    private final SimulatedBroker broker = new SimulatedBroker() {
        @Override
        public nz.co.ksktech.trader.core.AccountState account() {
            if (breakBeforeOrder) loseLink(at(DAY, 9, 50));
            return super.account();
        }
    };
    private final List<String> messages = new ArrayList<>();
    private final TestSupport.MutableClock clock = new TestSupport.MutableClock(at(DAY, 9, 20));
    private TradingEngine engine;

    @BeforeEach
    void setUp() {
        broker.connect();
        List<Candle> daily = new ArrayList<>();
        LocalDate d = DAY.minusDays(20);
        while (daily.size() < 14) {
            if (d.getDayOfWeek().getValue() <= 5) {
                daily.add(bar(at(d, 9, 30), "29.00", "30.20", "28.80", "29.50", 5_000_000));
                broker.setIntraday(SOXL, d, List.of(bar(at(d, 9, 30), "29", "29.5", "28.9", "29.2", 150_000)));
            }
            d = d.plusDays(1);
        }
        broker.setDaily(SOXL, daily);
        broker.setIntraday(SOXL, DAY, session(DAY, "30.10",
                List.<String[]>of(new String[]{"30.85", "31.30", "30.80", "31.20", "120000"})));
        engine = new TradingEngine(TestSupport.config("trader.data-dir", dir.toString()), broker, messages::add, clock);
        engine.prepareDay();
        messages.clear();
    }

    private static OrderUpdate update(OrderUpdate.Role role, OrderUpdate.Status status, long qty, String price, String msg) {
        return new OrderUpdate("41", role, "SOXL", status, qty, new BigDecimal(price), msg);
    }

    private long count(String start) {
        return messages.stream().filter(m -> m.startsWith(start)).count();
    }

    @Test
    void noBuyWhileIbkrIsOutOfReachAndABuyOnceItIsBack() {
        clock.set(at(DAY, 9, 50));
        broker.loseLink(clock.instant());
        engine.tick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages).isEmpty();                      // it didn't even look for a trade
        broker.restoreLink();
        engine.tick();
        assertThat(broker.orders()).hasSize(1);
        assertThat(messages).noneMatch(m -> m.contains("UNREACHABLE"));   // seconds only: not worth a message
    }

    /** The link can break after the check of the minute and before the order. */
    @Test
    void noBuyWhenTheLinkBreaksJustBeforeTheOrder() {
        clock.set(at(DAY, 9, 50));
        breakBeforeOrder = true;
        engine.tick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages).anyMatch(m -> m.startsWith("Skipped SOXL") && m.contains("lost its line to IBKR"));
    }

    @Test
    void saysSoOnceAfterAMinuteAndSaysWhenItIsBack() {
        broker.loseLink(at(DAY, 10, 0));
        for (int m = 5; m <= 20; m += 5) {
            clock.set(at(DAY, 10, m));
            engine.heartbeat();
        }
        assertThat(count("WARNING: IBKR UNREACHABLE since 10:00 New York")).isEqualTo(1);
        broker.restoreLink();
        engine.heartbeat();
        engine.heartbeat();
        assertThat(count("IBKR reachable again")).isEqualTo(1);
        assertThat(count("IBKR connection")).isZero();
    }

    @Test
    void statusCashAndHealthDoNotSayAllIsWell() {
        assertThat(engine.status()).contains("connected").doesNotContain("UNREACHABLE");
        assertThat(engine.brokerConnected()).isTrue();
        broker.loseLink(at(DAY, 10, 0));
        assertThat(engine.status()).contains("gateway up, but IBKR UNREACHABLE since 10:00 New York");
        assertThat(engine.cash()).contains("may be old");
        assertThat(engine.brokerConnected()).isFalse();
    }

    /** Getting out matters more: a warning that never clears must not keep the bot from selling. */
    @Test
    void theSaleBeforeTheCloseIsStillTriedAndTheOwnerIsTold() {
        clock.set(at(DAY, 9, 50));
        engine.tick();
        broker.emit(update(OrderUpdate.Role.ENTRY, OrderUpdate.Status.FILLED, 15, "31.22", ""));
        broker.loseLink(at(DAY, 15, 45));
        for (int m = 50; m <= 53; m++) {
            clock.set(at(DAY, 15, m));
            engine.flattenIfDue();
        }
        assertThat(broker.closes()).containsExactly("15 SOXL");
        assertThat(count("WARNING: it is time to sell before the close, but IBKR is UNREACHABLE")).isEqualTo(1);
    }

    /** A break and a repair between two looks: what happened meanwhile is read before the next buy. */
    @Test
    void afterABreakNobodySawTheRecordsAreReadBeforeBuying() {
        engine.heartbeat();                                  // read once: nothing in the way of a buy
        clock.set(at(DAY, 9, 50));
        broker.loseLink(clock.instant());
        broker.restoreLink();
        broker.executionsFail(true);
        engine.tick();
        assertThat(broker.orders()).isEmpty();
        assertThat(count("NO NEW TRADES yet")).isEqualTo(1);
        broker.executionsFail(false);
        engine.tick();
        assertThat(broker.orders()).hasSize(1);
    }

    /** The gateway restarted while IBKR was out of reach: one "back" message, not two. */
    @Test
    void aGatewayRestartEndsTheWarning() {
        broker.loseLink(at(DAY, 10, 0));
        clock.set(at(DAY, 10, 5));
        engine.heartbeat();
        broker.disconnect();
        clock.set(at(DAY, 10, 10));
        engine.heartbeat();
        assertThat(messages.stream().filter(m -> m.contains("again") || m.contains("restored"))).hasSize(1);
        assertThat(engine.status()).doesNotContain("UNREACHABLE");
    }
}
