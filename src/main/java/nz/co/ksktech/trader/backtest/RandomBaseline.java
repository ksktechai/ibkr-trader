package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.risk.CommissionModel;
import nz.co.ksktech.trader.risk.PositionSizer;
import nz.co.ksktech.trader.strategy.Signal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * The "is it skill or luck?" check. Takes the same number of trades as the strategy, but on random days, random
 * symbols and at a random time in the entry window, ignoring every entry filter. Everything else is identical:
 * stop at the opening-range low, the same target or exits, the same position sizing, fees and slippage. This is
 * repeated many times with different random seeds.
 *
 * <p>If the strategy's result is no better than most random runs, its entry rules add nothing: the result came from
 * the market's general direction, the exits or luck. A strategy worth trading should beat about 95% of them.
 *
 * <p>Simplifications: one trade per date, sizing from the starting cash (no compounding), and the same price
 * rescaling as the backtest for instruments marked {@code rescale-split-history}. Pure: no I/O, seeded randomness,
 * so a run is repeatable.
 */
public final class RandomBaseline {

    public record Result(int runs, int tradesPerRun, double[] totals, double strategyTotal) {
        public double median() {
            return percentileValue(0.5);
        }

        public double percentileValue(double p) {
            double[] s = totals.clone();
            Arrays.sort(s);
            if (s.length == 0) return 0;
            int i = (int) Math.round(p * (s.length - 1));
            return s[Math.max(0, Math.min(s.length - 1, i))];
        }

        /** Share of random runs that the strategy beat, 0 to 100. */
        public double strategyBeatsPct() {
            if (totals.length == 0) return 0;
            long below = Arrays.stream(totals).filter(t -> t < strategyTotal).count();
            return 100.0 * below / totals.length;
        }
    }

    private static final LocalTime OPEN = LocalTime.of(9, 30);
    private static final int MIN_HISTORY = 5;
    private static final int BAR_SECONDS = 300;

    private final TraderConfig cfg;
    private final Backtester backtester;
    private final PositionSizer sizer;
    private final ZoneId zone;
    private final Set<String> rescaleKeys;

    public RandomBaseline(TraderConfig cfg, Backtester.Costs costs, Backtester.ExitStyle exitStyle) {
        this.cfg = cfg;
        this.backtester = new Backtester(cfg, costs, exitStyle);
        this.sizer = new PositionSizer(cfg.risk(), new CommissionModel(cfg.commission()));
        this.zone = ZoneId.of(cfg.schedule().timeZone());
        this.rescaleKeys = new HashSet<>();
        cfg.instruments().stream().filter(TraderConfig.InstrumentConfig::rescaleSplitHistory)
                .forEach(i -> rescaleKeys.add(Instrument.from(i).key()));
    }

    public Result run(Map<Instrument, List<Session>> data, BigDecimal startCash, int trades, double strategyTotal,
                      int runs) {
        List<Candidate> candidates = new ArrayList<>();
        data.forEach((i, sessions) -> {
            for (int k = MIN_HISTORY; k < sessions.size(); k++) {
                if (!sessions.get(k).bars().isEmpty()) candidates.add(new Candidate(i, sessions.get(k)));
            }
        });
        double[] totals = new double[runs];
        for (int r = 0; r < runs; r++) {
            totals[r] = oneRun(candidates, startCash, trades, new Random(1000L + r));
        }
        return new Result(runs, trades, totals, strategyTotal);
    }

    private record Candidate(Instrument instrument, Session session) {
    }

    double oneRun(List<Candidate> candidates, BigDecimal startCash, int trades, Random rnd) {
        List<Candidate> shuffled = new ArrayList<>(candidates);
        Collections.shuffle(shuffled, rnd);
        Set<LocalDate> usedDates = new HashSet<>();
        double total = 0;
        int taken = 0;
        for (Candidate c : shuffled) {
            if (taken >= trades) break;
            if (usedDates.contains(c.session().date())) continue;
            SimTrade t = randomTrade(c, startCash, rnd);
            if (t == null) continue;
            usedDates.add(c.session().date());
            total += t.pnl().doubleValue();
            taken++;
        }
        return total;
    }

    /** A random entry on this session, or null if there is no valid one (stop above entry, unaffordable, unfilled). */
    SimTrade randomTrade(Candidate c, BigDecimal startCash, Random rnd) {
        Session s = rescaled(c);
        Instant open = s.date().atTime(OPEN).atZone(zone).toInstant();
        Instant rangeEnd = open.plusSeconds(60L * cfg.strategy().openingRangeMinutes());
        Instant entryEnd = s.date().atTime(cfg.schedule().entryEnd()).atZone(zone).toInstant();

        BigDecimal rangeLow = null;
        List<Candle> choices = new ArrayList<>();
        for (Candle b : s.bars()) {
            if (!b.start().isBefore(open) && b.start().isBefore(rangeEnd)) {
                rangeLow = rangeLow == null ? b.low() : rangeLow.min(b.low());
            } else if (!b.start().isBefore(rangeEnd) && !b.start().plusSeconds(BAR_SECONDS).isAfter(entryEnd)) {
                choices.add(b);
            }
        }
        if (rangeLow == null || choices.isEmpty()) return null;

        Candle bar = choices.get(rnd.nextInt(choices.size()));
        BigDecimal entry = bar.close().multiply(BigDecimal.ONE.add(cfg.strategy().entryLimitBufferPct()))
                .setScale(2, RoundingMode.UP);
        BigDecimal stop = rangeLow.setScale(2, RoundingMode.DOWN);
        BigDecimal risk = entry.subtract(stop);
        if (risk.signum() <= 0) return null;
        BigDecimal target = entry.add(risk.multiply(cfg.strategy().rewardToRisk())).setScale(2, RoundingMode.UP);

        Signal signal = new Signal(c.instrument(), entry, stop, target, "random");
        long qty = sizer.size(signal, startCash);
        if (qty <= 0) return null;
        BracketOrder order = new BracketOrder(c.instrument(), qty, entry, stop, target);
        Instant sentAt = bar.start().plusSeconds(BAR_SECONDS);
        return backtester.exitStyle() == Backtester.ExitStyle.SCALE_OUT
                ? backtester.simulateScaleOut(order, s, sentAt)
                : backtester.simulate(order, s, sentAt);
    }

    private Session rescaled(Candidate c) {
        if (!rescaleKeys.contains(c.instrument().key())) return c.session();
        BigDecimal f = backtester.scaleFactor(c.session().bars().getFirst().open());
        if (f.compareTo(BigDecimal.ONE) == 0) return c.session();
        List<Candle> bars = c.session().bars().stream().map(b -> new Candle(b.start(),
                b.open().divide(f, 4, RoundingMode.HALF_UP), b.high().divide(f, 4, RoundingMode.HALF_UP),
                b.low().divide(f, 4, RoundingMode.HALF_UP), b.close().divide(f, 4, RoundingMode.HALF_UP),
                b.volume())).toList();
        return new Session(c.session().date(), bars);
    }
}
