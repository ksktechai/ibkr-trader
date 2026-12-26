package nz.co.ksktech.trader.smallcap;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.ScanHit;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.engine.TradingEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.smallcap.SmallCapFixture.GAPR;
import static org.assertj.core.api.Assertions.assertThat;

class SmallCapEngineTest {

    @TempDir
    Path dir;

    private final SimulatedBroker broker = new SimulatedBroker();
    private final List<String> messages = new ArrayList<>();

    @BeforeEach
    void setUp() {
        broker.connect();
        broker.setDaily(GAPR, List.of(bar(at(DAY.minusDays(1), 9, 30), "4.80", "5.10", "4.70", "5.00", 900_000)));
        broker.setExtended(GAPR, DAY, SmallCapFixture.breakout());
        broker.setScan(List.of(new ScanHit(GAPR, 0)));
    }

    private TradingEngine engine(String kind, Instant now) {
        var cfg = TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", kind);
        return new TradingEngine(cfg, broker, messages::add, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void scannerPickBreakingItsPremarketHighGetsABracketThatExpiresInFiveMinutes() throws Exception {
        Instant now = at(DAY, 9, 32).plusSeconds(15);
        TradingEngine e = engine("smallcap", now);
        e.smallCapTick();

        assertThat(broker.scans()).isEqualTo(1);
        assertThat(e.watched()).extracting(Instrument::symbol).containsExactly("GAPR");
        assertThat(broker.orders()).hasSize(1);
        var o = broker.orders().getFirst();
        assertThat(o.instrument()).isEqualTo(GAPR);
        assertThat(o.entryLimit()).isEqualByComparingTo("6.64");
        assertThat(o.stop()).isEqualByComparingTo("6.30");
        // worst case within the 15 USD test limit
        assertThat(o.entryLimit().subtract(o.stop()).multiply(java.math.BigDecimal.valueOf(o.quantity())))
                .isLessThanOrEqualTo(new java.math.BigDecimal("15"));
        assertThat(broker.expiries().getFirst()).isEqualTo(now.plusSeconds(300));
        assertThat(messages).anyMatch(m -> m.contains("watching GAPR"));
        assertThat(messages).anyMatch(m -> m.startsWith("BUY") && m.contains("GAPR"));

        List<String> log = Files.readAllLines(dir.resolve("smallcap").resolve(DAY + ".csv"));
        assertThat(log.getFirst()).startsWith("time_ny,symbol");
        assertThat(log.get(1)).contains("GAPR", "NASDAQ", "32.0", "600000", "SIGNAL");
    }

    /** The live bot, with night minutes in IBKR's answer: the same order and the same log line as without them. */
    @Test
    void nightMinutesChangeNothingForTheLiveBot() throws Exception {
        broker.setExtended(GAPR, DAY, SmallCapFixture.withNight(SmallCapFixture.breakout()));
        engine("smallcap", at(DAY, 9, 32).plusSeconds(15)).smallCapTick();
        assertThat(broker.orders()).hasSize(1);
        assertThat(broker.orders().getFirst().entryLimit()).isEqualByComparingTo("6.64");
        assertThat(Files.readAllLines(dir.resolve("smallcap").resolve(DAY + ".csv")).get(1))
                .contains(",32.0,600000,6.50,08:00,").contains(",0.81,").contains("SIGNAL");   // 730,000 of an average 900,000 shares
    }

    @Test
    void ordinaryOpeningRangeModeIgnoresTheScanner() {
        TradingEngine e = engine("orb", at(DAY, 9, 32).plusSeconds(15));
        e.smallCapTick();
        assertThat(broker.scans()).isZero();
        assertThat(broker.orders()).isEmpty();
    }

    @Test
    void smallCapModeDoesNotRunTheOpeningRangeStrategy() {
        TradingEngine e = engine("smallcap", at(DAY, 9, 50));
        e.tick();
        assertThat(broker.orders()).isEmpty();
    }

    @Test
    void otcAndForeignScannerRowsAreDropped() {
        broker.setScan(List.of(new ScanHit(new Instrument("OTCX", "SMART", "PINK", "USD"), 0),
                new ScanHit(new Instrument("CANX", "SMART", "NASDAQ", "CAD"), 1)));
        TradingEngine e = engine("smallcap", at(DAY, 9, 32).plusSeconds(15));
        e.smallCapTick();
        assertThat(e.watched()).isEmpty();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages).anyMatch(m -> m.contains("watching nothing"));
    }

    @Test
    void noNewTradeWhileHoldingOne() {
        TradingEngine e = engine("smallcap", at(DAY, 9, 32).plusSeconds(15));
        e.smallCapTick();
        e.smallCapTick();
        assertThat(broker.orders()).hasSize(1);
    }

    @Test
    void noEntriesAfterTheWindow() {
        TradingEngine e = engine("smallcap", at(DAY, 10, 31));
        e.smallCapTick();
        assertThat(broker.scans()).isZero();
        assertThat(broker.orders()).isEmpty();
    }

    @Test
    void etfsFromTheScannerAreSkippedAndReported() {
        Instrument etf = new Instrument("OKLL", "SMART", "NASDAQ", "USD");
        broker.setScan(List.of(new ScanHit(etf, 0), new ScanHit(GAPR, 1)));
        broker.setStockType(etf, "ETF");
        broker.setStockType(GAPR, "COMMON");
        TradingEngine e = engine("smallcap", at(DAY, 9, 32).plusSeconds(15));
        e.smallCapTick();
        assertThat(e.watched()).extracting(Instrument::symbol).containsExactly("GAPR");
        assertThat(messages).anyMatch(m -> m.contains("watching GAPR | skipped, not ordinary shares: OKLL (ETF)"));
    }

    @Test
    void delayedDataStopsTradingAndWarnsOnce() {
        broker.setExtended(GAPR, DAY, SmallCapFixture.breakout());
        TradingEngine e = engine("smallcap", at(DAY, 9, 47).plusSeconds(15));  // newest bar is 15 minutes old
        e.smallCapTick();
        e.smallCapTick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages.stream().filter(m -> m.startsWith("NO TRADES: market data is delayed"))).hasSize(1);
    }

    @Test
    void unfilledSmallCapEntrySaysFiveMinutes() {
        TradingEngine e = engine("smallcap", at(DAY, 9, 32).plusSeconds(15));
        e.smallCapTick();
        broker.emit(new nz.co.ksktech.trader.broker.OrderUpdate("41", nz.co.ksktech.trader.broker.OrderUpdate.Role.ENTRY,
                "GAPR", nz.co.ksktech.trader.broker.OrderUpdate.Status.CANCELLED, 0, java.math.BigDecimal.ZERO, ""));
        assertThat(messages).contains("No fill: the GAPR entry was not filled within 5 minutes and has been cancelled. "
                + "Unfilled entries don't count toward the daily limit.");
    }

    private static final Instrument NEXT = new Instrument("NEXT", "SMART", "NASDAQ", "USD");

    /** NEXT: prev close 2.40, premarket high 3.20 on 700k shares, breaks it on the 09:32 bar. */
    private void addNext() {
        broker.setDaily(NEXT, List.of(bar(at(DAY.minusDays(1), 9, 30), "2.30", "2.50", "2.20", "2.40", 900_000)));
        broker.setExtended(NEXT, DAY, List.of(
                bar(at(DAY, 8, 0), "2.60", "3.20", "2.55", "3.00", 700_000),
                bar(at(DAY, 9, 30), "3.05", "3.15", "3.00", "3.10", 50_000),
                bar(at(DAY, 9, 31), "3.10", "3.15", "3.02", "3.10", 50_000),
                bar(at(DAY, 9, 32), "3.10", "3.30", "3.08", "3.28", 90_000)));
        broker.setScan(List.of(new ScanHit(GAPR, 0), new ScanHit(NEXT, 1)));
    }

    @Test
    void unfilledEntryDoesNotUseUpTheDayButBlocksWhileItWaits() {
        addNext();
        engine("smallcap", at(DAY, 9, 32).plusSeconds(15)).smallCapTick();   // GAPR order
        assertThat(broker.orders()).hasSize(1);
        broker.clearPositions();   // the simulator books a position on order; IBKR only does so on a fill

        engine("smallcap", at(DAY, 9, 33).plusSeconds(15)).smallCapTick();   // NEXT signals, GAPR still pending
        assertThat(broker.orders()).hasSize(1);

        broker.emit(new nz.co.ksktech.trader.broker.OrderUpdate("41", nz.co.ksktech.trader.broker.OrderUpdate.Role.ENTRY,
                "GAPR", nz.co.ksktech.trader.broker.OrderUpdate.Status.CANCELLED, 0, java.math.BigDecimal.ZERO, ""));
        assertThat(messages).anyMatch(m -> m.contains("Unfilled entries don't count toward the daily limit"));

        engine("smallcap", at(DAY, 9, 33).plusSeconds(15)).smallCapTick();   // now NEXT may go
        assertThat(broker.orders()).hasSize(2);
        assertThat(broker.orders().get(1).instrument()).isEqualTo(NEXT);
    }

    /** Two losses the size of the first real one (24 Dec 2026) add up to 119.88: a third trade must not follow. */
    @Test
    void twoFullLossesEndTheDay() {
        var journal = new nz.co.ksktech.trader.journal.TradeJournal(dir.resolve("journal.jsonl"), ET);
        for (String order : List.of("3", "6")) {
            journal.record(new nz.co.ksktech.trader.journal.JournalEvent(at(DAY, 9, 31),
                    nz.co.ksktech.trader.journal.JournalEvent.Type.EXITED, "AAA" + order, 461L, java.math.BigDecimal.ONE,
                    null, null, new java.math.BigDecimal("-59.94"), "stop-loss order " + order));
        }
        var cfg = TestSupport.config("trader.data-dir", dir.toString(), "trader.strategy.kind", "smallcap",
                "trader.risk.max-loss-per-trade-usd", "60.00", "trader.risk.weekly-loss-limit-usd", "160.00");
        new TradingEngine(cfg, broker, messages::add, Clock.fixed(at(DAY, 9, 32).plusSeconds(15), ZoneOffset.UTC))
                .smallCapTick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages).anyMatch(m -> m.startsWith("No more small-cap trades today: daily loss stop (-119.88 USD"));
    }

    @Test
    void dailyLossStopEndsTradingForTheDay() {
        var journal = new nz.co.ksktech.trader.journal.TradeJournal(dir.resolve("journal.jsonl"), ET);
        journal.record(new nz.co.ksktech.trader.journal.JournalEvent(at(DAY, 9, 31), 
                nz.co.ksktech.trader.journal.JournalEvent.Type.EXITED, "AAAA", 100L, java.math.BigDecimal.ONE, null,
                null, new java.math.BigDecimal("-121.50"), "stop-loss order 9"));
        TradingEngine e = engine("smallcap", at(DAY, 9, 32).plusSeconds(15));
        e.smallCapTick();
        e.smallCapTick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages.stream().filter(m -> m.startsWith("No more small-cap trades today: daily loss stop")))
                .hasSize(1);
    }

    @Test
    void tenFilledTradesIsTheDailyLimit() {
        var journal = new nz.co.ksktech.trader.journal.TradeJournal(dir.resolve("journal.jsonl"), ET);
        for (int k = 0; k < 10; k++) {
            journal.record(new nz.co.ksktech.trader.journal.JournalEvent(at(DAY, 9, 31),
                    nz.co.ksktech.trader.journal.JournalEvent.Type.ENTRY_FILLED, "S" + k, 1L, java.math.BigDecimal.ONE,
                    null, null, null, ""));
        }
        engine("smallcap", at(DAY, 9, 32).plusSeconds(15)).smallCapTick();
        assertThat(broker.orders()).isEmpty();
        assertThat(messages).anyMatch(m -> m.contains("daily limit of 10 trades reached"));
    }

    @Test
    void candidateLogCarriesCountryTrendAndHighTime() throws Exception {
        broker.setIsin(GAPR, "KYG1234A1012");
        List<nz.co.ksktech.trader.core.Candle> qqq = new java.util.ArrayList<>();
        for (int k = 25; k >= 1; k--) {
            String px = Integer.toString(500 + (25 - k));         // rising: last close above its 20-day average
            qqq.add(bar(at(DAY.minusDays(k), 9, 30), px, px, px, px, 1_000_000));
        }
        broker.setDaily(new Instrument("QQQ", "SMART", "NASDAQ", "USD"), qqq);
        engine("smallcap", at(DAY, 9, 32).plusSeconds(15)).smallCapTick();
        assertThat(messages).anyMatch(m -> m.contains("watching GAPR (KY)"));
        List<String> log = java.nio.file.Files.readAllLines(dir.resolve("smallcap").resolve(DAY + ".csv"));
        assertThat(log.getFirst()).isEqualTo("time_ny,symbol,exchange,last,gap_pct,premarket_volume,premarket_high,"
                + "premarket_high_at,isin,country,qqq_trend,vol_vs_avg_day,likely_halts,last_halt_at,decision");
        // 730k traded so far against a 900k average day (the one daily bar set up for GAPR)
        assertThat(log.get(1)).contains(",6.50,08:00,KYG1234A1012,KY,up,0.81,0,,\"SIGNAL");
    }

    @Test
    void afterTheCloseTheBiggestGainersAreComparedWithWhatTheBotWatched() throws Exception {
        engine("smallcap", at(DAY, 9, 32).plusSeconds(15)).smallCapTick();     // GAPR watched (and bought)
        Instrument bigr = new Instrument("BIGR", "SMART", "NYSE", "USD");
        Instrument penny = new Instrument("PNNY", "SMART", "NASDAQ", "USD");
        broker.setDaily(GAPR, List.of(bar(at(DAY.minusDays(1), 9, 30), "4.80", "5.10", "4.70", "5.00", 900_000),
                bar(at(DAY, 9, 30), "6.40", "7.40", "6.30", "7.10", 5_000_000)));
        broker.setDaily(bigr, List.of(bar(at(DAY.minusDays(1), 9, 30), "5", "5", "5", "5.00", 100_000),
                bar(at(DAY, 9, 30), "5.5", "13", "5.4", "12.00", 9_000_000)));
        broker.setDaily(penny, List.of(bar(at(DAY.minusDays(1), 9, 30), "1", "1", "1", "1.20", 100_000),
                bar(at(DAY, 9, 30), "1.2", "2", "1.2", "1.80", 9_000_000)));
        broker.setScan(List.of(new ScanHit(bigr, 0), new ScanHit(GAPR, 1), new ScanHit(penny, 2)));

        String msg = engine("smallcap", at(DAY, 16, 15)).moversReview();

        assertThat(msg).startsWith("Top movers " + DAY + ": the bot watched 1 of today's 3 biggest gainers.");
        assertThat(msg).contains("BIGR +140.0% (not in the morning scan's top 5", "PNNY +50.0% (price outside 2.00-20.00)");
        List<String> csv = java.nio.file.Files.readAllLines(dir.resolve("review").resolve(DAY + ".csv"));
        assertThat(csv.getFirst()).isEqualTo("rank,symbol,exchange,change_pct,close,high,volume,watched,note");
        assertThat(csv.get(2)).startsWith("2,GAPR,NASDAQ,42.0,7.10,7.40,5000000,yes,\"watched; last check: SIGNAL");
    }

    @Test
    void openingRangeModeHasNoMoversReview() {
        assertThat(engine("orb", at(DAY, 16, 15)).moversReview()).isEmpty();
        assertThat(broker.scans()).isZero();
    }

    /** Characterisation (2026-12-23, before the BrokerGateway split): the exact small-cap bracket and expiry. */
    @Test
    void characterisationSmallCapBracketIsUnchanged() {
        Instant now = at(DAY, 9, 32).plusSeconds(15);
        engine("smallcap", now).smallCapTick();
        assertThat(broker.orders()).hasSize(1);
        assertThat(broker.orders().getFirst().toString() + " expires " + broker.expiries().getFirst()).isEqualTo(
                "BracketOrder[instrument=Instrument[symbol=GAPR, exchange=SMART, primaryExchange=NASDAQ, currency=USD], quantity=38, entryLimit=6.64, stop=6.30, target=7.32] expires 2026-12-16T14:37:15Z");
    }
}
