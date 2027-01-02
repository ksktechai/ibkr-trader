package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.backtest.LaterFills;
import nz.co.ksktech.trader.backtest.SimTrade;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.HalfDays;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.risk.CommissionModel;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/**
 * Stage 1 of docs/SMALLCAP-HISTORY-TEST.md with amendments 1 and 2: goes through every morning of the free months with {@link PastDay}, the bot's own rules and prices from after each order. What the
 * result means is decided in {@link StageVerdict}. Here is only what happened. It never prints a price.
 */
final class StageOne {

    static final YearMonth FIRST = YearMonth.of(2025, 1), LAST = YearMonth.of(2026, 9);
    /** Settled cash each morning, as registered. Profits aren't added. */
    static final BigDecimal CASH = new BigDecimal("6000");     // an example in this copy
    /** Amendment 2: the information account is also shown with at most one share in 20 (5%) of the minute in which it bought. */
    static final int ONE_IN = 20;

    /**
     * One order. {@code risk}: what it would lose at its stop, before costs.
     *
     * @param trade       null: not filled, or no answer
     * @param why         only without an answer: the reason
     * @param open        without an answer, and nobody can say how bad it was (perhaps held through a halt)
     * @param minuteVolume all shares traded in the minute of the purchase; 0 if not filled
     */
    record Played(LocalDate day, String symbol, Instant sent, BigDecimal risk, SimTrade trade, String why, boolean open, boolean unknownSize, boolean unknownType, boolean edge, boolean pause,
                  long minuteVolume) { }

    /** @param certain false: facts were missing for a scan, so nothing may be concluded */
    record Walk(List<Played> orders, boolean certain) { }

    private final Mornings mornings;
    private final List<YearMonth> months;
    private final Consumer<String> say;
    private final Set<LocalTime> scanTimes;

    static List<YearMonth> months() {
        return IntStream.rangeClosed(0, (int) ChronoUnit.MONTHS.between(FIRST, LAST)).mapToObj(FIRST::plusMonths).toList();
    }

    StageOne(PriceFolder prices, List<YearMonth> months, TraderConfig registered, Consumer<String> say) {
        this.months = months;
        this.say = say;
        this.mornings = new Mornings(prices, months, m -> false, registered);
        var sc = registered.smallcap();
        this.scanTimes = new TreeSet<>();
        for (LocalTime t = sc.entryStart(); t.isBefore(sc.rescanUntil()); t = t.plusMinutes(1)) scanTimes.add(t.plusSeconds(15));      // an order can move the scans, so every minute is prepared
    }

    /** Reads everything. False: files are missing, stage 1 may not run. */
    boolean prepare() throws IOException {
        mornings.read();
        if (mornings.missing(say) > 0) return false;
        for (YearMonth m : months) mornings.look(m, d -> scanTimes);
        List<LocalDate> empty = months.stream().flatMap(m -> Tables.tradingDays(m).stream()).filter(d -> quietMinutes(d) == WINDOW).toList();
        if (!empty.isEmpty()) {
            say.accept("Missing: no stock has a minute from 09:30 to 10:30 on " + empty.size() + " days, the first is " + empty.getFirst());
            return false;                                                       // else it would look like a day without signals
        }
        for (LocalDate d : mornings.days()) for (LocalTime t : CodeCheck.SCANS) mornings.scan(d, t, true);     // asks for the facts of the usual six scans at once
        return true;
    }

    private static final int WINDOW = 60;

    /** Minutes from 09:30 to 10:30 in which no downloaded stock traded: a signal could be missing there. */
    private int quietMinutes(LocalDate day) {
        Instant open = Mornings.instant(day, LocalTime.of(9, 30));
        return (int) IntStream.range(0, WINDOW).filter(k -> mornings.nobodyTraded(day, open.plusSeconds(60L * k))).count();
    }

    /** "date,ticker": facts to download first. */
    Set<String> wanted() { return mornings.wanted(); }

    /** The information account of amendment 2: the bot's rules with the risk and the two loss limits of another account. */
    static TraderConfig account(BigDecimal start, BigDecimal riskPct) throws IOException {
        BigDecimal risk = start.multiply(riskPct).movePointLeft(2).setScale(2, RoundingMode.DOWN);
        return RegisteredRules.with(Map.of("trader.risk.max-loss-per-trade-usd", risk.toPlainString(), "trader.smallcap.daily-loss-limit-usd", risk.multiply(BigDecimal.valueOf(2)).toPlainString(),
                "trader.risk.weekly-loss-limit-usd", risk.multiply(BigDecimal.valueOf(4)).toPlainString()));
    }

    Walk walk(PastDay player, TraderConfig cfg, BigDecimal cash) throws IOException {
        List<Played> out = new ArrayList<>();
        Map<LocalDate, BigDecimal> weeks = new HashMap<>();
        int before = mornings.wanted().size();
        for (YearMonth m : months) for (LocalDate day : Tables.tradingDays(m)) {
            LocalDate monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            LocalTime close = HalfDays.close(day);
            Set<String> unknown = new HashSet<>(), untyped = new HashSet<>();
            var orders = player.run(day, (t, now) -> {
                var r = mornings.scan(day, now.atZone(PriceFolder.NY).toLocalTime(), true);
                unknown.addAll(r.unknownSize());
                untyped.addAll(r.unknownType());
                return r.watched();
            }, false, new PastDay.Prices() {
                @Override public List<Candle> minutes(Instrument i) throws IOException { return mornings.minutes(day, i.symbol()); }
                @Override public BigDecimal previousClose(Instrument i) { return mornings.previousClose(day, i.symbol()); }
            }, cash, weeks.getOrDefault(monday, BigDecimal.ZERO), close);
            for (PastDay.Order o : orders) {
                Played p = played(day, o, unknown, untyped, close, cfg);
                out.add(p);
                if (p.trade() != null) weeks.merge(monday, p.trade().pnl(), BigDecimal::add);
                if (p.why() != null) break;                                 // what the bot did afterwards that day isn't known
            }
        }
        return new Walk(List.copyOf(out), mornings.wanted().size() == before && before == 0);
    }

    private Played played(LocalDate day, PastDay.Order o, Set<String> unknown, Set<String> untyped, LocalTime close, TraderConfig cfg) throws IOException {
        String symbol = o.order().instrument().symbol(), why = null;
        boolean open = false;
        List<Candle> bars = mornings.minutes(day, symbol);
        if (o.outcome() == LaterFills.Outcome.NO_PRICES || o.outcome() == LaterFills.Outcome.INCOMPLETE) {
            Instant shut = day.atTime(close).atZone(PriceFolder.NY).toInstant();
            Instant last = bars.stream().map(Candle::start).filter(t -> t.isBefore(shut)).reduce((a, b) -> b).orElse(null);
            why = last == null || last.isBefore(o.sentAt()) ? "no prices after the order" : "the prices end at " + last.atZone(PriceFolder.NY).toLocalTime() + ", perhaps a halt";
            open = true;
        } else if (hole(day, o, cfg)) {
            why = "minutes are missing for every stock " + (o.trade() == null ? "while the order waited" : "between the order and the sale");
        }
        BigDecimal risk = o.order().entryLimit().subtract(o.order().stop()).multiply(BigDecimal.valueOf(o.order().quantity()));
        long volume = o.trade() == null ? 0 : bars.stream().filter(b -> b.start().equals(o.trade().entryTime())).mapToLong(Candle::volume).sum();
        return new Played(day, symbol, o.sentAt(), risk, why == null ? o.trade() : null, why, open, unknown.contains(symbol), untyped.contains(symbol), o.edgeTouched(), o.pause(), volume);
    }

    /**
     * Amendment 1, "missing or quiet": a minute without a trade in this stock is a hole if no other downloaded stock has one either. It matters from the first minute in which the order could fill to its
     * end: a purchase, the stop or the target could have been in it (amendment 2). Later ones can't change a finished trade.
     */
    private boolean hole(LocalDate day, PastDay.Order o, TraderConfig cfg) {
        Instant until = o.trade() != null ? o.trade().exitTime() : o.sentAt().plusSeconds(60L * cfg.smallcap().entryExpiryMinutes()).truncatedTo(ChronoUnit.MINUTES);
        for (Instant t = o.sentAt().truncatedTo(ChronoUnit.MINUTES).plusSeconds(60); t.isBefore(until); t = t.plusSeconds(60)) if (mornings.nobodyTraded(day, t)) return true;
        return false;
    }

    /** The result with no trade larger than one share in {@link #ONE_IN} of the minute it bought in. The other shares count as not bought. The trades stay the same ones: freed cash or other limits aren't played. */
    static BigDecimal cut(List<Played> orders, CommissionModel fees) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Played p : orders) {
            if (p.trade() == null) continue;
            SimTrade t = p.trade();
            long q = Math.min(t.quantity(), p.minuteVolume() / ONE_IN);
            if (q > 0) sum = sum.add(t.exitPrice().subtract(t.entryPrice()).multiply(BigDecimal.valueOf(q)).subtract(fees.roundTrip(q, t.entryPrice(), t.exitPrice())));
        }
        return sum.setScale(2, RoundingMode.HALF_UP);
    }

    /** All three walks, then the text. Empty: facts are missing; nothing was concluded or printed. */
    java.util.Optional<String> run(BigDecimal start, BigDecimal riskPct) throws IOException {
        TraderConfig cfg = RegisteredRules.load();
        Walk real = walk(new PastDay(cfg), cfg, CASH), old = walk(PastDay.asTheReplayFills(cfg), cfg, CASH);
        TraderConfig own = start == null ? null : account(start, riskPct);
        Walk info = own == null ? null : walk(new PastDay(own), own, start);
        if (!real.certain() || !old.certain() || info != null && !info.certain()) return java.util.Optional.empty();
        StringBuilder s = new StringBuilder(new StageVerdict(real.orders(), cfg).report());
        List<String> gaps = months.stream().flatMap(m -> Tables.tradingDays(m).stream()).filter(d -> quietMinutes(d) > 0).map(d -> d + " (" + quietMinutes(d) + ")").toList();
        s.append("\nDays with minutes from 09:30 to 10:30 in which no downloaded stock traded: %d%s. A signal could be missing there.%n".formatted(gaps.size(), gaps.isEmpty() ? "" : ": " + String.join(", ", gaps)));
        s.append("Stock-days with 500,000 shares left out because the stock didn't trade on the day before: %d.%n".formatted(mornings.olderOnly()));
        BigDecimal faulty = old.orders().stream().filter(p -> p.trade() != null).map(p -> p.trade().pnl()).reduce(BigDecimal.ZERO, BigDecimal::add);
        s.append("\nFAULTY, only for comparison: the old fills (docs/STUDY-AMENDMENT-1.md) give ").append(old.orders().stream().filter(p -> p.trade() != null).count()).append(" trades and ")
                .append(StageVerdict.usd(faulty)).append(". It never counts.\n");
        if (info != null) s.append(information(info.orders(), start, own));
        return java.util.Optional.of(s.toString());
    }

    private static String information(List<Played> orders, BigDecimal start, TraderConfig own) {
        List<SimTrade> t = orders.stream().map(Played::trade).filter(java.util.Objects::nonNull).toList();
        BigDecimal sum = t.stream().map(SimTrade::pnl).reduce(BigDecimal.ZERO, BigDecimal::add);
        Set<String> big = new LinkedHashSet<>();
        for (Played p : orders) if (p.trade() != null && p.trade().quantity() > p.minuteVolume() / ONE_IN) big.add(p.day() + p.symbol());
        return "\nINFORMATION ONLY, amendment 2: the same mornings with %s of settled cash each day and %s risk a trade. Modelled sizes, not paper fills. It decides nothing.%n".formatted(start.toPlainString(), own.risk().maxLossPerTradeUsd().toPlainString())
                + "  %d trades, %s after costs; %d orders without an answer%n".formatted(t.size(), StageVerdict.usd(sum), orders.stream().filter(p -> p.why() != null).count())
                + "  %d trades wanted more than 5%% of all shares traded in the minute they bought in. The same trades with those cut to 5%%: %s%n".formatted(big.size(), StageVerdict.usd(cut(orders, new CommissionModel(own.commission()))))
                + "  Included: commissions, 0.05% on stops, 0.02% on the sale before the close. Not included: price data and taxes. Each morning starts with the same cash; nothing is added up.\n"
                + "  Days after an order without an answer, in the same week, may have gone differently.\n";
    }
}
