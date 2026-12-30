package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.risk.CommissionModel;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A bracket order played forward on 1-minute prices from after the order only. {@link Backtester} stays as it is: its results are kept, with its faults, as the old series.
 * What differs here (independent reviews of 29 December 2026):
 *
 * <ul>
 * <li>Bought only in whole minutes that begin after the order and end before it expires. Where one of the two pieces left out touched the limit, {@code edgeTouched} says so.</li>
 * <li>Bought at an opening price that is already at or below the stop: sold at that price, not at the stop, which wasn't there any more.</li>
 * <li>The sale before the close goes by the clock, not by the last minute in the file.</li>
 * <li>Nothing trades in a minute with volume 0 (IBKR sends such minutes in a pause, with the last price).</li>
 * <li>From a source that sends every minute, a missing one is missing data: INCOMPLETE, never "not filled".</li>
 * <li>A file that begins after the order or ends before the sale before the close gives INCOMPLETE, whatever happened in between: so a result never depends on whether it came early.</li>
 * </ul>
 *
 * Not proof of what a real order would have got: a minute doesn't tell the order of its prices, nor how many shares were there. Pure: no I/O, no clock.
 */
public final class LaterFills {

    /** How the prices were made. IBKR sends every minute from a stock's first trade on, those without a trade with volume 0 (seen in all files of 28 December 2026). Massive leaves them out. */
    public enum Source { EVERY_MINUTE, ONLY_TRADED_MINUTES }

    public enum Outcome { FILLED, NOT_FILLED, INCOMPLETE, NO_PRICES }

    /**
     * @param trade       only with FILLED
     * @param edgeTouched a piece of a minute that doesn't count touched the limit: the order may have been filled there. That alone is no fill, and it takes none away: a whole minute that fits still counts
     * @param pause       5 minutes or more without a trade while the order waited or the shares were held: perhaps a trading halt, perhaps missing prices
     * @param absent      whole minutes in which the order could have filled and for which the source has nothing at all. With {@link Source#ONLY_TRADED_MINUTES} nobody can tell from this stock alone whether nothing traded or the prices are missing
     */
    public record Result(Outcome outcome, SimTrade trade, boolean edgeTouched, boolean pause, int absent) { }

    /** The sale before the close starts 10 minutes before it, so the minute that ends then is the first one that counts for it. */
    private static final Duration LAST_MINUTE = Duration.ofMinutes(11);
    private static final Duration PAUSE = Duration.ofMinutes(5);

    private final CommissionModel fees;
    private final Backtester.Costs costs;
    private final ZoneId zone;
    private final Source source;

    public LaterFills(TraderConfig cfg, Backtester.Costs costs, Source source) {
        this.source = source;
        this.fees = new CommissionModel(cfg.commission());
        this.costs = costs;
        this.zone = ZoneId.of(cfg.schedule().timeZone());
    }

    /** @param bars the day's 1-minute bars, oldest first; those outside regular hours are left out here */
    public Result play(BracketOrder o, LocalDate day, List<Candle> bars, Instant sentAt, Instant expiry, LocalTime closes) {
        Instant open = day.atTime(9, 30).atZone(zone).toInstant(), close = day.atTime(closes).atZone(zone).toInstant();
        List<Candle> regular = bars.stream().filter(b -> !b.start().isBefore(open) && b.start().isBefore(close)).toList();
        if (regular.isEmpty()) return new Result(Outcome.NO_PRICES, null, false, false, 0);
        Instant sellFrom = close.minus(LAST_MINUTE);
        if (regular.getFirst().start().isAfter(sentAt) || regular.getLast().start().isBefore(sellFrom)) return new Result(Outcome.INCOMPLETE, null, false, false, 0);

        Instant minute = sentAt.truncatedTo(ChronoUnit.MINUTES), from = minute.equals(sentAt) ? minute : minute.plusSeconds(60), until = expiry.truncatedTo(ChronoUnit.MINUTES);
        Set<Instant> there = regular.stream().map(Candle::start).collect(Collectors.toSet());
        int absent = missing(there, from, until);
        if (source == Source.EVERY_MINUTE && missing(there, minute, sellFrom.plusSeconds(60)) > 0) return new Result(Outcome.INCOMPLETE, null, false, false, absent);

        List<Candle> traded = regular.stream().filter(b -> b.volume() > 0).toList();
        boolean edge = traded.stream().filter(b -> b.start().equals(minute) && minute.isBefore(from) || b.start().equals(until) && until.isBefore(expiry))
                .anyMatch(b -> b.low().compareTo(o.entryLimit()) <= 0);

        int k = 0;
        while (k < traded.size() && traded.get(k).start().isBefore(from)) k++;
        while (k < traded.size() && traded.get(k).start().isBefore(until) && traded.get(k).low().compareTo(o.entryLimit()) > 0) k++;
        if (k == traded.size() || !traded.get(k).start().isBefore(until)) return new Result(Outcome.NOT_FILLED, null, edge, quiet(traded, minute, until), absent);

        Candle first = traded.get(k);
        boolean atOpen = first.open().compareTo(o.entryLimit()) <= 0;
        BigDecimal entry = atOpen ? first.open() : o.entryLimit();
        for (int j = k; j < traded.size(); j++) {
            Candle b = traded.get(j);
            // In the minute of the purchase the opening price was there for us only if we bought at it.
            boolean fromOpen = j > k || atOpen;
            BigDecimal out = null;
            String why = null;
            if (b.low().compareTo(o.stop()) <= 0) {                                    // both touched: the stop counts
                out = slip(fromOpen ? b.open().min(o.stop()) : o.stop(), costs.stopSlippage());
                why = "stop";
            } else if (fromOpen && b.high().compareTo(o.target()) >= 0) {
                out = j > k ? b.open().max(o.target()) : o.target();
                why = "target";
            } else if (!b.start().isBefore(sellFrom)) {
                out = slip(b.close(), costs.closeSlippage());
                why = "close";
            }
            if (out != null) return new Result(Outcome.FILLED, trade(o, day, first.start(), entry, b.start(), out, why), edge, quiet(traded, minute, b.start()), absent);
        }
        return new Result(Outcome.INCOMPLETE, null, edge, true, absent);                     // no trade at all in the last minutes: no price to sell at
    }

    private static int missing(Set<Instant> there, Instant from, Instant until) {
        int n = 0;
        for (Instant t = from; t.isBefore(until); t = t.plusSeconds(60)) if (!there.contains(t)) n++;
        return n;
    }

    /** No trade for 5 minutes, from the last one before {@code a} to the first one at or after {@code b}. */
    private static boolean quiet(List<Candle> traded, Instant a, Instant b) {
        Instant last = null;
        for (Candle c : traded) {
            if (last != null && c.start().isAfter(a) && Duration.between(last, c.start()).compareTo(PAUSE) >= 0) return true;
            last = c.start();
            if (!last.isBefore(b)) return false;
        }
        return true;                                                                   // nothing traded up to there
    }

    private SimTrade trade(BracketOrder o, LocalDate day, Instant in, BigDecimal entry, Instant outAt, BigDecimal exit, String why) {
        long q = o.quantity();
        BigDecimal fee = fees.roundTrip(q, entry, exit);
        return new SimTrade(day, o.instrument().symbol(), q, in, entry, outAt, exit, why, fee, exit.subtract(entry).multiply(BigDecimal.valueOf(q)).subtract(fee).setScale(2, RoundingMode.HALF_UP));
    }

    private static BigDecimal slip(BigDecimal price, BigDecimal fraction) {
        return price.multiply(BigDecimal.ONE.subtract(fraction)).setScale(2, RoundingMode.DOWN);
    }
}
