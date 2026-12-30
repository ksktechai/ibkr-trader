package nz.co.ksktech.cryptoforward;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class EngineTest {
    static final LocalDate S = LocalDate.of(2027, 1, 1);   // a Friday
    static final List<Settings.Venue> K = List.of(Settings.Venue.KRAKEN), BOTH = List.of(Settings.Venue.values());
    static final List<Settings.Model> ALL = List.of(Settings.Model.values());
    @TempDir Path dir;
    Pretend market;
    Journal journal;
    Engine engine;

    /** Bitcoin breaks out on 1 January and falls out on the 5th; ether on the 5th and never. */
    static double story(Settings.Venue v, int coin, LocalDate d) {
        long i = d.toEpochDay() - S.toEpochDay();
        if (coin == 0) return i < -1 ? 50_000 : i < 4 ? 51_000 + 100 * i : 40_000;
        return i < 4 ? 2_000 : 2_100;
    }

    @BeforeEach void begin() throws IOException { market = new Pretend(EngineTest::story); }

    void open(List<Settings.Venue> v) throws IOException {
        market.now = at("2026-12-31T12:00:00Z");
        journal = new Journal(dir.resolve("journal.jsonl"), false);
        engine = new Engine(journal, market, v, ALL, S, market.now, e -> { });
    }

    static Instant at(String s) { return Instant.parse(s); }

    void tick(String s) throws IOException { market.now = at(s); engine.tick(market.now); }

    /** The real rhythm, but only at the interesting times. */
    void through(LocalDate from, LocalDate to) throws IOException {
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) for (String t : List.of("00:00:00", "00:02:00", "00:59:30", "01:00:00", "01:00:30", "02:02:00", "12:00:00", "23:59:30")) tick(d + "T" + t + "Z");
    }

    Event event(String id) { return journal.get(id); }

    List<Event> of(String type) { return journal.events().stream().filter(e -> e.type().equals(type)).toList(); }

    static String book(Settings.Model m, int share) { return "KRAKEN." + m + ".C2-" + share; }

    @Test void nothingIsDecidedBeforeTheDayIsOver() throws IOException {
        open(K);
        tick("2026-12-31T23:59:59Z");
        tick("2027-01-01T00:01:59Z");
        assertThat(of("DECISION")).isEmpty();
        tick("2027-01-01T00:02:00Z");
        assertThat(of("DECISION")).hasSize(32);
        Event d = event("DECISION|" + book(Settings.Model.QUOTE, 15) + "|BTC|2027-01-01");
        assertThat(d.text("action")).isEqualTo("BUY");
        assertThat(d.number("close")).isEqualTo(50_900);     // 31 December's own close
        assertThat(d.number("highest20")).isEqualTo(50_000); // without the last close
        assertThat(d.number("target")).isEqualTo(75);
        assertThat(event("DECISION|" + book(Settings.Model.QUOTE, 15) + "|ETH|2027-01-01").text("action")).isEqualTo("WAIT");   // a tie
    }

    @Test void theMarketsClockDecidesWhetherADayIsOver() throws IOException {
        open(K);
        Pretend slow = new Pretend(EngineTest::story) {
            @Override public Candles candles(Settings.Venue v, String c, Size s, Instant f) throws IOException { var x = super.candles(v, c, s, f); return new Candles(x.candles(), now.minusSeconds(300), x.raw()); }
        };
        market = slow;
        journal.close();
        Files.delete(dir.resolve("journal.jsonl"));
        open(K);
        tick("2027-01-01T00:03:00Z");
        assertThat(of("DECISION")).isEmpty();
        tick("2027-01-01T00:08:00Z");
        assertThat(of("DECISION")).hasSize(32);
    }

    @Test void pastModelTakesTheFirstCompletedHourWithTrades() throws IOException {
        open(K);
        market.noTrades.add("BTC 2027-01-01T01");
        market.absent.add("BTC 2027-01-01T02");
        tick("2027-01-01T00:02:00Z");
        tick("2027-01-01T02:02:00Z");
        tick("2027-01-01T03:02:00Z");
        tick("2027-01-01T04:01:00Z");                       // the hour from 03:00 has ended, but only a minute ago
        assertThat(of("FILL").stream().filter(e -> e.text("book").contains("PAST"))).isEmpty();
        tick("2027-01-01T04:07:00Z");
        Event f = event("FILL|" + book(Settings.Model.PAST, 15) + "|BTC|2027-01-01");
        assertThat(f.text("time")).isEqualTo("2027-01-01T03:00:00Z");
        double open = Pretend.open(51_000, 3), coins = Math.floor(75 / 1.001 / (open * 1.0005) * 1e6 + 1e-9) / 1e6;
        assertThat(f.number("coins")).isEqualTo(coins, within(1e-12));
        assertThat(f.number("paid")).isEqualTo(open * 1.0005, within(1e-9));
        assertThat(f.number("fee")).isEqualTo(coins * open * 1.0005 * 0.001, within(1e-12));
        assertThat(event("FILL|" + book(Settings.Model.PAST_DOUBLED, 15) + "|BTC|2027-01-01").number("paid")).isEqualTo(open * 1.001, within(1e-9));
    }

    @Test void aDayWithoutTradesInTheWindowIsAMissNotAnInventedPrice() throws IOException {
        open(K);
        for (int h = 1; h < 24; h++) market.noTrades.add(String.format("BTC 2027-01-01T%02d", h));
        through(S, S);
        tick("2027-01-02T00:02:00Z");
        assertThat(event("MISS|" + book(Settings.Model.PAST, 15) + "|BTC|2027-01-01").text("reason")).contains("no hour with trades");
        assertThat(event("DECISION|" + book(Settings.Model.PAST, 15) + "|BTC|2027-01-02").text("action")).isEqualTo("BUY");   // decided anew
    }

    @Test void quoteModelBuysAtTheAskAndStressDoublesEachOnce() throws IOException {
        open(K);
        tick("2027-01-01T00:02:00Z");
        tick("2027-01-01T00:59:59Z");
        assertThat(market.quotes).isZero();
        tick("2027-01-01T01:00:00Z");
        Event q = event("FILL|" + book(Settings.Model.QUOTE, 15) + "|BTC|2027-01-01"), s = event("FILL|" + book(Settings.Model.QUOTE_STRESS, 15) + "|BTC|2027-01-01");
        assertThat(q.number("reference")).isEqualTo(51_000, within(1e-9));
        assertThat(q.number("paid")).isEqualTo(51_051, within(1e-6));         // the ask, no assumed gap on top
        assertThat(q.number("fee") / q.number("value")).isEqualTo(0.008, within(1e-12));
        assertThat(s.number("paid")).isEqualTo(51_102, within(1e-6));
        assertThat(s.number("fee") / s.number("value")).isEqualTo(0.016, within(1e-12));
        assertThat(q.number("value") + q.number("fee")).isBetween(74.99, 75.0);
        assertThat(q.number("spread")).isEqualTo(q.number("coins") * 51, within(1e-6));
        assertThat(q.data().get("delaySeconds")).isEqualTo(0L);
    }

    @Test void grossFeesAndGapAddUpToTheNetResult() throws IOException {
        open(K);
        through(S, S.plusDays(6));
        List<Event> sold = of("FILL").stream().filter(e -> e.text("side").equals("SELL")).toList();
        assertThat(sold).hasSize(16);
        for (Event e : sold) {
            assertThat(e.number("gross") - e.number("tripFees") - e.number("tripSpread")).isEqualTo(e.number("net"), within(1e-9));
            assertThat(e.number("net")).isNegative();
        }
        Event quote = event("FILL|" + book(Settings.Model.QUOTE, 15) + "|BTC|2027-01-06");
        assertThat(quote.number("paid")).isEqualTo(39_960, within(1e-6));     // the bid
        assertThat(quote.text("boughtOn")).isEqualTo("2027-01-01");
        assertThat(Audit.of(journal.events()).problems()).isEmpty();
    }

    @Test void weekendsAreDaysLikeAnyOther() throws IOException {
        open(BOTH);
        through(S, S.plusDays(9));
        assertThat(of("DECIDED").stream().filter(e -> e.venue() == Settings.Venue.KRAKEN).map(Event::day)).containsExactlyElementsOf(S.datesUntil(S.plusDays(10)).toList());
        assertThat(of("DAY")).hasSize(32 * 9);
        assertThat(of("CLOSE").stream().map(Event::venue)).contains(Settings.Venue.BINANCE);
    }

    void rejected(String reason, UnaryOperator<Market.Quote> bend) throws IOException {
        market.bend = bend;
        tick("2027-01-01T01:00:00Z");
        assertThat(of("QUOTE").getLast().text("reason")).contains(reason);
        assertThat(of("QUOTE").getLast().yes("valid")).isFalse();
        assertThat(of("FILL").stream().filter(e -> e.text("book").contains("QUOTE"))).isEmpty();
    }

    @Test void badQuotesAreRejectedAndTheNextGoodOneIsUsed() throws IOException {
        int n = 0;
        List<Object[]> bad = List.of(
                new Object[]{"crossed", (UnaryOperator<Market.Quote>) q -> new Market.Quote(q.ask(), 1.0, q.bid(), 1.0, q.asked(), q.answered(), q.serverTime(), q.newest(), false, "r")},
                new Object[]{"crossed", (UnaryOperator<Market.Quote>) q -> new Market.Quote(5.0, 1.0, 5.0, 1.0, q.asked(), q.answered(), q.serverTime(), q.newest(), false, "r")},
                new Object[]{"only one side", (UnaryOperator<Market.Quote>) q -> new Market.Quote(q.bid(), 1.0, null, null, q.asked(), q.answered(), q.serverTime(), q.newest(), false, "r")},
                new Object[]{"only one side", (UnaryOperator<Market.Quote>) q -> new Market.Quote(q.bid(), 0.0, q.ask(), 1.0, q.asked(), q.answered(), q.serverTime(), q.newest(), false, "r")},
                new Object[]{"cache", (UnaryOperator<Market.Quote>) q -> new Market.Quote(q.bid(), 1.0, q.ask(), 1.0, q.asked(), q.answered(), q.serverTime(), q.newest(), true, "r")},
                new Object[]{"too long", (UnaryOperator<Market.Quote>) q -> new Market.Quote(q.bid(), 1.0, q.ask(), 1.0, q.asked(), q.asked().plusMillis(5001), q.serverTime(), q.newest(), false, "r")},
                new Object[]{"clocks", (UnaryOperator<Market.Quote>) q -> new Market.Quote(q.bid(), 1.0, q.ask(), 1.0, q.asked(), q.answered(), q.serverTime().plusSeconds(12), q.newest(), false, "r")},
                new Object[]{"hasn't changed", (UnaryOperator<Market.Quote>) q -> new Market.Quote(q.bid(), 1.0, q.ask(), 1.0, q.asked(), q.answered(), q.serverTime(), q.serverTime().minusSeconds(61), false, "r")},
                new Object[]{"before 01:00", (UnaryOperator<Market.Quote>) q -> new Market.Quote(q.bid(), 1.0, q.ask(), 1.0, q.asked(), q.answered(), q.serverTime().minusSeconds(3), q.newest(), false, "r")});
        for (Object[] b : bad) {
            Path was = dir;
            dir = Files.createDirectory(was.resolve("b" + n++));
            market = new Pretend(EngineTest::story);
            open(K);
            tick("2027-01-01T00:02:00Z");
            @SuppressWarnings("unchecked") var bend = (UnaryOperator<Market.Quote>) b[1];
            rejected((String) b[0], bend);
            market.bend = q -> q;
            tick("2027-01-01T01:00:30Z");
            assertThat(of("FILL").stream().filter(e -> e.text("book").contains("QUOTE"))).hasSize(8).allMatch(e -> e.data().get("delaySeconds").equals(30L));
            journal.close();
            dir = was;
        }
    }

    @Test void tooFewCoinsOfferedIsSkippedPerAccount() throws IOException {
        open(K);
        market.size = 200.0 / 51_000;                          // enough for 75 and 125 dollars, not for 250
        tick("2027-01-01T00:02:00Z");
        tick("2027-01-01T01:00:00Z");
        assertThat(event("FILL|" + book(Settings.Model.QUOTE, 25) + "|BTC|2027-01-01")).isNotNull();
        assertThat(event("FILL|" + book(Settings.Model.QUOTE, 50) + "|BTC|2027-01-01")).isNull();
        assertThat(event("SKIP|" + book(Settings.Model.QUOTE, 50) + "|BTC|2027-01-01|2027-01-01T01:00:00Z").number("needed")).isGreaterThan(200.0 / 51_000);
        market.size = 1e9;
        tick("2027-01-01T01:00:30Z");
        assertThat(event("FILL|" + book(Settings.Model.QUOTE, 100) + "|BTC|2027-01-01")).isNotNull();
    }

    @Test void theMarketsSmallestOrderAndStepAreRespected() throws IOException {
        market.limits = new Market.Limits(true, "0.001", 0.0001, 5, "r");
        open(K);
        tick("2027-01-01T00:02:00Z");
        tick("2027-01-01T01:00:00Z");
        assertThat(event("FILL|" + book(Settings.Model.QUOTE, 15) + "|BTC|2027-01-01").number("coins")).isEqualTo(0.001);
        journal.close();
        Files.delete(dir.resolve("journal.jsonl"));
        market.limits = new Market.Limits(true, "0.001", 0.002, 5, "r");
        open(K);
        tick("2027-01-01T00:02:00Z");
        tick("2027-01-01T01:00:00Z");
        assertThat(event("MISS|" + book(Settings.Model.QUOTE, 15) + "|BTC|2027-01-01").text("reason")).contains("smallest order");
        assertThat(event("FILL|" + book(Settings.Model.QUOTE, 100) + "|BTC|2027-01-01")).isNotNull();
    }

    @Test void aHaltedMarketGivesNoFill() throws IOException {
        market.limits = new Market.Limits(false, "0.001", 0.0001, 5, "r");
        open(K);
        through(S, S);
        tick("2027-01-02T00:02:00Z");
        assertThat(event("MISS|" + book(Settings.Model.QUOTE, 15) + "|BTC|2027-01-01").text("reason")).contains("halted");
    }

    @Test void withoutAQuoteTheOrderIsMissedAndNeverFilledLater() throws IOException {
        open(K);
        tick("2027-01-01T00:02:00Z");
        market.down = true;
        tick("2027-01-01T01:00:00Z");
        tick("2027-01-01T01:20:00Z");
        tick("2027-01-01T23:59:30Z");
        market.down = false;
        tick("2027-01-02T00:02:00Z");
        Event m = event("MISS|" + book(Settings.Model.QUOTE, 15) + "|BTC|2027-01-01");
        assertThat(m.text("reason")).isEqualTo("no quote was read that day");
        assertThat(of("FILL").stream().filter(e -> e.text("book").contains("QUOTE"))).isEmpty();
        assertThat(event("FILL|" + book(Settings.Model.PAST, 15) + "|BTC|2027-01-01")).isNotNull();       // its price is defined by the candle
        assertThat(of("ALERT").stream().map(e -> e.text("text"))).anyMatch(t -> t.contains("no usable answer")).anyMatch(t -> t.contains("order of 2027-01-01 missed"));
    }

    @Test void afterDaysOffQuoteOrdersAreMissedAndPastOnesCaughtUp() throws IOException {
        open(K);
        tick("2027-01-01T00:02:00Z");
        tick("2027-01-08T15:00:00Z");                          // off for a week
        for (int i = 1; i < 12; i++) tick("2027-01-08T15:" + String.format("%02d", i * 5) + ":00Z");
        assertThat(engine.ledger().decided.get(Settings.Venue.KRAKEN)).isEqualTo(LocalDate.of(2027, 1, 8));
        assertThat(event("MISS|" + book(Settings.Model.QUOTE, 15) + "|BTC|2027-01-01")).isNotNull();
        assertThat(of("DECISION").stream().filter(e -> e.day().equals(LocalDate.of(2027, 1, 4)))).allMatch(e -> e.yes("late"));
        assertThat(event("FILL|" + book(Settings.Model.PAST, 15) + "|BTC|2027-01-06").text("side")).isEqualTo("SELL");
        for (Event f : of("FILL")) if (f.text("book").contains("QUOTE")) assertThat(f.day()).isEqualTo(LocalDate.of(2027, 1, 8));
        assertThat(Audit.of(journal.events()).problems()).isEmpty();
    }

    @Test void aMissingCloseStopsTheDecisionAndTheTwentyDaysAfterIt() throws IOException {
        Pretend.Close holes = (v, c, d) -> d.equals(S.plusDays(1)) && c == 0 ? Double.NaN : story(v, c, d);
        for (boolean zero : new boolean[]{true, false}) {      // a candle with 0 trades and no candle at all are the same
            market = new Pretend(holes);
            market.zeroCandles = zero;
            open(K);
            through(S, S.plusDays(5));
            tick("2027-01-03T00:02:00Z");
            assertThat(event("DECISION|" + book(Settings.Model.PAST, 15) + "|BTC|2027-01-03").text("action")).isEqualTo("NO DECISION");
            assertThat(event("DAY|" + book(Settings.Model.PAST, 15) + "|2027-01-02").yes("oldPriceUsed")).isTrue();
            assertThat(event("DECISION|" + book(Settings.Model.PAST, 15) + "|BTC|2027-01-06").text("action")).isEqualTo("SELL");   // a sale uses the closes there are
            assertThat(event("CLOSE|KRAKEN|BTC|2027-01-02").yes("missing")).isTrue();
            journal.close();
            Files.delete(dir.resolve("journal.jsonl"));
        }
    }

    @Test void aLateCloseIsAwaitedUntil0055() throws IOException {
        open(K);
        market.absent.add("BTC 2026-12-31");
        tick("2027-01-01T00:02:00Z");
        tick("2027-01-01T00:20:00Z");
        assertThat(of("DECISION")).isEmpty();
        tick("2027-01-01T00:55:00Z");
        assertThat(event("DECISION|" + book(Settings.Model.PAST, 15) + "|BTC|2027-01-01").text("action")).isEqualTo("NO DECISION");
        market.absent.clear();                                   // it appears later: the record stays as it was
        through(S, S.plusDays(1));
        assertThat(event("CLOSE|KRAKEN|BTC|2026-12-31").yes("missing")).isTrue();
    }

    @Test void neverMoreThanTheCashAndSalesPayForPurchases() throws IOException {
        // Both coins break out on the 1st: all the money. Bitcoin falls out on the day ether, sold before, breaks out again.
        market = new Pretend((v, c, d) -> { long i = d.toEpochDay() - S.toEpochDay(); return c == 0 ? (i < -1 ? 100 : i < 9 ? 110 : 50) : i < -1 ? 100 : i < 3 ? 110 : i < 9 ? 90 : 200; });
        open(K);
        through(S, S.plusDays(12));
        Book full = engine.ledger().books.get(book(Settings.Model.QUOTE, 100));
        Event both = event("DAY|" + full.id + "|2027-01-01");
        assertThat(both.number("cash")).isBetween(0.0, 0.01);
        Event sale = event("FILL|" + full.id + "|BTC|2027-01-11"), purchase = event("FILL|" + full.id + "|ETH|2027-01-11");
        assertThat(sale.text("side") + purchase.text("side")).isEqualTo("SELLBUY");
        for (Event e : of("DAY")) assertThat(e.number("cash")).isGreaterThan(-1e-9);
        assertThat(Audit.of(journal.events()).problems()).isEmpty();
    }

    /** On 11 January bitcoin is sold and ether bought, and the account with all its money in coins needs the sale first. */
    void swap(java.util.function.Consumer<Pretend> trouble) throws IOException {
        market = new Pretend((v, c, d) -> { long i = d.toEpochDay() - S.toEpochDay(); return c == 0 ? (i < -1 ? 100 : i < 9 ? 110 : 105) : i < -1 ? 100 : i < 3 ? 110 : i < 9 ? 90 : 200; });
        open(K);
        through(S, S.plusDays(9));
        trouble.accept(market);
        tick("2027-01-11T00:02:00Z");
    }

    @Test void aPurchaseWaitsForALaterSaleInThePastModel() throws IOException {
        swap(m -> { for (int h = 1; h < 5; h++) m.noTrades.add("BTC 2027-01-11T0" + h); });
        String b = book(Settings.Model.PAST, 100);
        tick("2027-01-11T02:02:00Z");
        assertThat(event("BAR|KRAKEN|ETH|2027-01-11")).isNotNull();
        assertThat(event("FILL|" + b + "|ETH|2027-01-11")).isNull();
        tick("2027-01-11T06:02:00Z");
        double wanted = event("DECISION|" + b + "|ETH|2027-01-11").number("target");
        assertThat(event("FILL|" + b + "|BTC|2027-01-11").text("time")).isEqualTo("2027-01-11T05:00:00Z");
        assertThat(event("FILL|" + b + "|ETH|2027-01-11").number("value")).isCloseTo(wanted, within(wanted * 0.01));   // the whole order, thanks to the sale
        assertThat(event("FILL|" + b + "|ETH|2027-01-11").text("time")).isEqualTo("2027-01-11T01:00:00Z");
    }

    @Test void aPurchaseWaitsForASaleOnlyWhenTheCashIsShort() throws IOException {
        swap(m -> m.bend = q -> q.bid() < 107 ? new Market.Quote(q.bid(), 0.0001, q.ask(), 1e9, q.asked(), q.answered(), q.serverTime(), q.newest(), false, "r") : q);   // nobody buys bitcoin yet
        tick("2027-01-11T01:00:00Z");
        assertThat(event("FILL|" + book(Settings.Model.QUOTE, 15) + "|ETH|2027-01-11")).isNotNull();    // enough cash without the sale
        assertThat(event("FILL|" + book(Settings.Model.QUOTE, 100) + "|ETH|2027-01-11")).isNull();
        market.bend = q -> q;
        tick("2027-01-11T01:00:30Z");
        double wanted = event("DECISION|" + book(Settings.Model.QUOTE, 100) + "|ETH|2027-01-11").number("target");
        assertThat(event("FILL|" + book(Settings.Model.QUOTE, 100) + "|ETH|2027-01-11").number("value")).isCloseTo(wanted, within(wanted * 0.02));
    }

    @Test void saleAndPurchaseHappenInTheSameRound() throws IOException {
        swap(m -> { });
        tick("2027-01-11T01:00:00Z");
        Event e = event("FILL|" + book(Settings.Model.QUOTE, 100) + "|ETH|2027-01-11");
        assertThat(e.data().get("delaySeconds")).isEqualTo(0L);
        assertThat(e.number("value")).isGreaterThan(0.95 * event("DECISION|" + book(Settings.Model.QUOTE, 100) + "|ETH|2027-01-11").number("target"));
    }

    @Test void troubleAtOneMarketDoesNotStopTheOther() throws IOException {
        open(BOTH);
        market.downOnly = Settings.Venue.KRAKEN;
        through(S, S.plusDays(2));
        assertThat(of("DECIDED").stream().filter(e -> e.venue() == Settings.Venue.BINANCE)).hasSize(3);
        assertThat(of("DECISION").stream().filter(e -> e.text("book").startsWith("KRAKEN"))).isNotEmpty().allMatch(e -> e.text("action").equals("NO DECISION"));
        assertThat(of("FILL")).isNotEmpty().allMatch(e -> e.text("book").startsWith("BINANCE"));
    }

    /** Stop after every single line of the journal, start again, and end with the same accounts and nothing twice. */
    @Test void aStopAnywhereChangesNothing() throws IOException {
        open(BOTH);
        List<Integer> lengths = new ArrayList<>();
        through(S, S.plusDays(6));
        List<Event> whole = journal.events();
        journal.close();
        List<String> lines = Files.readAllLines(dir.resolve("journal.jsonl"));
        assertThat(lines).hasSize(whole.size());
        for (int cut = 1; cut < lines.size(); cut++) {
            Path f = dir.resolve("cut.jsonl");
            Files.write(f, lines.subList(0, cut));
            String from = whole.get(cut - 1).recorded();
            try (Journal j = new Journal(f, false)) {
                Engine e = new Engine(j, market, BOTH, ALL, S, at(from), x -> { });
                for (LocalDate d = S; !d.isAfter(S.plusDays(6)); d = d.plusDays(1)) for (String t : List.of("00:00:00", "00:02:00", "00:59:30", "01:00:00", "01:00:30", "02:02:00", "12:00:00", "23:59:30")) {
                    Instant now = at(d + "T" + t + "Z");
                    if (now.isBefore(at(from))) continue;       // the program comes back at the moment it stopped
                    market.now = now;
                    e.tick(now);
                }
                assertThat(Audit.of(j.events()).problems()).as("cut after line %s", cut).isEmpty();
                for (Event x : whole) if (x.type().equals("DAY") || x.type().equals("FILL")) assertThat(j.get(x.id()).data().toString()).as("cut after line %s", cut).isEqualTo(x.data().toString());
                assertThat(j.events().stream().filter(x -> x.type().equals("FILL")).count()).isEqualTo(whole.stream().filter(x -> x.type().equals("FILL")).count());
            }
        }
    }

    @Test void otherSettingsOrAChangedJournalDoNotStart() throws IOException {
        open(K);
        through(S, S);
        journal.close();
        try (Journal j = new Journal(dir.resolve("journal.jsonl"), false)) {
            assertThatThrownBy(() -> new Engine(j, market, BOTH, ALL, S, market.now, e -> { })).hasMessageContaining("other settings");
        }
        List<String> l = new ArrayList<>(Files.readAllLines(dir.resolve("journal.jsonl")));
        int i = 0;
        while (!l.get(i).contains("\"type\":\"FILL\"")) i++;
        l.set(i, l.get(i).replaceFirst("\"fee\":[0-9.E-]+", "\"fee\":0.5"));
        Files.write(dir.resolve("changed.jsonl"), l);
        assertThat(Audit.of(Journal.readOnly(dir.resolve("changed.jsonl"))).problems()).isNotEmpty();
    }

    @Test void delaysAreMeasuredFromOneOClock() throws IOException {
        open(K);
        tick("2027-01-01T00:02:00Z");
        tick("2027-01-01T09:30:00Z");
        assertThat(event("FILL|" + book(Settings.Model.QUOTE, 15) + "|BTC|2027-01-01").data().get("delaySeconds")).isEqualTo(Duration.ofMinutes(510).toSeconds());
    }
}
