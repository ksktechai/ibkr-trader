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
    private volatile java.time.Duration ahead = java.time.Duration.ZERO;
    private final Clock clock = new Clock() {
        @Override
        public java.time.ZoneId getZone() {
            return java.time.ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.now().plus(ahead);
        }
    };
    private FakeGateway ib;
    private IbkrBrokerGateway bot;
    private final List<OrderUpdate> updates = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        ib = new FakeGateway();
        bot = new IbkrBrokerGateway(TestSupport.config("trader.gateway.host", "127.0.0.1",
                "trader.gateway.port", "" + ib.port()), clock);
        bot.setOrderListener(updates::add);
        bot.connect();
    }

    @AfterEach
    void tearDown() throws Exception {
        bot.close();
        ib.close();
    }

    private void later(int seconds) {
        ahead = ahead.plusSeconds(seconds);
    }

    private static void eventually(BooleanSupplier what) throws InterruptedException {
        for (int k = 0; k < 300 && !what.getAsBoolean(); k++) Thread.sleep(10);
        assertThat(what.getAsBoolean()).isTrue();
    }

    /** 24 Dec 2026: the third lookup of the day was refused, so a second buy would have been impossible. */
    @Test
    void theCashCanBeReadBeforeEveryBuy() {
        for (int k = 0; k < 25; k++) assertThat(bot.account().settledCash()).isEqualByComparingTo("5012.40");
        assertThat(ib.summariesPerConnection).containsExactly(1);
    }

    @Test
    void aChangedBalanceArrivesByItself() throws Exception {
        bot.account();
        ib.cashChanges("4952.44");
        eventually(() -> bot.account().settledCash().compareTo(new BigDecimal("4952.44")) == 0);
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
            assertThat(bot.account().settledCash()).isEqualByComparingTo("5012.40");
        }
    }

    /** IBKR reports it in the account's own currency. */
    @Test
    void theDaysResultIsInUsd() {
        assertThat(bot.realisedPnlToday()).isEqualByComparingTo("-72.00");
    }

    private void buy461() throws Exception {
        bot.placeBracket(new BracketOrder(RGP, 461, new BigDecimal("2.83"), new BigDecimal("2.71"),
                new BigDecimal("3.07")), Instant.now().plusSeconds(300), bot.nextEntryId());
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

    /** What IBKR sent for DFLI on 31 Dec 2026: the target is held, and stays PreSubmitted without another word. */
    @Test
    void anOrderOnHoldIsKnownUntilItIsActiveOrGone() throws Exception {
        buy461();
        ib.status(1, "Filled", 461, 0, "2.83", 0);
        ib.status(3, "PreSubmitted", 0, 461, "0", 1);
        eventually(() -> updates.size() == 1);
        assertThat(bot.orderOnHold("RGP")).isEmpty();              // a waiting stop is normal
        ib.saysAbout(2, 404, "Order held while securities are located.");
        eventually(() -> bot.orderOnHold("RGP").isPresent());
        assertThat(bot.orderOnHold("RGP")).contains("take-profit order 2: 404: Order held while securities are located.");
        assertThat(bot.orderOnHold("DFLI")).isEmpty();
        ib.status(2, "PreSubmitted", 0, 461, "0", 1);
        ib.status(3, "PreSubmitted", 0, 400, "0", 1);
        eventually(() -> bot.stopQuantity("RGP") == 400);
        assertThat(bot.orderOnHold("RGP")).isPresent();
        assertThat(bot.workingOrders("RGP")).isEqualTo(2);         // it still has to be cancelled before a sale
        assertThat(updates).hasSize(1);
        ib.status(2, "Submitted", 0, 461, "0", 1);
        eventually(() -> bot.orderOnHold("RGP").isEmpty());
        ib.saysAbout(2, 404, "Order held while securities are located.");
        eventually(() -> bot.orderOnHold("RGP").isPresent());
        ib.status(2, "Cancelled", 0, 461, "0", 1);
        eventually(() -> bot.orderOnHold("RGP").isEmpty());
    }

    // ---- a cancel without a clear answer (review of b5782b6, finding 2)

    private void listed(int id, String type, long quantity) {
        listed(id, type, quantity, 0);
    }

    private void listed(int id, String type, long quantity, long permId) {
        listed(id, type, quantity, permId, "PreSubmitted");
    }

    private void listed(int id, String type, long quantity, long permId, String status) {
        listed(id, type, quantity, permId, status, "RGP");
    }

    private void listed(int id, String type, long quantity, long permId, String status, String stock) {
        listed(id, type, quantity, permId, status, stock, "SELL");
    }

    private void listed(int id, String type, long quantity, long permId, String status, String stock, String side) {
        com.ib.client.Contract c = new com.ib.client.Contract();
        c.symbol(stock);
        c.secType("STK");
        com.ib.client.Order o = new com.ib.client.Order();
        o.orderRef("taihoro");
        o.action(side);
        o.orderType(type);
        o.totalQuantity(com.ib.client.Decimal.get(quantity));
        o.permId(permId);
        bot.openOrder(id, c, o, com.ib.client.EDecoderUtils.decodeOrderState(com.ib.client.protobuf.OrderStateProto.OrderState.newBuilder()
                .setStatus(status).build()));
    }

    private void boughtAndOnlyTheStopIsLeft() throws Exception {
        buy461();
        ib.status(1, "Filled", 461, 0, "2.83", 0);
        ib.status(2, "Cancelled", 0, 461, "0", 1);
        ib.status(3, "PreSubmitted", 0, 461, "0", 1);
        ib.listOpenOrders = () -> listed(3, "STP", 461);
        eventually(() -> updates.size() == 2 && bot.workingOrders("RGP") == 1);
        updates.clear();
    }

    @Test
    void aRefusedCancelDoesNotEndAnOrderThatIsStillOpen() throws Exception {
        for (int code : new int[]{161, 10147, 10148}) {
            tearDown();
            setUp();
            updates.clear();
            boughtAndOnlyTheStopIsLeft();
            bot.cancelBotOrders("RGP");
            ib.saysAbout(3, code, "the cancel was refused");
            bot.executions();                              // reads the open orders too: the stop is still there
            assertThat(bot.workingOrders("RGP")).as("code " + code).isEqualTo(1);
            assertThat(updates).as("code " + code).isEmpty();
        }
    }

    /** 10148 can mean "already filled": the report of that fill must still arrive. */
    @Test
    void aFillAfterARefusedCancelIsReported() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        bot.cancelBotOrders("RGP");
        ib.saysAbout(3, 10148, "OrderId 3 that needs to be cancelled can not be cancelled, state: Filled.");
        ib.status(3, "Filled", 461, 0, "2.71", 1);
        eventually(() -> updates.size() == 1);
        assertThat(updates.getFirst().status()).isEqualTo(OrderUpdate.Status.FILLED);
        assertThat(updates.getFirst().filledQuantity()).isEqualTo(461);
        assertThat(bot.orders("RGP").busy()).isZero();
    }

    @Test
    void aNormalCancelEndsTheOrder() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        bot.cancelBotOrders("RGP");
        ib.status(3, "PendingCancel", 0, 461, "0", 1);
        ib.status(3, "Cancelled", 0, 461, "0", 1);
        eventually(() -> bot.workingOrders("RGP") == 0);
        assertThat(bot.orders("RGP").unresolved()).isZero();
    }

    /** Missing from the list of open orders is never the end of an order, however often and however long. */
    @Test
    void anOrderThatIsOnlyMissingStaysUnresolvedAndCanComeBack() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.listOpenOrders = () -> { };
        for (int k = 0; k < 5; k++) {
            bot.executions();
            assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
            later(40);
        }
        ib.listOpenOrders = () -> listed(3, "STP", 461);
        bot.executions();
        assertThat(bot.workingOrders("RGP")).isEqualTo(1);
        assertThat(bot.orders("RGP").unresolved()).isZero();
    }

    @Test
    void theSameAfterANewConnection() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.listOpenOrders = () -> { };
        bot.executions();
        ib.drop();
        eventually(() -> !bot.isConnected());
        later(40);
        bot.connect();
        bot.executions();
        later(40);
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
        ib.listOpenOrders = () -> listed(3, "STP", 461);
        bot.executions();
        assertThat(bot.workingOrders("RGP")).isEqualTo(1);
    }

    private static Instant minutesAgo(int n) {
        return Instant.now().minusSeconds(60L * n);
    }

    private void finished(String type, long permId, String filled) {
        finished(type, permId, filled, minutesAgo(0), FakeGateway.ACCOUNT);
    }

    private void finished(String type, long permId, String filled, Instant when, String account) {
        finished(type, permId, filled, when, account, "SELL");
    }

    private void finished(String type, long permId, String filled, Instant when, String account, String side) {
        com.ib.client.Contract c = new com.ib.client.Contract();
        c.symbol("RGP");
        c.secType("STK");
        com.ib.client.Order o = new com.ib.client.Order();
        o.orderRef("taihoro");
        o.action(side);
        o.orderType(type);
        o.permId(permId);
        o.account(account);
        o.filledQuantity(com.ib.client.Decimal.parse(filled));
        bot.completedOrder(c, o, com.ib.client.EDecoderUtils.decodeOrderState(com.ib.client.protobuf.OrderStateProto.OrderState.newBuilder()
                .setStatus("Cancelled").setCompletedTime(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd HH:mm:ss")
                        .format(when.atZone(java.time.ZoneId.of("America/New_York"))) + " US/Eastern").build()));
    }

    /** IBKR's list of finished orders is the proof. Its records carry no order number, only IBKR's own lasting one. */
    @Test
    void ibkrsListOfFinishedOrdersIsProof() throws Exception {
        boughtAndOnlyTheStopIsLeft();                     // the stand-in's statuses give every order the lasting number 0
        ib.status(3, "PreSubmitted", 0, 461, "0", 1, 7003);
        ib.listOpenOrders = () -> { };
        ib.listFinishedOrders = () -> finished("STP", 9999, "0");      // another one
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
        ib.listFinishedOrders = () -> finished("STP", 7003, "100");    // ended, but the sale of 100 isn't in the records yet
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
        ib.trades.add(new FakeGateway.Trade(today(), 3, "SLD", "100", "2.71"));
        bot.executions();
        assertThat(bot.orders("RGP").busy()).isZero();
        ib.listOpenOrders = () -> listed(3, "STP", 361);               // and still: open overrules it
        bot.executions();
        assertThat(bot.workingOrders("RGP")).isEqualTo(1);
    }

    private static String today() {
        return java.time.LocalDate.now(java.time.ZoneId.of("America/New_York")).toString().replace("-", "");
    }

    @Test
    void withoutAnAnswerAboutFinishedOrdersItStaysUnresolved() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.listOpenOrders = () -> { };
        ib.answersFinishedOrders = false;
        assertThat(bot.executions()).isEmpty();                        // the rest still works
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
    }

    /** After a restart the bot knows only what IBKR lists. Shares bought with order 1 had target 2 and stop 3. */
    @Test
    void afterARestartTheStopAndTargetThatIbkrDoesNotListAreUnresolved() {
        bot.expectExits("RGP", "1", minutesAgo(5));
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(2);
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(2);
        ib.listOpenOrders = () -> listed(3, "STP", 461);
        ib.listFinishedOrders = () -> finished("LMT", 7002, "0");
        bot.executions();
        assertThat(bot.orders("RGP")).satisfies(o -> assertThat(o.working()).isEqualTo(1)).satisfies(o -> assertThat(o.unresolved()).isZero());
        bot.expectExits("RGP", "1", minutesAgo(5));                                   // again: nothing new
        assertThat(bot.orders("RGP").busy()).isEqualTo(1);
    }

    /** Two finished stops and no lasting number to tell them apart: no proof. */
    @Test
    void twoCandidatesAreNoProof() {
        bot.expectExits("RGP", "1", minutesAgo(5));
        ib.listFinishedOrders = () -> {
            finished("LMT", 7002, "0");
            finished("STP", 7003, "0");
            finished("STP", 7009, "0");
        };
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
    }

    // ---- review of f3925a3, finding 1: one trade counts once, however often IBKR sends it

    private static FakeGateway.Trade sale(String id, String shares) {
        return new FakeGateway.Trade(today(), 44, "SLD", shares, "2.60").id(id);
    }

    private long sold() {
        return nz.co.ksktech.trader.journal.FillRecovery.finishedOrders(List.of(), bot.executions(), java.time.ZoneId.of("America/New_York"))
                .stream().mapToLong(f -> f.update().filledQuantity()).sum();
    }

    @Test
    void aCorrectedTradeIsNotASecondOne() {
        for (String[] ids : new String[][]{{"abc.01", "abc.02"}, {"abc.02", "abc.01"}, {"abc.01", "abc.01"}, {"abc.9", "abc.10"}}) {
            bot.expectClose("RGP", "44", 100, minutesAgo(5));
            ib.trades.clear();
            for (String id : ids) ib.trades.add(sale(id, "50"));
            for (int k = 0; k < 2; k++) assertThat(sold()).isEqualTo(50);
            assertThat(bot.hasEnded("44")).as(String.join(" ", ids)).isFalse();
            assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
        }
    }

    @Test
    void theLatestVersionCountsAlsoIfItIsSmaller() {
        bot.expectClose("RGP", "44", 100, minutesAgo(5));
        ib.trades.add(sale("abc.10", "60"));
        ib.trades.add(sale("abc.9", "100"));
        assertThat(sold()).isEqualTo(60);
        assertThat(bot.hasEnded("44")).isFalse();
    }

    @Test
    void twoTradesOfFiftyEndASaleOfAHundred() {
        bot.expectClose("RGP", "44", 100, minutesAgo(5));
        ib.trades.add(sale("abc.01", "50"));
        ib.trades.add(sale("abd.01", "50"));
        assertThat(sold()).isEqualTo(100);
        assertThat(bot.hasEnded("44")).isTrue();
    }

    /** After a restart in the middle of a purchase: IBKR's stop was for 300 shares and grew to 461. Selling 461 is not too much. */
    @Test
    void aStopThatGrewMaySellAllOfIt() {
        ib.listOpenOrders = () -> listed(3, "STP", 300, 7003);
        bot.executions();
        ib.listOpenOrders = () -> listed(3, "STP", 461, 7003);
        bot.executions();
        ib.listOpenOrders = () -> { };
        ib.trades.add(new FakeGateway.Trade(today(), 3, "SLD", "461", "2.60").lasting(7003));
        bot.executions();
        assertThat(bot.hasEnded("3")).isTrue();
    }

    /** Two versions with one number that differ, or more sold than the order was for: then the records prove nothing. */
    @Test
    void recordsThatContradictThemselvesAreAnError() {
        bot.expectClose("RGP", "44", 100, minutesAgo(5));
        ib.trades.add(sale("abc.01", "50"));
        ib.trades.add(sale("abc.01", "100"));
        assertThatThrownBy(() -> bot.executions()).hasMessageContaining("contradict");
        assertThat(bot.hasEnded("44")).isFalse();
        ib.trades.clear();
        ib.trades.add(sale("abc.01", "100"));
        ib.trades.add(sale("abd.01", "50"));
        assertThatThrownBy(() -> bot.executions()).hasMessageContaining("contradict");
        assertThat(bot.hasEnded("44")).isFalse();
    }

    // ---- finding 2: the same number isn't the same order

    @Test
    void onlyItsOwnTradesEndASale() {
        bot.expectClose("RGP", "44", 100, minutesAgo(5));
        String yesterday = java.time.LocalDate.now(java.time.ZoneId.of("America/New_York")).minusDays(1).toString().replace("-", "");
        ib.earlierDaysToo = true;
        ib.trades.add(new FakeGateway.Trade(today(), 44, "BOT", "100", "9.00").id("a.01").of("OTHER"));
        ib.trades.add(new FakeGateway.Trade(today(), 44, "SLD", "100", "9.00").id("b.01").of("OTHER"));
        ib.trades.add(new FakeGateway.Trade(today(), 44, "BOT", "100", "2.60").id("c.01"));
        ib.trades.add(new FakeGateway.Trade(yesterday, 44, "SLD", "100", "2.60").id("d.01"));
        bot.executions();
        assertThat(bot.hasEnded("44")).isFalse();
        ib.trades.add(sale("e.01", "100"));
        bot.executions();
        assertThat(bot.hasEnded("44")).isTrue();
    }

    @Test
    void ibkrsLastingNumberDecidesIfItIsKnown() throws Exception {
        bot.expectClose("RGP", "44", 100, minutesAgo(5));
        listed(44, "MKT", 100, 7044);
        eventually(() -> bot.workingOrders("RGP") == 1);
        ib.trades.add(sale("a.01", "100").lasting(6044));
        bot.executions();                                              // not listed any more, and the trade is another order's
        assertThat(bot.hasEnded("44")).isFalse();
        ib.trades.add(sale("b.01", "100").lasting(7044));
        bot.executions();
        assertThat(bot.hasEnded("44")).isTrue();
    }

    /** No lasting number known, and the trades with this number come from two orders: nobody can tell which is ours. */
    @Test
    void tradesOfTwoOrdersWithOneNumberProveNothing() {
        bot.expectClose("RGP", "44", 100, minutesAgo(5));
        ib.trades.add(sale("a.01", "50").lasting(6044));
        ib.trades.add(sale("b.01", "50").lasting(7044));
        bot.executions();
        assertThat(bot.hasEnded("44")).isFalse();
    }

    @Test
    void anOlderFinishedOrderIsNotProof() {
        bot.expectExits("RGP", "1", minutesAgo(5));
        ib.listFinishedOrders = () -> {
            finished("LMT", 7002, "0", minutesAgo(60), FakeGateway.ACCOUNT);
            finished("STP", 7003, "0", minutesAgo(1), FakeGateway.ACCOUNT);
        };
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
    }

    @Test
    void aFinishedOrderOfAnotherAccountIsNotProof() {
        bot.expectExits("RGP", "1", minutesAgo(5));
        ib.listFinishedOrders = () -> {
            finished("LMT", 7002, "0", minutesAgo(1), "DU0000002");
            finished("STP", 7003, "0", minutesAgo(1), null);
        };
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(2);
    }

    // ---- finding 3: 135 "can't find order" answers a cancel. It doesn't say that the order has ended

    @Test
    void anOrderThatCannotBeFoundHasNotEnded() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.listOpenOrders = () -> { };
        bot.cancelBotOrders("RGP");
        ib.saysAbout(3, 135, "Can't find order with id = 3");
        bot.executions();
        assertThat(bot.hasEnded("3")).isFalse();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
        assertThat(updates).isEmpty();
        assertThatThrownBy(() -> bot.closePosition(RGP, 461, bot.orders("RGP").version(), bot.nextCloseId()))
                .isInstanceOf(nz.co.ksktech.trader.broker.OrderGateway.NotSent.class);
        ib.listOpenOrders = () -> listed(3, "STP", 461);               // it is there after all
        bot.executions();
        assertThat(bot.workingOrders("RGP")).isEqualTo(1);
        ib.status(3, "Filled", 461, 0, "2.71", 1);                     // and its late fill is heard
        eventually(() -> updates.size() == 1);
        assertThat(updates.getFirst().status()).isEqualTo(OrderUpdate.Status.FILLED);
    }

    @Test
    void theSameForAMarketSale() throws Exception {
        String id = bot.nextCloseId();
        bot.closePosition(RGP, 461, bot.orders("RGP").version(), id);
        eventually(() -> ib.orders.containsKey(id));
        bot.cancelBotOrders("RGP");
        ib.saysAbout(Integer.parseInt(id), 135, "Can't find order with id = " + id);
        bot.executions();
        assertThat(bot.hasEnded(id)).isFalse();
        assertThat(updates).isEmpty();
        ib.status(Integer.parseInt(id), "Cancelled", 0, 461, "0", 0);  // a real end still counts
        eventually(() -> bot.hasEnded(id));
        assertThat(updates).singleElement().satisfies(u -> assertThat(u.status()).isEqualTo(OrderUpdate.Status.CANCELLED));
    }

    /** The cancel went out before a restart, and its answer comes now. */
    @Test
    void aLateAnswerToACancelOfTheLastRunEndsNothing() {
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        for (int code : new int[]{135, 161, 10147, 10148}) {
            try {
                ib.saysAbout(44, code, "no such order");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            bot.executions();
            assertThat(bot.hasEnded("44")).as("code " + code).isFalse();
        }
        assertThat(updates).isEmpty();
    }

    /** After a cancel was sent, no error text says whether it is about the order or about the cancel. */
    @Test
    void afterACancelOnlyTheStatusEndsAnOrder() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        bot.cancelBotOrders("RGP");
        ib.saysAbout(3, 201, "Order rejected - reason: cannot cancel a filled order");
        bot.executions();
        assertThat(bot.hasEnded("3")).isFalse();
        assertThat(updates).isEmpty();
        ib.status(3, "Inactive", 0, 461, "0", 1);                      // not an end either
        bot.executions();
        assertThat(bot.hasEnded("3")).isFalse();
        ib.status(3, "Cancelled", 0, 461, "0", 1);
        eventually(() -> bot.hasEnded("3"));
    }

    // ---- review of e263447, finding 2: "Inactive" says that an order isn't active, not that it is gone

    private void noSaleIsAccepted() {
        assertThatThrownBy(() -> bot.closePosition(RGP, 461, bot.orders("RGP").version(), bot.nextCloseId()))
                .isInstanceOf(nz.co.ksktech.trader.broker.OrderGateway.NotSent.class);
    }

    @Test
    void anInactiveOrderCanComeBackAndBlocksTheSaleAllTheTime() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        bot.cancelBotOrders("RGP");
        for (String status : List.of("Inactive", "PendingCancel", "Submitted", "Inactive")) {
            ib.status(3, status, 0, 461, "0", 1);
            ib.status(1, "Filled", 461, 0, "2.83", 0);                  // a message that changes nothing ...
            bot.realisedPnlToday();                                    // ... and an answer: all before it has been read
            noSaleIsAccepted();
            assertThat(bot.hasEnded("3")).as(status).isFalse();
        }
        assertThat(updates).isEmpty();
        assertThat(bot.orders("RGP").busy()).isEqualTo(1);
        ib.status(3, "Cancelled", 0, 461, "0", 1);
        eventually(() -> bot.orders("RGP").busy() == 0);
        String id = bot.nextCloseId();
        bot.closePosition(RGP, 461, bot.orders("RGP").version(), id);  // once
        noSaleIsAccepted();
    }

    /** 100 sold, then inactive: the 100 are not forgotten, and the order isn't over before IBKR says so with them. */
    @Test
    void aPartSoldByAnInactiveOrderIsKept() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.status(3, "PreSubmitted", 0, 461, "0", 1, 7003);
        ib.status(3, "Inactive", 100, 361, "2.71", 1, 7003);
        ib.listOpenOrders = () -> { };
        ib.listFinishedOrders = () -> finished("STP", 7003, "0");      // finished, it says, but without the 100
        bot.executions();
        assertThat(bot.hasEnded("3")).isFalse();
        ib.status(3, "Cancelled", 100, 361, "2.71", 1, 7003);
        eventually(() -> bot.hasEnded("3"));
        assertThat(updates).singleElement().satisfies(u -> {
            assertThat(u.status()).isEqualTo(OrderUpdate.Status.CANCELLED);
            assertThat(u.filledQuantity()).isEqualTo(100);
        });
    }

    /** After a restart IBKR lists the stop as inactive: it is there, and its end isn't known. */
    @Test
    void anInactiveOrderInTheListAfterARestartIsUnresolved() {
        ib.listOpenOrders = () -> listed(3, "STP", 461, 7003, "Inactive");
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
        noSaleIsAccepted();
        ib.listOpenOrders = () -> { };
        ib.listFinishedOrders = () -> finished("STP", 7003, "0");
        bot.executions();
        assertThat(bot.hasEnded("3")).isTrue();
    }

    /** What IBKR sent for JLHL on 30 December 2026: inactive, and then the refusal itself. */
    @Test
    void aRefusedPurchaseIsReportedWithItsReason() throws Exception {
        buy461();
        for (int id = 1; id <= 3; id++) ib.status(id, "Inactive", 0, 461, "0", id == 1 ? 0 : 1);
        for (int id = 1; id <= 3; id++) ib.saysAbout(id, 201, "Order rejected - reason:No Trading Permission");
        eventually(() -> updates.size() == 3);
        assertThat(updates).allSatisfy(u -> {
            assertThat(u.status()).isEqualTo(OrderUpdate.Status.REJECTED);
            assertThat(u.message()).contains("No Trading Permission");
        });
        assertThat(bot.orders("RGP").busy()).isZero();
    }

    /** 100 traded, and then a refusal: that can't be the end of the order, at least not of all of it. */
    @Test
    void aRefusalAfterAPartIsNoEnd() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.status(3, "Inactive", 100, 361, "2.71", 1);
        ib.saysAbout(3, 201, "Order rejected");
        bot.executions();
        assertThat(bot.hasEnded("3")).isFalse();
        assertThat(updates).isEmpty();
    }

    /** Refused, and filled after all: the fill is told. */
    @Test
    void aFillAfterARefusalIsStillReported() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.saysAbout(3, 201, "Order rejected");
        ib.status(3, "Filled", 461, 0, "2.71", 1);
        eventually(() -> updates.stream().anyMatch(u -> u.status() == OrderUpdate.Status.FILLED && u.filledQuantity() == 461));
    }

    // ---- finding 3: an error about something else

    /** A request for prices and an order had the same number: 1001. */
    @Test
    void anErrorAboutARequestIsNotAboutAnOrder() throws Exception {
        for (int id = 1001; id < 1008; id++) bot.expectClose("RGP", "" + id, 461, minutesAgo(5));
        listed(1001, "MKT", 461, 8001);
        eventually(() -> bot.workingOrders("RGP") == 1);
        for (int code : new int[]{354, 200, 321, 322, 110, 201}) {
            ib.barsError = code;
            assertThatThrownBy(() -> bot.intradayBarsExtended(RGP, java.time.LocalDate.now())).hasMessageContaining("" + code);
        }
        for (int id = 1001; id < 1008; id++) assertThat(bot.hasEnded("" + id)).as("order " + id).isFalse();
        assertThat(updates).isEmpty();
    }

    /** Errors that can be about anything, or only say that the number is taken: they don't end an order. */
    @Test
    void anErrorThatDoesNotRefuseTheOrderEndsNothing() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        for (int code : new int[]{103, 200, 203, 321, 322, 354}) {
            ib.saysAbout(3, code, "something");
            bot.executions();
            assertThat(bot.hasEnded("3")).as("code " + code).isFalse();
            assertThat(bot.orders("RGP").busy()).isEqualTo(1);
            noSaleIsAccepted();
        }
        assertThat(updates).isEmpty();
    }

    /** The number of the sale was taken: by which order, nobody knows. No second try until that is clear. */
    @Test
    void aTakenNumberBlocksTheNextSale() throws Exception {
        String id = bot.nextCloseId();
        bot.closePosition(RGP, 461, bot.orders("RGP").version(), id);
        eventually(() -> ib.orders.containsKey(id));
        ib.saysAbout(Integer.parseInt(id), 103, "Duplicate order id");
        bot.executions();
        assertThat(bot.hasEnded(id)).isFalse();
        assertThat(updates).isEmpty();
        noSaleIsAccepted();
        ib.listOpenOrders = () -> listed(Integer.parseInt(id), "STP", 50, 7002, "PreSubmitted", "OTHER");   // another stock's order has it
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
        noSaleIsAccepted();
        foreignCallbacksChangeNothing(Integer.parseInt(id), 7002);
    }

    // ---- review of e3a47c1, finding 1: a number that two orders have

    /** Everything the other order does after that says nothing about the bot's, and the bot doesn't cancel it. */
    private void foreignCallbacksChangeNothing(int id, long foreign) throws Exception {
        updates.clear();
        ib.cancels.clear();
        for (String status : List.of("Submitted", "PendingCancel", "Cancelled", "Filled")) {
            boolean filled = status.equals("Filled");
            ib.status(id, status, filled ? 461 : 0, filled ? 0 : 461, "2.50", 0, foreign);
            bot.realisedPnlToday();                                    // an answer: all before it has been read
            assertThat(bot.hasEnded("" + id)).as(status).isFalse();
            assertThat(bot.orders("RGP").busy()).as(status).isEqualTo(1);
            noSaleIsAccepted();
        }
        bot.cancelBotOrders("RGP");
        bot.cancelUnfilledEntries();
        bot.realisedPnlToday();
        assertThat(ib.cancels).isEmpty();
        assertThat(updates).isEmpty();
        assertThat(bot.numberConflicts()).containsKey("" + id);
        assertThat(Integer.parseInt(bot.nextCloseId())).isGreaterThan(id);
    }

    /** The bot's stop is known by IBKR's lasting number 7001. */
    private void theStopIsKnownAs7001() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.listOpenOrders = () -> listed(3, "STP", 461, 7001);
        bot.executions();
        assertThat(bot.numberConflicts()).isEmpty();
    }

    @Test
    void anotherLastingNumberIsAnotherOrder() throws Exception {
        theStopIsKnownAs7001();
        foreignCallbacksChangeNothing(3, 7002);
        ib.status(3, "Cancelled", 0, 461, "0", 1, 7001);               // the right one, and only once
        eventually(() -> bot.hasEnded("3"));
        ib.status(3, "Cancelled", 0, 461, "0", 1, 7001);
        bot.realisedPnlToday();
        assertThat(updates).singleElement().satisfies(u -> assertThat(u.status()).isEqualTo(OrderUpdate.Status.CANCELLED));
        assertThat(bot.orders("RGP").busy()).isZero();
        bot.closePosition(RGP, 461, bot.orders("RGP").version(), bot.nextCloseId());
    }

    @Test
    void theSameStockWithAnotherRoleOrNumberIsAnotherOrder() throws Exception {
        for (Runnable foreign : List.<Runnable>of(() -> listed(3, "LMT", 461, 7002), () -> listed(3, "STP", 461, 7002),
                () -> listed(3, "STP", 461, 7002, "PreSubmitted", "OTHER"))) {
            tearDown();
            setUp();
            theStopIsKnownAs7001();
            ib.listOpenOrders = foreign;
            bot.executions();
            foreignCallbacksChangeNothing(3, 7002);
            ib.listOpenOrders = () -> { };
            ib.listFinishedOrders = () -> finished("STP", 7002, "0");
            bot.executions();
            assertThat(bot.hasEnded("3")).isFalse();
            ib.listFinishedOrders = () -> finished("STP", 7001, "0");
            bot.executions();
            assertThat(bot.hasEnded("3")).isTrue();
        }
    }

    /** Numbers belong to a client. What another one's order does isn't about ours, and ours goes on. */
    @Test
    void aCallbackOfAnotherClientIsIgnored() throws Exception {
        theStopIsKnownAs7001();
        ib.status(3, "Cancelled", 0, 461, "0", 1, 7001, 99);
        ib.status(3, "Filled", 461, 0, "2.50", 1, 0, 99);
        bot.realisedPnlToday();
        assertThat(bot.hasEnded("3")).isFalse();
        assertThat(updates).isEmpty();
        assertThat(bot.workingOrders("RGP")).isEqualTo(1);
    }

    /** After a restart only the number is known. A status alone doesn't say whose order it is; IBKR's list does. */
    @Test
    void afterARestartAStatusAloneEndsNothing() throws Exception {
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        ib.status(44, "Cancelled", 0, 461, "0", 0, 7002);
        bot.cancelBotOrders("RGP");
        bot.realisedPnlToday();
        assertThat(bot.hasEnded("44")).isFalse();
        assertThat(updates).isEmpty();
        assertThat(ib.cancels).isEmpty();                              // whose order would that be?
        listed(44, "MKT", 461, 7044, "Cancelled");                     // the list names it, and its status follows
        ib.status(44, "Cancelled", 0, 461, "0", 0, 7044);
        eventually(() -> bot.hasEnded("44"));
        assertThat(updates).hasSize(1);
    }

    /** The number of the written-down sale already belongs to another stock's order that the bot knows: both stay apart. */
    @Test
    void aNumberThatAKnownOrderHasDoesNotEndTheSale() throws Exception {
        ib.listOpenOrders = () -> listed(44, "STP", 50, 7002, "PreSubmitted", "OTHER");
        bot.executions();
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
        assertThat(bot.numberConflicts()).containsKey("44");
        ib.status(44, "Cancelled", 0, 50, "0", 0, 7002);
        eventually(() -> bot.workingOrders("OTHER") == 0);             // the other one's end is its own
        assertThat(bot.hasEnded("44")).isFalse();
        noSaleIsAccepted();
        bot.cancelBotOrders("RGP");
        bot.realisedPnlToday();
        assertThat(ib.cancels).isEmpty();
    }

    /** Remembered from before a restart: now not even a fitting line, trade or finished order is taken for the bot's. */
    @Test
    void aConflictFromBeforeTheRestartStillCounts() throws Exception {
        bot.expectConflict("44");
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        ib.listOpenOrders = () -> listed(44, "MKT", 461, 7002);
        ib.trades.add(new FakeGateway.Trade(today(), 44, "SLD", "461", "2.60").lasting(7002));
        ib.listFinishedOrders = () -> finished("MKT", 7002, "461");
        bot.executions();
        ib.listOpenOrders = () -> { };
        bot.executions();
        assertThat(bot.hasEnded("44")).isFalse();
        foreignCallbacksChangeNothing(44, 7002);
        bot.expectConflict("60");
        assertThat(bot.nextCloseId()).isEqualTo("61");
    }

    /** The same, and IBKR lists the other order already while connecting, before the bot asks for its own. */
    @Test
    void aConflictIsKnownBeforeTheFirstList() throws Exception {
        bot.expectConflict("44");
        ib.listOpenOrders = () -> listed(44, "MKT", 461, 7002);
        bot.executions();
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        foreignCallbacksChangeNothing(44, 7002);
    }

    /** The bot's stop has no lasting number yet, and IBKR lists a target of the same stock under its number. */
    @Test
    void anotherRoleIsAnotherOrderAlsoWithoutALastingNumber() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.listOpenOrders = () -> listed(3, "LMT", 461, 7002);
        bot.executions();
        foreignCallbacksChangeNothing(3, 7002);
        ib.listOpenOrders = () -> { };
        ib.listFinishedOrders = () -> finished("STP", 7001, "0");      // could be the bot's, but that is a guess now
        bot.executions();
        assertThat(bot.hasEnded("3")).isFalse();
    }

    /** A number that any order at IBKR has is never given to a new one. */
    @Test
    void aNumberSeenAtIbkrIsNotUsed() throws Exception {
        ib.listOpenOrders = () -> listed(70, "STP", 50, 7002, "PreSubmitted", "OTHER");
        bot.executions();
        assertThat(Integer.parseInt(bot.nextEntryId())).isGreaterThan(70);
    }

    // ---- review of f074d7b, finding 1: trades in a conflict

    private nz.co.ksktech.trader.broker.Fill only(List<nz.co.ksktech.trader.broker.Fill> fills) {
        assertThat(fills).hasSize(1);
        return fills.getFirst();
    }

    /** The collision is known. A trade without a lasting number, or with the other one's, proves nothing; the right one does. */
    @Test
    void inAConflictOnlyTheLastingNumberMakesATradeTheBots() throws Exception {
        for (long number : new long[]{0, 7002}) {
            tearDown();
            setUp();
            theStopIsKnownAs7001();
            ib.listOpenOrders = () -> listed(3, "STP", 461, 7002);
            bot.executions();
            ib.listOpenOrders = () -> { };
            ib.trades.add(new FakeGateway.Trade(today(), 3, "SLD", "461", "2.60").lasting(number));
            var trade = only(bot.executions());
            assertThat(bot.hasEnded("3")).as("lasting number " + number).isFalse();
            assertThat(bot.mayBeAnothers(trade)).isTrue();
            // IBKR calls the bot's order finished, but how much it sold isn't certain while that trade is unclear
            ib.listFinishedOrders = () -> finished("STP", 7001, "0");
            bot.executions();
            assertThat(bot.hasEnded("3")).as("finished, lasting number " + number).isEqualTo(number != 0);
            if (number != 0) continue;
            foreignCallbacksChangeNothing(3, 7002);
            ib.trades.clear();
            ib.trades.add(new FakeGateway.Trade(today(), 3, "SLD", "461", "2.60").lasting(7001));
            assertThat(bot.mayBeAnothers(only(bot.executions()))).isFalse();
            assertThat(bot.hasEnded("3")).isTrue();
        }
    }

    /** Nobody listed the other order, but its trade shows it. */
    @Test
    void aTradeWithAnotherLastingNumberIsAConflict() throws Exception {
        theStopIsKnownAs7001();
        ib.listOpenOrders = () -> { };
        ib.trades.add(new FakeGateway.Trade(today(), 3, "SLD", "461", "2.60").lasting(7002));
        assertThat(bot.mayBeAnothers(only(bot.executions()))).isTrue();
        assertThat(bot.numberConflicts()).containsKey("3");
        foreignCallbacksChangeNothing(3, 7002);
    }

    /** The bot's stop is still listed as open, and an unclear trade isn't called a part of it. */
    @Test
    void anUnclearTradeIsNoPartOfTheOpenOrder() throws Exception {
        theStopIsKnownAs7001();
        ib.status(3, "Submitted", 0, 461, "0", 0, 7002);
        ib.trades.add(new FakeGateway.Trade(today(), 3, "SLD", "100", "2.60"));
        var trade = only(bot.executions());
        assertThat(bot.workingOrders("RGP")).isEqualTo(1);
        assertThat(trade.orderWorking()).isFalse();
        assertThat(bot.mayBeAnothers(trade)).isTrue();
    }

    /** A trade from before the order was sent is an earlier order's: no conflict, and nothing unclear about it. */
    @Test
    void anEarlierTradeWithTheSameNumberIsNoConflict() throws Exception {
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        listed(44, "MKT", 461, 7044);
        ib.earlierDaysToo = true;
        String yesterday = java.time.LocalDate.now(java.time.ZoneId.of("America/New_York")).minusDays(1).toString().replace("-", "");
        ib.trades.add(new FakeGateway.Trade(yesterday, 44, "SLD", "100", "2.60").lasting(6044));
        assertThat(bot.mayBeAnothers(only(bot.executions()))).isFalse();
        assertThat(bot.numberConflicts()).isEmpty();
    }

    /** After a restart: same stock, same kind of order, but not as many shares as were written down. */
    @Test
    void anotherQuantityIsAnotherOrder() throws Exception {
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        ib.listOpenOrders = () -> listed(44, "MKT", 100, 7002);
        bot.executions();
        foreignCallbacksChangeNothing(44, 7002);

        tearDown();
        setUp();
        bot.expectEntry("RGP", "11", 461, minutesAgo(5));
        ib.listOpenOrders = () -> listed(11, "LMT", 100, 7002, "PreSubmitted", "RGP", "BUY");
        bot.executions();
        assertThat(bot.numberConflicts()).containsKey("11");
        ib.status(11, "Cancelled", 0, 100, "0", 0, 7002);
        bot.realisedPnlToday();
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
    }

    /** The same if IBKR listed it before the bot said what it expects. */
    @Test
    void anotherQuantityIsAnotherOrderAlsoIfItWasListedFirst() throws Exception {
        ib.listOpenOrders = () -> listed(44, "MKT", 100, 7002);
        bot.executions();
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        foreignCallbacksChangeNothing(44, 7002);
    }

    /** IBKR sizes a stop to what was bought: that isn't a conflict. */
    @Test
    void aStopOfAnotherSizeIsStillTheBots() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.listOpenOrders = () -> listed(3, "STP", 200, 7001);
        bot.executions();
        assertThat(bot.numberConflicts()).isEmpty();
        assertThat(bot.workingOrders("RGP")).isEqualTo(1);
    }

    /** Finding 2: the owner has looked. That ends what nobody knows, not what IBKR lists as open. */
    @Test
    void theOwnersWordEndsOnlyAnUnresolvedEntry() throws Exception {
        bot.expectEntry("RGP", "11", 461, minutesAgo(1000));
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
        bot.ownerSaysEnded("11");
        assertThat(bot.entriesNotEnded()).isZero();
        listed(11, "LMT", 461, 7011, "PreSubmitted", "RGP", "BUY");
        eventually(() -> bot.entriesNotEnded() == 1);
        bot.ownerSaysEnded("11");
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
    }

    /** IBKR lists it as Inactive: not active, but it can still become so. Nobody's word ends that. */
    @Test
    void theOwnersWordDoesNotEndAnInactiveEntryThatIsListed() throws Exception {
        bot.expectEntry("RGP", "11", 461, minutesAgo(1000));
        ib.listOpenOrders = () -> listed(11, "LMT", 461, 7011, "Inactive", "RGP", "BUY");
        bot.executions();
        bot.ownerSaysEnded("11");
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
        assertThat(bot.certainlyNotListed("11")).isFalse();
        ib.listOpenOrders = () -> { };
        assertThat(bot.certainlyNotListed("11")).isTrue();            // gone from the list: now it can be settled
        bot.ownerSaysEnded("11");
        assertThat(bot.entriesNotEnded()).isZero();
        bot.executions();
        assertThat(bot.entriesNotEnded()).isZero();
    }

    /** Settled by the owner, and then IBKR mentions it again, in its list or with a status: unresolved again, and it stays so. */
    @Test
    void anInactiveEntryThatTurnsUpAgainUndoesTheOwnersWord() throws Exception {
        for (boolean list : new boolean[]{true, false}) {
            tearDown();
            setUp();
            bot.expectEntry("RGP", "11", 461, minutesAgo(1000));
            listed(11, "LMT", 461, 7011, "Inactive", "RGP", "BUY");
            eventually(() -> bot.listedEntries().contains("11"));
            bot.executions();
            bot.ownerSaysEnded("11");
            assertThat(bot.entriesNotEnded()).isZero();
            if (list) ib.listOpenOrders = () -> listed(11, "LMT", 461, 7011, "Inactive", "RGP", "BUY");
            else ib.status(11, "Inactive", 0, 461, "0", 0, 7011);
            bot.executions();
            assertThat(bot.entriesNotEnded()).as("list " + list).isEqualTo(1);
            assertThat(bot.listedEntries()).containsExactly("11");
            assertThat(bot.hasEnded("11")).isFalse();
            ib.listOpenOrders = () -> { };
            bot.executions();
            assertThat(bot.entriesNotEnded()).isEqualTo(1);           // not listed any more is no proof, as always
            ib.status(11, "Cancelled", 0, 461, "0", 0, 7011);
            eventually(() -> bot.entriesNotEnded() == 0);             // a real end still counts
        }
    }

    /** The same with a number that two orders have: a buy order in the list blocks, whoever it belongs to. */
    @Test
    void inAConflictAListedEntryOutweighsTheOwnersWord() throws Exception {
        bot.expectConflict("11");
        bot.expectEntry("RGP", "11", 461, minutesAgo(1000));
        ib.listOpenOrders = () -> listed(11, "LMT", 461, 7011, "Inactive", "RGP", "BUY");
        assertThat(bot.certainlyNotListed("11")).isFalse();
        bot.ownerSaysEnded("11");
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
        ib.listOpenOrders = () -> { };
        assertThat(bot.certainlyNotListed("11")).isTrue();
        bot.ownerSaysEnded("11");
        assertThat(bot.entriesNotEnded()).isZero();
        ib.listOpenOrders = () -> listed(11, "LMT", 461, 7011, "Inactive", "RGP", "BUY");
        bot.executions();
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
        // Another stock's sale with that number isn't the buy order.
        ib.listOpenOrders = () -> listed(11, "STP", 50, 7002, "PreSubmitted", "OTHER");
        assertThat(bot.certainlyNotListed("11")).isTrue();
    }

    /** The bot's own order 1 has ended, and another open buy order has its number: that one can still buy. */
    @Test
    void anotherOpenBuyOrderWithAnEndedNumberCounts() throws Exception {
        buy461();
        ib.status(1, "Cancelled", 0, 461, "0", 0, 7001);
        eventually(() -> bot.entriesNotEnded() == 0);
        ib.listOpenOrders = () -> listed(1, "LMT", 100, 7002, "Inactive", "RGP", "BUY");
        bot.executions();
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
        ib.listOpenOrders = () -> { };
        bot.executions();
        assertThat(bot.entriesNotEnded()).isZero();
    }

    @Test
    void withoutAListNothingIsCertain() throws Exception {
        ib.drop();
        eventually(() -> !bot.isConnected());
        assertThat(bot.certainlyNotListed("11")).isFalse();
    }

    /** "Duplicate order id": the number is somebody else's, so the next one isn't, and no cancel goes to it. */
    @Test
    void aDuplicateNumberIsAConflict() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.saysAbout(3, 103, "Duplicate order id");
        bot.executions();
        foreignCallbacksChangeNothing(3, 7002);
    }

    /** A refusal says whose order it is no better than a status does. */
    @Test
    void aRefusalOfAConflictedOrUnverifiedNumberEndsNothing() throws Exception {
        theStopIsKnownAs7001();
        ib.listOpenOrders = () -> listed(3, "STP", 461, 7002);
        bot.executions();
        ib.saysAbout(3, 201, "Order rejected");
        bot.executions();
        assertThat(bot.hasEnded("3")).isFalse();
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        ib.saysAbout(44, 201, "Order rejected");
        bot.executions();
        assertThat(bot.hasEnded("44")).isFalse();
        assertThat(updates).isEmpty();
    }

    /** After a restart an entry is cancelled by its number only once IBKR's list has shown that it is the bot's. */
    @Test
    void anEntryIsCancelledOnlyWhenItIsCertainlyTheBots() throws Exception {
        bot.expectEntry("RGP", "11", 461, minutesAgo(9));
        assertThat(bot.cancelUnfilledEntries()).isEmpty();
        listed(11, "LMT", 461, 7011, "PreSubmitted", "RGP", "BUY");
        eventually(() -> bot.workingOrders("RGP") == 1);
        assertThat(bot.cancelUnfilledEntries()).containsExactly("11");
        ib.listOpenOrders = () -> { };
        bot.executions();                                              // listed nowhere: still asked again
        assertThat(bot.cancelUnfilledEntries()).containsExactly("11");
        ib.status(11, "Cancelled", 0, 461, "0", 0, 7011);
        eventually(() -> bot.entriesNotEnded() == 0);
        assertThat(bot.cancelUnfilledEntries()).isEmpty();
    }

    /** A buy order written down with a number that another order has here. */
    @Test
    void anEntryWhoseNumberAnotherOrderHasStaysOpen() throws Exception {
        ib.listOpenOrders = () -> listed(44, "STP", 50, 7002, "PreSubmitted", "OTHER");
        bot.executions();
        bot.expectEntry("RGP", "44", 461, minutesAgo(5));
        ib.status(44, "Cancelled", 0, 50, "0", 0, 7002);
        eventually(() -> bot.workingOrders("OTHER") == 0);
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
    }

    /** An order without the bot's mark, or of another account, with one of its numbers. */
    @Test
    void anOrderThatIsNotTheBotsIsAConflict() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        com.ib.client.Contract c = new com.ib.client.Contract();
        c.symbol("RGP");
        c.secType("STK");
        com.ib.client.Order o = new com.ib.client.Order();
        o.action("SELL");
        o.orderType("STP");
        o.totalQuantity(com.ib.client.Decimal.get(461));
        o.permId(7002);
        bot.openOrder(3, c, o, null);                                  // no mark
        assertThat(bot.numberConflicts()).containsKey("3");
        foreignCallbacksChangeNothing(3, 7002);
    }

    // ---- finding 2: a buy order that can still buy

    @Test
    void anEntryCountsUntilItsEndIsProven() throws Exception {
        assertThat(bot.entriesNotEnded()).isZero();
        buy461();
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
        bot.executions();                                              // IBKR lists it nowhere
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
        ib.status(1, "Cancelled", 0, 461, "0", 0);
        eventually(() -> bot.entriesNotEnded() == 0);
        bot.expectEntry("RGP", "11", 461, minutesAgo(5));              // written down before a restart
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
        ib.listFinishedOrders = () -> finished("LMT", 7012, "0", minutesAgo(1), FakeGateway.ACCOUNT, "SELL");      // the finished target isn't the finished entry
        bot.executions();
        assertThat(bot.hasEnded("11")).isFalse();
        ib.listFinishedOrders = () -> finished("LMT", 7011, "0", minutesAgo(1), FakeGateway.ACCOUNT, "BUY");
        bot.executions();
        assertThat(bot.hasEnded("11")).isTrue();
        assertThat(bot.entriesNotEnded()).isZero();
    }

    /** 201 after the cancel of an entry can be about the cancel. */
    @Test
    void anErrorAfterTheCancelOfAnEntryDoesNotEndIt() throws Exception {
        buy461();
        assertThat(bot.cancelUnfilledEntries()).containsExactly("1");
        ib.saysAbout(1, 201, "Order rejected - reason: cannot cancel a filled order");
        bot.executions();
        assertThat(updates).isEmpty();
        assertThat(bot.hasEnded("1")).isFalse();
        assertThat(bot.entriesNotEnded()).isEqualTo(1);
        ib.status(1, "Filled", 461, 0, "2.83", 0);
        eventually(() -> updates.size() == 1);
        assertThat(updates.getFirst().status()).isEqualTo(OrderUpdate.Status.FILLED);
        assertThat(bot.entriesNotEnded()).isZero();
    }

    @Test
    void withoutAConnectionAnEntryIsCertainlyNotSent() throws Exception {
        ib.drop();
        eventually(() -> !bot.isConnected());
        assertThatThrownBy(() -> bot.placeBracket(new BracketOrder(RGP, 461, new BigDecimal("2.83"), new BigDecimal("2.71"), new BigDecimal("3.07")),
                Instant.now().plusSeconds(300), bot.nextEntryId())).isInstanceOf(nz.co.ksktech.trader.broker.OrderGateway.NotSent.class);
        assertThat(bot.entriesNotEnded()).isZero();
    }

    // ---- review of 0269adf

    /** One finished stop can't be the end of two. */
    @Test
    void oneFinishedOrderEndsOnlyOneAndOnlyIfThereIsNoChoice() {
        bot.expectExits("RGP", "1", minutesAgo(5));
        bot.expectExits("RGP", "11", minutesAgo(5));
        ib.listFinishedOrders = () -> {
            finished("LMT", 7002, "0");
            finished("LMT", 7012, "0");
            finished("STP", 7003, "0");
        };
        for (int k = 0; k < 3; k++) bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(4);
    }

    @Test
    void aFinishedOrderThatWasUsedIsNotUsedAgain() {
        bot.expectExits("RGP", "1", minutesAgo(5));
        ib.listFinishedOrders = () -> {
            finished("LMT", 7002, "0");
            finished("STP", 7003, "0");
            finished("STP", 7003, "0");                                // listed twice is still one
        };
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isZero();
        bot.expectExits("RGP", "11", minutesAgo(5));
        bot.executions();
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(2);
    }

    /** After a restart: a market sale was written down as number 44, and IBKR lists it nowhere. */
    @Test
    void aSaleThatWasWrittenDownStaysUnresolvedWithoutProof() {
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        ib.listFinishedOrders = () -> finished("MKT", 7044, "0");       // could be an earlier try: it has no number of ours
        for (int k = 0; k < 3; k++) {
            bot.executions();
            later(200);
        }
        assertThat(bot.orders("RGP").unresolved()).isEqualTo(1);
        assertThat(bot.hasEnded("44")).isFalse();
        ib.trades.add(new FakeGateway.Trade(today(), 44, "SLD", "461", "2.60"));
        bot.executions();
        assertThat(bot.hasEnded("44")).isTrue();
        assertThat(bot.orders("RGP").busy()).isZero();
    }

    @Test
    void aSaleOnlyEndsWithItsOwnFinalStatus() throws Exception {
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        listed(44, "MKT", 461, 7044);
        eventually(() -> bot.workingOrders("RGP") == 1);
        assertThat(bot.hasEnded("44")).isFalse();
        ib.status(44, "Cancelled", 0, 461, "0", 0, 7044);
        eventually(() -> bot.hasEnded("44"));
        assertThat(bot.hasEnded("45")).isFalse();                      // never heard of
    }

    /** IBKR may offer a number again that was written down and perhaps used. */
    @Test
    void aNumberThatWasWrittenDownIsNeverUsedAgain() throws Exception {
        bot.expectClose("RGP", "44", 461, minutesAgo(5));
        assertThat(bot.nextCloseId()).isEqualTo("45");
        ib.drop();
        eventually(() -> !bot.isConnected());
        bot.connect();                                                 // the stand-in says "next is 1" again
        assertThat(bot.nextCloseId()).isEqualTo("46");
    }

    @Test
    void withoutAConnectionTheSaleIsCertainlyNotSent() throws Exception {
        ib.drop();
        eventually(() -> !bot.isConnected());
        assertThatThrownBy(() -> bot.closePosition(RGP, 461, bot.orders("RGP").version(), "44"))
                .isInstanceOf(nz.co.ksktech.trader.broker.OrderGateway.NotSent.class);
        assertThat(bot.orders("RGP").busy()).isZero();
    }

    // ---- review of ed55803, finding 2

    /** The order comes back between the last look and the sale: the sale isn't sent. */
    @Test
    void aSaleIsRefusedIfAnOrderChangedSinceTheLastLook() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.status(3, "Cancelled", 0, 461, "0", 1);
        eventually(() -> bot.orders("RGP").busy() == 0);
        long seen = bot.orders("RGP").version();
        listed(3, "STP", 461);
        assertThatThrownBy(() -> bot.closePosition(RGP, 461, seen, bot.nextCloseId())).isInstanceOf(nz.co.ksktech.trader.broker.OrderGateway.OrdersChanged.class);
        assertThatThrownBy(() -> bot.closePosition(RGP, 461, bot.orders("RGP").version(), bot.nextCloseId()))
                .isInstanceOf(nz.co.ksktech.trader.broker.OrderGateway.OrdersChanged.class);
        // It came back and sold everything: nothing is open, as at the last look, and still it isn't the same.
        ib.status(3, "Filled", 461, 0, "2.71", 1);
        eventually(() -> bot.orders("RGP").busy() == 0);
        assertThatThrownBy(() -> bot.closePosition(RGP, 461, seen, bot.nextCloseId())).isInstanceOf(nz.co.ksktech.trader.broker.OrderGateway.OrdersChanged.class);
        bot.executions();
        assertThat(ib.orders).doesNotContainKey("4");
    }

    /** An order going back and forth between missing and open is never counted as nothing. */
    @Test
    void theCountNeverMissesAnOrderThatChangesItsState() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.listOpenOrders = () -> { };
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicInteger missed = new java.util.concurrent.atomic.AtomicInteger();
        Thread looker = new Thread(() -> {
            while (!done.get()) if (bot.orders("RGP").busy() != 1) missed.incrementAndGet();
        });
        looker.start();
        for (int k = 0; k < 40; k++) {
            bot.executions();
            listed(3, "STP", 461);
        }
        done.set(true);
        looker.join();
        assertThat(missed.get()).isZero();
    }

    @Test
    void aMissingOrderWhoseSharesAreAllInTheRecordsHasEnded() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.listOpenOrders = () -> { };
        String today = java.time.LocalDate.now(java.time.ZoneId.of("America/New_York")).toString().replace("-", "");
        ib.trades.add(new FakeGateway.Trade(today, 3, "SLD", "461", "2.71"));
        bot.executions();
        assertThat(bot.orders("RGP").busy()).isZero();
    }

    /** Cancelled, and then listed as open after all: open counts. */
    @Test
    void anOpenReportOverrulesACancelledOne() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.status(3, "Cancelled", 0, 461, "0", 1);
        eventually(() -> bot.workingOrders("RGP") == 0);
        bot.executions();
        assertThat(bot.workingOrders("RGP")).isEqualTo(1);
    }

    /** No cancel and sale in the same breath: whoever sells has waited for the end of the other orders. */
    @Test
    void aSaleSendsNoCancelOfItsOwn() throws Exception {
        boughtAndOnlyTheStopIsLeft();
        ib.listOpenOrders = () -> { };
        bot.executions();
        assertThatThrownBy(() -> bot.closePosition(RGP, 461, bot.orders("RGP").version(), bot.nextCloseId()))
                .isInstanceOf(nz.co.ksktech.trader.broker.OrderGateway.OrdersChanged.class);
        bot.cancelBotOrders("RGP");                        // a missing order is cancelled too
        eventually(() -> ib.cancels.contains("3"));
        ib.cancels.clear();
        ib.status(3, "Cancelled", 0, 461, "0", 1);
        eventually(() -> bot.orders("RGP").busy() == 0);
        bot.closePosition(RGP, 461, bot.orders("RGP").version(), "4");
        eventually(() -> ib.orders.containsKey("4"));
        assertThat(ib.cancels).isEmpty();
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
