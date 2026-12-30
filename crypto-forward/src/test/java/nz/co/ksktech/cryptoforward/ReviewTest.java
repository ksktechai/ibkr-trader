package nz.co.ksktech.cryptoforward;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The findings of the external review of d81e332. The first seven tests were written before the correction and seen to fail. */
class ReviewTest {
    static final LocalDate S = LocalDate.of(2027, 1, 1);
    static final List<Settings.Venue> K = List.of(Settings.Venue.KRAKEN), BOTH = List.of(Settings.Venue.values());
    static final String DAY = "2027-01-11";
    @TempDir Path dir;
    Pretend market;
    Journal journal;
    Engine engine;
    List<Settings.Venue> venues;

    void open(List<Settings.Venue> v, Pretend m) throws IOException {
        market = m;
        venues = v;
        market.now = Instant.parse("2026-12-31T12:00:00Z");
        start();
    }

    void start() throws IOException {
        journal = new Journal(dir.resolve("journal.jsonl"), false);
        engine = new Engine(journal, market, venues, List.of(Settings.Model.values()), S, market.now, e -> { });
    }

    void tick(String s) throws IOException { market.now = Instant.parse(s); engine.tick(market.now); }

    void through(LocalDate from, LocalDate to) throws IOException {
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) for (String t : List.of("00:02:00", "01:00:00", "01:00:30", "02:02:00", "12:00:00", "23:59:30")) tick(d + "T" + t + "Z");
    }

    Event fill(int share, String coin, String day) { return journal.get("FILL|KRAKEN.QUOTE.C2-" + share + "|" + coin + "|" + day); }

    List<Event> of(String type) { return journal.events().stream().filter(e -> e.type().equals(type)).toList(); }

    void noProblems() { assertThat(Audit.of(journal.events()).problems()).isEmpty(); }

    /** On 11 January one coin is sold and the other bought. The account with all its money in coins can't buy without the sale. */
    void swap(String sold) throws IOException {
        int s = Settings.COINS.indexOf(sold);
        open(K, new Pretend((v, c, d) -> { long i = d.toEpochDay() - S.toEpochDay(); return c == s ? (i < -1 ? 100 : i < 9 ? 110 : 105) : i < -1 ? 100 : i < 3 ? 110 : i < 9 ? 90 : 200; }));
        through(S, S.plusDays(9));
        tick(DAY + "T00:02:00Z");
    }

    // 1. A purchase can use money that arrived after its quoted price

    @Test void aPurchaseNeverUsesMoneyThatCameAfterItsPrice() throws IOException {
        for (String sold : Settings.COINS) {
            String bought = sold.equals("BTC") ? "ETH" : "BTC";
            swap(sold);
            market.later.put(bought, Duration.ofSeconds(1));    // the purchase's price is there first, the sale's 3 seconds later
            market.later.put(sold, Duration.ofSeconds(4));
            tick(DAY + "T01:00:00Z");
            Event sale = fill(100, sold, DAY), early = fill(100, bought, DAY);
            assertThat(sale.text("side")).isEqualTo("SELL");
            assertThat(early).as("sold %s: a purchase in the same round would pay with money that wasn't there yet", sold).isNull();
            assertThat(fill(15, bought, DAY).text("time")).isEqualTo(DAY + "T01:00:01.200Z");      // enough cash of its own: nothing to wait for
            tick(DAY + "T01:00:30Z");
            Event purchase = fill(100, bought, DAY);
            Event quote = journal.get(purchase.text("source"));
            assertThat(Instant.parse(quote.text("asked"))).isAfterOrEqualTo(Instant.parse(sale.text("time")));
            double target = journal.get("DECISION|KRAKEN.QUOTE.C2-100|" + bought + "|" + DAY).number("target");
            assertThat(purchase.number("value")).isGreaterThan(0.95 * target);
            noProblems();
            journal.close();
            Files.delete(dir.resolve("journal.jsonl"));
        }
    }

    @Test void theSameAfterARestartBehindTheSale() throws IOException {
        swap("ETH");
        market.later.put("BTC", Duration.ofSeconds(1));
        market.later.put("ETH", Duration.ofSeconds(4));
        tick(DAY + "T01:00:00Z");
        journal.close();
        List<String> lines = Files.readAllLines(dir.resolve("journal.jsonl"));
        int cut = 0;
        while (!lines.get(cut).contains("\"FILL|KRAKEN.QUOTE.C2-100|ETH|" + DAY)) cut++;
        Files.write(dir.resolve("journal.jsonl"), lines.subList(0, cut + 1));                         // the power went right after the sale
        market.now = Instant.parse(DAY + "T01:00:00Z");
        start();
        tick(DAY + "T01:00:00Z");                                                                     // the clock gives the same early price again
        assertThat(fill(100, "BTC", DAY)).isNull();
        tick(DAY + "T01:00:30Z");
        assertThat(fill(100, "BTC", DAY).text("time")).isEqualTo(DAY + "T01:00:31.200Z");
        noProblems();
    }

    // 2. A good quote can be discarded because a different request failed

    /** Both coins break out on 1 January. The good coin costs 100 in the first round and 110 in the next. */
    void bothSignal(String good) throws IOException {
        int g = Settings.COINS.indexOf(good);
        Pretend m = new Pretend((v, c, d) -> d.isBefore(S.minusDays(1)) ? 90 : 100);
        open(K, m);
        m.bend = q -> m.now.isBefore(Instant.parse("2027-01-01T01:00:30Z")) ? q : new Market.Quote(q.bid() * 1.1, q.bidSize(), q.ask() * 1.1, q.askSize(), q.asked(), q.answered(), q.serverTime(), q.newest(), false, "r");
        tick("2027-01-01T00:02:00Z");
    }

    @Test void aGoodQuoteIsUsedWhenTheOtherCoinFails() throws IOException {
        for (String good : Settings.COINS) for (String what : List.of("quote ", "limits ")) {
            String bad = good.equals("BTC") ? "ETH" : "BTC";
            bothSignal(good);
            market.failing.add(what + bad);
            tick("2027-01-01T01:00:00Z");
            tick("2027-01-01T01:00:30Z");
            assertThat(fill(15, good, "2027-01-01")).as("%s fails for %s", what, bad).isNotNull();
            assertThat(fill(15, good, "2027-01-01").number("paid")).isBetween(100.0, 100.2);
            assertThat(fill(15, bad, "2027-01-01")).isNull();
            assertThat(of("MISS")).isEmpty();
            market.failing.clear();
            tick("2027-01-01T01:01:00Z");
            assertThat(fill(15, bad, "2027-01-01").number("paid")).isBetween(110.0, 110.2);           // never the old price
            noProblems();
            journal.close();
            Files.delete(dir.resolve("journal.jsonl"));
        }
    }

    @Test void aFailingHourlyCandleDoesNotHoldBackQuotes() throws IOException {
        for (String bad : Settings.COINS) {
            bothSignal("BTC");
            market.bend = q -> q.asked().isBefore(Instant.parse("2027-01-01T02:02:00Z")) ? new Market.Quote(q.bid(), 0.0, q.ask(), 1.0, q.asked(), q.answered(), q.serverTime(), q.newest(), false, "r") : q;
            tick("2027-01-01T01:00:00Z");                                                             // no usable quote yet
            market.failing.add("HOUR " + bad);
            tick("2027-01-01T02:02:00Z");
            assertThat(fill(15, "BTC", "2027-01-01")).as("hour of %s fails", bad).isNotNull();
            assertThat(fill(15, "ETH", "2027-01-01")).isNotNull();
            String good = bad.equals("BTC") ? "ETH" : "BTC";
            assertThat(journal.get("FILL|KRAKEN.PAST.C2-15|" + good + "|2027-01-01")).isNotNull();
            assertThat(journal.get("FILL|KRAKEN.PAST.C2-15|" + bad + "|2027-01-01")).isNull();
            noProblems();
            journal.close();
            Files.delete(dir.resolve("journal.jsonl"));
        }
    }

    @Test void twoSalesDoNotWaitForEachOther() throws IOException {
        for (String bad : Settings.COINS) {
            open(K, new Pretend((v, c, d) -> { long i = d.toEpochDay() - S.toEpochDay(); return i < -1 ? 90 : i < 4 ? 100 : 80; }));
            through(S, S.plusDays(4));
            tick("2027-01-06T00:02:00Z");
            market.failing.add("quote " + bad);
            tick("2027-01-06T01:00:00Z");
            String good = bad.equals("BTC") ? "ETH" : "BTC";
            assertThat(fill(100, good, "2027-01-06")).as("%s fails", bad).isNotNull();
            assertThat(fill(100, good, "2027-01-06").text("side")).isEqualTo("SELL");
            assertThat(fill(100, bad, "2027-01-06")).isNull();
            noProblems();
            journal.close();
            Files.delete(dir.resolve("journal.jsonl"));
        }
    }

    // 3. A continuing candle outage can avoid the 15-minute alert

    List<Event> silent() { return of("ALERT").stream().filter(e -> e.text("text").contains("has given no usable answer")).toList(); }

    @Test void aCandleOutageRaisesOneAlertAfterFifteenMinutes() throws IOException {
        open(BOTH, new Pretend((v, c, d) -> 100));
        market.failing.add("DAY BTC");
        for (Instant t = Instant.parse("2027-01-01T00:02:00Z"); t.isBefore(Instant.parse("2027-01-01T00:17:00Z")); t = t.plusSeconds(30)) tick(t.toString());
        assertThat(silent()).isEmpty();
        for (Instant t = Instant.parse("2027-01-01T00:17:00Z"); t.isBefore(Instant.parse("2027-01-01T00:40:00Z")); t = t.plusSeconds(30)) tick(t.toString());
        assertThat(silent()).hasSize(2).allMatch(e -> e.recorded().equals("2027-01-01T00:17:00Z"));    // one for each market
        market.failing.clear();
        for (Instant t = Instant.parse("2027-01-01T00:40:00Z"); t.isBefore(Instant.parse("2027-01-01T00:50:00Z")); t = t.plusSeconds(30)) tick(t.toString());
        assertThat(of("DECIDED")).hasSize(2);
        assertThat(silent()).hasSize(2);
        market.failing.add("DAY BTC");                                                                // the next night: a new outage counts from its own start
        for (Instant t = Instant.parse("2027-01-02T00:02:00Z"); t.isBefore(Instant.parse("2027-01-02T00:17:00Z")); t = t.plusSeconds(30)) tick(t.toString());
        assertThat(silent()).hasSize(2);
        tick("2027-01-02T00:17:00Z");
        assertThat(silent()).hasSize(4);
    }

    // 4. Summary statistics can mix two reporting dates

    Report.Line line(String book) { return Report.lines(journal.events()).stream().filter(l -> l.book().id.equals(book)).findFirst().orElseThrow(); }

    @Test void theSummaryStopsAtTheLastFinishedDay() throws IOException {
        open(K, new Pretend(EngineTest::story));
        through(S, S.plusDays(4));
        tick("2027-01-06T00:02:00Z");
        Report.Line before = line("KRAKEN.QUOTE.C2-15");
        tick("2027-01-06T01:00:00Z");                                                                 // bitcoin is sold, the day still runs
        assertThat(fill(15, "BTC", "2027-01-06").text("side")).isEqualTo("SELL");
        Report.Line now = line("KRAKEN.QUOTE.C2-15");
        assertThat(now.trips()).isZero();
        assertThat(now.fills()).isEqualTo(before.fills());
        assertThat(now.allFees()).isEqualTo(before.allFees());
        assertThat(now.equity()).isEqualTo(before.equity());
        tick("2027-01-07T00:02:00Z");
        assertThat(line("KRAKEN.QUOTE.C2-15").trips()).isEqualTo(1);
    }

    // Written after the corrections: they cover new code or were true before

    @Test void aMarketThatIsBehindIsShownWithItsOwnDate() throws IOException {
        open(BOTH, new Pretend(EngineTest::story));
        through(S, S.plusDays(2));
        market.downOnly = Settings.Venue.KRAKEN;
        tick("2027-01-04T00:30:00Z");                           // before 00:55 Kraken may still answer
        assertThat(line("KRAKEN.QUOTE.C2-15").through()).isEqualTo(S.plusDays(1));
        assertThat(line("BINANCE.QUOTE.C2-15").through()).isEqualTo(S.plusDays(2));
        assertThat(line("KRAKEN.QUOTE.C2-15").finished()).isEqualTo(2);
        Report.write(journal.events(), dir.resolve("tables"));
        assertThat(Files.readString(dir.resolve("tables/REPORT.md"))).contains("| C2-15 (primary) | 2 | 2027-01-02 |").contains("| C2-15 (primary) | 3 | 2027-01-03 |");
    }

    @Test void theOutageCountSurvivesARestart() throws IOException {
        open(K, new Pretend((v, c, d) -> 100));
        market.failing.add("DAY ETH");
        tick("2027-01-01T00:02:00Z");
        tick("2027-01-01T00:07:00Z");
        journal.close();
        market.now = Instant.parse("2027-01-01T00:16:30Z");
        start();
        tick("2027-01-01T00:16:30Z");
        assertThat(silent()).isEmpty();
        tick("2027-01-01T00:17:00Z");
        tick("2027-01-01T00:17:30Z");
        assertThat(silent()).hasSize(1);
        assertThat(silent().getFirst().text("text")).contains("KRAKEN ETH daily candles").contains("2027-01-01T00:02:00Z");
    }

    @Test void anOutageEndsWhenNothingWaitsForItAnyMore() throws IOException {
        bothSignal("BTC");
        market.failing.add("quote ETH");
        tick("2027-01-01T23:50:00Z");
        tick("2027-01-02T00:00:00Z");                                                                 // the order's day is over
        tick("2027-01-02T00:02:00Z");
        assertThat(of("FAILING_OVER").getLast().text("why")).isEqualTo("nothing waits for it");
        tick("2027-01-02T00:30:00Z");
        assertThat(silent()).isEmpty();
        assertThat(journal.get("MISS|KRAKEN.QUOTE.C2-15|ETH|2027-01-01").text("reason")).isEqualTo("no quote was read that day");
    }

    @Test void troubleWithTheJournalStopsTheProgram() throws IOException {
        open(K, new Pretend(EngineTest::story));
        journal.close();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tick("2027-01-01T00:02:00Z")).isInstanceOf(IOException.class);
    }

    /** The program stops after the first account's fill and comes back five minutes later to other prices. */
    @Test void aLateRestartInTheMiddleOfTheAccounts() throws IOException {
        bothSignal("BTC");
        tick("2027-01-01T01:00:00Z");
        journal.close();
        List<String> lines = Files.readAllLines(dir.resolve("journal.jsonl"));
        int cut = 0;
        while (!lines.get(cut).contains("\"id\":\"FILL|KRAKEN.QUOTE.C2-15|BTC")) cut++;
        Files.write(dir.resolve("journal.jsonl"), lines.subList(0, cut + 1));
        market.now = Instant.parse("2027-01-01T01:05:00Z");
        start();
        tick("2027-01-01T01:05:00Z");
        tick("2027-01-01T01:05:30Z");
        List<Event> fills = of("FILL").stream().filter(e -> e.text("coin").equals("BTC")).toList();
        assertThat(fills).hasSize(8);
        for (Event f : fills) {
            boolean first = f.text("book").equals("KRAKEN.QUOTE.C2-15");
            assertThat(f.text("source")).isEqualTo("QUOTE|KRAKEN|BTC|2027-01-01T01:0" + (first ? "0" : "5") + ":00Z");
            assertThat(f.data().get("delaySeconds").toString()).isEqualTo(first ? "0" : "300");
            assertThat(f.number("reference")).isEqualTo(first ? 100 : 110, org.assertj.core.api.Assertions.within(1e-9));
        }
        noProblems();
    }

    @Test void smallOffersAreCountedPerOrderAndPerQuote() throws IOException {
        bothSignal("BTC");
        market.failing.add("quote ETH");
        int[] n = {0};
        market.bend = q -> {      // three times half a coin at 100 and plenty at 101, then plenty at 99
            boolean thin = n[0] < 3;
            String name = "book" + n[0]++ + ".json";
            try {
                Files.writeString(dir.resolve(name), "{\"lastUpdateId\":1,\"bids\":[[\"98\",\"9\"]],\"asks\":" + (thin ? "[[\"100\",\"0.5\"],[\"101\",\"9\"]]" : "[[\"99\",\"9\"]]") + "}");
            } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
            return new Market.Quote(98.0, 9.0, thin ? 100.0 : 99.0, thin ? 0.5 : 9.0, q.asked(), q.answered(), q.serverTime(), q.newest(), false, name);
        };
        for (String t : List.of("01:00:00", "01:00:30", "01:01:00", "01:01:30", "01:02:00")) tick("2027-01-01T" + t + "Z");
        List<SmallOffers.Order> o = SmallOffers.orders(journal.events(), dir).stream().filter(x -> x.book().equals("KRAKEN.QUOTE.C2-15")).toList();
        assertThat(o).hasSize(1);
        assertThat(o.getFirst().rejections()).isEqualTo(3);
        assertThat(o.getFirst().waited()).isEqualTo(90);
        double needed = o.getFirst().needed();
        assertThat(needed).isEqualTo(75 / 1.008 / 100, org.assertj.core.api.Assertions.within(1e-7));
        double atOnce = (0.5 * 100 + (needed - 0.5) * 101) / needed;
        assertThat(o.getFirst().atOnce()).isEqualTo(atOnce, org.assertj.core.api.Assertions.within(1e-9));
        assertThat(o.getFirst().effect()).isEqualTo(needed * (99 - atOnce), org.assertj.core.api.Assertions.within(1e-9));
        assertThat(of("FILL").stream().filter(e -> e.text("book").equals("KRAKEN.QUOTE.C2-15") && e.text("coin").equals("BTC"))).hasSize(1);
        assertThat(of("SKIP").stream().filter(e -> e.text("book").equals("KRAKEN.QUOTE.C2-15")).map(e -> e.text("source")).distinct()).hasSize(3);
        assertThat(SmallOffers.atOnce(dir.resolve("book0.json"), true, 10)).isNull();                 // the saved levels aren't enough
        assertThat(SmallOffers.pairs(journal.events())).hasSize(4).allMatch(SmallOffers.Pair::same);
        noProblems();
    }

    /** The stressed order needs fewer coins, so it can fit an offer that is too small for the plain one. */
    @Test void aStressedOrderThatFitsASmallerOfferIsMarked() throws IOException {
        bothSignal("BTC");
        market.failing.add("quote ETH");
        market.size = 0.74;       // plain: 0.744 coins, stressed: 0.738
        market.gap = 0.0001;
        tick("2027-01-01T01:00:00Z");
        market.size = 9;
        tick("2027-01-01T01:00:30Z");
        assertThat(SmallOffers.pairs(journal.events()).stream().filter(p -> p.share() == 15)).hasSize(1).noneMatch(SmallOffers.Pair::same);
        assertThat(SmallOffers.pairs(journal.events()).stream().filter(p -> p.share() == 100)).allMatch(SmallOffers.Pair::same);
    }

    /** The check of a finished journal finds a purchase that used money from the future. */
    @Test void theAuditFindsMoneyFromTheFuture() throws IOException {
        swap("ETH");
        market.later.put("BTC", Duration.ofSeconds(1));
        market.later.put("ETH", Duration.ofSeconds(4));
        tick(DAY + "T01:00:00Z");
        List<Event> all = new java.util.ArrayList<>(journal.events());
        Event quote = journal.get("QUOTE|KRAKEN|BTC|" + DAY + "T01:00:01Z"), limits = journal.get("LIMITS|KRAKEN|BTC|" + DAY);
        Book b = engine.ledger().books.get("KRAKEN.QUOTE.C2-100");
        all.add(engine.ledger().fill(b, 0, Ledger.quote(Settings.Venue.KRAKEN, b.model, "BUY", quote, limits), DAY + "T01:00:00Z"));
        assertThat(Audit.of(all).problems()).hasSize(1).first().asString().contains("money that came after its price");
    }

    // Second review, of 4ed16c0: a failed request for daily candles could hold back the other coin beyond 00:55 UTC

    String action(String coin, String day) { return journal.get("DECISION|KRAKEN.QUOTE.C2-15|" + coin + "|" + day).text("action"); }

    boolean decided(String day) { return journal.get("DECIDED|KRAKEN|" + day) != null; }

    void every30Seconds(String from, String to) throws IOException {
        for (Instant t = Instant.parse(from); !t.isAfter(Instant.parse(to)); t = t.plusSeconds(30)) tick(t.toString());
    }

    void again() throws IOException { journal.close(); Files.delete(dir.resolve("journal.jsonl")); }

    /** The very first night, with no earlier close of the failing coin at all. */
    @Test void aFailedDailyRequestHoldsTheOtherCoinOnlyUntil0055() throws IOException {
        for (String good : Settings.COINS) {
            String bad = good.equals("BTC") ? "ETH" : "BTC";
            open(K, new Pretend((v, c, d) -> d.isBefore(S.minusDays(1)) ? 90 : 100));
            market.failing.add("DAY " + bad);
            every30Seconds("2027-01-01T00:02:00Z", "2027-01-01T00:54:30Z");
            assertThat(decided("2027-01-01")).as("%s fails, before the deadline", bad).isFalse();
            tick("2027-01-01T00:55:00Z");
            assertThat(decided("2027-01-01")).as("%s fails, at the deadline", bad).isTrue();
            assertThat(action(good, "2027-01-01")).isEqualTo("BUY");
            assertThat(action(bad, "2027-01-01")).isEqualTo("NO DECISION");
            tick("2027-01-01T01:00:00Z");
            assertThat(fill(15, good, "2027-01-01").data().get("delaySeconds").toString()).isEqualTo("0");
            assertThat(fill(15, bad, "2027-01-01")).isNull();
            assertThat(journal.get("CLOSE|KRAKEN|" + bad + "|2026-12-31").yes("missing")).isTrue();
            assertThat(silent()).hasSize(1);
            // still nothing the next night: the account is worth its cash and the good coin
            every30Seconds("2027-01-02T00:02:00Z", "2027-01-02T00:55:00Z");
            Event day = journal.get("DAY|KRAKEN.QUOTE.C2-15|2027-01-01");
            assertThat(day.yes("oldPriceUsed")).isTrue();
            assertThat(day.number("equity")).isEqualTo(day.number("cash") + day.number(good.toLowerCase()) * 100, org.assertj.core.api.Assertions.within(1e-9));
            Report.write(journal.events(), dir.resolve("tables-" + good));
            Files.createDirectories(Path.of("target/outage"));   // invented prices; second-opinion/check_journal.py reads them too
            Files.copy(dir.resolve("journal.jsonl"), Path.of("target/outage/" + bad + "-fails.jsonl"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            noProblems();
            again();
        }
    }

    /** A coin that is held keeps its last known price, and is never sold or bought without a close. */
    @Test void aHeldCoinKeepsItsLastPriceWhenItsRequestFails() throws IOException {
        open(K, new Pretend((v, c, d) -> { long i = d.toEpochDay() - S.toEpochDay(); return c == 1 ? (i < -1 ? 90 : 100 + i) : i < 3 ? 90 : 100; }));
        through(S, S.plusDays(3));                              // ether is bought on the 1st
        market.failing.add("DAY ETH");
        every30Seconds("2027-01-05T00:02:00Z", "2027-01-05T00:55:00Z");
        assertThat(action("BTC", "2027-01-05")).isEqualTo("BUY");
        assertThat(action("ETH", "2027-01-05")).isEqualTo("NO DECISION");
        Event day = journal.get("DAY|KRAKEN.QUOTE.C2-15|2027-01-04");
        assertThat(day.number("ethValue")).isEqualTo(day.number("eth") * 102, org.assertj.core.api.Assertions.within(1e-9));     // the close of the 3rd
        assertThat(day.yes("oldPriceUsed")).isTrue();
        market.failing.clear();
        through(S.plusDays(4), S.plusDays(5));
        assertThat(journal.get("CLOSE|KRAKEN|ETH|2027-01-04").yes("missing")).isTrue();              // it stays missing, as registered
        assertThat(journal.get("CLOSE|KRAKEN|ETH|2027-01-05").yes("missing")).isFalse();
        noProblems();
    }

    /** Started again after the deadline, or after days off: one failed request must not turn good closes into missing ones. */
    @Test void afterALateStartAFailureGetsFifteenMinutes() throws IOException {
        for (boolean back : new boolean[]{true, false}) {
            open(K, new Pretend((v, c, d) -> d.isBefore(S.minusDays(1)) ? 90 : 100));
            market.failing.add("DAY ETH");
            every30Seconds("2027-01-01T00:02:00Z", "2027-01-01T00:40:00Z");
            journal.close();
            market.now = Instant.parse("2027-01-01T01:00:00Z");
            start();
            every30Seconds("2027-01-01T01:00:00Z", "2027-01-01T01:04:30Z");
            assertThat(decided("2027-01-01")).isFalse();
            if (back) market.failing.clear();
            every30Seconds("2027-01-01T01:05:00Z", "2027-01-01T01:14:30Z");
            assertThat(decided("2027-01-01")).isEqualTo(back);
            every30Seconds("2027-01-01T01:15:00Z", "2027-01-01T01:15:30Z");
            assertThat(decided("2027-01-01")).isTrue();
            assertThat(action("ETH", "2027-01-01")).isEqualTo(back ? "BUY" : "NO DECISION");
            assertThat(action("BTC", "2027-01-01")).isEqualTo("BUY");
            assertThat(fill(15, "BTC", "2027-01-01")).isNotNull();
            noProblems();
            again();
        }
    }

    @Test void daysOffAndOneFailedRequestLoseNoClose() throws IOException {
        open(K, new Pretend(EngineTest::story));
        through(S, S);
        journal.close();
        market.now = Instant.parse("2027-01-05T15:00:00Z");
        start();
        market.failing.add("DAY BTC");
        market.failing.add("DAY ETH");
        every30Seconds("2027-01-05T15:00:00Z", "2027-01-05T15:03:00Z");
        market.failing.clear();
        every30Seconds("2027-01-05T15:03:30Z", "2027-01-05T15:40:00Z");
        assertThat(decided("2027-01-05")).isTrue();
        assertThat(of("CLOSE")).noneMatch(e -> e.yes("missing"));
        noProblems();
    }

    /** Only yesterday's close has a deadline. The older ones needed at the start are read as soon as the market answers. */
    @Test void olderClosesAreReadLater() throws IOException {
        open(K, new Pretend((v, c, d) -> 100));
        market.failing.add("DAY ETH");
        every30Seconds("2027-01-01T00:02:00Z", "2027-01-01T00:55:00Z");
        assertThat(of("CLOSE").stream().filter(e -> e.text("coin").equals("ETH"))).hasSize(1);
        market.failing.clear();
        tick("2027-01-02T00:02:00Z");
        assertThat(of("CLOSE").stream().filter(e -> e.text("coin").equals("ETH"))).hasSize(21);
        assertThat(of("CLOSE").stream().filter(e -> e.yes("missing"))).hasSize(1);
        noProblems();
    }

    // Found while correcting it: an order at past prices whose hourly candles never come held back the whole next day

    @Test void failedHourlyCandlesHoldTheNextDayOnlyUntil0055() throws IOException {
        for (String good : Settings.COINS) {
            String bad = good.equals("BTC") ? "ETH" : "BTC";
            bothSignal(good);
            market.failing.addAll(List.of("HOUR " + bad, "DAY " + bad));
            for (String t : List.of("01:00:00", "01:00:30", "02:02:00", "12:00:00", "23:59:30")) tick("2027-01-01T" + t + "Z");
            every30Seconds("2027-01-02T00:02:00Z", "2027-01-02T00:54:30Z");
            assertThat(journal.get("MISS|KRAKEN.PAST.C2-15|" + bad + "|2027-01-01")).isNull();
            tick("2027-01-02T00:55:00Z");
            assertThat(decided("2027-01-02")).as("%s fails", bad).isTrue();
            assertThat(journal.get("MISS|KRAKEN.PAST.C2-15|" + bad + "|2027-01-01").text("reason")).contains("no usable answer");
            assertThat(journal.get("FILL|KRAKEN.PAST.C2-15|" + good + "|2027-01-01")).isNotNull();
            assertThat(action(good, "2027-01-02")).isEqualTo("HOLD");
            noProblems();
            again();
        }
    }

    /** Back before the deadline, or after days off: the candle still defines the price, so nothing is missed. */
    @Test void hourlyCandlesThatComeInTimeStillFillTheOrder() throws IOException {
        for (boolean off : new boolean[]{false, true}) {
            bothSignal("BTC");
            market.failing.add("HOUR ETH");
            for (String t : List.of("01:00:00", "02:02:00", "23:59:30")) tick("2027-01-01T" + t + "Z");
            if (off) {
                journal.close();
                market.now = Instant.parse("2027-01-04T09:00:00Z");
                start();
                every30Seconds("2027-01-04T09:00:00Z", "2027-01-04T09:06:00Z");
            } else every30Seconds("2027-01-02T00:00:00Z", "2027-01-02T00:40:00Z");
            market.failing.clear();
            if (off) every30Seconds("2027-01-04T09:06:30Z", "2027-01-04T09:30:00Z"); else every30Seconds("2027-01-02T00:40:30Z", "2027-01-02T00:50:00Z");
            assertThat(journal.get("FILL|KRAKEN.PAST.C2-15|ETH|2027-01-01").text("time")).isEqualTo("2027-01-01T01:00:00Z");
            assertThat(decided(off ? "2027-01-04" : "2027-01-02")).isTrue();
            noProblems();
            again();
        }
    }

    /** A stop after every single line of a night whose deadline passes, and a start at that moment. */
    @Test void aStopAnywhereInSuchANight() throws IOException {
        bothSignal("BTC");
        market.failing.addAll(List.of("HOUR ETH", "DAY ETH"));
        for (String t : List.of("01:00:00", "01:00:30", "02:02:00", "12:00:00", "23:59:30")) tick("2027-01-01T" + t + "Z");
        every30Seconds("2027-01-02T00:02:00Z", "2027-01-02T00:56:00Z");
        List<Event> whole = journal.events();
        journal.close();
        List<String> lines = Files.readAllLines(dir.resolve("journal.jsonl"));
        int from = 0;
        while (whole.get(from).recorded().compareTo("2027-01-02") < 0) from++;
        for (int cut = from; cut < lines.size(); cut++) {
            Files.write(dir.resolve("journal.jsonl"), lines.subList(0, cut));
            String at = whole.get(cut - 1).recorded();
            market.now = Instant.parse(at.compareTo("2027-01-02") < 0 ? "2027-01-02T00:02:00Z" : at);
            start();
            every30Seconds(market.now.toString(), "2027-01-02T01:30:00Z");                         // a start at the deadline gets its 15 minutes, twice at most
            assertThat(decided("2027-01-02")).as("cut after line %s", cut).isTrue();
            for (Event x : whole) if (List.of("DECISION", "MISS", "FILL", "DAY").contains(x.type())) assertThat(journal.get(x.id()).data().keySet()).as("cut after line %s, %s", cut, x.id()).containsAll(x.data().keySet());
            for (Event x : whole) if (x.type().equals("DECISION")) assertThat(journal.get(x.id()).text("action")).isEqualTo(x.text("action"));
            for (Event x : whole) if (x.type().equals("DAY")) assertThat(journal.get(x.id()).data().toString()).isEqualTo(x.data().toString());
            noProblems();
            journal.close();
        }
        journal = new Journal(dir.resolve("other.jsonl"), false);
    }

    // Third review, of 1ee458f: answers that come but can't be used, and the 15 minutes after a restart

    void aDay(String day) throws IOException { for (String t : List.of("01:00:00", "01:00:30", "02:02:00", "12:00:00", "23:59:30")) tick(day + "T" + t + "Z"); }

    /** The market answers, but its clock stands still: the hour never ends, or the day never does. */
    @Test void unusableHourlyAnswersHoldTheNextDayOnlyUntil0055() throws IOException {
        for (String good : Settings.COINS) for (String clock : List.of("2027-01-01T01:30:00Z", "2027-01-01T20:00:00Z")) {
            String bad = good.equals("BTC") ? "ETH" : "BTC";
            bothSignal(good);
            market.stuck.put("HOUR " + bad, Instant.parse(clock));
            if (clock.contains("T20")) for (int h = 1; h < 24; h++) market.absent.add(String.format("%s 2027-01-01T%02d", bad, h));
            aDay("2027-01-01");
            every30Seconds("2027-01-02T00:02:00Z", "2027-01-02T00:54:30Z");
            assertThat(journal.get("MISS|KRAKEN.PAST.C2-15|" + bad + "|2027-01-01")).isNull();
            tick("2027-01-02T00:55:00Z");
            assertThat(decided("2027-01-02")).as("clock of %s stands at %s", bad, clock).isTrue();
            assertThat(journal.get("MISS|KRAKEN.PAST.C2-15|" + bad + "|2027-01-01").text("reason")).contains("no usable answer");
            assertThat(journal.get("FILL|KRAKEN.PAST.C2-15|" + good + "|2027-01-01")).isNotNull();
            assertThat(action(good, "2027-01-02")).isEqualTo("HOLD");
            noProblems();
            again();
        }
    }

    /** Started again every ten minutes: the 15 minutes run on, they don't begin again. */
    @Test void restartsDoNotRenewTheFifteenMinutes() throws IOException {
        for (boolean fails : new boolean[]{true, false}) for (String what : List.of("DAY ETH", "HOUR ETH")) {
            String day = what.startsWith("DAY") ? "2027-01-01" : "2027-01-02";
            if (what.startsWith("DAY")) open(K, new Pretend((v, c, d) -> d.isBefore(S.minusDays(1)) ? 90 : 100)); else bothSignal("BTC");
            if (fails) market.failing.add(what); else market.stuck.put(what, Instant.parse(what.startsWith("DAY") ? "2026-12-31T20:00:00Z" : "2027-01-01T01:30:00Z"));
            if (what.startsWith("HOUR")) aDay("2027-01-01");
            for (String t : List.of("01:00:00", "01:10:00", "01:20:00")) {
                assertThat(decided(day)).as("%s, before %s", what, t).isFalse();
                journal.close();
                market.now = Instant.parse(day + "T" + t + "Z");
                start();
                tick(market.now.toString());
                tick(market.now.plusSeconds(30).toString());
            }
            if (what.startsWith("HOUR") && !decided(day)) tick(day + "T01:25:00Z");
            assertThat(decided(day)).as("%s, %s", what, fails ? "fails" : "unusable").isTrue();
            assertThat(action("BTC", day)).isEqualTo(what.startsWith("DAY") ? "BUY" : "HOLD");
            noProblems();
            again();
        }
    }

    /** An old answer says nothing about a day it can't know yet. */
    @Test void anOldAnswerLosesNoClose() throws IOException {
        open(K, new Pretend((v, c, d) -> d.isBefore(S.minusDays(1)) ? 90 : 100));
        market.stuck.put("DAY ETH", Instant.parse("2026-12-28T12:00:00Z"));                          // the very first night: 21 closes are needed
        every30Seconds("2027-01-01T00:02:00Z", "2027-01-01T00:30:00Z");
        assertThat(of("CLOSE")).noneMatch(e -> e.yes("missing"));
        market.stuck.clear();
        every30Seconds("2027-01-01T00:30:30Z", "2027-01-01T00:40:00Z");
        assertThat(of("CLOSE")).hasSize(42).noneMatch(e -> e.yes("missing"));
        assertThat(action("ETH", "2027-01-01")).isEqualTo("BUY");
        again();
        open(K, new Pretend((v, c, d) -> d.isBefore(S.minusDays(1)) ? 90 : 100));                     // and right after a late start
        market.stuck.put("DAY ETH", Instant.parse("2026-12-31T20:00:00Z"));
        tick("2027-01-01T01:30:00Z");
        market.stuck.clear();
        every30Seconds("2027-01-01T01:30:30Z", "2027-01-01T01:36:00Z");
        assertThat(of("CLOSE")).noneMatch(e -> e.yes("missing"));
        assertThat(action("ETH", "2027-01-01")).isEqualTo("BUY");
        noProblems();
    }
}
