package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static nz.co.ksktech.trader.TestSupport.*;
import static nz.co.ksktech.trader.backtest.LaterFills.Outcome.*;
import static org.assertj.core.api.Assertions.assertThat;

class LaterFillsTest {
    final LaterFills later = new LaterFills(TestSupport.config("trader.strategy.kind", "smallcap"), Backtester.Costs.standard(), LaterFills.Source.EVERY_MINUTE);
    final LaterFills tradedOnly = new LaterFills(TestSupport.config("trader.strategy.kind", "smallcap"), Backtester.Costs.standard(), LaterFills.Source.ONLY_TRADED_MINUTES);
    final BracketOrder order = new BracketOrder(new Instrument("X", "SMART", "NASDAQ", "USD"), 100, n("4.85"), n("4.55"), n("5.45"));
    static final LocalTime FULL = LocalTime.of(16, 0);

    static BigDecimal n(String s) { return new BigDecimal(s); }

    LaterFills.Result play(List<Candle> bars) { return later.play(order, DAY, bars, at(DAY, 9, 35).plusSeconds(15), at(DAY, 9, 40).plusSeconds(15), FULL); }

    /** Quiet prices around 5.00 all day, and the given minutes from 09:35 on. */
    static List<Candle> day(int untilHour, int untilMinute, String... from0935) {
        List<Candle> out = new ArrayList<>();
        for (Instant t = at(DAY, 9, 30); t.isBefore(at(DAY, untilHour, untilMinute)); t = t.plusSeconds(60)) {
            int k = (int) ((t.getEpochSecond() - at(DAY, 9, 35).getEpochSecond()) / 60);
            String[] b = (k >= 0 && k < from0935.length && !t.isBefore(at(DAY, 9, 35)) ? from0935[k] : "5.00 5.05 4.95 5.00").split(" ");
            out.add(bar(t, b[0], b[1], b[2], b[3], b.length > 4 ? Long.parseLong(b[4]) : 1000));
        }
        return out;
    }

    /** The reviewer's case, minute by minute. */
    @Test void boughtBelowTheStopIsSoldThereAtMost() {
        var r = play(day(16, 0, "5.00 5.05 4.95 5.00", "4.20 4.30 4.10 4.15"));
        assertThat(r.outcome()).isEqualTo(FILLED);
        assertThat(r.trade().entryPrice()).isEqualByComparingTo("4.20");
        assertThat(r.trade().exitPrice()).isEqualByComparingTo("4.19");
        assertThat(r.trade().pnl()).isNegative();
    }

    @Test void theStopInTheMinuteOfThePurchaseAndAGapLater() {
        assertThat(play(day(16, 0, "5.00 5.05 4.95 5.00", "4.90 4.95 4.50 4.60")).trade()).satisfies(t -> {
            assertThat(t.entryPrice()).isEqualByComparingTo("4.85");
            assertThat(t.exitPrice()).isEqualByComparingTo("4.54");
        });
        assertThat(play(day(16, 0, "5.00 5.05 4.95 5.00", "4.90 4.95 4.80 4.90", "4.10 4.20 4.00 4.10")).trade().exitPrice()).isEqualByComparingTo("4.09");
    }

    @Test void theSaleBeforeTheCloseGoesByTheClock() {
        var r = play(day(16, 0, "5.00 5.05 4.95 5.00", "4.90 4.95 4.80 4.90"));
        assertThat(r.trade().exitReason()).isEqualTo("close");
        assertThat(r.trade().exitTime()).isEqualTo(at(DAY, 15, 49));                       // the minute that ends at 15:50
        assertThat(play(day(15, 50, "5.00 5.05 4.95 5.00", "4.90 4.95 4.80 4.90")).trade().exitTime()).isEqualTo(at(DAY, 15, 49));
        assertThat(later.play(order, DAY, day(13, 0, "5.00 5.05 4.95 5.00", "4.90 4.95 4.80 4.90"), at(DAY, 9, 35).plusSeconds(15), at(DAY, 9, 40).plusSeconds(15), LocalTime.of(13, 0)).trade().exitTime())
                .isEqualTo(at(DAY, 12, 49));
    }

    /** Also when the stop came early: else only the trades that ended early would be left of such files. */
    @Test void aFileThatDoesntCoverTheDayIsNoAnswer() {
        assertThat(play(day(10, 15)).outcome()).isEqualTo(INCOMPLETE);
        assertThat(play(day(15, 49, "5.00 5.05 4.95 5.00", "4.90 4.95 4.50 4.60")).outcome()).isEqualTo(INCOMPLETE);
        assertThat(play(day(16, 0).subList(6, 390)).outcome()).isEqualTo(INCOMPLETE);       // begins at 09:36
        assertThat(play(day(16, 0)).outcome()).isEqualTo(NOT_FILLED);
        assertThat(play(List.of()).outcome()).isEqualTo(NO_PRICES);
    }

    @Test void aPauseIsToldApart() {
        assertThat(play(day(16, 0, "5.00 5.05 4.95 5.00", "4.90 4.95 4.80 4.90")).pause()).isFalse();
        List<Candle> halt = day(16, 0, "5.00 5.05 4.95 5.00", "4.90 4.95 4.80 4.90", "4.90 4.90 4.90 4.90 0", "4.90 4.90 4.90 4.90 0", "4.90 4.90 4.90 4.90 0", "4.90 4.90 4.90 4.90 0", "4.00 4.10 3.90 4.00");
        assertThat(play(halt).pause()).isTrue();
        assertThat(play(halt).trade().exitPrice()).isEqualByComparingTo("3.99");
        List<Candle> left = halt.stream().filter(b -> b.volume() > 0).toList();                             // the same pause from a source that leaves out empty minutes
        var r = tradedOnly.play(order, DAY, left, at(DAY, 9, 35).plusSeconds(15), at(DAY, 9, 40).plusSeconds(15), FULL);
        assertThat(r.trade()).isEqualTo(play(halt).trade());
        assertThat(r.pause()).isTrue();
    }

    // ---- third review of 29 December ----

    /** The reviewer's case: the order's own minute touched the limit, the next one had no trade, 09:37 did. The touch alone is no fill, but it doesn't undo the later one either. */
    @Test void aTouchAtTheEdgeNeitherMakesNorUndoesAFill() {
        var r = play(day(16, 0, "4.90 4.95 4.80 4.90", "4.90 4.90 4.90 4.90 0", "4.75 4.80 4.70 4.78"));
        assertThat(r.outcome()).isEqualTo(FILLED);
        assertThat(r.edgeTouched()).isTrue();
        assertThat(r.trade().entryTime()).isEqualTo(at(DAY, 9, 37));
        var early = play(day(16, 0, "5.00 5.05 4.95 5.00", "4.80 4.90 4.75 4.85", "4.90 4.95 4.86 4.90", "4.90 4.95 4.86 4.90", "4.90 4.95 4.86 4.90", "4.80 4.90 4.70 4.80"));
        assertThat(early.trade().entryTime()).as("bought at 09:36; the last piece, 09:40, touched too").isEqualTo(at(DAY, 9, 36));
        assertThat(early.edgeTouched()).isTrue();
        assertThat(play(day(16, 0, "4.90 4.95 4.80 4.90"))).satisfies(x -> { assertThat(x.outcome()).isEqualTo(NOT_FILLED); assertThat(x.edgeTouched()).isTrue(); });
    }

    /** IBKR sends every minute, also those without a trade: one that isn't there is missing data, never a missed order. A source that leaves out minutes without trades can't tell the two apart: counted. */
    @Test void aMinuteThatIsMissingIsNotAMinuteWithoutTrades() {
        List<Candle> hole = day(16, 0).stream().filter(b -> b.start().isBefore(at(DAY, 9, 36)) || !b.start().isBefore(at(DAY, 9, 40))).toList();
        assertThat(play(hole)).satisfies(x -> { assertThat(x.outcome()).isEqualTo(INCOMPLETE); assertThat(x.absent()).isEqualTo(4); });
        assertThat(tradedOnly.play(order, DAY, hole, at(DAY, 9, 35).plusSeconds(15), at(DAY, 9, 40).plusSeconds(15), FULL)).satisfies(x -> {
            assertThat(x.outcome()).isEqualTo(NOT_FILLED);
            assertThat(x.pause()).isTrue();
            assertThat(x.absent()).isEqualTo(4);
        });
        List<Candle> quiet = day(16, 0, "5.00 5.05 4.95 5.00", "5.00 5.00 5.00 5.00 0", "5.00 5.00 5.00 5.00 0", "5.00 5.00 5.00 5.00 0", "5.00 5.00 5.00 5.00 0");
        assertThat(play(quiet)).satisfies(x -> { assertThat(x.outcome()).isEqualTo(NOT_FILLED); assertThat(x.absent()).isZero(); });
        List<Candle> later = day(16, 0, "5.00 5.05 4.95 5.00", "4.90 4.95 4.50 4.60").stream().filter(b -> !b.start().equals(at(DAY, 14, 0))).toList();
        assertThat(play(later).outcome()).as("also when the stop came long before").isEqualTo(INCOMPLETE);
        assertThat(play(day(16, 0).stream().filter(b -> !b.start().equals(at(DAY, 15, 55))).toList()).outcome()).as("after the sale before the close it doesn't matter").isEqualTo(NOT_FILLED);
    }

    /** Where none of the faults plays a part, the old and the new way give the same trade. */
    @Test void otherwiseTheSameAsTheBacktester() {
        Backtester old = new Backtester(TestSupport.config("trader.strategy.kind", "smallcap"), Backtester.Costs.standard());
        Random rnd = new Random(29);
        int filled = 0;
        for (int i = 0; i < 2000; i++) {
            List<Candle> bars = new ArrayList<>();
            int p = 470 + rnd.nextInt(40);
            for (Instant t = at(DAY, 9, 30); t.isBefore(at(DAY, 16, 0)); t = t.plusSeconds(60)) {
                int o = p + rnd.nextInt(5) - 2, c = o + rnd.nextInt(11) - 5, h = Math.max(o, c) + rnd.nextInt(4), l = Math.min(o, c) - rnd.nextInt(4);
                bars.add(new Candle(t, cents(o), cents(h), cents(l), cents(c), 100));
                p = c;
            }
            SimTrade a = old.simulate(order, new Session(DAY, bars), at(DAY, 9, 36), at(DAY, 9, 40));
            if (a != null && a.entryPrice().compareTo(order.stop()) <= 0) continue;
            assertThat(play(bars).trade()).isEqualTo(a);
            if (a != null) filled++;
        }
        assertThat(filled).isGreaterThan(300);
    }

    static BigDecimal cents(int c) { return BigDecimal.valueOf(c, 2); }
}
