package nz.co.ksktech.trader.strategy;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.DailyContext;
import nz.co.ksktech.trader.core.Instrument;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * Long-only opening-range breakout. Pure logic: no I/O, no clock, so live trading and backtests run the same code.
 *
 * <p>Long SOXL is the bullish trade, long SOXS the bearish one; the bot never shorts. A signal needs all of:
 * <ol>
 *   <li>today's open gapped up at least {@code minGapPct} over yesterday's close</li>
 *   <li>the latest close is above yesterday's high</li>
 *   <li>opening-range volume is at least {@code minRelativeVolume} times its recent average</li>
 *   <li>a completed bar closed above the opening-range high, inside the entry window</li>
 * </ol>
 * Stop = opening-range low. Target = entry + rewardToRisk x risk.
 */
public final class OpeningRangeBreakout {

    private static final LocalTime MARKET_OPEN = LocalTime.of(9, 30);

    private final TraderConfig.Strategy cfg;
    private final TraderConfig.Schedule schedule;
    private final ZoneId zone;

    public OpeningRangeBreakout(TraderConfig.Strategy cfg, TraderConfig.Schedule schedule) {
        this.cfg = cfg;
        this.schedule = schedule;
        this.zone = ZoneId.of(schedule.timeZone());
    }

    /**
     * @param todayBars today's regular-hours bars in time order, completed bars only
     * @param now       current time, used for the entry window
     */
    public Optional<Signal> evaluate(Instrument instrument, DailyContext ctx, List<Candle> todayBars, Instant now) {
        LocalTime nowEt = now.atZone(zone).toLocalTime();
        if (nowEt.isBefore(schedule.entryStart()) || nowEt.isAfter(schedule.entryEnd()) || todayBars.isEmpty()) {
            return Optional.empty();
        }

        Instant rangeEnd = todayBars.getFirst().start().atZone(zone).with(MARKET_OPEN)
                .plusMinutes(cfg.openingRangeMinutes()).toInstant();
        List<Candle> range = todayBars.stream().filter(b -> b.start().isBefore(rangeEnd)).toList();
        List<Candle> after = todayBars.stream().filter(b -> !b.start().isBefore(rangeEnd)).toList();
        if (range.isEmpty() || after.isEmpty() || !coversRange(range, rangeEnd)) {
            return Optional.empty();
        }

        BigDecimal open = todayBars.getFirst().open();
        BigDecimal minOpen = ctx.prevClose().multiply(BigDecimal.ONE.add(cfg.minGapPct()));
        if (open.compareTo(minOpen) < 0) {
            return Optional.empty();
        }

        Candle last = after.getLast();
        if (last.close().compareTo(ctx.prevHigh()) <= 0) {
            return Optional.empty();
        }

        long rangeVolume = range.stream().mapToLong(Candle::volume).sum();
        if (ctx.avgOpeningRangeVolume() <= 0) {
            return Optional.empty();
        }
        BigDecimal relVol = BigDecimal.valueOf(rangeVolume)
                .divide(BigDecimal.valueOf(ctx.avgOpeningRangeVolume()), 4, RoundingMode.HALF_UP);
        if (relVol.compareTo(cfg.minRelativeVolume()) < 0) {
            return Optional.empty();
        }

        BigDecimal rangeHigh = range.stream().map(Candle::high).reduce(BigDecimal::max).orElseThrow();
        BigDecimal rangeLow = range.stream().map(Candle::low).reduce(BigDecimal::min).orElseThrow();
        if (last.close().compareTo(rangeHigh) <= 0) {
            return Optional.empty();
        }
        // Only act on the first breakout bar: if an earlier post-range bar already closed above, the move is stale.
        boolean earlierBreakout = after.subList(0, after.size() - 1).stream()
                .anyMatch(b -> b.close().compareTo(rangeHigh) > 0);
        if (earlierBreakout) {
            return Optional.empty();
        }

        BigDecimal entry = cents(last.close().multiply(BigDecimal.ONE.add(cfg.entryLimitBufferPct())), RoundingMode.UP);
        BigDecimal stop = cents(rangeLow, RoundingMode.DOWN);
        BigDecimal risk = entry.subtract(stop);
        if (risk.signum() <= 0) {
            return Optional.empty();
        }
        BigDecimal target = cents(entry.add(risk.multiply(cfg.rewardToRisk())), RoundingMode.UP);

        String reason = "ORB %s: open %s gap>=%s, close %s > prevHigh %s and ORH %s, relVol %s"
                .formatted(instrument.symbol(), open, cfg.minGapPct(), last.close(), ctx.prevHigh(), rangeHigh, relVol);
        return Optional.of(new Signal(instrument, entry, stop, target, reason));
    }

    /** The range bars must start at the open and reach the range end, otherwise data is missing. */
    private boolean coversRange(List<Candle> range, Instant rangeEnd) {
        Instant first = range.getFirst().start();
        boolean startsAtOpen = first.atZone(zone).toLocalTime().equals(MARKET_OPEN);
        Instant lastStart = range.getLast().start();
        Duration gap = Duration.between(lastStart, rangeEnd);
        return startsAtOpen && gap.toMinutes() <= 5;
    }

    private static BigDecimal cents(BigDecimal v, RoundingMode mode) {
        return v.setScale(2, mode);
    }
}
