package nz.co.ksktech.trader.strategy;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * A rule-based, long-only version of the small-cap momentum setups in YC's interview (docs/SMALLCAP.md):
 * <ol>
 *   <li>The stock is a gapper: up at least {@code minGapPct} since yesterday's close, priced between
 *       {@code minPrice} and {@code maxPrice}, with at least {@code minPremarketVolume} shares traded from 04:00 to 09:30.</li>
 *   <li>The premarket high is the level where short sellers who faded the gap have their stops.</li>
 *   <li>Signal: the first regular-hours 1-minute bar that closes above the premarket high, on at least average
 *       volume. If an earlier bar already closed above it, the move is gone: no chasing.</li>
 *   <li>Stop under the last three 1-minute lows, never more than {@code maxStopPct} below the entry.
 *       Target {@code rewardToRisk} x the risk.</li>
 * </ol>
 * Premarket is 04:00 to 09:30 New York. US shares also trade from 21:00 to 04:00 since 6 December 2026; those minutes may be in
 * {@code bars}, but nothing here uses them.
 * Pure: no I/O, no clock. Every evaluation returns a plain-English decision for the candidate log.
 */
public final class SmallCapMomentum {

    /** {@code premarketHighAt}: New York time of the bar that set the premarket high (first one, if tied). */
    public record Evaluation(Optional<Signal> signal, String decision, BigDecimal last, BigDecimal gapPct,
                             BigDecimal premarketHigh, long premarketVolume, LocalTime premarketHighAt) {

        Evaluation(Optional<Signal> signal, String decision, BigDecimal last, BigDecimal gapPct,
                   BigDecimal premarketHigh, long premarketVolume) {
            this(signal, decision, last, gapPct, premarketHigh, premarketVolume, null);
        }

        Evaluation withHighAt(LocalTime t) {
            return new Evaluation(signal, decision, last, gapPct, premarketHigh, premarketVolume, t);
        }
    }

    public static final LocalTime PREMARKET_START = LocalTime.of(4, 0);
    private static final LocalTime OPEN = LocalTime.of(9, 30);
    private final TraderConfig.SmallCap cfg;
    private final ZoneId zone;

    public SmallCapMomentum(TraderConfig.SmallCap cfg, ZoneId zone) {
        this.cfg = cfg;
        this.zone = zone;
    }

    /** That day's bars from 04:00 on: without the night session, and without the evening before. */
    public static List<Candle> withoutNight(List<Candle> bars, java.time.LocalDate day, ZoneId zone) {
        Instant from = day.atTime(PREMARKET_START).atZone(zone).toInstant();
        return bars.stream().filter(b -> !b.start().isBefore(from)).toList();
    }

    public Evaluation evaluate(Instrument i, BigDecimal prevClose, List<Candle> allBars, Instant now) {
        List<Candle> bars = withoutNight(allBars, now.atZone(zone).toLocalDate(), zone);
        Evaluation ev = decide(i, prevClose, bars, now);
        if (ev.premarketHigh() == null) return ev;
        Instant open = now.atZone(zone).toLocalDate().atTime(OPEN).atZone(zone).toInstant();
        return bars.stream().filter(b -> b.start().isBefore(open) && !b.start().plusSeconds(60).isAfter(now))
                .filter(b -> b.high().compareTo(ev.premarketHigh()) == 0).findFirst()
                .map(b -> ev.withHighAt(b.start().atZone(zone).toLocalTime())).orElse(ev);
    }

    private Evaluation decide(Instrument i, BigDecimal prevClose, List<Candle> bars, Instant now) {
        List<Candle> done = bars.stream().filter(b -> !b.start().plusSeconds(60).isAfter(now)).toList();
        Instant open = now.atZone(zone).toLocalDate().atTime(OPEN).atZone(zone).toInstant();
        List<Candle> pre = done.stream().filter(b -> b.start().isBefore(open)).toList();
        List<Candle> rth = done.stream().filter(b -> !b.start().isBefore(open)).toList();
        if (pre.isEmpty() || prevClose == null || prevClose.signum() <= 0) {
            return none("skip: no premarket trading", null, null, null, 0);
        }
        BigDecimal pmHigh = pre.stream().map(Candle::high).reduce(BigDecimal::max).orElseThrow();
        long pmVol = pre.stream().mapToLong(Candle::volume).sum();
        BigDecimal last = done.getLast().close();
        BigDecimal gap = last.divide(prevClose, 6, RoundingMode.HALF_UP).subtract(BigDecimal.ONE);

        if (last.compareTo(cfg.minPrice()) < 0 || last.compareTo(cfg.maxPrice()) > 0) {
            return none("skip: price %s outside %s-%s".formatted(last, cfg.minPrice(), cfg.maxPrice()), last, gap,
                    pmHigh, pmVol);
        }
        if (gap.compareTo(cfg.minGapPct()) < 0) {
            return none("skip: up only %s%%".formatted(pct(gap)), last, gap, pmHigh, pmVol);
        }
        if (pmVol < cfg.minPremarketVolume()) {
            return none("skip: premarket volume %d < %d".formatted(pmVol, cfg.minPremarketVolume()), last, gap,
                    pmHigh, pmVol);
        }
        LocalTime t = now.atZone(zone).toLocalTime();
        long delay = delayMinutes(done, now);
        if (!t.isBefore(cfg.entryStart()) && delay > MAX_DELAY_MINUTES) {
            return none("skip: market data is %d minutes behind (delayed data, no real-time subscription?)"
                    .formatted(delay), last, gap, pmHigh, pmVol);
        }
        if (t.isBefore(cfg.entryStart()) || t.isAfter(cfg.entryEnd()) || rth.isEmpty()) {
            return none("watching: outside the entry window or before the first 1-minute bar", last, gap, pmHigh,
                    pmVol);
        }
        for (int k = 0; k < rth.size() - 1; k++) {
            if (rth.get(k).close().compareTo(pmHigh) > 0) {
                return none("skip: already broke the premarket high at %s (no chasing)".formatted(
                        rth.get(k).start().atZone(zone).toLocalTime()), last, gap, pmHigh, pmVol);
            }
        }
        Candle bar = rth.getLast();
        if (bar.close().compareTo(pmHigh) <= 0) {
            return none("watching: %s still at or below the premarket high %s".formatted(bar.close(), pmHigh), last,
                    gap, pmHigh, pmVol);
        }
        List<Candle> before = rth.subList(Math.max(0, rth.size() - 6), rth.size() - 1);
        if (!before.isEmpty()) {
            double avg = before.stream().mapToLong(Candle::volume).average().orElse(0);
            if (bar.volume() < avg) {
                return none("skip: breakout on weak volume (%d < average %.0f)".formatted(bar.volume(), avg), last,
                        gap, pmHigh, pmVol);
            }
        }
        BigDecimal entry = bar.close().multiply(BigDecimal.ONE.add(cfg.entryLimitBufferPct()))
                .setScale(2, RoundingMode.UP);
        BigDecimal swingLow = rth.subList(Math.max(0, rth.size() - 3), rth.size()).stream().map(Candle::low)
                .reduce(BigDecimal::min).orElseThrow();
        BigDecimal floor = entry.multiply(BigDecimal.ONE.subtract(cfg.maxStopPct()));
        BigDecimal stop = swingLow.max(floor).setScale(2, RoundingMode.DOWN);
        BigDecimal risk = entry.subtract(stop);
        if (risk.signum() <= 0) {
            return none("skip: no room for a stop below the entry", last, gap, pmHigh, pmVol);
        }
        BigDecimal target = entry.add(risk.multiply(cfg.rewardToRisk())).setScale(2, RoundingMode.UP);
        String reason = "SMALLCAP %s: up %s%% on %d premarket shares; 1-min close %s > premarket high %s"
                .formatted(i.symbol(), pct(gap), pmVol, bar.close(), pmHigh);
        return new Evaluation(Optional.of(new Signal(i, entry, stop, target, reason)), "SIGNAL: " + reason, last,
                gap, pmHigh, pmVol);
    }

    /** Completed 1-minute bars may lag by a minute or two; more means delayed data. */
    public static final long MAX_DELAY_MINUTES = 3;

    /** Minutes between the end of the newest completed bar and now. */
    public static long delayMinutes(List<Candle> done, Instant now) {
        if (done.isEmpty()) return 0;
        return java.time.Duration.between(done.getLast().start().plusSeconds(60), now).toMinutes();
    }

    private static Evaluation none(String why, BigDecimal last, BigDecimal gap, BigDecimal pmHigh, long pmVol) {
        return new Evaluation(Optional.empty(), why, last, gap, pmHigh, pmVol);
    }

    private static String pct(BigDecimal fraction) {
        return fraction.multiply(BigDecimal.valueOf(100)).setScale(1, RoundingMode.HALF_UP).toPlainString();
    }
}
