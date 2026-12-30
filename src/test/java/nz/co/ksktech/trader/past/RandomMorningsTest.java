package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.reconcile.SmallCapReplay;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static nz.co.ksktech.trader.TestSupport.at;
import static org.assertj.core.api.Assertions.assertThat;

/** The program's walk through a day against the bot's own replay on 400 random mornings with four stocks each (fixed seed): the same orders, fills and exits. */
class RandomMorningsTest {

    private static final LocalDate DAY = LocalDate.parse("2026-10-06");

    @Test
    void theSameOrdersAsTheBotsOwnReplay() throws Exception {
        var cfg = RegisteredRules.load();
        Random r = new Random(20261226);
        int orders = 0, unfilled = 0, several = 0, twoLosses = 0;
        for (int k = 0; k < 400; k++) {
            List<SmallCapReplay.Watched> list = new ArrayList<>();
            Map<String, List<Candle>> bars = new HashMap<>();
            Map<String, BigDecimal> closes = new HashMap<>();
            for (String t : List.of("AA", "BB", "CC", "DD")) {
                Instrument i = new Instrument(t, "SMART", "NASDAQ", "USD");
                list.add(new SmallCapReplay.Watched(i, LocalTime.of(9, 31).plusMinutes(5L * r.nextInt(3)).plusSeconds(15)));
                bars.put(i.key(), morning(r));
                closes.put(i.key(), new BigDecimal("5.00"));
            }
            BigDecimal cash = new BigDecimal(r.nextBoolean() ? "6000" : "2500");
            LocalTime close = r.nextInt(10) == 0 ? LocalTime.of(13, 0) : LocalTime.of(16, 0);
            var bot = new SmallCapReplay(cfg).replay(DAY, list, bars, closes, cash, close).stream().filter(x -> x.order() != null).toList();
            var mine = PastDay.asTheReplayFills(cfg).run(DAY, (t, now) -> list.stream().filter(w -> !t.isBefore(w.firstSeen().withSecond(0))).map(SmallCapReplay.Watched::instrument).toList(), true,
                    new PastDay.Prices() {
                        @Override
                        public List<Candle> minutes(Instrument i) {
                            return bars.get(i.key());
                        }

                        @Override
                        public BigDecimal previousClose(Instrument i) {
                            return closes.get(i.key());
                        }
                    }, cash, BigDecimal.ZERO, close);
            assertThat(CodeCheck.differences(bot, mine)).as("morning " + k).isEmpty();
            orders += mine.size();
            if (mine.size() > 1) several++;
            if (mine.stream().filter(o -> o.trade() != null && o.trade().exitReason().startsWith("stop")).count() >= 2) twoLosses++;
            unfilled += (int) mine.stream().filter(o -> o.trade() == null).count();
        }
        // The test is worth something only if all of this really happened.
        assertThat(orders).isGreaterThan(300);
        assertThat(several).isGreaterThan(50);
        assertThat(unfilled).isGreaterThan(20);
        assertThat(twoLosses).as("days on which the daily loss stop matters").isGreaterThan(10);
    }

    /** The study's own fills on the same random mornings: never before the order, one position at a time, only the day's own cash, and the day stops when an answer is missing. */
    @Test
    void theStudysWalkWithFillsAfterTheOrder() throws Exception {
        var cfg = RegisteredRules.load();
        var later = new nz.co.ksktech.trader.backtest.LaterFills(cfg, nz.co.ksktech.trader.backtest.Backtester.Costs.standard(), nz.co.ksktech.trader.backtest.LaterFills.Source.ONLY_TRADED_MINUTES);
        Random r = new Random(20261229);
        int trades = 0, several = 0, differs = 0;
        for (int k = 0; k < 400; k++) {
            Map<String, List<Candle>> bars = new HashMap<>();
            List<Instrument> list = new ArrayList<>();
            for (String t : List.of("AA", "BB", "CC", "DD")) {
                list.add(new Instrument(t, "SMART", "NASDAQ", "USD"));
                bars.put(t, morning(r));
            }
            var prices = new PastDay.Prices() {
                @Override
                public List<Candle> minutes(Instrument i) {
                    return bars.get(i.symbol());
                }

                @Override
                public BigDecimal previousClose(Instrument i) {
                    return new BigDecimal("5.00");
                }
            };
            BigDecimal cash = new BigDecimal(r.nextBoolean() ? "6000" : "2500"), spent = BigDecimal.ZERO;
            var o = new PastDay(cfg).run(DAY, (t, now) -> list, true, prices, cash, BigDecimal.ZERO, LocalTime.of(16, 0));
            var old = PastDay.asTheReplayFills(cfg).run(DAY, (t, now) -> list, true, prices, cash, BigDecimal.ZERO, LocalTime.of(16, 0));
            Instant free = Instant.MIN;
            for (var x : o) {
                assertThat(x.sentAt()).as("morning " + k).isAfterOrEqualTo(free);
                assertThat(x.order().notional()).isLessThanOrEqualTo(cash.subtract(spent));
                var again = later.play(x.order(), DAY, bars.get(x.order().instrument().symbol()), x.sentAt(), x.sentAt().plusSeconds(300), LocalTime.of(16, 0));
                assertThat(x.trade()).isEqualTo(again.trade());
                if (x.trade() == null) {
                    free = x.sentAt().plusSeconds(300);
                    continue;
                }
                assertThat(x.trade().entryTime()).isAfter(x.sentAt());
                free = x.trade().exitTime().plusSeconds(60);
                spent = spent.add(x.trade().entryPrice().multiply(BigDecimal.valueOf(x.trade().quantity()))).add(x.trade().fees());
                trades++;
            }
            if (o.size() > 1) several++;
            if (!o.stream().map(PastDay.Order::order).toList().equals(old.stream().map(PastDay.Order::order).toList())) differs++;
        }
        assertThat(trades).isGreaterThan(200);
        assertThat(several).isGreaterThan(50);
        assertThat(differs).as("mornings on which other fills lead to other later orders").isGreaterThan(20);
    }

    private static List<Candle> morning(Random r) {
        List<Candle> out = new ArrayList<>();
        double p = 6 + r.nextDouble() * 4, step = 0.005 + r.nextDouble() * 0.025;
        for (Instant t = at(DAY, 9, 0); t.isBefore(at(DAY, 16, 0)); t = t.plusSeconds(60)) {
            if (r.nextInt(25) == 0) continue;
            boolean pre = t.isBefore(at(DAY, 9, 30));
            double open = p * (1 + (!pre && r.nextInt(4) == 0 ? 3 : 0.3) * step * r.nextGaussian()), end = open * (1 + (pre ? 0.3 : 1) * step * r.nextGaussian());
            double high = Math.max(open, end) * (1 + 0.3 * step * r.nextDouble()), low = Math.min(open, end) * (1 - 0.3 * step * r.nextDouble());
            out.add(new Candle(t, c(open), c(high), c(low), c(end), pre ? 40_000 : 5_000 + r.nextInt(100_000)));
            p = end;
        }
        return out;
    }

    private static BigDecimal c(double x) {
        return BigDecimal.valueOf(x).setScale(2, RoundingMode.HALF_UP);
    }
}
