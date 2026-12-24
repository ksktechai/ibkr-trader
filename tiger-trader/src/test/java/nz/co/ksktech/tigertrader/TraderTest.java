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
}
