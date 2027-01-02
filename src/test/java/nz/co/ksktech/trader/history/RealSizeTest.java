package nz.co.ksktech.trader.history;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.engine.TradingEngine;
import nz.co.ksktech.trader.journal.Corrections;
import nz.co.ksktech.trader.journal.TradeJournal;
import nz.co.ksktech.trader.risk.CommissionModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Every expected amount is worked out by hand in the comments. Example account from 24 December: 2,000 USD, 1.5% risk = 30 USD. */
class RealSizeTest {
    static final ZoneId NY = ZoneId.of("America/New_York");
    static final RealSize.Settings S = new RealSize.Settings(LocalDate.of(2026, 12, 24), new BigDecimal("2000"), new BigDecimal("1.5"), RealSize.Settings.data("2026-12=10"));
    @TempDir Path dir;
    BarHistory bars;
    final CommissionModel fees = new CommissionModel(TestSupport.config().commission());

    @BeforeEach void bars() { bars = new BarHistory(dir.resolve("history"), NY); }

    void line(String time, String type, String symbol, long q, String price, String rest) throws Exception {
        Files.writeString(dir.resolve("journal.jsonl"), "{\"time\":\"%s\",\"type\":\"%s\",\"symbol\":\"%s\",\"quantity\":%d,\"price\":%s%s}%n".formatted(time, type, symbol, q, price, rest),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
    void sent(String t, String sym, long q, String limit, String stop) throws Exception {
        line(t, "ENTRY_SUBMITTED", sym, q, limit, ",\"stop\":" + stop + ",\"target\":99,\"detail\":\"corr 1 | SMALLCAP " + sym + ": up\"");
    }
    void bought(String t, String sym, long q, String price) throws Exception { line(t, "ENTRY_FILLED", sym, q, price, ",\"detail\":\"order 1\""); }
    void sold(String t, String sym, long q, String price, String how) throws Exception { line(t, "EXITED", sym, q, price, ",\"pnl\":-1.00,\"detail\":\"" + how + " order 3\""); }

    List<RealSize.Order> orders() { return RealSize.orders(new TradeJournal(dir.resolve("journal.jsonl"), NY).readAll(), Corrections.load(dir.resolve("corrections.csv")), S.from(), NY); }
    RealSize.Result run(int cents) { return RealSize.run(orders(), S, fees, cents, bars::load, NY); }

    /** Bought at 10.00, stopped at 9.00: 28 shares, since 28 x 1.00 + 2 x 1.00 of commission = 30. */
    void loser(String day, String hour, String sym) throws Exception {
        sent(day + "T" + hour + ":00:00Z", sym, 60, "10.00", "9.00");
        bought(day + "T" + hour + ":01:00Z", sym, 60, "10.00");
        sold(day + "T" + hour + ":10:00Z", sym, 60, "9.00", "stop-loss");
    }

    @Test void oneLoserByHand() throws Exception {
        loser("2026-12-30", "15", "AAA");
        // bought 280.00 + 1.00 + 0.01 = 281.01; sold 252.00 - 1.00 - 0.01 (SEC 0.0052) - 0.01 (CAT) = 250.98; result -30.03
        assertThat(run(0).trades()).containsExactly(new RealSize.Trade(LocalDate.of(2026, 12, 30), "AAA", 28, new BigDecimal("-30.0300"), new BigDecimal("2.0300")));
        assertThat(run(0).end()).isEqualByComparingTo("1969.97");
        assertThat(run(0).mostInShares()).isEqualByComparingTo("280");
        assertThat(run(5).end()).isEqualByComparingTo("1968.57");                                    // 28 x 0.05 = 1.40 less
    }

    @Test void theTargetIsNotMadeWorse() throws Exception {
        sent("2026-12-30T15:00:00Z", "AAA", 60, "10.00", "9.00");
        bought("2026-12-30T15:01:00Z", "AAA", 60, "9.90");
        sold("2026-12-30T15:10:00Z", "AAA", 60, "12.00", "take-profit");
        // 28 x 9.90 + 1.01 = 278.21; 336.00 - 1.00 - 0.01 - 0.01 = 334.98
        assertThat(run(0).end()).isEqualByComparingTo("2056.77").isEqualByComparingTo(run(5).end());
    }

    @Test void neverMoreSharesThanPaperGotAndPartsInProportion() throws Exception {
        sent("2026-12-30T15:00:00Z", "AAA", 60, "10.00", "9.00");
        bought("2026-12-30T15:01:00Z", "AAA", 20, "10.00");
        sold("2026-12-30T15:10:00Z", "AAA", 15, "11.00", "take-profit");
        sold("2026-12-30T15:20:00Z", "AAA", 5, "9.00", "stop-loss");
        // 20: 200.00 + 1.01 = 201.01; 15 at 11 = 165.00 - 1.02 = 163.98; 5 at 9 = 45.00 - 1.02 = 43.98 -> +6.95
        assertThat(run(0).trades()).singleElement().satisfies(t -> { assertThat(t.shares()).isEqualTo(20); assertThat(t.pnl()).isEqualByComparingTo("6.95"); });
        assertThat(run(2).trades().getFirst().pnl()).isEqualByComparingTo("6.85");                   // only the 5 shares of the stop
    }

    @Test void moneyOfASaleWaitsForTheNextDay() throws Exception {
        // stop 1 cent below: the risk allows 2,000+ shares, the cash 199: 199 x 10.00 + 1.00 + 0.01 = 1,991.01
        sent("2026-12-30T15:00:00Z", "AAA", 9000, "10.00", "9.99");
        bought("2026-12-30T15:01:00Z", "AAA", 9000, "10.00");
        sold("2026-12-30T15:10:00Z", "AAA", 9000, "10.10", "take-profit");
        sent("2026-12-30T16:00:00Z", "BBB", 60, "10.00", "9.00");                                    // 8.99 of settled cash left
        bought("2026-12-30T16:01:00Z", "BBB", 60, "10.00");
        sold("2026-12-30T16:10:00Z", "BBB", 60, "9.00", "stop-loss");
        loser("2026-12-31", "15", "CCC");                                                            // the next day it is there
        var r = run(0);
        assertThat(r.trades()).extracting(RealSize.Trade::symbol).containsExactly("AAA", "CCC");
        assertThat(r.trades().getFirst().shares()).isEqualTo(199);
        assertThat(r.skipped()).containsExactly(java.util.Map.entry("not enough settled cash", 1));
    }

    @Test void moneyIsSetAsideWhileAnOrderWaits() throws Exception {
        sent("2026-12-30T15:00:00Z", "AAA", 9000, "10.00", "9.99");
        sent("2026-12-30T15:02:00Z", "BBB", 60, "10.00", "9.00");
        line("2026-12-30T15:05:00Z", "ENTRY_EXPIRED", "AAA", 0, "10.00", ",\"detail\":\"order 1\"");
        line("2026-12-30T15:07:00Z", "ENTRY_EXPIRED", "BBB", 0, "10.00", ",\"detail\":\"order 2\"");
        loser("2026-12-30", "16", "CCC");
        var r = run(0);
        assertThat(r.skipped()).containsExactly(java.util.Map.entry("not enough settled cash", 1));
        assertThat(r.notFilled()).isEqualTo(1);
        assertThat(r.trades()).extracting(RealSize.Trade::symbol).containsExactly("CCC");            // given back in time
    }

    @Test void stopsForTheDayAndTheWeek() throws Exception {
        for (String h : List.of("14", "15", "16")) loser("2026-12-28", h, "A" + (char) ('A' + Integer.parseInt(h) - 14));
        for (String h : List.of("14", "15", "16")) loser("2026-12-29", h, "B" + (char) ('A' + Integer.parseInt(h) - 14));
        loser("2026-12-30", "15", "CCC");
        loser("2027-01-04", "15", "DDD");                                                            // a new week
        var r = run(0);
        assertThat(r.trades()).extracting(RealSize.Trade::symbol).containsExactly("AA", "AB", "BA", "BB", "DDD");
        assertThat(r.skipped()).isEqualTo(java.util.Map.of("stop for the day", 2, "stop for the week", 1));
        assertThat(r.fall()).isEqualByComparingTo("150.15");                                         // 5 x 30.03
    }

    @Test void tooSmallOpenAndUncertain() throws Exception {
        sent("2026-12-30T15:00:00Z", "AAA", 1, "80.00", "40.00");                                    // 1 share would risk 42
        bought("2026-12-30T15:01:00Z", "AAA", 1, "80.00");
        sold("2026-12-30T15:10:00Z", "AAA", 1, "40.00", "stop-loss");
        sent("2026-12-30T16:00:00Z", "BBB", 60, "10.00", "9.00");
        bought("2026-12-30T16:01:00Z", "BBB", 60, "10.00");
        var r = run(0);
        assertThat(r.trades()).isEmpty();
        assertThat(r.skipped()).containsExactly(java.util.Map.entry("too small for the risk", 1));
        assertThat(r.leftOut()).isEqualTo(1);
        assertThat(r.end()).isEqualByComparingTo("2000");
    }

    @Test void theOpenLossCountsTheMinutesInBetweenOnly() throws Exception {
        sent("2026-12-30T15:00:00Z", "AAA", 60, "10.00", "9.00");
        bought("2026-12-30T15:01:30Z", "AAA", 60, "10.00");
        sold("2026-12-30T15:04:30Z", "AAA", 60, "12.00", "take-profit");
        List<Candle> c = new ArrayList<>();
        String[] lows = {"5.00", "5.00", "9.50", "9.40", "5.00"};                                    // 15:00, 15:01 (bought within), 15:02, 15:03, 15:04 (sold within)
        for (int i = 0; i < 5; i++) c.add(new Candle(Instant.parse("2026-12-30T15:00:00Z").plusSeconds(60L * i), new BigDecimal("10"), new BigDecimal("12"), new BigDecimal(lows[i]), new BigDecimal("10"), 100));
        bars.save(LocalDate.of(2026, 12, 30), "AAA", c);
        var r = run(0);
        assertThat(r.fall()).isEqualByComparingTo("0");
        assertThat(r.fallOpen()).isEqualByComparingTo("17.81");                                      // 28 x 0.60 and the 1.01 paid for buying
        assertThat(r.measured()).isEqualTo(1);
    }

    @Test void theReportAndTheBotsWeeklyMessage() throws Exception {
        loser("2026-12-23", "15", "OLD");                                                            // before the account began
        loser("2026-12-24", "15", "AAA");
        loser("2026-12-30", "15", "BBB");
        Files.writeString(dir.resolve("corrections.csv"), "written,kind,day,symbol,was,is,reason\n2026-12-31,UNVERIFIED,2026-12-24,AAA,,,odd\n");
        List<String> sentTexts = new ArrayList<>();
        SimulatedBroker broker = new SimulatedBroker();
        broker.connect();
        new TradingEngine(TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap", "trader.real-size.start-usd", "2000",
                "trader.real-size.risk-pct", "1.5", "trader.real-size.start-day", "2026-12-24", "trader.real-size.data-usd-by-month", "2026-12=10.50,2027-01=5.50"), broker, sentTexts::add, Clock.fixed(Instant.parse("2027-01-08T21:40:00Z"), ZoneOffset.UTC)).weeklySummary();
        String t = sentTexts.stream().filter(x -> x.startsWith("Small caps at the real size")).findFirst().orElseThrow();
        assertThat(t).contains("Account now: 1939.94 USD, -60.06 after trading costs. 2 closed: 0 won, 2 not. Average -1.00 R.", "Without the trades not verified: -30.03",
                "Known before the method was fixed: 1 (-30.03). After it: 1 (-30.03)", "not a trading cost and not in the figures above: 16.00 for the months begun", "After it: -76.06", "not available (no minute prices)", "TOO FEW TO JUDGE: 2 of 100", "not one of the registered gates");
        assertThat(Files.readString(dir.resolve("weekly/2027-01-04-real-size.txt"))).isEqualTo(t + "\n");
        assertThat(broker.orders()).isEmpty();
        sentTexts.clear();
        new TradingEngine(TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap"), broker, sentTexts::add,
                Clock.fixed(Instant.parse("2027-01-08T21:40:00Z"), ZoneOffset.UTC)).weeklySummary();
        assertThat(sentTexts).isNotEmpty().noneMatch(x -> x.contains("real size") || x.contains("Real-size"));   // off without amounts
    }

    // ---- from the independent review of 29 December ----

    /** A purchase that is still open: its money is gone, whether we know its result or not. */
    @Test void moneyInAnOpenPositionCantBeSpentAgain() throws Exception {
        sent("2026-12-30T15:00:00Z", "AAA", 9000, "10.00", "9.98");                                  // 199 shares, 1,991.01
        bought("2026-12-30T15:01:00Z", "AAA", 9000, "10.00");
        sent("2026-12-31T15:00:00Z", "BBB", 9000, "10.00", "9.98");
        bought("2026-12-31T15:01:00Z", "BBB", 9000, "10.00");
        sold("2026-12-31T15:10:00Z", "BBB", 9000, "10.10", "take-profit");
        var r = run(0);
        assertThat(r.trades()).isEmpty();
        assertThat(r.skipped()).containsExactly(java.util.Map.entry("not enough settled cash", 1));
    }

    /** Sent and filled in the same instant: the order comes first, and its money isn't set aside for ever. */
    @Test void sentAndFilledInTheSameInstant() throws Exception {
        sent("2026-12-30T15:00:00Z", "AAA", 9000, "10.00", "9.99");
        bought("2026-12-30T15:00:00Z", "AAA", 9000, "10.00");
        sold("2026-12-30T15:00:00Z", "AAA", 9000, "10.10", "take-profit");
        loser("2026-12-31", "15", "BBB");
        assertThat(run(0).trades()).extracting(RealSize.Trade::symbol).containsExactly("AAA", "BBB");
    }

    /** 28 shares, 25 of them sold at 10.00: a later price of 9.00 costs the 3 that are left. */
    @Test void afterAPartialSaleOnlyTheRestIsAtRisk() throws Exception {
        sent("2026-12-30T15:00:00Z", "AAA", 28, "10.00", "9.00");
        bought("2026-12-30T15:00:30Z", "AAA", 28, "10.00");
        sold("2026-12-30T15:01:30Z", "AAA", 25, "10.00", "take-profit");
        sold("2026-12-30T15:04:30Z", "AAA", 3, "10.00", "take-profit");
        List<Candle> c = new ArrayList<>();
        String[] lows = {"10.00", "10.00", "10.00", "9.00", "10.00"};
        for (int i = 0; i < 5; i++) c.add(new Candle(Instant.parse("2026-12-30T15:00:00Z").plusSeconds(60L * i), new BigDecimal("10"), new BigDecimal("12"), new BigDecimal(lows[i]), new BigDecimal("10"), 100));
        bars.save(LocalDate.of(2026, 12, 30), "AAA", c);
        // paid 281.01; got 250.00 - 1.00 - 0.01 - 0.01 = 248.98; at 9.00 the 3 are worth 27.00: 2,000 - 281.01 + 248.98 + 27.00 = 1,994.97
        assertThat(run(0).fallOpen()).isEqualByComparingTo("5.03");
    }

    @Test void withoutMinutePricesTheOpenFallIsNotAvailable() throws Exception {
        loser("2026-12-30", "15", "AAA");
        String t = RealSize.report(new TradeJournal(dir.resolve("journal.jsonl"), NY).readAll(), Corrections.NONE, S, fees, bars, LocalDate.of(2026, 12, 31), NY);
        assertThat(t).contains("with the worst price while holding: not available (no minute prices)", "30.03 with closed trades");
        assertThat(t).contains("Trading costs paid: 2.03");
        assertThat(t).contains("back to paper at -300 from the start or -400 from the best point, the end at -500", "not reached");
    }

    /** A price nobody can be sure of: its money stays set aside, and the report says from when on it isn't complete. */
    @Test void anUncertainPriceMakesWhatFollowsIncomplete() throws Exception {
        sent("2026-12-30T15:00:00Z", "AAA", 9000, "10.00", "9.98");
        line("2026-12-30T15:01:00Z", "ENTRY_FILLED", "AAA", 9000, "10.00", ",\"detail\":\"order 1, price not certain\"");
        sold("2026-12-30T15:10:00Z", "AAA", 9000, "10.10", "take-profit");
        loser("2026-12-31", "15", "BBB");
        var r = run(0);
        assertThat(r.trades()).isEmpty();
        assertThat(r.incompleteSince()).isEqualTo("2026-12-30");
        assertThat(RealSize.report(new TradeJournal(dir.resolve("journal.jsonl"), NY).readAll(), Corrections.NONE, S, fees, bars, LocalDate.of(2026, 12, 31), NY)).contains("INCOMPLETE since 2026-12-30", "left out (open, or price not known): 1");
    }

    /** The known part of an open position: what was sold came back the next day, the rest is still spent. */
    @Test void aPartlySoldPositionThatIsStillOpen() throws Exception {
        sent("2026-12-30T15:00:00Z", "AAA", 200, "10.00", "9.98");                                  // 199 shares, 1,991.01
        bought("2026-12-30T15:01:00Z", "AAA", 200, "10.00");
        sold("2026-12-30T15:10:00Z", "AAA", 100, "10.00", "take-profit");                           // 99 of ours: 987.98 or so, tomorrow
        loser("2026-12-31", "15", "BBB");
        assertThat(run(0).trades()).extracting(RealSize.Trade::symbol).containsExactly("BBB");
        assertThat(run(0).leftOut()).isEqualTo(1);
    }

    @Test void aNewPriceForTheDataChangesNoEarlierMonth() {
        var data = RealSize.Settings.data("2026-12=10.50, 2027-02=4.50");
        var s = new RealSize.Settings(LocalDate.of(2026, 12, 24), new BigDecimal("2000"), new BigDecimal("1.5"), data);
        assertThat(s.dataUntil(java.time.YearMonth.of(2026, 12))).isEqualByComparingTo("10.50");
        assertThat(s.dataUntil(java.time.YearMonth.of(2027, 3))).isEqualByComparingTo("30.00");      // 2 x 10.50 + 2 x 4.50
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> RealSize.Settings.data("10.50")).hasMessageContaining("MONTH=USD");
    }

    @Test void allLimitsFollowFromTheMoneyAndThePercentage() {
        var s = new RealSize.Settings(LocalDate.of(2026, 12, 31), new BigDecimal("4000"), new BigDecimal("2"), RealSize.Settings.data(null));
        assertThat(s.risk()).isEqualByComparingTo("80");
        assertThat(s.perDay()).isEqualByComparingTo("160");
        assertThat(s.perWeek()).isEqualByComparingTo("320");
    }

    /** A risk of 80 USD allows more than the paper bot's 60: 78 shares here, and the paper account got 58. */
    @Test void aTradeCutToThePaperSizeIsCounted() throws Exception {
        sent("2026-12-30T15:00:00Z", "OLD", 58, "10.00", "9.00");                                    // before the account's first day
        bought("2026-12-30T15:01:00Z", "OLD", 58, "10.00");
        sold("2026-12-30T15:10:00Z", "OLD", 58, "9.00", "stop-loss");
        sent("2026-12-31T15:00:00Z", "AAA", 58, "10.00", "9.00");
        bought("2026-12-31T15:01:00Z", "AAA", 58, "10.00");
        sold("2026-12-31T15:10:00Z", "AAA", 58, "9.00", "stop-loss");
        var s = new RealSize.Settings(LocalDate.of(2026, 12, 31), new BigDecimal("4000"), new BigDecimal("2"), RealSize.Settings.data("2027-01=10.50"));
        String t = RealSize.report(new TradeJournal(dir.resolve("journal.jsonl"), NY).readAll(), Corrections.NONE, s, fees, bars, LocalDate.of(2026, 12, 31), NY);
        // 580.00 + 1.01 = 581.01; 522.00 - 1.00 - 0.02 (SEC 0.0108) - 0.01 = 520.97; result -60.04
        assertThat(t).contains("4000 USD on 2026-12-31, 80 risk a trade", "Account now: 3939.96 USD, -60.04 after trading costs. 1 closed", "Cut to the shares the paper account got: 1 of 1.",
                "back to paper at -600 from the start or -800 from the best point, the end at -1000", "0.00 for the months begun").doesNotContain("Known before");
        assertThat(run(0).cut()).isZero();                                                           // the example account wanted 28 and got them
    }

    @Test void theLevelsOfTheStopRules() throws Exception {
        String[] days = {"2027-01-04", "2027-01-05", "2027-01-11", "2027-01-12", "2027-01-18", "2027-01-19"};
        int k = 0;
        for (String d : days) for (String h : new String[]{"15", "16"}) loser(d, h, "A" + (char) ('A' + k++));
        String t = RealSize.report(new TradeJournal(dir.resolve("journal.jsonl"), NY).readAll(), Corrections.NONE, S, fees, bars, LocalDate.of(2027, 1, 20), NY);
        assertThat(t).contains("BACK TO PAPER reached on 2027-01-18");                              // the 10th loss: 300.30
    }
}
