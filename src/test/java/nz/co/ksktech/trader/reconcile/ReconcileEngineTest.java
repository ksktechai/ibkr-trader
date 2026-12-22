package nz.co.ksktech.trader.reconcile;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.OrderUpdate;
import nz.co.ksktech.trader.broker.ScanHit;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.engine.TradingEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.reconcile.ReplayFixture.GAPR;
import static org.assertj.core.api.Assertions.assertThat;

class ReconcileEngineTest {

    @TempDir
    Path dir;

    private final SimulatedBroker broker = new SimulatedBroker();
    private final List<String> messages = new ArrayList<>();

    @BeforeEach
    void setUp() {
        broker.connect();
        broker.setDaily(GAPR, List.of(bar(at(DAY.minusDays(1), 9, 30), "4.80", "5.10", "4.70", "5.00", 900_000)));
        broker.setExtended(GAPR, DAY, ReplayFixture.day());
        broker.setScan(List.of(new ScanHit(GAPR, 0)));
    }

    private TradingEngine engine(Instant now) {
        var cfg = TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap");
        return new TradingEngine(cfg, broker, messages::add, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void paperTradeThatFollowedTheRulesMatchesTheReplay() throws Exception {
        TradingEngine morning = engine(at(DAY, 9, 32).plusSeconds(15));
        morning.smallCapTick();
        long qty = broker.orders().getFirst().quantity();
        broker.emit(new OrderUpdate("41", OrderUpdate.Role.ENTRY, "GAPR", OrderUpdate.Status.FILLED, qty,
                new BigDecimal("6.62"), ""));
        broker.emit(new OrderUpdate("42", OrderUpdate.Role.TAKE_PROFIT, "GAPR", OrderUpdate.Status.FILLED, qty,
                new BigDecimal("7.32"), ""));

        String msg = engine(at(DAY, 16, 20)).reconcileDay();

        assertThat(msg).contains("Paper vs backtest " + DAY + " (smallcap)", "OK, same trade");
        assertThat(msg).contains("Backtest: BUY " + qty + " GAPR limit 6.64 at 09:32");
        assertThat(messages.getLast()).isEqualTo(msg);
        List<String> csv = Files.readAllLines(dir.resolve("reconcile").resolve("reconcile.csv"));
        assertThat(csv.get(1)).startsWith(DAY + ",smallcap,MATCH,GAPR," + qty);
        assertThat(broker.orders()).hasSize(1);  // the comparison never sends orders
    }

    @Test
    void missedTradeShowsAsBacktestOnly() {
        // The bot was not running in the morning: no candidate log, so nothing to replay either.
        String msg = engine(at(DAY, 16, 20)).reconcileDay();
        assertThat(msg).contains("OK, no trade, as expected");
    }

    @Test
    void holidayIsSkipped() {
        broker.setClose(DAY, null);
        assertThat(engine(at(DAY, 16, 20)).reconcileDay()).contains("market closed");
    }

    @Test
    void comparisonStillRunsWhenIbkrRefusesTheBalance() {
        TradingEngine morning = engine(at(DAY, 9, 32).plusSeconds(15));
        morning.smallCapTick();
        long qty = broker.orders().getFirst().quantity();
        broker.accountFails(true);   // as on 22 Dec: IB 322, maximum account summary requests exceeded
        String msg = engine(at(DAY, 16, 20)).reconcileDay();
        assertThat(msg).contains("Paper vs backtest");
        assertThat(msg).doesNotContain("failed");
        assertThat(msg).contains("BUY " + qty + " GAPR");   // sized from the position cap: same size as live
    }
}
