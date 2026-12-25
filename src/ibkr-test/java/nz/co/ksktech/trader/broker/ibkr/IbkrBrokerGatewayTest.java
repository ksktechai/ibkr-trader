package nz.co.ksktech.trader.broker.ibkr;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.OrderUpdate;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Instrument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The real IBKR code against a stand-in gateway. Runs with -Pibkr, so also in every Docker build of the trader. */
class IbkrBrokerGatewayTest {

    private static final Instrument RGP = new Instrument("RGP", "SMART", "NASDAQ", "USD");
    private FakeGateway ib;
    private IbkrBrokerGateway bot;
    private final List<OrderUpdate> updates = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        ib = new FakeGateway();
        bot = new IbkrBrokerGateway(TestSupport.config("trader.gateway.host", "127.0.0.1",
                "trader.gateway.port", "" + ib.port()), Clock.systemUTC());
        bot.setOrderListener(updates::add);
        bot.connect();
    }

    @AfterEach
    void tearDown() throws Exception {
        bot.close();
        ib.close();
    }

    private static void eventually(BooleanSupplier what) throws InterruptedException {
        for (int k = 0; k < 300 && !what.getAsBoolean(); k++) Thread.sleep(10);
        assertThat(what.getAsBoolean()).isTrue();
    }

    /** 24 Dec 2026: the third lookup of the day was refused, so a second buy would have been impossible. */
    @Test
    void theCashCanBeReadBeforeEveryBuy() {
        for (int k = 0; k < 25; k++) assertThat(bot.account().settledCash()).isEqualByComparingTo("6301.70");
        assertThat(ib.summariesPerConnection).containsExactly(1);
    }

    @Test
    void aChangedBalanceArrivesByItself() throws Exception {
        bot.account();
        ib.cashChanges("6241.74");
        eventually(() -> bot.account().settledCash().compareTo(new BigDecimal("6241.74")) == 0);
        assertThat(ib.summariesPerConnection).containsExactly(1);
    }

    @Test
    void afterALostConnectionTheOldBalanceIsNeverUsed() throws Exception {
        bot.account();
        ib.usdCash = "5900.00";
        ib.drop();
        eventually(() -> !bot.isConnected());
        assertThatThrownBy(() -> bot.account()).hasMessageContaining("not connected");
        bot.connect();
        assertThat(bot.account().settledCash()).isEqualByComparingTo("5900.00");
        assertThat(ib.summariesPerConnection).containsExactly(1, 1);
    }

    /** The old connection's reader must be gone before the new one starts, or it swallows the new one's messages. */
    @Test
    void manyQuickReconnectsAllWork() throws Exception {
        for (int k = 0; k < 40; k++) {
            ib.drop();
            eventually(() -> !bot.isConnected());
            bot.connect();
            assertThat(bot.account().settledCash()).isEqualByComparingTo("6301.70");
        }
    }

    /** IBKR reports it in the account's own currency. */
    @Test
    void theDaysResultIsInUsd() {
        assertThat(bot.realisedPnlToday()).isEqualByComparingTo("-59.96");
    }

    private void buy461() throws Exception {
        bot.placeBracket(new BracketOrder(RGP, 461, new BigDecimal("2.83"), new BigDecimal("2.71"),
                new BigDecimal("3.07")), Instant.now().plusSeconds(300));
        eventually(() -> ib.orders.size() == 3);
    }

    @Test
    void aBuyIsAlwaysABracketOfThreeOrdersOfTheSameSize() throws Exception {
        buy461();
        assertThat(ib.orders).containsOnlyKeys("1", "2", "3");
        assertThat(ib.orders.values()).allSatisfy(f -> assertThat(f).contains("RGP", "461", "taihoro"));
        assertThat(ib.orders.get("1")).contains("BUY", "LMT", "GTD");
        assertThat(ib.orders.get("2")).contains("SELL", "LMT", "GTC");
        assertThat(ib.orders.get("3")).contains("SELL", "STP", "GTC");
    }

    /** The status messages IBKR really sent for RGP on 24 Dec 2026: the stop grows with the shares bought. */
    @Test
    void theStopIsKnownToCoverThePartsBoughtSoFar() throws Exception {
        buy461();
        ib.status(3, "PreSubmitted", 0, 300, "0", 1);
        ib.status(1, "Submitted", 300, 161, "2.83", 0);
        eventually(() -> bot.stopQuantity("RGP") == 300);
        ib.status(3, "PreSubmitted", 0, 400, "0", 1);
        eventually(() -> bot.stopQuantity("RGP") == 400);
        assertThat(updates).isEmpty();            // a part is not reported as filled
        ib.status(3, "PreSubmitted", 0, 461, "0", 1);
        ib.status(1, "Filled", 461, 0, "2.83", 0);
        ib.status(1, "Filled", 461, 0, "2.83", 0);   // IBKR sends it twice
        eventually(() -> updates.size() == 1 && bot.stopQuantity("RGP") == 461);
        assertThat(updates.getFirst().status()).isEqualTo(OrderUpdate.Status.FILLED);
        assertThat(updates.getFirst().filledQuantity()).isEqualTo(461);
    }

    @Test
    void anEntryThatExpiresHalfFilledReportsWhatWasBought() throws Exception {
        buy461();
        ib.status(3, "PreSubmitted", 0, 300, "0", 1);
        ib.status(1, "Submitted", 300, 161, "2.83", 0);
        ib.status(1, "Cancelled", 300, 161, "2.83", 0);
        eventually(() -> updates.size() == 1);
        assertThat(updates.getFirst().role()).isEqualTo(OrderUpdate.Role.ENTRY);
        assertThat(updates.getFirst().status()).isEqualTo(OrderUpdate.Status.CANCELLED);
        assertThat(updates.getFirst().filledQuantity()).isEqualTo(300);
        assertThat(bot.stopQuantity("RGP")).isEqualTo(300);
        ib.status(3, "Cancelled", 0, 0, "0", 1);     // if IBKR took the stop away, the bot must know
        eventually(() -> bot.stopQuantity("RGP") == 0);
    }

    @Test
    void stopQuantityIsPerStock() throws Exception {
        buy461();
        assertThat(bot.stopQuantity("OTHER")).isZero();
        assertThat(bot.cancelBotOrders("OTHER")).isZero();
        assertThat(ib.cancels).isEmpty();
    }
}
