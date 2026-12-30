package nz.co.ksktech.fillcheck;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.fillcheck.FillCheckTest.feed;
import static nz.co.ksktech.fillcheck.FillCheckTest.halt;
import static nz.co.ksktech.fillcheck.FillCheckTest.ny;
import static org.assertj.core.api.Assertions.assertThat;

/** The two false results found by the third independent review of 29 December 2026, through the whole program. Invented prices. */
class ThirdReviewTest {
    @TempDir Path dir;

    /** Lines of the journal as the bot writes them: price as the broker's average, 4 decimals. */
    static String line(String at, String type, long q, String price, String pnl, String detail) {
        return "{\"time\":\"" + ny(at) + "\",\"type\":\"" + type + "\",\"symbol\":\"ABC\",\"quantity\":" + q + ",\"price\":" + price + (pnl == null ? "" : ",\"pnl\":" + pnl) + ",\"detail\":\"" + detail + "\"}";
    }
    static final String SENT = line("09:35:15", "ENTRY_SUBMITTED", 200, "4.85", null, "corr 1 | SMALLCAP ABC: up");
    static final List<String> JOURNAL = List.of(SENT, line("09:35:20", "ENTRY_FILLED", 200, "4.85", null, "order 1"), line("09:45:00", "EXITED", 200, "5.45", "118.00", "take-profit order 2"));

    static int n;
    static Fills.Execution exec(int order, boolean buy, long shares, String price, String at) { return exec("e" + ++n + ".01", order, 777, buy, shares, price, at); }
    static Fills.Execution exec(String id, int order, int contract, boolean buy, long shares, String price, String at) { return new Fills.Execution(id, order, "ABC", contract, buy, shares, new BigDecimal(price), ny(at)); }

    /** Ordinary quotes and plenty of trades at every price the broker reports. */
    static List<Ticks.Trade> plenty(List<Fills.Execution> done) { return done.stream().map(e -> new Ticks.Trade(e.at(), e.price().doubleValue(), 10_000)).toList(); }

    String evening(List<String> journal, List<Fills.Execution> done, List<Ticks.Trade> prints, String... halts) throws Exception {
        Path j = Files.writeString(dir.resolve("journal.jsonl"), String.join("\n", journal) + "\n");
        return Run.once(j, new Store(dir.resolve("own")), () -> new Run.Broker() {
            @Override public List<Fills.Execution> executions() { return done; }
            @Override public Ticks.All<Ticks.Quote> quotes(Fills.Execution e, Instant from, Instant until) {
                List<Ticks.Quote> q = new ArrayList<>();
                for (var x : done.stream().filter(x -> !x.at().isBefore(from) && x.at().isBefore(until) && x.buy() == e.buy()).sorted(java.util.Comparator.comparing(Fills.Execution::at)).toList()) {
                    double p = x.price().doubleValue();
                    q.add(new Ticks.Quote(x.at(), x.buy() ? p - 0.01 : p, x.buy() ? p : p + 0.01));
                }
                return new Ticks.All<>(q, true);
            }
            @Override public Ticks.All<Ticks.Trade> trades(Fills.Execution e, Instant from, Instant until) {
                return new Ticks.All<>(prints.stream().filter(x -> !x.at().isBefore(from) && x.at().isBefore(until)).toList(), true);
            }
            @Override public void close() { }
        }, d -> feed(halts.length, halts), () -> ny("18:20:00"), d -> { }).text();
    }

    static void notChecked(String text, String why) {
        assertThat(text).contains("ABC, 200 shares, +118.00: NOT CHECKED").containsPattern("(?m)^ +not checked +1, \\+118\\.00$").contains(why);
    }

    static void fine(String text) { assertThat(text).doesNotContain("ABC, 200 shares, +118.00: NOT CHECKED").containsPattern("(?m)^ +not checked +0, 0\\.00$").containsPattern("(?m)^ +unverified +0, 0\\.00$").containsPattern("(?m)^ +halt overlap / unverified +0, 0\\.00$"); }

    // ---- 1: a different sale can't confirm a profit --------------------------------------------------------

    @Test void theReviewersCase() throws Exception {
        var other = List.of(exec(21, true, 100, "4.85", "09:35:18"), exec(21, true, 100, "4.85", "09:35:19"), exec(22, false, 200, "4.25", "09:44:58"));
        notChecked(evening(JOURNAL, other, plenty(other)), "order 1 is in the journal but not in the broker's records");
    }

    @Test void onlyTheOrderNumbersDiffer() throws Exception {
        var other = List.of(exec(1, true, 200, "4.85", "09:35:18"), exec(22, false, 200, "5.45", "09:44:58"));
        notChecked(evening(JOURNAL, other, plenty(other)), "order 2 is in the journal but not in the broker's records");
    }

    @Test void onlyThePriceDiffers() throws Exception {
        var other = List.of(exec(1, true, 200, "4.85", "09:35:18"), exec(2, false, 200, "4.25", "09:44:58"));
        notChecked(evening(JOURNAL, other, plenty(other)), "order 2: 5.45 in the journal, 4.25 at the broker");
    }

    @Test void theBrokerCorrectsAPriceLater() throws Exception {
        List<Fills.Execution> done = new ArrayList<>(List.of(exec("a.1.01", 1, 777, true, 200, "4.85", "09:35:18"), exec("a.2.01", 2, 777, false, 200, "5.45", "09:44:58")));
        fine(evening(JOURNAL, done, plenty(done)));
        done.set(1, exec("a.2.02", 2, 777, false, 200, "5.06", "09:44:58"));
        notChecked(evening(JOURNAL, done, plenty(done)), "order 2: 5.45 in the journal, 5.06 at the broker");
    }

    @Test void theSharesOfEachOrderMustFit() throws Exception {
        // 200 bought and 200 sold in all, but not by the orders the journal names.
        var j = List.of(SENT, line("09:35:20", "ENTRY_FILLED", 200, "4.85", null, "order 1"), line("09:45:00", "EXITED", 150, "5.45", "88.00", "take-profit order 2"), line("09:46:00", "EXITED", 50, "5.45", "30.00", "closing order 3"));
        var d = List.of(exec(1, true, 200, "4.85", "09:35:18"), exec(2, false, 100, "5.45", "09:44:58"), exec(3, false, 100, "5.45", "09:45:58"));
        notChecked(evening(j, d, plenty(d)), "order 2: 150 shares in the journal, 100 at the broker");
    }

    @Test void theSideAndTheStockMustFit() throws Exception {
        var wrongWay = List.of(exec(2, true, 200, "4.85", "09:35:18"), exec(1, false, 200, "5.45", "09:44:58"));
        notChecked(evening(JOURNAL, wrongWay, plenty(wrongWay)), "order 1 isn't a purchase at the broker");
        dir = Files.createDirectories(dir.resolve("b"));
        var twoStocks = List.of(exec(1, true, 200, "4.85", "09:35:18"), exec("z.01", 2, 888, false, 200, "5.45", "09:44:58"));
        notChecked(evening(JOURNAL, twoStocks, plenty(twoStocks)), "more than one contract");
    }

    @Test void moreAtTheBrokerThanInTheJournal() throws Exception {
        var d = List.of(exec(1, true, 200, "4.85", "09:35:18"), exec(2, false, 200, "5.45", "09:44:58"), exec(9, true, 50, "4.90", "09:36:00"));
        notChecked(evening(JOURNAL, d, plenty(d)), "order 9 is in the broker's records but not in the journal");
    }

    @Test void aLineWithoutANumberOrWithADoubtfulPriceIsNotMatchedByForce() throws Exception {
        var d = List.of(exec(1, true, 200, "4.85", "09:35:18"), exec(2, false, 200, "5.45", "09:44:58"));
        notChecked(evening(List.of(JOURNAL.get(0), JOURNAL.get(1).replace("order 1", "bought"), JOURNAL.get(2)), d, plenty(d)), "a line of the journal has no order number");
        notChecked(evening(List.of(JOURNAL.get(0), JOURNAL.get(1).replace("order 1", "order 1, price not certain"), JOURNAL.get(2)), d, plenty(d)), "price isn't certain");
    }

    /** The journal has the broker's average with 4 decimals; what is booked later gets the price that is left, and an early sale its result in a line of its own. */
    @Test void partsAveragesAndResultsBookedLater() throws Exception {
        var d = List.of(exec(1, true, 100, "4.84", "09:35:18"), exec(1, true, 60, "4.85", "09:35:21"), exec(1, true, 40, "4.8567", "09:35:24"), exec(3, false, 60, "4.55", "09:44:50"), exec(3, false, 140, "4.5412", "09:44:55"));
        var j = List.of(SENT, line("09:35:19", "ENTRY_FILLED", 100, "4.84", null, "order 1"), line("09:35:30", "ENTRY_FILLED", 100, "4.8526", null, "order 1"),
                line("09:44:51", "EXITED", 60, "4.55", null, "stop-loss order 3"), line("09:44:56", "EXITED", 140, "4.541143", null, "stop-loss order 3, rest"), line("09:44:57", "EXITED", 0, "4.5438", "118.00", "stop-loss order 3, rest, result"));
        fine(evening(j, d, plenty(d)));
        notChecked(evening(j.stream().map(l -> l.replace("4.8526", "4.8530")).toList(), d, plenty(d)), "order 1: 4.8465 in the journal, 4.8463 at the broker");
    }

    /** Sent again within the same second: the execution belongs to the submission whose order it names, and never to both. */
    @Test void oneExecutionForOneSubmission() throws Exception {
        var j = List.of(SENT, line("09:35:20", "ENTRY_FILLED", 200, "4.85", null, "order 1"), line("09:45:00", "EXITED", 200, "5.45", "118.00", "take-profit order 2"),
                line("09:45:00", "ENTRY_SUBMITTED", 200, "5.45", null, "corr 2 | SMALLCAP ABC: up"), line("09:45:01", "ENTRY_FILLED", 100, "5.45", null, "order 4"), line("09:50:00", "EXITED", 100, "5.00", "-47.00", "stop-loss order 5"));
        var d = List.of(exec(1, true, 200, "4.85", "09:35:18"), exec(2, false, 200, "5.45", "09:44:59"), exec(4, true, 100, "5.45", "09:45:00"), exec(5, false, 100, "5.00", "09:50:00"));
        fine(evening(j, d, plenty(d)));
        // The same number in both, in the second that both could claim: it is given to neither.
        dir = Files.createDirectories(dir.resolve("b"));
        var same = j.stream().map(l -> l.replace("stop-loss order 5", "stop-loss order 2")).toList();
        var one = List.of(d.get(0), d.get(1), d.get(2));
        assertThat(evening(same, one, plenty(one))).contains("ABC, 200 shares, +118.00: NOT CHECKED", "ABC, 100 shares, -47.00: NOT CHECKED", "could belong to two orders of the journal");
    }

    // ---- 2: the same traded shares count once --------------------------------------------------------------

    static final List<Fills.Execution> TWO = List.of(exec("t.1.01", 1, 777, true, 100, "4.85", "09:35:18"), exec("t.2.01", 1, 777, true, 100, "4.85", "09:35:19"), exec("t.3.01", 2, 777, false, 200, "5.45", "09:44:58"));
    static Ticks.Trade print(String at, double price, double shares) { return new Ticks.Trade(ny(at), price, shares); }

    @Test void oneTradeOfAHundredSharesIsNotEnoughForTwoHundred() throws Exception {
        String t = evening(JOURNAL, TWO, List.of(print("09:35:18", 4.85, 100), print("09:44:58", 5.45, 200)));
        assertThat(t).contains("ABC, 200 shares, +118.00: EXECUTION UNVERIFIED", "fewer shares really traded").containsPattern("(?m)^ +unverified +1, \\+118\\.00$");
    }

    @Test void aSecondTradeIsEnough() throws Exception {
        fine(evening(JOURNAL, TWO, List.of(print("09:35:18", 4.85, 100), print("09:35:19", 4.85, 100), print("09:44:58", 5.45, 200))));
        dir = Files.createDirectories(dir.resolve("b"));
        fine(evening(JOURNAL, TWO, List.of(print("09:35:18", 4.85, 100), print("09:35:18", 4.85, 100), print("09:44:58", 5.45, 200))));      // two equal ones in one second are two
    }

    /** Bought at 4.85 and at 4.80: a trade at 4.85 can only stand for the first. */
    @Test void aTradeCountsOnlyWhereItsPriceFits() throws Exception {
        var j = List.of(SENT, line("09:35:20", "ENTRY_FILLED", 200, "4.825", null, "order 1"), JOURNAL.get(2));
        var d = List.of(exec("p.1.01", 1, 777, true, 100, "4.85", "09:35:18"), exec("p.2.01", 1, 777, true, 100, "4.80", "09:35:19"), TWO.get(2));
        String t = evening(j, d, List.of(print("09:35:18", 4.85, 100), print("09:44:58", 5.45, 200)));
        assertThat(t).containsPattern("purchase 09:35:18, 100 at 4\\.85: (?!EXECUTION)").contains("purchase 09:35:19, 100 at 4.80: EXECUTION UNVERIFIED");
        dir = Files.createDirectories(dir.resolve("b"));
        fine(evening(j, d, List.of(print("09:35:18", 4.85, 100), print("09:35:18", 4.79, 100), print("09:44:58", 5.45, 200))));               // the cheap one must go to the cheap purchase
        dir = Files.createDirectories(dir.resolve("c"));
        assertThat(evening(j, d, List.of(print("09:35:18", 4.79, 100), print("09:44:58", 5.45, 200)))).contains("ABC, 200 shares, +118.00: EXECUTION UNVERIFIED");
    }

    @Test void twoTradesOfOneStockShareTheMarketToo() throws Exception {
        var j = List.of(SENT, line("09:35:16", "ENTRY_FILLED", 100, "4.85", null, "order 1"), line("09:35:17", "EXITED", 100, "4.55", "-32.00", "stop-loss order 3"),
                line("09:35:17", "ENTRY_SUBMITTED", 100, "4.85", null, "corr 2 | SMALLCAP ABC: up"), line("09:35:18", "ENTRY_FILLED", 100, "4.85", null, "order 4"), line("09:45:00", "EXITED", 100, "5.45", "58.00", "take-profit order 5"));
        var d = List.of(exec(1, true, 100, "4.85", "09:35:16"), exec(3, false, 100, "4.55", "09:35:17"), exec(4, true, 100, "4.85", "09:35:18"), exec(5, false, 100, "5.45", "09:44:58"));
        assertThat(evening(j, d, List.of(print("09:35:17", 4.85, 100), print("09:44:58", 5.45, 100)))).contains("purchase 09:35:16, 100 at 4.85: EXECUTION UNVERIFIED", "purchase 09:35:18, 100 at 4.85: EXECUTION UNVERIFIED");
    }

    @Test void aHaltStillComesFirst() throws Exception {
        assertThat(evening(JOURNAL, TWO, List.of(print("09:35:18", 4.85, 100), print("09:44:58", 5.45, 200)), halt("ABC", "09:35:19 .100", "09:40:19"))).contains("ABC, 200 shares, +118.00: HALT OVERLAP / EXECUTION UNVERIFIED");
    }

    /** Against counting every combination: a group can be served exactly if no selection of its fills wants more than what fits any of them. */
    @Test void theSharingOutIsRight() {
        var r = new java.util.Random(3);
        int yes = 0, no = 0;
        for (int k = 0; k < 3000; k++) {
            List<Fills.Part> parts = new ArrayList<>();
            for (int i = 0; i < 1 + r.nextInt(5); i++) {
                var e = exec("r" + k + "." + i + ".01", i, 777, true, 1 + r.nextInt(6), "4.8" + r.nextInt(3), "09:35:1" + r.nextInt(6));
                parts.add(new Fills.Part(Fills.Kind.ENTRY, e, e.shares()));
            }
            List<Ticks.Trade> prints = new ArrayList<>();
            for (int i = 0; i < r.nextInt(7); i++) prints.add(print("09:35:1" + r.nextInt(6), 4.80 + r.nextInt(3) / 100.0, 1 + r.nextInt(6)));
            var all = new java.util.HashMap<Fills.Part, Ticks.All<Ticks.Trade>>();
            for (var p : parts) all.put(p, new Ticks.All<>(prints, true));
            boolean can = true;
            for (int set = 1; set < 1 << parts.size(); set++) {
                List<Fills.Part> some = new ArrayList<>();
                for (int i = 0; i < parts.size(); i++) if ((set >> i & 1) == 1) some.add(parts.get(i));
                double fit = prints.stream().filter(x -> some.stream().anyMatch(p -> Shares.near(x.at(), p.first().at()) && x.price() <= p.first().price().doubleValue() + 1e-9)).mapToDouble(Ticks.Trade::shares).sum();
                can &= fit >= some.stream().mapToLong(Fills.Part::shares).sum();
            }
            assertThat(Shares.of(all).values().stream().allMatch(Shares.Answer::enough)).as("case " + k).isEqualTo(can);
            if (can) yes++; else no++;
        }
        assertThat(yes).isGreaterThan(200);
        assertThat(no).isGreaterThan(200);
    }
}
