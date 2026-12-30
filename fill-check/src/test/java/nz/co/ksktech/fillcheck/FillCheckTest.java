package nz.co.ksktech.fillcheck;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Invented prices. The one real thing is Nasdaq's public halt record of EHGO on 28 December 2026. */
class FillCheckTest {
    static final LocalDate MON = LocalDate.parse("2026-12-28");
    @TempDir Path dir;

    static Instant ny(String t) { return LocalDateTime.parse("2026-12-28T" + t).atZone(Halts.NY).toInstant(); }

    static String halt(String symbol, String from, String until) {
        return "<item><title>" + symbol + "</title><pubDate>Mon, 28 Dec 2026 05:00:00 GMT</pubDate><ndaq:IssueSymbol>" + symbol + "</ndaq:IssueSymbol><ndaq:IssueName>A Company</ndaq:IssueName><ndaq:Mkt>Q</ndaq:Mkt><ndaq:ReasonCode>LUDP</ndaq:ReasonCode>"
                + "<ndaq:PauseThresholdPrice/><ndaq:HaltDate>12/28/2026</ndaq:HaltDate><ndaq:HaltTime>" + from + "</ndaq:HaltTime><ndaq:ResumptionDate>" + (until.isEmpty() ? "" : "12/28/2026") + "</ndaq:ResumptionDate><ndaq:ResumptionQuoteTime/>"
                + "<ndaq:ResumptionTradeTime>" + until + "</ndaq:ResumptionTradeTime><description><![CDATA[ <table><tr><td>x</td></tr></table> ]]></description></item>";
    }

    static String feed(int says, String... items) {
        return "\n<?xml version=\"1.0\" encoding=\"utf-8\"?><rss version=\"2.0\" xmlns:ndaq=\"http://www.nasdaqtrader.com/\"><channel><title>NASDAQTrader.com</title><ndaq:numItems>" + says + "</ndaq:numItems>" + String.join("", items) + "</channel></rss>";
    }

    static final String EHGO = halt("EHGO", "09:35:47                      .380", "09:40:47");

    @Test void nasdaqsList() {
        assertThat(Halts.parse(feed(2, EHGO, halt("OTHR", "10:00:00 .000", "")), MON)).containsExactly(new Halts.Halt("EHGO", "LUDP", ny("09:35:47.380"), ny("09:40:47")), new Halts.Halt("OTHR", "LUDP", ny("10:00:00"), null));
        assertThat(Halts.parse(feed(0), MON)).isEmpty();
        assertThatThrownBy(() -> Halts.parse(feed(3, EHGO), MON)).hasMessageContaining("isn't whole");
        assertThatThrownBy(() -> Halts.parse("<html>busy</html>", MON)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> Halts.parse("", MON)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> Halts.parse(feed(1, EHGO), MON.minusDays(1))).hasMessageContaining("another day");
        assertThatThrownBy(() -> Halts.parse(feed(1, EHGO.replace("ndaq:HaltTime", "ndaq:Time")), MON)).hasMessageContaining("has changed");
        assertThat(Nasdaq.address(MON)).hasToString("https://www.nasdaqtrader.com/rss.aspx?feed=tradehalts&haltdate=12282026");
    }

    static Fills.Execution exec(String id, int order, String symbol, boolean buy, long shares, String price, String at) { return new Fills.Execution(id, order, symbol, 777, buy, shares, new BigDecimal(price), ny(at)); }

    static Fills.Part part(boolean buy, long shares, String price, String at) { return new Fills.Part(buy ? Fills.Kind.ENTRY : Fills.Kind.TARGET, exec("x.01", 1, "EHGO", buy, shares, price, at), shares); }

    static Ticks.All<Ticks.Quote> quotes(Object... atBidAsk) {
        List<Ticks.Quote> l = new ArrayList<>();
        for (int i = 0; i < atBidAsk.length; i += 3) l.add(new Ticks.Quote(ny((String) atBidAsk[i]), (Double) atBidAsk[i + 1], (Double) atBidAsk[i + 2]));
        return new Ticks.All<>(l, true);
    }

    static Ticks.All<Ticks.Trade> trades(Object... atPriceShares) {
        List<Ticks.Trade> l = new ArrayList<>();
        for (int i = 0; i < atPriceShares.length; i += 3) l.add(new Ticks.Trade(ny((String) atPriceShares[i]), (Double) atPriceShares[i + 1], (Double) atPriceShares[i + 2]));
        return new Ticks.All<>(l, true);
    }

    /** A sale in the second in which the halt begins, on a locked quote. What was seen is kept beside the label, and neither says which came first. */
    @Test void theSaleInTheSecondOfTheHalt() {
        var halts = Halts.parse(feed(1, EHGO), MON);
        var f = Check.of(part(false, 75, "5.45", "09:35:47"), halts, quotes("09:35:46", 5.06, 5.10, "09:35:47", 5.46, 5.46), trades("09:35:47", 5.06, 500.0));
        assertThat(f.label().text).isEqualTo("HALT OVERLAP / EXECUTION UNVERIFIED");
        assertThat(f.seen()).isEqualTo("buyers at this price or higher: only in 1 locked or crossed quotes; really traded there: 0 shares");
        assertThat(f.why()).contains("from 09:35:47.380 to 09:40:47", "what came first isn't known");
        assertThat(Check.of(part(false, 75, "5.45", "09:38:00"), halts, null, null)).satisfies(x -> {
            assertThat(x.label()).isEqualTo(Check.Label.HALT);
            assertThat(x.why()).doesNotContain("same second");
        });
        assertThat(Check.of(part(false, 75, "5.45", "09:40:47"), halts, null, null).label()).isEqualTo(Check.Label.HALT);
        assertThat(Check.of(part(false, 75, "5.45", "09:35:46"), halts, quotes("09:35:46", 5.45, 5.46), trades("09:35:46", 5.45, 75.0)).label()).isEqualTo(Check.Label.SUPPORTED);
        assertThat(Check.of(part(false, 75, "5.45", "15:00:00"), Halts.parse(feed(1, halt("EHGO", "14:00:00 .000", "")), MON), null, null).label()).as("a halt without an end").isEqualTo(Check.Label.HALT);
    }

    /** The same rules both ways: a purchase, a stop and a target, whether they won or lost. */
    @Test void theSameRulesForEveryFill() {
        List<Halts.Halt> none = List.of();
        assertThat(Check.of(part(true, 75, "4.85", "09:35:18"), none, quotes("09:35:17", 4.80, 4.84), trades("09:35:18", 4.85, 100.0)).label()).isEqualTo(Check.Label.SUPPORTED);
        assertThat(Check.of(part(true, 75, "4.85", "09:35:18"), none, quotes("09:35:17", 4.86, 4.87), trades("09:35:18", 4.85, 100.0)).why()).isEqualTo("no quote fits the price");
        assertThat(Check.of(part(false, 75, "4.55", "09:50:00"), none, quotes("09:50:00", 4.55, 4.56), trades("09:50:01", 4.55, 75.0)).label()).isEqualTo(Check.Label.SUPPORTED);
        assertThat(Check.of(part(false, 75, "4.55", "09:50:00"), none, quotes("09:50:00", 4.40, 4.45), trades("09:50:01", 4.42, 9000.0)).label()).as("a stop sold too well").isEqualTo(Check.Label.UNVERIFIED);
        assertThat(Check.of(part(false, 75, "4.55", "09:50:00"), none, quotes("09:50:00", 4.55, 4.56), trades("09:50:01", 4.55, 74.0)).why()).contains("fewer shares really traded");
        assertThat(Check.of(part(false, 75, "4.55", "09:50:00"), none, quotes("09:50:02", 4.55, 4.56), trades()).label()).as("two seconds away").isEqualTo(Check.Label.UNVERIFIED);
    }

    /** What couldn't be looked up is never "fine". */
    @Test void nothingMissingCountsAsSupported() {
        var q = quotes("09:35:17", 4.80, 4.84);
        var t = trades("09:35:18", 4.85, 100.0);
        assertThat(Check.of(part(true, 75, "4.85", "09:35:18"), null, q, t).label()).isEqualTo(Check.Label.NOT_CHECKED);
        assertThat(Check.of(part(true, 75, "4.85", "09:35:18"), List.of(), null, null).label()).isEqualTo(Check.Label.NOT_CHECKED);
        assertThat(Check.of(part(true, 75, "4.85", "09:35:18"), List.of(), new Ticks.All<>(q.ticks(), false), t).label()).isEqualTo(Check.Label.NOT_CHECKED);
        assertThat(Check.of(part(true, 75, "4.85", "09:35:18"), List.of(), quotes(), t).label()).isEqualTo(Check.Label.NOT_CHECKED);
    }

    static String line(String at, String type, String symbol, long q, String pnl, String detail) {
        return "{\"time\":\"" + ny(at) + "\",\"type\":\"" + type + "\",\"symbol\":\"" + symbol + "\",\"quantity\":" + q + ",\"price\":" + (type.equals("EXITED") ? symbol.equals("LOSE") ? "2.71" : "5.45" : symbol.equals("LOSE") ? "2.83" : "4.85") + (pnl == null ? "" : ",\"pnl\":" + pnl) + ",\"detail\":\"" + detail + "\"}";
    }

    /** The journal wrote the fills down five minutes late; only the broker's time counts. */
    static final List<String> JOURNAL = List.of(line("09:31:15", "ENTRY_SUBMITTED", "LOSE", 100, null, "corr 1 | SMALLCAP LOSE: up"), line("09:31:20", "ENTRY_FILLED", "LOSE", 100, null, "order 1"), line("09:34:00", "EXITED", "LOSE", 100, "-60.00", "stop-loss order 3"),
            line("09:35:15", "ENTRY_SUBMITTED", "EHGO", 193, null, "corr 2 | SMALLCAP EHGO: up"), line("09:40:15", "ENTRY_FILLED", "EHGO", 75, null, "order 4, partial, rest cancelled"), line("09:40:15", "EXITED", "EHGO", 75, "43.00", "take-profit order 5"),
            line("09:50:00", "ENTRY_SUBMITTED", "MISS", 10, null, "corr 3 | SMALLCAP MISS: up"), line("09:55:00", "ENTRY_EXPIRED", "MISS", 0, null, "order 7"), line("09:35:15", "ENTRY_SUBMITTED", "ORBX", 10, null, "corr 9 | ORB"), line("09:35:16", "ENTRY_FILLED", "ORBX", 10, null, "order 9"));
    static final List<Fills.Execution> DONE = List.of(exec("a.1.01.01", 1, "LOSE", true, 60, "2.83", "09:31:18"), exec("a.2.01.01", 1, "LOSE", true, 40, "2.83", "09:31:18"), exec("a.3.01.01", 3, "LOSE", false, 100, "2.71", "09:33:50"),
            exec("a.4.01.01", 4, "EHGO", true, 75, "4.85", "09:35:18"), exec("a.5.01.01", 5, "EHGO", false, 75, "5.45", "09:35:47"));

    @Test void theJournalAndTheBrokerTogether() {
        List<Fills.Trade> t = Fills.trades(JOURNAL, DONE);
        assertThat(t).extracting(Fills.Trade::symbol).containsExactly("LOSE", "EHGO");
        assertThat(t).allMatch(Fills.Trade::matched);
        assertThat(t.getFirst().parts()).extracting(p -> p.kind() + " " + p.shares()).containsExactly("ENTRY 100", "STOP 100");     // two executions in one second: one check for all 100 shares
        assertThat(t.getLast().parts()).extracting(p -> p.kind() + " " + Report.time(p.first().at(), false)).containsExactly("ENTRY 09:35:18", "TARGET 09:35:47");
        assertThat(Fills.trades(JOURNAL, DONE.subList(0, 4)).getLast().matched()).isFalse();
        assertThat(Fills.trades(JOURNAL.subList(0, 5), DONE).getLast().result()).isNull();
    }

    // ---- one evening ---------------------------------------------------------------------------------------

    Instant now = ny("18:20:00");
    final List<LocalDate> asked = new ArrayList<>();
    final List<Duration> slept = new ArrayList<>();
    int came = DONE.size();
    boolean nasdaq = true, broker = true, records = true;

    Run.Outcome evening() throws Exception {
        Path journal = Files.writeString(dir.resolve("journal.jsonl"), String.join("\n", JOURNAL) + "\n{\"half");
        Run.Connect c = () -> {
            if (!broker) throw new IllegalStateException("can't connect to IB Gateway");
            return new Run.Broker() {
                @Override public List<Fills.Execution> executions() { return DONE.subList(0, came); }
                @Override public String asked() { return "the last 7 days"; }
                @Override public Ticks.All<Ticks.Quote> quotes(Fills.Execution e, Instant from, Instant until) {
                    if (!records) throw new IllegalStateException("no answer in 60 seconds: BID_ASK");
                    double p = e.price().doubleValue();
                    return new Ticks.All<>(List.of(e.symbol().equals("EHGO") && !e.buy() ? new Ticks.Quote(e.at(), 5.46, 5.46) : new Ticks.Quote(e.at(), e.buy() ? p - 0.02 : p, e.buy() ? p : p + 0.02)), true);
                }
                @Override public Ticks.All<Ticks.Trade> trades(Fills.Execution e, Instant from, Instant until) { return new Ticks.All<>(List.of(new Ticks.Trade(e.at(), e.symbol().equals("EHGO") && !e.buy() ? 5.06 : e.price().doubleValue(), 1000)), true); }
                @Override public void close() { }
            };
        };
        return Run.once(journal, new Store(dir.resolve("own")), c, d -> {
            asked.add(d);
            if (!nasdaq) throw new java.io.IOException("Nasdaq answers 503");
            return feed(1, EHGO);
        }, () -> now, d -> { slept.add(d); now = now.plus(d); });
    }

    @Test void everyTradeStaysAndTheFlaggedOneIsShownApart() throws Exception {
        var o = evening();
        assertThat(o.problems()).isEmpty();
        assertThat(o.text()).contains("all finished trades            2, -17.00", "of these: consistent           1, -60.00", "halt overlap / unverified      1, +43.00",
                "1 of 2 trades are flagged or unchecked. The total is on the same side of zero without them", "won: 1 HALT OVERLAP / EXECUTION UNVERIFIED", "lost: 1 consistent with nearby market activity",
                "purchase: 2 consistent with nearby market activity", "stop: 1 consistent with nearby market activity", "target: 1 HALT OVERLAP / EXECUTION UNVERIFIED",
                "2026-12-28 EHGO, 75 shares, +43.00: HALT OVERLAP / EXECUTION UNVERIFIED", "seen: buyers at this price or higher: only in 1 locked or crossed quotes");
        assertThat(asked).containsExactly(MON);
        assertThat(evening().text()).isEqualTo(o.text());
        assertThat(asked).as("kept, not asked again").hasSize(1);
        assertThat(Files.readString(dir.resolve("own/report.txt"))).startsWith(o.text().strip());
    }

    /** Fourth review of 29 December: the broker's list can be shorter than the days asked for, so the report says what was asked, what came now and what is only kept from earlier. */
    @Test void whatTheBrokerSentNowAndWhatIsOnlyKept() throws Exception {
        assertThat(evening().text()).contains("Broker's records: asked for the last 7 days, 5 executions came. Kept from earlier and not in this answer: 0");
        came = 3;
        assertThat(evening().text()).contains("5.45", "3 executions came. Kept from earlier and not in this answer: 2 (EHGO 2026-12-28)", "1, +43.00");
        broker = false;
        assertThat(evening().text()).contains("Broker's records: no answer now. Kept from earlier: 5");
    }

    /** If the total changes sides without the flagged trades, no verdict. */
    @Test void aVerdictThatHangsOnAFlaggedTradeWaits() {
        List<String> j = JOURNAL.stream().map(l -> l.replace("\"pnl\":43.00", "\"pnl\":90.00")).toList();
        var t = Fills.trades(j, DONE);
        var checked = t.stream().map(x -> {
            var m = new java.util.LinkedHashMap<Fills.Part, Check.Finding>();
            x.parts().forEach(p -> m.put(p, new Check.Finding(x.symbol().equals("EHGO") ? Check.Label.HALT : Check.Label.SUPPORTED, "", "")));
            return new Report.Checked(x, m);
        }).toList();
        assertThat(Report.text(checked, List.of(), "", now)).contains("2, +30.00", "NO VERDICT MAY REST ON THIS");
    }

    @Test void whatFailsIsSaidAndTriedAgain() throws Exception {
        nasdaq = false;
        var o = evening();
        assertThat(o.problems()).containsExactly("the trading halts of 2026-12-28: Nasdaq answers 503");
        assertThat(o.text()).contains("NOT DONE: the trading halts", "not checked                    2, -17.00", "NO VERDICT MAY REST ON THIS");
        nasdaq = true;
        now = now.plusSeconds(20);
        assertThat(evening().problems()).isEmpty();
        assertThat(slept).as("at most one question a minute, also over a restart").containsExactly(Duration.ofSeconds(41));
        broker = false;                                                        // the evidence is kept: the same report without a broker
        assertThat(evening().text()).contains("NOT DONE: the broker's executions: can't connect", "1, +43.00");
    }

    @Test void withoutQuotesOrExecutionsNothingIsSupported() throws Exception {
        records = false;
        assertThat(evening().text()).contains("of these: consistent           0, 0.00", "not checked                    1, -60.00", "halt overlap / unverified      1, +43.00");
        broker = false;
        dir = Files.createDirectories(dir.resolve("other"));
        assertThat(evening().text()).contains("not checked                    2, -17.00", "is in the journal but not in the broker's records");
    }

    @Test void aCorrectionByTheBrokerTakesThePlaceOfTheOldOne() throws Exception {
        Store s = new Store(dir.resolve("s"));
        s.add(DONE);
        s.add(List.of(exec("a.5.01.02", 5, "EHGO", false, 75, "5.06", "09:35:47")));
        assertThat(s.executions()).hasSize(5).extracting(e -> e.price().toPlainString()).contains("5.06").doesNotContain("5.45");
        assertThat(Files.readAllLines(dir.resolve("s/executions.csv"))).hasSize(6);
    }

    @Test void notWhileTheBotNeedsTheLimit() {
        assertThat(Run.allowed(ny("06:59:59"))).isTrue();
        assertThat(Run.allowed(ny("07:00:00"))).isFalse();
        assertThat(Run.allowed(ny("17:59:59"))).isFalse();
        assertThat(Run.allowed(ny("18:00:00"))).isTrue();
        assertThat(Run.allowed(ny("12:00:00").minus(Duration.ofDays(1)))).isTrue();
    }
}
