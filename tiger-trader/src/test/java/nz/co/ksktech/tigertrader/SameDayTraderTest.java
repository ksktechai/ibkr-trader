package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SameDayTraderTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 22);
    private static final ZonedDateTime AT_1030 = ZonedDateTime.of(2026, 12, 22, 10, 30, 0, 0, NY);

    @TempDir
    Path dir;

    private FakeBroker broker;
    private SameDayTrader sd;
    private Trader weekly;
    private final List<String> notes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        broker = new FakeBroker();
        broker.spot = FakeBroker.spotAt(700, AT_1030.toInstant(), 696);
        broker.expirations = List.of(TODAY, TODAY.plusDays(38));
        chain(1.20, 1.24, 0.55, 0.60);
        weekly = new Trader(Rules.defaults(), broker, new StateStore(dir, "SPY"),
                new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000), dir, notes::add, s -> { }, NY);
        SameDayRules spyOnly = new SameDayRules(List.of("SPY"), SameDayRules.DEFAULT_WIDTHS, java.time.LocalTime.of(10, 30),
                java.time.LocalTime.of(11, 0), 0.175, 0.12, 0.25, 0.55, 500, 0.15, 0.5, 2.0,
                java.time.LocalTime.of(15, 45), 150, null, null);
        sd = new SameDayTrader(spyOnly, broker, new Executor(broker, ms -> { }, s -> { }, 4, 15_000, 3_000), dir, weekly,
                notes::add, s -> { }, NY);
    }

    /** Today's puts: 690 (short, ~18 delta) and 685 (long). */
    private void chain(double sBid, double sAsk, double lBid, double lAsk) {
        broker.chains.put(TODAY, List.of(
                FakeBroker.put(TODAY, 695, 2.40, 2.45, -0.30),
                FakeBroker.put(TODAY, 690, sBid, sAsk, -0.18),
                FakeBroker.put(TODAY, 685, lBid, lAsk, -0.09)));
    }

    private void fills() {
        broker.fillBuyAt.put(new BigDecimal("685.0"), 0.58);
        broker.fillSellAt.put(new BigDecimal("690.0"), 1.22);
        broker.fillBuyAt.put(new BigDecimal("690.0"), 0.0);
        broker.fillSellAt.put(new BigDecimal("685.0"), 99.0);
    }

    @Test
    void opensOnAnUpMorningLongLegFirst() {
        fills();
        sd.cycle(AT_1030);
        assertThat(broker.orders).containsExactly("BUY 685 @0.58", "SELL 690 @1.22");
        Position p = sd.store("SPY").position().orElseThrow();
        assertThat(p.expiry()).isEqualTo(TODAY);
        assertThat(p.credit()).isEqualTo(0.64);
        assertThat(notes.getLast()).startsWith("Tiger same-day SPY OPENED SPY 2026-12-22 690/685 put spread for 0.64");
        sd.cycle(AT_1030.plusMinutes(1));
        assertThat(broker.orders).hasSize(2);
    }

    @Test
    void noTradeOnADownMorningOrOutsideTheWindow() {
        fills();
        sd.cycle(AT_1030.minusMinutes(5));
        assertThat(broker.orders).isEmpty();
        broker.spot = FakeBroker.spotAt(694, AT_1030.toInstant(), 696);
        sd.cycle(AT_1030);
        assertThat(broker.orders).isEmpty();
        assertThat(notes.getLast()).contains("not an up morning");
    }

    @Test
    void takesProfitAndStopsOut() {
        fills();
        sd.cycle(AT_1030);
        chain(0.40, 0.42, 0.10, 0.12);   // worth 0.30 <= half of 0.64
        sd.cycle(AT_1030.plusMinutes(20));
        assertThat(broker.orders.get(2)).startsWith("BUY 690");
        assertThat(broker.orders.getLast()).startsWith("SELL 685");
        assertThat(sd.store("SPY").trades().getLast()).contains("take profit");
        assertThat(sd.dayPnl(TODAY)).isPositive();
    }

    @Test
    void stopAtTwiceTheCredit() {
        fills();
        sd.cycle(AT_1030);
        chain(2.10, 2.15, 0.70, 0.75);   // worth 1.40 >= 2 x 0.64
        sd.cycle(AT_1030.plusMinutes(30));
        assertThat(sd.store("SPY").trades().getLast()).contains("stop loss");
        assertThat(sd.dayPnl(TODAY)).isNegative();
    }

    /** 15:45: the short put is bought back, and nobody bids for the long 685 put. */
    private void leaveTheLongPut() {
        fills();
        sd.cycle(AT_1030);
        chain(0.0, 0.05, 0.0, 0.01);
        broker.fillBuyAt.put(new BigDecimal("690.0"), 0.0);
        sd.cycle(TODAY.atTime(15, 45).atZone(NY));
        assertThat(broker.orders.get(2)).startsWith("BUY 690");
    }

    private void nextDay(double price) {
        ZonedDateTime next = TODAY.plusDays(1).atTime(9, 45).atZone(NY);
        broker.spot = FakeBroker.spotAt(price, next.toInstant(), price);
        new SameDayTrader(sd.rules(), broker, new Executor(broker, ms -> { }, s -> { }, 4, 15_000, 3_000), dir, weekly,
                notes::add, s -> { }, NY).cycle(next);   // a restart in between, too
    }

    @Test
    void aLongPutWithoutABidIsNotBookedYet() {
        leaveTheLongPut();
        Position p = sd.store("SPY").position().orElseThrow();
        assertThat(p.status()).isEqualTo(Position.Status.PENDING_EXPIRY);
        assertThat(sd.store("SPY").trades()).isEmpty();
        assertThat(sd.dayPnl(TODAY)).isEqualTo(p.pnl(0, 0));   // but the daily loss limit already counts it
        assertThat(notes).anyMatch(n -> n.contains("booked once Tiger's account shows what happened"));
        assertThat(StateStore.unbooked(dir.resolve("sameday")).getFirst()).contains("outcome not known yet");
        int notesSoFar = notes.size(), orders = broker.orders.size();
        sd.cycle(TODAY.atTime(15, 46).atZone(NY));
        assertThat(broker.orders).hasSize(orders);
        assertThat(notes).hasSize(notesSoFar);
    }

    @Test
    void aMissingQuoteIsNotAWorthlessPut() {
        fills();
        sd.cycle(AT_1030);
        chain(0.0, 0.05, 0.0, 0.01);
        broker.chains.put(TODAY, broker.chains.get(TODAY).stream().filter(q -> q.strike().intValue() != 685).toList());
        broker.chains.put(TODAY, List.of(broker.chains.get(TODAY).get(1), new OptionQuote(TODAY, new BigDecimal("685.0"), "PUT", null, null, null)));
        sd.cycle(TODAY.atTime(15, 45).atZone(NY));
        assertThat(sd.store("SPY").trades()).isEmpty();
        assertThat(sd.store("SPY").position().orElseThrow().status()).isEqualTo(Position.Status.PENDING_EXPIRY);
        chain(0.0, 0.05, 0.30, 0.32);   // the quote comes back, and it was worth something: sold
        sd.cycle(TODAY.atTime(15, 47).atZone(NY));
        assertThat(sd.store("SPY").position()).isEmpty();
        assertThat(sd.store("SPY").trades()).hasSize(2);
        assertThat(sd.store("SPY").trades().getLast().split(",")[9]).isEqualTo("0.31");
        assertThat(Scorecard.executedOrders(sd.store("SPY").trades().getLast().split(",", -1))).isEqualTo(4);
    }

    @Test
    void bookedAsWorthlessWhenAccountSharesAndCloseAgree() {
        leaveTheLongPut();
        broker.expire(TODAY);
        broker.closeOn.put(TODAY, 699.5);
        nextDay(695);
        assertThat(weekly.halted()).isEmpty();
        assertThat(sd.store("SPY").position()).isEmpty();
        String row = sd.store("SPY").trades().getLast();
        assertThat(row).startsWith(TODAY + ",SPY,").contains("long put expired worthless");   // booked on the day it ended
        assertThat(Scorecard.executedOrders(row.split(",", -1))).isEqualTo(3);
    }

    @Test
    void waitsWhileTigerStillListsThePutOrHasNoClose() {
        leaveTheLongPut();
        broker.closeOn.put(TODAY, 699.5);
        nextDay(695);   // still in the account
        assertThat(weekly.halted()).isEmpty();
        assertThat(sd.store("SPY").trades()).isEmpty();
        assertThat(notes).anyMatch(n -> n.contains("still lists the expired put"));
        broker.expire(TODAY);
        broker.closeOn.clear();
        nextDay(695);   // gone, but no closing price
        assertThat(sd.store("SPY").trades()).isEmpty();
        assertThat(notes).anyMatch(n -> n.contains("no closing price"));
        for (double bad : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            broker.closeOn.put(TODAY, bad);
            nextDay(695);
            assertThat(sd.store("SPY").trades()).as("close " + bad).isEmpty();
            assertThat(weekly.halted()).isEmpty();
        }
    }

    @Test
    void anExercisedOrInTheMoneyPutStopsTheBot() {
        leaveTheLongPut();
        broker.expire(TODAY);
        broker.closeOn.put(TODAY, 684.0);
        nextDay(695);
        assertThat(weekly.halted()).get().asString().contains("not above the long put's strike");
        assertThat(sd.store("SPY").trades()).isEmpty();
    }

    @Test
    void sharesInTheAccountStopTheBot() {
        leaveTheLongPut();
        broker.expire(TODAY);
        broker.closeOn.put(TODAY, 699.5);
        broker.shares = -100;
        nextDay(695);
        assertThat(weekly.halted()).get().asString().contains("-100 SPY shares");
        assertThat(sd.store("SPY").trades()).isEmpty();
    }

    @Test
    void sameDayWaitsForCommissionsToo() {
        broker.commission = null;
        fills();
        sd.cycle(AT_1030);
        chain(2.10, 2.15, 0.70, 0.75);
        sd.cycle(AT_1030.plusMinutes(30));
        assertThat(sd.store("SPY").trades()).isEmpty();
        assertThat(sd.dayPnl(TODAY)).isLessThan(-70);   // the loss limit doesn't wait
        broker.commissionsArrive(3.02);
        sd.cycle(AT_1030.plusMinutes(31));
        assertThat(sd.store("SPY").trades()).hasSize(2);
        assertThat(sd.store("SPY").trades().getLast().split(",")[11]).isEqualTo("12.08");
    }

    @Test
    void dailyLossLimitStopsNewTrades() {
        StateStore s = sd.store("SPY");
        s.save(new Position("SPY", TODAY, new BigDecimal("690"), new BigDecimal("685"), 1, Position.Status.SHORT_CLOSED,
                0.6, 1.2, 2.8, 0, TODAY));
        s.close(s.position().orElseThrow(), TODAY, 0.6, 0, "stop loss");
        assertThat(sd.dayPnl(TODAY)).isEqualTo(-160.0);
        fills();
        sd.cycle(AT_1030);
        assertThat(broker.orders).isEmpty();
        assertThat(notes.getLast()).contains("loss limit");
    }

    @Test
    void weeklyAndSameDayDoNotTripEachOthersChecks() {
        fills();
        broker.closes = new ArrayList<>(Collections.nCopies(20, 650.0));
        LocalDate exp = TODAY.plusDays(38);
        broker.chains.put(exp, List.of(FakeBroker.put(exp, 700, 6.00, 6.10, -0.50),
                FakeBroker.put(exp, 689, 4.00, 4.10, -0.30), FakeBroker.put(exp, 684, 2.90, 3.00, -0.25)));
        broker.fillBuyAt.put(new BigDecimal("684.0"), 2.95);
        broker.fillSellAt.put(new BigDecimal("689.0"), 4.05);
        weekly.cycle(AT_1030);                       // weekly opens 38-day 689/684
        sd.cycle(AT_1030);                           // same-day opens today's 690/685
        assertThat(weekly.position()).isPresent();
        assertThat(sd.store("SPY").position()).isPresent();
        Trader weekly2 = new Trader(Rules.defaults(), broker, new StateStore(dir, "SPY"),
                new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000), dir, notes::add, s -> { }, NY);
        assertThat(weekly2.reconcile(TODAY)).isEmpty();
        assertThat(sd.reconcile("SPY", TODAY)).isEmpty();
        assertThat(weekly2.halted()).isEmpty();
    }

    @Test
    void stillOpenAfterExpiryHalts() {
        StateStore s = sd.store("SPY");
        s.save(new Position("SPY", TODAY.minusDays(1), new BigDecimal("690"), new BigDecimal("685"), 1,
                Position.Status.OPEN, 0.6, 1.2, null, 0, TODAY.minusDays(1)));
        sd.cycle(AT_1030);
        assertThat(weekly.halted()).get().asString().contains("still open at expiry");
    }

    @Test
    void rulesAndDescription() {
        SameDayRules r = SameDayRules.fromEnv(Map.of("TIGER_TRADER_PAUSE_ENTRIES", "2027-01-06..2027-01-08"),
                Rules.fromEnv(Map.of("TIGER_TRADER_PAUSE_ENTRIES", "2027-01-06..2027-01-08")));
        assertThat(r.underlyings()).containsExactly("SPY", "QQQ", "IWM");
        assertThat(r.describe()).contains("SPY 5.0 wide", "IWM 2.0 wide", "close all at 15:45", "daily loss limit USD 150",
                "no new trades 2027-01-06 to 2027-01-08");
        assertThat(r.paused(LocalDate.of(2027, 1, 7))).isTrue();
    }

    /** 24 Dec 2026 closes at 13:00: a trade opened at 10:30 could never reach the 15:45 close-out. */
    @Test
    void noTradeOnAHalfDay() {
        LocalDate half = LocalDate.of(2026, 12, 24);
        ZonedDateTime at = half.atTime(10, 30).atZone(NY);
        broker.spot = FakeBroker.spotAt(700, at.toInstant(), 696);
        broker.expirations = List.of(half);
        broker.chains.put(half, List.of(FakeBroker.put(half, 690, 1.20, 1.24, -0.18), FakeBroker.put(half, 685, 0.55, 0.60, -0.09)));
        fills();
        sd.cycle(at);
        assertThat(broker.orders).isEmpty();
        assertThat(notes.getLast()).contains("closes early");
    }

    @Test
    void frozenPricesOpenNothing() {
        fills();
        broker.frozen = true;
        sd.cycle(AT_1030);
        assertThat(broker.orders).isEmpty();
        assertThat(notes.getLast()).contains("no option price moved in 30 s");
    }

    /** The smallest credit is judged on the exact mid price: half a cent short is short. */
    @Test
    void halfACentBelowTheMinimumIsNotEnough() {
        chain(1.20, 1.21, 0.65, 0.67);   // 1.205 - 0.66 = 0.545
        sd.cycle(AT_1030);
        assertThat(broker.orders).isEmpty();
        assertThat(notes.getLast()).contains("credit 0.545 below 0.55");
    }

    @Test
    void exactlyTheMinimumIsEnough() {
        fills();
        chain(1.20, 1.22, 0.65, 0.67);   // 1.21 - 0.66 = 0.55
        broker.fillBuyAt.put(new BigDecimal("685.0"), 0.66);
        broker.fillSellAt.put(new BigDecimal("690.0"), 1.21);
        sd.cycle(AT_1030);
        assertThat(sd.store("SPY").position().orElseThrow().credit()).isEqualTo(0.55);
    }

    /** An answer Tiger didn't complete is not "nothing there" (review of f1f5326). */
    @Test
    void incompleteAccountAnswersKeepItPending() {
        leaveTheLongPut();
        broker.expire(TODAY);
        broker.closeOn.put(TODAY, 699.5);
        for (String missing : List.of("shares", "events")) {
            broker.incomplete.clear();
            broker.incomplete.add(missing);
            nextDay(695);
            assertThat(sd.store("SPY").trades()).as(missing).isEmpty();
            assertThat(weekly.halted()).isEmpty();
            assertThat(notes.getLast()).contains("was not complete");
        }
        broker.incomplete.clear();
        broker.incomplete.add("options");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> nextDay(695)).hasMessageContaining("not complete");   // reported, retried
        assertThat(sd.store("SPY").trades()).isEmpty();
        broker.incomplete.clear();
        nextDay(695);
        assertThat(sd.store("SPY").trades()).hasSize(2);
    }

    /** Exercised and sold again before the bot looked: no option, no shares, but the account's orders show it. */
    @Test
    void anExerciseOrForcedSaleInBetweenStopsTheBot() {
        leaveTheLongPut();
        broker.expire(TODAY);
        broker.closeOn.put(TODAY, 699.5);
        broker.events.add("a forced sale");
        nextDay(695);
        assertThat(weekly.halted()).get().asString().contains("a forced sale");
        assertThat(sd.store("SPY").trades()).isEmpty();
    }

    @Test
    void theDaysResultCountsABookedSpreadOnce() throws Exception {
        leaveTheLongPut();
        Path state = dir.resolve("sameday/state-SPY.properties");
        broker.expire(TODAY);
        broker.closeOn.put(TODAY, 699.5);
        broker.commissionsArrive(null);
        nextDay(695);   // ended, waiting for commissions: the state a stop would leave behind
        String waiting = java.nio.file.Files.readString(state);
        broker.commissionsArrive(3.02);
        nextDay(695);
        double once = sd.dayPnl(TODAY);
        assertThat(sd.store("SPY").trades()).hasSize(2);
        java.nio.file.Files.writeString(state, waiting);
        assertThat(sd.dayPnl(TODAY)).isEqualTo(once);
        broker.commissionsArrive(3.03);
        nextDay(695);
        assertThat(sd.store("SPY").trades()).hasSize(2);
        assertThat(sd.dayPnl(TODAY)).isEqualTo(once);
    }
}
