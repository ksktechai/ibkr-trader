package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TraderTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 22);
    private static final LocalDate EXP = TODAY.plusDays(38);
    private static final ZonedDateTime AT_10 = ZonedDateTime.of(2026, 12, 22, 10, 5, 0, 0, NY);

    @TempDir
    Path dir;

    private FakeBroker broker;
    private StateStore store;
    private Trader trader;
    private final List<String> notes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        broker = new FakeBroker();
        broker.spot = FakeBroker.spotAt(700, AT_10.toInstant());
        broker.closes = new ArrayList<>(Collections.nCopies(20, 690.0));
        broker.expirations = List.of(TODAY.plusDays(10), EXP, TODAY.plusDays(60));
        chain(4.00, 4.10, 2.90, 3.00);
        store = new StateStore(dir);
        Executor ex = new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000);
        trader = new Trader(Rules.defaults(), broker, store, ex, dir, notes::add, s -> { }, NY);
    }

    private void chain(double sBid, double sAsk, double lBid, double lAsk) {
        broker.chains.put(EXP, List.of(
                FakeBroker.put(EXP, 700, 6.00, 6.10, -0.40),
                FakeBroker.put(EXP, 690, sBid, sAsk, -0.30),
                FakeBroker.put(EXP, 685, lBid, lAsk, -0.25)));
    }

    private void fills() {
        broker.fillBuyAt.put(new BigDecimal("685.0"), 2.95);
        broker.fillSellAt.put(new BigDecimal("690.0"), 4.05);
        broker.fillBuyAt.put(new BigDecimal("690.0"), 0.0);
        broker.fillSellAt.put(new BigDecimal("685.0"), 99.0);
    }

    @Test
    void opensLongFirstThenShort() {
        fills();
        trader.cycle(AT_10);
        assertThat(broker.orders).containsExactly("BUY 685 @2.95", "SELL 690 @4.05");
        Position p = store.position().orElseThrow();
        assertThat(p.status()).isEqualTo(Position.Status.OPEN);
        assertThat(p.credit()).isEqualTo(1.10);
        assertThat(notes).anyMatch(n -> n.startsWith("Tiger trader OPENED SPY " + EXP + " 690/685 put spread for a credit of 1.10"));
        trader.cycle(AT_10.plusMinutes(5));
        assertThat(broker.orders).hasSize(2);   // one entry a day, and the spread is held
    }

    @Test
    void walksUpTheLongLegPatiently() {
        broker.fillBuyAt.put(new BigDecimal("685.0"), 3.00);
        broker.fillSellAt.put(new BigDecimal("690.0"), 4.05);
        trader.cycle(AT_10);
        assertThat(broker.orders).startsWith("BUY 685 @2.95", "BUY 685 @2.96", "BUY 685 @2.98", "BUY 685 @2.99",
                "BUY 685 @3.00");
        assertThat(store.position().orElseThrow().longOpen()).isEqualTo(3.00);
    }

    @Test
    void noEntryBelowTheAverageOrAfterTheWeeklyLimitOrWithoutBars() {
        broker.closes = new ArrayList<>(Collections.nCopies(20, 710.0));
        trader.cycle(AT_10);
        assertThat(broker.orders).isEmpty();
        assertThat(notes.getLast()).contains("below its 20-day average");

        StateStore other = new StateStore(dir.resolve("b"));
        other.save(new Position("SPY", EXP, new BigDecimal("690"), new BigDecimal("685"), 1, Position.Status.SHORT_CLOSED,
                1.0, 2.0, 7.0, 0, TODAY));
        other.close(other.position().orElseThrow(), TODAY, 1.0, 0, "stop loss");
        assertThat(other.weekPnl(TODAY)).isEqualTo(-500.0);
        FakeBroker b2 = new FakeBroker();
        b2.spot = broker.spot;
        Trader t2 = new Trader(Rules.defaults(), b2, other, new Executor(b2, ms -> { }, s -> { }, 4, 1, 1),
                dir.resolve("b"), notes::add, s -> { }, NY);
        t2.cycle(AT_10);
        assertThat(b2.orders).isEmpty();
        assertThat(notes.getLast()).contains("weekly loss limit");

        FakeBroker b3 = new FakeBroker();
        b3.spot = broker.spot;
        b3.closesError = new IllegalStateException("permission denied");
        Trader t3 = new Trader(Rules.defaults(), b3, new StateStore(dir.resolve("c")),
                new Executor(b3, ms -> { }, s -> { }, 4, 1, 1), dir.resolve("c"), notes::add, s -> { }, NY);
        t3.cycle(AT_10);
        assertThat(b3.orders).isEmpty();
        assertThat(notes.getLast()).contains("daily bars unavailable");
    }

    @Test
    void shortNotFilledSellsTheLongBack() {
        broker.fillBuyAt.put(new BigDecimal("685.0"), 2.95);
        broker.fillSellAt.put(new BigDecimal("685.0"), 2.90);   // the long sells back at the bid
        trader.cycle(AT_10);
        assertThat(broker.orders.getFirst()).isEqualTo("BUY 685 @2.95");
        assertThat(broker.orders).filteredOn(o -> o.startsWith("SELL 690")).isNotEmpty()
                .allMatch(o -> Double.parseDouble(o.substring(o.indexOf('@') + 1)) >= 2.95 + 1.00 - 1e-9);
        assertThat(broker.orders.getLast()).startsWith("SELL 685");
        assertThat(store.position()).isEmpty();
        assertThat(store.trades().getLast()).contains("entry abandoned");
        assertThat(broker.positions.values()).allMatch(v -> v == 0);
    }

    @Test
    void takesProfitBuyingTheShortBackFirst() {
        fills();
        trader.cycle(AT_10);
        chain(1.50, 1.55, 1.00, 1.05);   // costs 0.55 to close at bid/ask (1.55 - 1.00) <= 50% of 1.10
        trader.cycle(AT_10.plusMinutes(30));
        assertThat(broker.orders.subList(2, broker.orders.size())).first().asString().startsWith("BUY 690");
        assertThat(broker.orders.getLast()).startsWith("SELL 685");
        assertThat(store.position()).isEmpty();
        String row = store.trades().getLast();
        assertThat(row).contains("take profit");
        assertThat(store.weekPnl(TODAY)).isPositive();
        assertThat(notes.getLast()).startsWith("Tiger trader CLOSED");
    }

    @Test
    void stopsOutAtTwiceTheCredit() {
        fills();
        trader.cycle(AT_10);
        chain(7.00, 7.10, 2.60, 2.70);   // worth 4.40 >= 3 x 1.10
        trader.cycle(AT_10.plusMinutes(30));
        assertThat(store.trades().getLast()).contains("stop loss");
        assertThat(store.weekPnl(TODAY)).isNegative();
    }

    @Test
    void unexpectedPositionsHaltTheBot() throws Exception {
        broker.positions.put("SPY " + EXP + " 600", 1L);
        fills();
        trader.cycle(AT_10);
        assertThat(broker.orders).isEmpty();
        assertThat(trader.halted()).isPresent();
        assertThat(notes.getLast()).contains("HALTED");
        trader.cycle(AT_10.plusMinutes(5));
        assertThat(broker.orders).isEmpty();
        Files.delete(dir.resolve("HALT"));
        broker.positions.clear();
        broker.spot = FakeBroker.spotAt(700, AT_10.plusDays(1).toInstant());
        trader.cycle(AT_10.plusDays(1));
        assertThat(broker.orders).isNotEmpty();
    }

    @Test
    void stuckOrderHalts() {
        broker.cancelIgnored = true;
        trader.cycle(AT_10);
        assertThat(broker.orders).hasSize(1);
        assertThat(trader.halted()).get().asString().contains("not confirmed cancelled");
    }

    @Test
    void quietOutsideHoursWeekendsAndClosedDays() {
        fills();
        trader.cycle(ZonedDateTime.of(2026, 12, 22, 9, 0, 0, 0, NY));
        trader.cycle(ZonedDateTime.of(2026, 12, 22, 16, 30, 0, 0, NY));
        trader.cycle(ZonedDateTime.of(2026, 12, 26, 11, 0, 0, 0, NY));
        assertThat(broker.orders).isEmpty();
        broker.spot = FakeBroker.spotAt(700, AT_10.minusDays(1).toInstant());   // holiday: last price is yesterday's
        trader.cycle(AT_10);
        assertThat(broker.orders).isEmpty();
        assertThat(notes.getLast()).contains("market closed");
    }

    @Test
    void travelPauseStopsNewSpreadsButNotExits() {
        Rules d = Rules.defaults();
        Rules paused = new Rules(d.underlying(), d.minDays(), d.maxDays(), d.targetDays(), d.targetDelta(), d.width(),
                d.minCredit(), d.maxLossUsd(), d.contracts(), d.maxLegSpread(), d.takeProfit(), d.stopMultiple(),
                d.exitDays(), d.smaDays(), d.weeklyLossUsd(), d.entryFrom(), d.entryUntil(), d.checkFrom(),
                d.checkUntil(), TODAY.plusDays(1), TODAY.plusDays(3));
        fills();
        trader.cycle(AT_10);   // today: not paused, opens
        assertThat(store.position()).isPresent();
        Trader t = new Trader(paused, broker, store, new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000), dir,
                notes::add, s -> { }, NY);
        chain(1.50, 1.55, 1.00, 1.05);
        broker.spot = FakeBroker.spotAt(700, AT_10.plusDays(1).toInstant());
        t.cycle(AT_10.plusDays(1));   // paused day: the exit still happens
        assertThat(store.trades().getLast()).contains("take profit");
        int before = broker.orders.size();
        t.cycle(AT_10.plusDays(1).plusMinutes(5));
        assertThat(broker.orders).hasSize(before);   // but no new spread
        assertThat(notes.getLast()).contains("paused");
        assertThat(paused.paused(TODAY.plusDays(3))).isTrue();
        assertThat(paused.paused(TODAY.plusDays(4))).isFalse();
        assertThat(Rules.fromEnv(java.util.Map.of("TIGER_TRADER_PAUSE_ENTRIES", "2027-01-02..2027-01-08")).describe())
                .contains("no new spreads 2027-01-02 to 2027-01-08");
    }

    @Test
    void staleLastPriceMeansNoOrders() {
        fills();
        trader.cycle(ZonedDateTime.of(2026, 12, 22, 11, 0, 0, 0, NY));   // last price 10:05: early close
        assertThat(broker.orders).isEmpty();
    }

    @Test
    void threeSymbolsOneSpreadEachSharedWeeklyLimitAndCap() {
        FakeBroker b = new FakeBroker();
        java.util.Map<String, Double> px = java.util.Map.of("SPY", 700.0, "QQQ", 600.0, "IWM", 250.0);
        List<Rules> rules = Rules.perSymbol(java.util.Map.of("TIGER_TRADER_UNDERLYINGS", "SPY,QQQ,IWM"));
        assertThat(rules).extracting(Rules::underlying).containsExactly("SPY", "QQQ", "IWM");
        assertThat(rules.get(2).width()).isEqualTo(3.0);
        assertThat(rules.get(2).minCredit()).isEqualTo(0.60);
        b.expirations = List.of(EXP);
        b.closes = new ArrayList<>(Collections.nCopies(20, 100.0));
        for (Rules r : rules) {
            double p = px.get(r.underlying());
            double s = p - 10, l = s - r.width();
            b.spots.put(r.underlying(), FakeBroker.spotAt(p, AT_10.toInstant()));
            b.chainsBy.put(r.underlying(), java.util.Map.of(EXP, List.of(
                    FakeBroker.put(EXP, p, 6.00, 6.10, -0.50), FakeBroker.put(EXP, s, 4.00, 4.10, -0.30),
                    FakeBroker.put(EXP, l, 2.90, 3.00, -0.25))));
            b.fillBuyAt.put(BigDecimal.valueOf(l), 2.95);
            b.fillSellAt.put(BigDecimal.valueOf(s), 4.05);
        }
        Path d = dir.resolve("multi");
        MultiTrader cap2 = new MultiTrader(rules, 2, b, new Executor(b, ms -> { }, x -> { }, 4, 10_000, 5_000), d,
                notes::add, x -> { }, NY);
        cap2.cycle(AT_10);
        assertThat(cap2.openSpreads()).isEqualTo(2);   // SPY and QQQ open, IWM blocked by the cap of 2
        assertThat(b.orders).noneMatch(o -> o.startsWith("IWM"));
        assertThat(notes).anyMatch(n -> n.startsWith("Tiger trader IWM: no new spread today, the limit on open spreads"));
        assertThat(notes).anyMatch(n -> n.startsWith("Tiger trader QQQ OPENED QQQ"));
        assertThat(Files.exists(d.resolve("state-SPY.properties"))).isTrue();
        assertThat(Files.exists(d.resolve("state-QQQ.properties"))).isTrue();
        assertThat(cap2.describe()).contains("IWM: 3 wide, credit >= 0.60", "at most 2 open");
    }

    @Test
    void oldSpyStateFileMovesToItsPerSymbolName() throws Exception {
        StateStore old = new StateStore(dir);
        old.save(new Position("SPY", EXP, new BigDecimal("690"), new BigDecimal("685"), 1, Position.Status.OPEN,
                2.95, 4.05, null, 1.3, TODAY));
        StateStore.migrate(dir);
        assertThat(new StateStore(dir, "SPY").position()).isPresent();
        assertThat(Files.exists(dir.resolve("state.properties"))).isFalse();
        assertThatOnlyIwmIsAllowedBesidesSpyAndQqq();
    }

    private static void assertThatOnlyIwmIsAllowedBesidesSpyAndQqq() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Rules.perSymbol(java.util.Map.of("TIGER_TRADER_UNDERLYINGS", "SPY,NVDA")))
                .hasMessageContaining("no spread width for NVDA");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Rules.perSymbol(java.util.Map.of("TIGER_TRADER_UNDERLYINGS", "NVDA",
                "TIGER_TRADER_WIDTHS", "NVDA:5"))).hasMessageContaining("only SPY, QQQ or IWM");
    }

    @Test
    void refusesALiveAccount() {
        broker.account = "50129912";
        assertThat(trader.paperProblem()).isPresent();
    }

    /** Review finding 2026-12-23: the weekly limit counts open spreads' losses, not only closed trades. */
    @Test
    void weeklyLimitCountsLossesOnOpenSpreads() {
        fills();
        Rules r250 = Rules.fromEnv(java.util.Map.of("TIGER_TRADER_WEEKLY_LOSS_USD", "250"));
        OpenMarks marks = new OpenMarks();
        marks.mark("QQQ", -260.0);   // another symbol's spread is losing USD 260 right now
        Executor ex = new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000);
        Trader t = new Trader(r250, broker, store, ex, dir, notes::add, s -> { }, NY, () -> true, marks, () -> false);
        t.cycle(AT_10);
        assertThat(broker.orders).isEmpty();
        assertThat(notes.getLast()).contains("weekly loss limit reached counting open spreads").contains("USD 260.00");

        marks.mark("QQQ", -100.0);   // a smaller open loss leaves room: next day the entry goes ahead
        broker.spot = FakeBroker.spotAt(700, AT_10.plusDays(1).toInstant());
        Trader t2 = new Trader(r250, broker, store, ex, dir, notes::add, s -> { }, NY, () -> true, marks, () -> false);
        t2.cycle(AT_10.plusDays(1));
        assertThat(broker.orders).containsExactly("BUY 685 @2.95", "SELL 690 @4.05");
        assertThat(marks.total("QQQ")).isNegative();   // marked at entry with its fees, priced at the next check
        broker.spot = FakeBroker.spotAt(700, AT_10.plusDays(1).plusMinutes(5).toInstant());
        t2.cycle(AT_10.plusDays(1).plusMinutes(5));
        assertThat(marks.has("SPY")).isTrue();
    }

    @Test
    void noNewSpreadWhileAnotherOpenSpreadCannotBePriced() {
        fills();
        Executor ex = new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000);
        Trader t = new Trader(Rules.defaults(), broker, store, ex, dir, notes::add, s -> { }, NY, () -> true,
                new OpenMarks(), () -> true);
        t.cycle(AT_10);
        assertThat(broker.orders).isEmpty();
        assertThat(notes.getLast()).contains("couldn't be priced");
    }

    @Test
    void openMarksSumOtherSymbolsOnly() {
        OpenMarks m = new OpenMarks();
        m.mark("SPY", -50);
        m.mark("QQQ", 20);
        assertThat(m.total("SPY")).isEqualTo(20);
        assertThat(m.total(null)).isEqualTo(-30);
        m.clear("QQQ");
        assertThat(m.total("SPY")).isZero();
    }

    /** On a half day the open spread is managed until 13:00 New York and left alone after that. */
    @Test
    void halfDayStopsAtTheEarlyClose() {
        fills();
        trader.cycle(AT_10);
        assertThat(broker.orders).hasSize(2);
        chain(9.00, 9.10, 5.00, 5.10);   // far past the stop loss
        ZonedDateTime half = ZonedDateTime.of(2026, 12, 24, 13, 5, 0, 0, NY);
        broker.spot = FakeBroker.spotAt(680, half.toInstant());
        trader.cycle(half);
        assertThat(broker.orders).hasSize(2);
        broker.spot = FakeBroker.spotAt(680, half.minusHours(1).toInstant());
        trader.cycle(half.minusHours(1));
        assertThat(broker.orders.size()).isGreaterThan(2);
    }

    /** Bad prices stop a new spread, never the care of an open one (review D6). */
    @Test
    void frozenOrBrokenPricesBlockEntriesButNotExits() {
        fills();
        trader.cycle(AT_10);
        assertThat(store.position()).isPresent();
        broker.frozen = true;
        broker.chains.put(EXP, List.of(FakeBroker.put(EXP, 690, 9.00, 9.10, 0), FakeBroker.put(EXP, 685, 5.00, 5.10, 0)));
        ZonedDateTime next = AT_10.plusDays(1);
        broker.spot = FakeBroker.spotAt(680, next.toInstant());
        Trader restarted = new Trader(Rules.defaults(), broker, store, new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000),
                dir, notes::add, s -> { }, NY);
        restarted.cycle(next);   // the account still matches the records, and the stop loss closes the spread
        assertThat(restarted.halted()).isEmpty();
        assertThat(store.position()).isEmpty();
        assertThat(store.trades().getLast()).contains("stop loss");
        int orders = broker.orders.size();
        restarted.cycle(next.plusMinutes(5));   // now flat: the same prices may not open anything
        assertThat(broker.orders).hasSize(orders);
        assertThat(notes.getLast()).contains("no new spread");
    }

    /** Christmas is a holiday, not a half day: the newest price is from the day before, so nothing happens. */
    @Test
    void nothingOnAHoliday() {
        fills();
        ZonedDateTime christmas = ZonedDateTime.of(2026, 12, 25, 10, 5, 0, 0, NY);
        broker.spot = FakeBroker.spotAt(700, christmas.minusDays(1).withHour(13).toInstant());
        trader.cycle(christmas);
        assertThat(EarlyClose.on(christmas.toLocalDate())).isFalse();
        assertThat(broker.orders).isEmpty();
        assertThat(notes.getLast()).contains("market closed?");
    }

    /** The bot stops after buying the long put; the next start sells it back and books it once (review follow-up). */
    @Test
    void restartInTheMiddleOfAnEntry() {
        broker.fillBuyAt.put(new BigDecimal("685.0"), 2.95);   // the short put never fills, and the long one can't be sold yet
        store.rulesVersion("v1");
        trader.cycle(AT_10);
        assertThat(store.position().orElseThrow().status()).isEqualTo(Position.Status.LONG_ONLY);
        assertThat(store.trades()).isEmpty();

        broker.fillSellAt.put(new BigDecimal("685.0"), 2.90);
        broker.spot = FakeBroker.spotAt(700, AT_10.plusMinutes(10).toInstant());
        StateStore reopened = new StateStore(dir).rulesVersion("v2");   // even if the rules changed meanwhile
        Trader restarted = new Trader(Rules.defaults(), broker, reopened, new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000),
                dir, notes::add, s -> { }, NY);
        restarted.cycle(AT_10.plusMinutes(10));
        restarted.cycle(AT_10.plusMinutes(15));
        assertThat(restarted.halted()).isEmpty();
        assertThat(reopened.position()).isEmpty();
        assertThat(reopened.trades()).hasSize(2);   // header and one row
        assertThat(reopened.trades().getLast()).contains("entry abandoned,v1,");
        assertThat(reopened.weekPnl(TODAY)).isNegative();   // the weekly limit sees the cost

        var r = Scorecard.compute(Scorecard.Gates.monthly(), reopened.trades(), reopened.entries(), TODAY, 2_000, 0.03, "v1");
        assertThat(r.trades()).isZero();
        assertThat(r.entries().tried()).isEqualTo(1);
        assertThat(r.entries().opened()).isZero();
        assertThat(r.entries().abandoned()).isEqualTo(1);
        assertThat(r.stressedPnl()).isEqualTo(Prices.round(r.netPnl() - 6));
    }

    @Test
    void entriesAndRefusalsAreRecorded() {
        fills();
        trader.cycle(AT_10);
        assertThat(store.entries()).hasSize(3);
        assertThat(store.entries().get(1)).startsWith(TODAY + ",SPY,tried," + EXP + ",690,685,");
        assertThat(store.entries().get(2)).startsWith(TODAY + ",SPY,opened," + EXP + ",690,685,");
        FakeBroker b = new FakeBroker();
        b.spot = broker.spot;
        b.closes = new ArrayList<>(Collections.nCopies(20, 710.0));
        StateStore other = new StateStore(dir.resolve("r"));
        new Trader(Rules.defaults(), b, other, new Executor(b, ms -> { }, s -> { }, 4, 1, 1), dir.resolve("r"), notes::add, s -> { }, NY)
                .cycle(AT_10);
        assertThat(other.entries().getLast()).contains(",SPY,refused,,,,below the average,");
    }

    // ---- commissions Tiger hasn't reported yet (review, finding 4) ------------------------------------------

    /** Opens at 10:05 and is stopped out at 10:15. */
    private void openAndStopOut() {
        fills();
        trader.cycle(AT_10);
        chain(9.00, 9.10, 5.00, 5.10);
        broker.spot = FakeBroker.spotAt(700, AT_10.plusMinutes(10).toInstant());
        trader.cycle(AT_10.plusMinutes(10));
    }

    private void later(java.time.Duration d) {
        ZonedDateTime at = AT_10.plus(d);
        broker.spot = FakeBroker.spotAt(700, at.toInstant());
        new Trader(Rules.defaults(), broker, new StateStore(dir), new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000),
                dir, notes::add, s -> { }, NY).cycle(at);   // always a fresh start: the state file must be enough
    }

    @Test
    void aMissingCommissionIsNotFree() {
        broker.commission = null;
        openAndStopOut();
        Position p = store.position().orElseThrow();
        assertThat(p.status()).isEqualTo(Position.Status.SETTLING);
        assertThat(p.fees()).isEqualTo(4 * Settlement.ASSUMED_FEE);
        assertThat(store.trades()).isEmpty();
        assertThat(store.orderFees()).hasSize(4).noneMatch(Settlement.OrderFee::known);
        double loss = store.weekPnl(TODAY);
        assertThat(loss).isNegative().isEqualTo(p.pnl(store.closing().orElseThrow().longClose(), 0));   // the limit counts it now
        assertThat(notes.getLast()).contains("hasn't reported every commission");
        int orders = broker.orders.size();

        later(java.time.Duration.ofMinutes(15));
        assertThat(broker.orders).hasSize(orders);   // nothing is held: no order, no new spread, no halt
        assertThat(trader.halted()).isEmpty();
        assertThat(store.trades()).isEmpty();

        broker.commissionsArrive(3.02);
        later(java.time.Duration.ofMinutes(20));
        assertThat(store.position()).isEmpty();
        String[] f = store.trades().getLast().split(",");
        assertThat(f[0]).isEqualTo(TODAY.toString());
        assertThat(f[11]).isEqualTo("12.08");   // the real fees, not the assumed ones
        assertThat(store.weekPnl(TODAY)).isEqualTo(Prices.round(loss + 4 * Settlement.ASSUMED_FEE - 12.08));
        assertThat(store.trades()).hasSize(2);
    }

    @Test
    void aZeroIsBelievedOnlyWhenItIsZeroAgainOnALaterDay() {
        broker.commission = 0.0;
        openAndStopOut();
        assertThat(store.orderFees()).allMatch(f -> TODAY.equals(f.zeroSeen()) && !f.known() && f.counted() == Settlement.ASSUMED_FEE);
        later(java.time.Duration.ofMinutes(20));
        assertThat(store.trades()).isEmpty();
        later(java.time.Duration.ofDays(1));
        assertThat(store.position().filter(x -> x.status() == Position.Status.SETTLING)).isEmpty();
        assertThat(store.trades().get(1).split(",")[11]).isEqualTo("0.00");
        assertThat(store.trades().get(1)).startsWith(TODAY.toString());   // still on the day it ended
    }

    @Test
    void aCorrectedCommissionReplacesTheFirstOne() {
        fills();
        trader.cycle(AT_10);
        broker.commissionsArrive(3.03);   // Tiger first said 0.65
        chain(9.00, 9.10, 5.00, 5.10);
        broker.spot = FakeBroker.spotAt(700, AT_10.plusMinutes(10).toInstant());
        trader.cycle(AT_10.plusMinutes(10));
        assertThat(store.trades().getLast().split(",")[11]).isEqualTo("12.12");
    }

    /** The two spreads of 22 December were saved without order numbers: their USD 6.05 stays as it is. */
    @Test
    void spreadsFromBeforeKeepTheirRecordedFees() throws Exception {
        Files.writeString(dir.resolve("state.properties"), """
                expiry=%s
                fees=6.05
                long_open=2.95
                long_strike=685.0
                opened_on=2026-12-22
                qty=1
                short_open=4.05
                short_strike=690.0
                status=OPEN
                underlying=SPY
                """.formatted(EXP));
        broker.positions.put("SPY " + EXP + " 685", 1L);
        broker.positions.put("SPY " + EXP + " 690", -1L);
        fills();
        chain(9.00, 9.10, 5.00, 5.10);
        trader.cycle(AT_10);
        assertThat(trader.halted()).isEmpty();
        assertThat(store.trades().getLast().split(",")[11]).isEqualTo("7.35");   // 6.05 and two orders at 0.65
        assertThat(store.trades().getLast()).contains(",opened-before-2026-12-23,SPY_2026-12-22_" + EXP + "_690_685_");
    }

    /** Stopped after writing the trade but before clearing the state: the next start doesn't book it again. */
    @Test
    void neverBookedTwice() throws Exception {
        broker.commission = null;
        openAndStopOut();
        String state = Files.readString(dir.resolve("state.properties"));
        broker.commissionsArrive(3.02);
        later(java.time.Duration.ofMinutes(15));
        assertThat(store.trades()).hasSize(2);
        Files.writeString(dir.resolve("state.properties"), state);
        later(java.time.Duration.ofMinutes(20));
        assertThat(store.trades()).hasSize(2);
        assertThat(store.position()).isEmpty();
    }

    // ---- settlement identity (review of f1f5326) ---------------------------------------------------------------

    /** Books at USD 3.02 an order, then puts back the state file as if the bot stopped before clearing it. */
    private double interruptedAfterBooking() throws Exception {
        broker.commission = null;
        openAndStopOut();
        String state = Files.readString(dir.resolve("state.properties"));
        broker.commissionsArrive(3.02);
        later(java.time.Duration.ofMinutes(15));
        assertThat(store.trades()).hasSize(2);
        double booked = store.weekPnl(TODAY);
        Files.writeString(dir.resolve("state.properties"), state);
        return booked;
    }

    @Test
    void aLaterFeeNeverMakesASecondTrade() throws Exception {
        double booked = interruptedAfterBooking();
        List<String> journal = store.trades();
        broker.commissionsArrive(3.03);
        for (int restart = 20; restart <= 40; restart += 10) later(java.time.Duration.ofMinutes(restart));
        assertThat(store.trades()).isEqualTo(journal);   // not a second row, and the booked one untouched
        assertThat(store.weekPnl(TODAY)).isEqualTo(booked);
        assertThat(store.position()).isEmpty();
    }

    @Test
    void aBookedSpreadIsNotCountedAgainAsProvisional() throws Exception {
        double booked = interruptedAfterBooking();
        assertThat(store.position()).isPresent();   // still in the state file...
        assertThat(store.weekPnl(TODAY)).isEqualTo(booked);   // ...but its money counts once
        assertThat(StateStore.unbooked(dir)).isEmpty();
    }

    @Test
    void aFirstZeroAfterMissingCommissionsIsNotBelieved() {
        broker.commission = null;
        openAndStopOut();
        broker.commissionsArrive(0.0);
        later(java.time.Duration.ofDays(1));   // the first zero ever seen
        assertThat(store.trades()).isEmpty();
        later(java.time.Duration.ofDays(1).plusMinutes(5));   // zero again, the same day
        assertThat(store.trades()).isEmpty();
        later(java.time.Duration.ofDays(2));
        assertThat(store.trades().get(1).split(",")[11]).isEqualTo("0.00");
    }

    @Test
    void anUnchangedFeeAfterAnInterruptionIsNotASecondTradeEither() throws Exception {
        double booked = interruptedAfterBooking();
        later(java.time.Duration.ofMinutes(20));
        assertThat(store.trades()).hasSize(2);
        assertThat(store.weekPnl(TODAY)).isEqualTo(booked);
        assertThat(store.position()).isEmpty();
    }

    /** Restarted again and again while waiting: nothing is booked, nothing is lost, the id stays the same. */
    @Test
    void repeatedRestartsWhileWaiting() {
        broker.commission = null;
        openAndStopOut();
        String id = store.settlementId().orElseThrow();
        double loss = store.weekPnl(TODAY);
        for (int m = 15; m <= 45; m += 5) {
            later(java.time.Duration.ofMinutes(m));
            assertThat(store.settlementId()).contains(id);
            assertThat(store.weekPnl(TODAY)).isEqualTo(loss);
            assertThat(store.trades()).isEmpty();
        }
        broker.commissionsArrive(3.02);
        later(java.time.Duration.ofMinutes(50));
        assertThat(store.trades()).hasSize(2);
        assertThat(store.trades().getLast()).endsWith("," + id);
    }

    /** The bot that ran on 24 December wrote rows and state files without ids. Upgrading in the middle is safe too. */
    @Test
    void anInterruptedSettlementFromBeforeIdsIsRecognised() throws Exception {
        interruptedAfterBooking();
        Path journal = dir.resolve("trades.csv"), state = dir.resolve("state.properties");
        List<String> old = Files.readAllLines(journal).stream().map(l -> l.substring(0, l.lastIndexOf(','))).toList();
        Files.write(journal, old);
        Files.write(state, Files.readAllLines(state).stream().filter(l -> !l.startsWith("settlement_id")).toList());
        broker.commissionsArrive(3.03);
        double once = Double.parseDouble(old.getLast().split(",")[12]);
        assertThat(store.weekPnl(TODAY)).isEqualTo(once);
        later(java.time.Duration.ofMinutes(20));
        assertThat(Files.readAllLines(journal)).isEqualTo(old);   // unchanged, to the letter
        assertThat(store.position()).isEmpty();
        assertThat(store.weekPnl(TODAY)).isEqualTo(once);
    }

    @Test
    void zeroThenARealCommissionUsesTheRealOne() {
        broker.commission = 0.0;
        openAndStopOut();
        broker.commissionsArrive(3.02);
        later(java.time.Duration.ofDays(1));
        assertThat(store.trades().get(1).split(",")[11]).isEqualTo("12.08");
    }

    /** A failed or empty answer between two zeros neither counts as a zero nor wipes the first one out. */
    @Test
    void missingAnswersAreNeverZeros() {
        broker.commission = 0.0;
        openAndStopOut();
        broker.commissionsArrive(null);
        later(java.time.Duration.ofDays(1));
        assertThat(store.trades()).isEmpty();
        assertThat(store.orderFees()).allMatch(f -> TODAY.equals(f.zeroSeen()));
        broker.commissionsArrive(0.0);
        later(java.time.Duration.ofDays(2));
        assertThat(store.trades().get(1).split(",")[11]).isEqualTo("0.00");
    }

    @Test
    void aCommissionOfAnotherOrderOrOfAPartialFillIsNotUsed() {
        broker.commission = null;
        openAndStopOut();
        long first = store.orderFees().getFirst().id();
        broker.commissionsArrive(3.02);
        for (Broker.OrderState wrong : List.of(new Broker.OrderState(first + 999, "Filled", 1, 2.95, 9.99, null),   // another order
                new Broker.OrderState(-1, "Filled", 1, 2.95, 9.99, null),                                            // no id in the answer
                new Broker.OrderState(first, "Filled", 0, null, 9.99, null))) {                                      // nothing filled
            broker.answers.put(first, wrong);
            later(java.time.Duration.ofMinutes(20));
            assertThat(store.trades()).as(wrong.toString()).isEmpty();
            assertThat(store.orderFees().getFirst().known()).isFalse();
        }
        broker.answers.clear();
        later(java.time.Duration.ofMinutes(25));
        assertThat(store.trades().getLast().split(",")[11]).isEqualTo("12.08");
    }

    // ---- exact quantity and older files (review of ad1d878) ----------------------------------------------------

    @Test
    void tooMuchFilledAtSettlementStopsTheBot() {
        broker.commission = null;
        openAndStopOut();
        long first = store.orderFees().getFirst().id();
        broker.commissionsArrive(3.02);
        broker.answers.put(first, new Broker.OrderState(first, "Filled", 2, 2.95, 6.04, null));
        later(java.time.Duration.ofMinutes(20));
        assertThat(trader.halted()).get().asString().contains("shows 2 filled, but the bot traded 1");
        assertThat(store.trades()).isEmpty();
        assertThat(store.orderFees().getFirst().known()).isFalse();   // its commission wasn't taken either
    }

    /** An unclear entry stops the bot; once the HALT file is gone, the account is compared before anything is traded. */
    @Test
    void afterAHaltTheAccountIsComparedAgain() throws Exception {
        fills();
        broker.cancelIgnored = true;
        broker.fillBuyAt.clear();
        trader.cycle(AT_10);
        assertThat(trader.halted()).isPresent();
        int orders = broker.orders.size();
        broker.positions.put("SPY " + EXP + " 685", 1L);   // the order had gone through after all
        broker.spot = FakeBroker.spotAt(700, AT_10.plusMinutes(5).toInstant());
        trader.cycle(AT_10.plusMinutes(5));
        Files.delete(dir.resolve("HALT"));
        trader.cycle(AT_10.plusMinutes(10));
        assertThat(trader.halted()).get().asString().contains("the account holds");
        assertThat(broker.orders).hasSize(orders);
    }
}
