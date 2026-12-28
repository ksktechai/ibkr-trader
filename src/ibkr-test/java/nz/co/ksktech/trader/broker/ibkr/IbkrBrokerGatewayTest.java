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

    @Test
    void aBrokenLineBetweenGatewayAndIbkrIsNoticedAndSoIsItsRepair() throws Exception {
        assertThat(bot.linkLostSince()).isEmpty();
        for (int lost : new int[]{1100, 2110}) {
            int before = bot.linkBreaks();
            ib.says(lost, "Connectivity between IBKR and Trader Workstation has been lost.");
            eventually(() -> bot.linkLostSince().isPresent());
            assertThat(bot.isConnected()).isTrue();             // which is why this has to be asked separately
            Instant since = bot.linkLostSince().orElseThrow();
            ib.says(1100, "said twice");
            ib.says(2104, "Market data farm connection is OK:usfarm");
            bot.realisedPnlToday();                             // an answer sent after them has been read
            assertThat(bot.linkLostSince()).contains(since);
            assertThat(bot.linkBreaks()).isEqualTo(before + 1);
            ib.says(1102, "Connectivity has been restored - data maintained.");
            eventually(() -> bot.linkLostSince().isEmpty());
        }
        ib.says(2103, "Market data farm connection is broken:usfarm");   // one data server is not the line
        bot.realisedPnlToday();
        assertThat(bot.linkLostSince()).isEmpty();
    }

    @Test
    void aNewConnectionForgetsTheOldOnesTrouble() throws Exception {
        ib.says(1100, "lost");
        eventually(() -> bot.linkLostSince().isPresent());
        ib.drop();
        eventually(() -> !bot.isConnected());
        bot.connect();
        assertThat(bot.linkLostSince()).isEmpty();
    }

    /** 1101: IBKR is back but has dropped the open requests, so the open balance would stay as it was for ever. */
    @Test
    void afterDroppedSubscriptionsTheCashIsReadOnANewConnection() throws Exception {
        for (int k = 1; k <= 4; k++) {
            bot.account();
            ib.usdCash = "500" + k + ".00";
            ib.says(1100, "lost");
            eventually(() -> bot.linkLostSince().isPresent());
            ib.says(1101, "Connectivity has been restored - data lost.");
            eventually(() -> bot.linkLostSince().isEmpty());
            assertThat(bot.account().settledCash()).isEqualByComparingTo("500" + k + ".00");
        }
        assertThat(ib.summariesPerConnection).containsExactly(1, 1, 1, 1, 1);
    }

    /** As on 24 December 2026: IBKR's answer starts at 21:00 the evening before. Night minutes are kept, and the rules don't use them. */
    @Test
    void nightMinutesArriveAndTheRuleLeavesThemOut() {
        java.time.LocalDate day = java.time.LocalDate.of(2026, 12, 24);
        var ny = java.time.ZoneId.of("America/New_York");
        java.util.function.BiFunction<java.time.LocalDate, String, String> time = (d, t) -> "" + d.atTime(java.time.LocalTime.parse(t)).atZone(ny).toEpochSecond();
        ib.bars = new String[][]{{time.apply(day.minusDays(1), "21:00"), "2.00", "9.00", "2.00", "3.00", "700000"},
                {time.apply(day, "03:59"), "3.00", "4.00", "2.40", "2.50", "700000"},
                {time.apply(day, "04:00"), "2.50", "2.60", "2.40", "2.50", "300000"},
                {time.apply(day, "09:29"), "2.50", "2.75", "2.50", "2.70", "300000"},
                {time.apply(day, "09:30"), "2.70", "2.82", "2.68", "2.81", "90000"}};
        var bars = bot.intradayBarsExtended(RGP, day);
        assertThat(bars).as("kept from midnight on").hasSize(4);
        var ev = new nz.co.ksktech.trader.strategy.SmallCapMomentum(TestSupport.config().smallcap(), ny)
                .evaluate(RGP, new java.math.BigDecimal("2.02"), bars, day.atTime(9, 31, 15).atZone(ny).toInstant());
        assertThat(ev.premarketHigh()).isEqualByComparingTo("2.75");
        assertThat(ev.premarketVolume()).isEqualTo(600_000);
        assertThat(ev.signal()).isPresent();
    }

    @Test
    void barsWithAZeroPriceNeverReachTheRules() {
        java.time.LocalDate day = java.time.LocalDate.of(2026, 12, 24);
        long t = day.atTime(9, 30).atZone(java.time.ZoneId.of("America/New_York")).toEpochSecond();
        ib.bars = new String[][]{{"" + t, "3.00", "3.10", "2.90", "3.05", "100"},
                {"" + (t + 300), "3.05", "3.10", "0.0", "3.06", "100"},
                {"" + (t + 600), "-1.0", "-1.0", "-1.0", "-1.0", "0"},
                {"" + (t + 900), "3.06", "3.20", "3.00", "3.15", "100"}};
        assertThat(bot.intradayBars(RGP, day)).extracting(c -> c.low().toPlainString()).containsExactly("2.9", "3.0");
        String today = java.time.LocalDate.now(java.time.ZoneId.of("America/New_York")).toString().replace("-", "");
        ib.bars = new String[][]{{"20261222", "3.00", "3.10", "2.90", "3.05", "100"},
                {today, "-1.0", "-1.0", "-1.0", "-1.0", "0"}};
        assertThat(bot.dailyBars(RGP, 2)).hasSize(1);
        ib.bars = new String[][]{{"20261222", "3.00", "3.10", "2.90", "3.05", "100"},
                {"20261223", "3.05", "3.10", "0.0", "3.06", "100"}};
        assertThatThrownBy(() -> bot.dailyBars(RGP, 2)).hasMessageContaining("without a price");
    }

    /** Asked for a week, IB Gateway gives today's trades only: why the engine has to notice a day it never read. */
    @Test
    void theGatewayOnlyKnowsTodaysTrades() {
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("America/New_York"));
        ib.trades.add(new FakeGateway.Trade(today.minusDays(1).toString().replace("-", ""), 1, "BOT", "461", "2.83"));
        assertThat(bot.executions()).isEmpty();
        ib.trades.add(new FakeGateway.Trade(today.toString().replace("-", ""), 4, "BOT", "100", "3.10"));
        assertThat(bot.executions()).singleElement().satisfies(f -> {
            assertThat(f.orderId()).isEqualTo("4");
            assertThat(f.buy()).isTrue();
            assertThat(f.quantity()).isEqualTo(100);
        });
    }
}
