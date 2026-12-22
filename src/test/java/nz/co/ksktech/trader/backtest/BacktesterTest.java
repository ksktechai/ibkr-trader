package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class BacktesterTest {

    private final TraderConfig cfg = TestSupport.config();
    private final Backtester bt = new Backtester(cfg, Backtester.Costs.standard());

    /** 14 quiet sessions before DAY: high 30.20, close 29.50, opening-range volume 150k. */
    private List<Session> history() {
        List<Session> out = new ArrayList<>();
        LocalDate d = DAY.minusDays(25);
        while (out.size() < 14) {
            if (d.getDayOfWeek().getValue() <= 5) {
                out.add(new Session(d, List.of(
                        bar(at(d, 9, 30), "29", "29.5", "28.9", "29.2", 50_000),
                        bar(at(d, 9, 35), "29.2", "29.4", "29.0", "29.1", 50_000),
                        bar(at(d, 9, 40), "29.1", "29.3", "29.0", "29.2", 50_000),
                        bar(at(d, 15, 55), "29.4", "30.20", "28.8", "29.50", 80_000))));
            }
            d = d.plusDays(1);
        }
        return out;
    }

    /** Opening range 30.40-31.00 with breakout bar at 09:45 closing 31.20 -> entry limit 31.24, stop 30.40, target 32.92. */
    private Session today(List<String[]> afterBreakout) {
        List<Candle> bars = new ArrayList<>(session(DAY, "30.10",
                List.<String[]>of(new String[]{"30.85", "31.30", "30.80", "31.20", "120000"})));
        Instant t = at(DAY, 9, 50);
        for (String[] a : afterBreakout) {
            bars.add(bar(t, a[0], a[1], a[2], a[3], 50_000));
            t = t.plusSeconds(300);
        }
        bars.add(bar(at(DAY, 15, 45), "31.5", "31.6", "31.4", "31.50", 50_000));
        bars.add(bar(at(DAY, 15, 50), "31.5", "31.6", "31.4", "31.55", 50_000));
        bars.add(bar(at(DAY, 15, 55), "31.5", "31.6", "31.4", "31.60", 50_000));
        return new Session(DAY, bars);
    }

    private BacktestResult run(Session day) {
        List<Session> soxl = new ArrayList<>(history());
        soxl.add(day);
        Map<Instrument, List<Session>> data = new LinkedHashMap<>();
        data.put(SOXL, soxl);
        return bt.run(data, new BigDecimal("1000"));
    }

    @Test
    void targetHitIsAWin() {
        BacktestResult r = run(today(List.of(
                new String[]{"31.20", "31.40", "31.10", "31.30"},   // fills at open 31.20
                new String[]{"31.30", "33.00", "31.25", "32.95"})));  // target 32.92
        assertThat(r.trades()).hasSize(1);
        SimTrade t = r.trades().getFirst();
        assertThat(t.exitReason()).isEqualTo("target");
        assertThat(t.entryPrice()).isEqualByComparingTo("31.20");
        assertThat(t.quantity()).isEqualTo(15);
        // (32.92 - 31.20) x 15 = 25.80 - 2.00 fees
        assertThat(t.pnl()).isEqualByComparingTo("23.80");
        assertThat(r.report()).contains("Trades: 1").contains("Win rate: 100.0%");
    }

    @Test
    void stopHitIsALossWithSlippage() {
        BacktestResult r = run(today(List.<String[]>of(
                new String[]{"31.20", "31.25", "30.30", "30.35"})));  // fills at 31.20 and the same bar hits 30.40
        SimTrade t = r.trades().getFirst();
        assertThat(t.exitReason()).isEqualTo("stop");
        assertThat(t.exitPrice()).isEqualByComparingTo("30.38");     // 30.40 minus 0.05% slippage, rounded down
        assertThat(t.pnl().signum()).isNegative();
    }

    @Test
    void entryThatNeverTradesDownToTheLimitDoesNotFill() {
        BacktestResult r = run(today(List.<String[]>of(
                new String[]{"31.60", "32.00", "31.50", "31.90"})));  // stays above 31.24
        assertThat(r.trades()).isEmpty();
        assertThat(r.unfilledEntries()).isEqualTo(1);
    }

    @Test
    void positionStillOpenIsSoldBeforeTheClose() {
        BacktestResult r = run(today(List.<String[]>of(
                new String[]{"31.20", "31.40", "31.10", "31.30"})));
        SimTrade t = r.trades().getFirst();
        assertThat(t.exitReason()).isEqualTo("close");
        assertThat(t.exitTime()).isEqualTo(at(DAY, 15, 45));         // bar ending 15:50
    }

    @Test
    void noLookAhead_contextUsesOnlyEarlierSessions() {
        assertThat(bt.context(history(), DAY)).hasValueSatisfying(c -> {
            assertThat(c.prevHigh()).isEqualByComparingTo("30.20");
            assertThat(c.prevClose()).isEqualByComparingTo("29.50");
            assertThat(c.avgOpeningRangeVolume()).isEqualTo(150_000);
        });
    }

    private Map<Instrument, List<Session>> winningDayAt100x() {
        // The same winning day as targetHitIsAWin, but at 100x the price (as after a 1:100 reverse split).
        List<Session> soxl = new ArrayList<>();
        for (Session s : history()) soxl.add(times100(s));
        soxl.add(times100(today(List.of(
                new String[]{"31.20", "31.40", "31.10", "31.30"},
                new String[]{"31.30", "33.00", "31.25", "32.95"}))));
        Map<Instrument, List<Session>> data = new LinkedHashMap<>();
        data.put(SOXL, soxl);
        return data;
    }

    @Test
    void ordinaryStocksAreNeverRescaled_aHighPriceIsReal() {
        BacktestResult r = bt.run(winningDayAt100x(), new BigDecimal("1000"));   // flag off by default
        assertThat(r.rescaledDays()).isZero();
        assertThat(r.trades()).isEmpty();                    // 3,120 USD a share: the 600 USD limit buys none
        assertThat(r.skippedByRisk()).isEqualTo(1);
    }

    @Test
    void reverseSplitAdjustedPricesAreRescaledToBeTradeable() {
        Backtester bt = new Backtester(TestSupport.config("trader.instruments[0].rescale-split-history", "true"),
                Backtester.Costs.standard());
        assertThat(bt.scaleFactor(new BigDecimal("4902"))).isEqualByComparingTo("100");   // -> 49.02
        assertThat(bt.scaleFactor(new BigDecimal("45.27"))).isEqualByComparingTo("1");
        BacktestResult r = bt.run(winningDayAt100x(), new BigDecimal("1000"));

        assertThat(r.trades()).hasSize(1);
        assertThat(r.trades().getFirst().exitReason()).isEqualTo("target");
        assertThat(r.trades().getFirst().pnl()).isEqualByComparingTo("23.80");
        assertThat(r.rescaledDays()).isPositive();
    }

    // ---- Blog-style exits. Fill at 31.20, stop 30.40, so R = 0.80: partial at 31.80, break-even from 32.00.
    // 15 shares: 5 sold at the partial, 10 left. Every sell is its own order with the 1 USD minimum.

    private SimTrade scaleOut(List<String[]> afterBreakout) {
        List<Session> soxl = new ArrayList<>(history());
        soxl.add(today(afterBreakout));
        Backtester so = new Backtester(cfg, Backtester.Costs.standard(), Backtester.ExitStyle.SCALE_OUT);
        BacktestResult r = so.run(Map.of(SOXL, soxl), new BigDecimal("1000"));
        assertThat(r.trades()).hasSize(1);
        return r.trades().getFirst();
    }

    @Test
    void scaleOut_partialThenBreakEven() {
        SimTrade t = scaleOut(List.of(
                new String[]{"31.20", "31.40", "31.10", "31.30"},     // fills at open 31.20
                new String[]{"31.30", "32.05", "31.30", "31.90"},     // 5 sold at 31.80, 1R reached
                new String[]{"31.90", "31.95", "31.15", "31.20"}));   // falls back to entry: 10 out at 31.18
        assertThat(t.exitReason()).isEqualTo("partial+breakeven");
        assertThat(t.fees()).isEqualByComparingTo("3.00");
        // 5 x 0.60 + 10 x (-0.02) = 2.80, minus 3.00 fees
        assertThat(t.pnl()).isEqualByComparingTo("-0.20");
    }

    @Test
    void scaleOut_trailsConfirmedSwingLows() {
        SimTrade t = scaleOut(List.of(
                new String[]{"31.20", "31.40", "31.10", "31.30"},
                new String[]{"31.30", "32.05", "31.30", "31.90"},     // partial, break-even
                new String[]{"31.90", "32.40", "31.60", "32.30"},
                new String[]{"32.30", "32.60", "31.50", "32.50"},     // swing low 31.50 ...
                new String[]{"32.50", "32.90", "31.70", "32.80"},     // ... confirmed: stop raised to 31.50
                new String[]{"31.80", "31.85", "31.45", "31.60"}));   // trail hit: 10 out at 31.48
        assertThat(t.exitReason()).isEqualTo("partial+trail");
        // 5 x 0.60 + 10 x 0.28 = 5.80, minus 3.00 fees
        assertThat(t.pnl()).isEqualByComparingTo("2.80");
    }

    @Test
    void scaleOut_stopBeforeAnyProfitSellsEverything() {
        SimTrade t = scaleOut(List.of(
                new String[]{"31.20", "31.40", "31.10", "31.30"},
                new String[]{"31.30", "31.90", "30.30", "30.50"}));   // touches the partial AND the stop: stop wins
        assertThat(t.exitReason()).isEqualTo("stop");
        // 15 x (30.38 - 31.20) = -12.30, minus 2.00 fees
        assertThat(t.pnl()).isEqualByComparingTo("-14.30");
    }

    @Test
    void scaleOut_restIsSoldBeforeTheClose() {
        SimTrade t = scaleOut(List.<String[]>of(
                new String[]{"31.20", "31.40", "31.10", "31.30"},
                new String[]{"31.30", "31.85", "31.30", "31.50"}));   // partial only, never reaches 1R
        assertThat(t.exitReason()).isEqualTo("partial+close");
        assertThat(t.exitTime()).isEqualTo(at(DAY, 15, 45));
        // 5 x 0.60 + 10 x (31.49 - 31.20) = 5.90, minus 3.00 fees
        assertThat(t.pnl()).isEqualByComparingTo("2.90");
    }

    @Test
    void suiteReportsEverySymbolOnItsOwnForBothExitStyles() {
        Instrument nvda = new Instrument("NVDA", "SMART", "NASDAQ", "USD");
        TraderConfig c = TestSupport.config("trader.instruments[2].symbol", "NVDA",
                "trader.instruments[2].primary-exchange", "NASDAQ", "trader.instruments[2].currency", "USD",
                "trader.instruments[2].live", "false");
        List<Session> soxl = new ArrayList<>(history());
        soxl.add(today(List.of(new String[]{"31.20", "31.40", "31.10", "31.30"},
                new String[]{"31.30", "33.00", "31.25", "32.95"})));
        Map<Instrument, List<Session>> data = new LinkedHashMap<>();
        data.put(SOXL, soxl);
        data.put(nvda, new ArrayList<>(history()));
        BacktestSuite.Outcome o = new BacktestSuite(c, Backtester.Costs.standard()).run(data, new BigDecimal("1000"));

        assertThat(o.combined()).containsKeys(Backtester.ExitStyle.FIXED, Backtester.ExitStyle.SCALE_OUT);
        assertThat(o.perSymbol().get(Backtester.ExitStyle.FIXED)).containsKeys("SOXL", "NVDA");
        String report = BacktestSuite.report(o, List.of("SOXL", "SOXS"));
        assertThat(report).contains("exits bracket").contains("exits scale-out").contains("Skill or luck?")
                .contains("By year");
        assertThat(o.baseline()).containsKeys(Backtester.ExitStyle.FIXED, Backtester.ExitStyle.SCALE_OUT);
        assertThat(report).containsPattern("SOXL\\s+yes\\s+bracket\\s+1 ");
        assertThat(report).containsPattern("NVDA\\s+no\\s+scale-out\\s+0 ");
    }

    @Test
    void randomBaselineIsRepeatableAndTakesTheRequestedNumberOfTrades() {
        // Ten winning breakout days: every random entry after the range has the same tidy shape, so trades happen.
        List<Session> soxl = new ArrayList<>(history());
        for (int k = 1; k <= 10; k++) {
            LocalDate d = DAY.plusDays(k);
            if (d.getDayOfWeek().getValue() > 5) continue;
            soxl.add(new Session(d, today(List.of(new String[]{"31.20", "31.40", "31.10", "31.30"},
                    new String[]{"31.30", "33.00", "31.25", "32.95"})).bars().stream()
                    .map(b -> bar(b.start().plus(java.time.Duration.ofDays(d.toEpochDay() - DAY.toEpochDay())),
                            b.open().toPlainString(), b.high().toPlainString(), b.low().toPlainString(),
                            b.close().toPlainString(), b.volume())).toList()));
        }
        RandomBaseline rb = new RandomBaseline(cfg, Backtester.Costs.standard(), Backtester.ExitStyle.FIXED);
        RandomBaseline.Result a = rb.run(Map.of(SOXL, soxl), new BigDecimal("1000"), 3, 10.0, 20);
        RandomBaseline.Result b = rb.run(Map.of(SOXL, soxl), new BigDecimal("1000"), 3, 10.0, 20);
        assertThat(a.totals()).containsExactly(b.totals());               // seeded: same answer every time
        assertThat(java.util.Arrays.stream(a.totals()).anyMatch(t -> t != 0)).isTrue();   // trades were taken
        assertThat(a.strategyBeatsPct()).isBetween(0.0, 100.0);
    }

    @Test
    void baselinePercentileMaths() {
        RandomBaseline.Result r = new RandomBaseline.Result(4, 5, new double[]{-10, 0, 5, 20}, 6);
        assertThat(r.strategyBeatsPct()).isEqualTo(75.0);                // beats -10, 0 and 5
        assertThat(r.percentileValue(0)).isEqualTo(-10);
        assertThat(r.percentileValue(1)).isEqualTo(20);
    }

    private static Session times100(Session s) {
        BigDecimal h = new BigDecimal("100");
        return new Session(s.date(), s.bars().stream().map(b -> new Candle(b.start(), b.open().multiply(h),
                b.high().multiply(h), b.low().multiply(h), b.close().multiply(h), b.volume())).toList());
    }

    private Map<Instrument, List<Session>> winningSoxlDay() {
        List<Session> soxl = new ArrayList<>(history());
        soxl.add(today(List.of(new String[]{"31.20", "31.40", "31.10", "31.30"},
                new String[]{"31.30", "33.00", "31.25", "32.95"})));
        Map<Instrument, List<Session>> data = new LinkedHashMap<>();
        data.put(SOXL, soxl);
        return data;
    }

    @Test
    void dayFilterDecidesWhatMayTradeWithoutChangingTheLevels() {
        var data = winningSoxlDay();
        assertThat(bt.withDayFilter((i, d) -> true).run(data, new BigDecimal("1000")).trades()).hasSize(1);
        Backtester blocked = new Backtester(cfg, Backtester.Costs.standard()).withDayFilter((i, d) -> !d.equals(DAY));
        assertThat(blocked.run(data, new BigDecimal("1000")).trades()).isEmpty();
    }

    @Test
    void downDayModeTradesInverseFundsOnlyOnFallingMarketDays() {
        var data = winningSoxlDay();
        Map<java.time.LocalDate, String> trend = new java.util.TreeMap<>();
        data.get(SOXL).forEach(x -> trend.put(x.date(), "up"));
        trend.put(DAY, "down");
        BacktestSuite suite = new BacktestSuite(cfg, Backtester.Costs.standard());

        // Pretend SOXL is an inverse fund: it may only trade on the down day, which is when the breakout happens.
        var asInverse = suite.byMarketTrend(data, new BigDecimal("1000"), trend, java.util.Set.of(SOXL.key()));
        assertThat(asInverse.get("Normal stocks, every day (today's setup)").trades()).isEmpty();
        assertThat(asInverse.get("DOWN-DAY MODE: normal on up days, inverse ETFs on down days").trades()).hasSize(1);
        assertThat(asInverse.get("Inverse ETFs on down days only").trades()).hasSize(1);

        // As a normal stock: traded every day, skipped when sitting out down days.
        var asNormal = suite.byMarketTrend(data, new BigDecimal("1000"), trend, java.util.Set.of());
        assertThat(asNormal.get("Normal stocks, every day (today's setup)").trades()).hasSize(1);
        assertThat(asNormal.get("Normal stocks, sit out down days").trades()).isEmpty();
        assertThat(asNormal.get("DOWN-DAY MODE: normal on up days, inverse ETFs on down days").trades()).isEmpty();

        String report = BacktestSuite.marketTrendReport(asInverse, trend);
        assertThat(report).contains("=== Up and down markets", "Down day = QQQ closed below its 20-day average",
                "1 of " + trend.size() + " days", "By year:");
    }
}
