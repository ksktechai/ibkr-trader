package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The same-day (0DTE) put credit spread strategy on the Tiger <b>paper</b> account, next to the weekly one. It has its
 * own records ({@code sameday/}: state files and trades.csv), its own daily loss limit, and it owns the option
 * positions that expire within {@link #OWNS_DAYS} days, so the two strategies never trip each other's checks.
 * Legs go one at a time in the safe order, as in {@link Trader}: long put first in, short put first out.
 */
public final class SameDayTrader {

    /** Positions expiring within this many days belong to this strategy; the weekly one owns the rest. */
    public static final int OWNS_DAYS = 3;

    private final SameDayRules rules;
    private final Broker broker;
    private final Executor executor;
    private final Path dir;
    private final Trader halter;
    private final Consumer<String> notify;
    private final Consumer<String> log;
    private final ZoneId zone;
    private final Map<String, StateStore> stores = new HashMap<>();
    private LocalDate reconciledOn;
    private LocalDate summarySentOn;
    private final Map<String, LocalDate> pendingNoticeOn = new HashMap<>();

    /**
     * @param halter any weekly {@link Trader}: shares its HALT file, so a stop of one strategy stops both
     */
    public SameDayTrader(SameDayRules rules, Broker broker, Executor executor, Path dataDir, Trader halter,
                         Consumer<String> notify, Consumer<String> log, ZoneId zone) {
        this.rules = rules;
        this.broker = broker;
        this.executor = executor;
        this.dir = dataDir.resolve("sameday");
        this.halter = halter;
        this.notify = s -> notify.accept("Tiger same-day " + s);
        this.log = log;
        this.zone = zone;
        for (String u : rules.underlyings()) stores.put(u, new StateStore(dir, u).rulesVersion(RulesVersion.sameDay(rules)));
    }

    public SameDayRules rules() {
        return rules;
    }

    public boolean anyOpen() {
        return stores.values().stream().anyMatch(s -> s.position().isPresent());
    }

    public StateStore store(String underlying) {
        return stores.get(underlying);
    }

    public void cycle(ZonedDateTime now) {
        ZonedDateTime ny = now.withZoneSameInstant(zone);
        LocalDate today = ny.toLocalDate();
        LocalTime t = ny.toLocalTime();
        if (ny.getDayOfWeek() == DayOfWeek.SATURDAY || ny.getDayOfWeek() == DayOfWeek.SUNDAY) return;
        if (t.isBefore(LocalTime.of(9, 45)) || t.isAfter(LocalTime.of(15, 58))) return;
        if (halter.halted().isPresent()) {
            reconciledOn = null;
            return;
        }
        if (!today.equals(reconciledOn)) {
            for (String u : rules.underlyings()) {
                Optional<String> m = reconcile(u, today);
                if (m.isPresent()) {
                    halter.halt("same-day " + u + ": " + m.get());
                    return;
                }
            }
            reconciledOn = today;
        }
        for (String u : rules.underlyings()) {
            StateStore store = stores.get(u);
            Optional<Position> pos = store.position();
            if (pos.isPresent()) {
                manage(u, pos.get(), today, t);
            } else if (!t.isBefore(rules.entryFrom()) && !t.isAfter(rules.entryUntil())
                    && !store.lastEntryAttempt().map(today::equals).orElse(false)) {
                tryEntry(u, store, today, now);
            }
            if (halter.halted().isPresent()) return;
        }
        if (!t.isBefore(LocalTime.of(15, 50)) && !today.equals(summarySentOn) && tradedToday(today)) {
            summarySentOn = today;
            notify.accept(String.format("%s: day's result %s (%d booked, %d not booked yet).", today, Trader.money(dayPnl(today)),
                    tradesOn(today).size(), StateStore.unbooked(dir).size()));
        }
    }

    // ---- entry ---------------------------------------------------------------------------------------------

    void tryEntry(String u, StateStore store, LocalDate today, ZonedDateTime now) {
        store.entryAttempted(today);
        if (rules.paused(today)) {
            refuse(store, u, today, "paused", u + ": no trade today, paused " + rules.pauseFrom() + " to " + rules.pauseUntil() + ".");
            return;
        }
        if (EarlyClose.on(today)) {
            refuse(store, u, today, "half day", u + ": no trade today, the market closes early (" + EarlyClose.CLOSE + " NY), before the "
                    + rules.hardClose() + " close-out.");
            return;
        }
        if (dayPnl(today) <= -rules.dailyLossUsd()) {
            refuse(store, u, today, "daily loss limit", u + ": no trade, today's same-day loss limit is reached (" + Trader.money(dayPnl(today)) + ").");
            return;
        }
        Broker.Spot spot = broker.spot(u);
        if (spot.time() == null || !spot.time().atZone(zone).toLocalDate().equals(today)
                || spot.time().isBefore(now.toInstant().minus(Duration.ofMinutes(40)))) {
            log.accept("same-day " + u + ": no fresh price, market not trading");
            return;
        }
        if (spot.open() == null || spot.price() <= spot.open()) {
            refuse(store, u, today, "not an up morning", String.format("%s: no trade, not an up morning (%.2f vs open %s).", u, spot.price(),
                    spot.open() == null ? "?" : String.format("%.2f", spot.open())));
            return;
        }
        if (!broker.expirations(u).contains(today)) {
            refuse(store, u, today, "no expiry", u + ": no trade, no option expiring today.");
            return;
        }
        double width = rules.widths().get(u);
        List<OptionQuote> before = broker.chain(u, today);
        executor.pause(ChainMoves.WAIT_MILLIS);
        List<OptionQuote> chain = broker.chain(u, today);
        if (!ChainMoves.moved(before, chain)) {
            refuse(store, u, today, "frozen prices", u + ": no trade, no option price moved in " + ChainMoves.WAIT_MILLIS / 1000 + " s (frozen quotes?).");
            return;
        }
        LiveDelta.Check check = LiveDelta.assess(chain, today, rules.maxLegSpread());
        if (!check.ok()) {
            refuse(store, u, today, "untrusted prices", u + ": no trade, option prices can't be trusted: " + check.problem() + ".");
            return;
        }
        List<OptionQuote> puts = check.chain().stream()
                .filter(q -> "PUT".equals(q.right()) && today.equals(q.expiry()) && q.strike() != null).toList();
        Optional<OptionQuote> shortQ = puts.stream()
                .filter(q -> q.delta() != null && q.hasMarket() && Math.abs(q.delta()) >= rules.minDelta()
                        && Math.abs(q.delta()) <= rules.maxDelta())
                .min(Comparator.comparingDouble((OptionQuote q) -> Math.abs(Math.abs(q.delta()) - rules.targetDelta()))
                        .thenComparing(OptionQuote::strike));
        if (shortQ.isEmpty()) {
            refuse(store, u, today, "no fitting strikes", u + ": no trade, no put between " + Math.round(rules.minDelta() * 100) + " and "
                    + Math.round(rules.maxDelta() * 100) + " delta with a market.");
            return;
        }
        OptionQuote s = shortQ.get();
        BigDecimal longStrike = s.strike().subtract(BigDecimal.valueOf(width));
        Optional<OptionQuote> longQ = puts.stream().filter(q -> q.strike().compareTo(longStrike) == 0).findFirst();
        if (longQ.isEmpty() || !longQ.get().hasMarket()) {
            refuse(store, u, today, "no fitting strikes", u + ": no trade, no market in the " + Position.plain(longStrike) + " put.");
            return;
        }
        OptionQuote l = longQ.get();
        if (s.width() > rules.maxLegSpread() || l.width() > rules.maxLegSpread()) {
            refuse(store, u, today, "quotes too wide", String.format("%s: no trade, quotes too wide (%.2f and %.2f).", u, s.width(), l.width()));
            return;
        }
        double credit = Prices.midCredit(s, l);
        double maxLoss = Prices.round((width - credit) * 100);
        String desc = String.format("%s %s %s/%s put spread", u, today, Position.plain(s.strike()), Position.plain(longStrike));
        if (credit < rules.minCredit() - 1e-9) {
            refuse(store, u, today, "credit too small", String.format("%s: no trade, credit %s below %.2f (%s).", u, Prices.text(credit), rules.minCredit(), desc));
            return;
        }
        if (maxLoss > rules.maxLossUsd()) {
            refuse(store, u, today, "max loss too big", String.format("%s: no trade, max loss USD %.0f above USD %.0f.", u, maxLoss, rules.maxLossUsd()));
            return;
        }
        log.accept(String.format("same-day entry: %s %.2f above open %.2f; %s, short delta %.2f, credit about %s "
                + "(%.2f at bid/ask); %s; stock price from %s", u, spot.price(), spot.open(), desc, s.delta(), Prices.text(credit),
                CloseCost.realCredit(s, l), check.describe(s, rules.targetDelta()), spot.time().atZone(zone).toLocalTime()));

        Broker.Put longPut = new Broker.Put(u, today, longStrike);
        store.entryEvent(today, u, StateStore.TRIED, today, s.strike(), longStrike, "");
        Executor.Fill lf = executor.work(longPut, true, 1, l.ask());
        if (lf.outcome() == Executor.Outcome.STUCK) {
            halter.halt("same-day entry: " + lf.note());
            return;
        }
        if (!lf.isFilled()) {
            notify.accept(u + ": no trade, the long put didn't fill (" + lf.note() + ").");
            return;
        }
        Position pos = new Position(u, today, s.strike(), longStrike, 1, Position.Status.LONG_ONLY, lf.price(), null,
                null, lf.fee(), today);
        store.save(pos, lf);
        // the credit actually received (short fill - long fill) must reach the minimum
        double floor = Prices.round(lf.price() + rules.minCredit());
        if (pos.status() != Position.Status.LONG_ONLY) throw new IllegalStateException("short put without the long put");
        Executor.Fill sf = executor.work(new Broker.Put(u, today, s.strike()), false, 1, floor);
        if (sf.outcome() == Executor.Outcome.STUCK) {
            halter.halt("same-day entry: " + sf.note() + " (long put held)");
            return;
        }
        if (sf.isFilled()) {
            Position open = pos.withShortOpen(sf.price(), sf.fee());
            store.save(open, sf);
            store.entryEvent(today, u, StateStore.OPENED, today, s.strike(), longStrike, "");
            notify.accept(String.format("%s OPENED %s for %.2f (USD %.0f). Max loss USD %.0f. Take profit at %.2f, "
                            + "stop at %.2f, closes by %s NY.", u, desc, open.credit(), open.credit() * 100,
                    (width - open.credit()) * 100, open.credit() * rules.takeProfit(),
                    open.credit() * rules.stopMultiple(), rules.hardClose()));
            return;
        }
        notify.accept(u + ": short put didn't fill (" + sf.note() + "), selling the long put back.");
        sellLong(u, pos, today, "entry abandoned");
    }

    private void refuse(StateStore store, String u, LocalDate today, String category, String message) {
        store.entryEvent(today, u, StateStore.REFUSED, null, null, null, category);
        notify.accept(message);
    }

    // ---- open trade ----------------------------------------------------------------------------------------

    void manage(String u, Position pos, LocalDate today, LocalTime t) {
        if (pos.expiry().isBefore(today) && pos.status() != Position.Status.PENDING_EXPIRY
                && pos.status() != Position.Status.SETTLING) {
            halter.halt("same-day " + pos.describe() + " was still open at expiry: check the Tiger app (assignment?)");
            return;
        }
        switch (pos.status()) {
            case LONG_ONLY -> sellLong(u, pos, today, "entry abandoned");
            case SHORT_CLOSED -> sellLong(u, pos, today, "closed");
            case SETTLING -> settle(u, today, false);
            case PENDING_EXPIRY -> pendingExpiry(u, pos, today);
            case OPEN -> {
                if (!t.isBefore(rules.hardClose())) {
                    close(u, pos, today, "end of day");
                    return;
                }
                List<OptionQuote> chain = broker.chain(u, pos.expiry());
                Optional<OptionQuote> s = find(chain, pos.shortStrike());
                Optional<OptionQuote> l = find(chain, pos.longStrike());
                if (s.isEmpty() || l.isEmpty() || !s.get().buyable()) {
                    log.accept("same-day: no market for " + pos.describe());
                    return;
                }
                CloseCost cost = CloseCost.of(s.get(), l.get(), rules.maxLegSpread());
                double value = cost.value();
                log.accept(String.format("same-day %s: cost to close %s vs credit %.2f", pos.describe(), cost.describe(),
                        pos.credit()));
                if (value <= pos.credit() * rules.takeProfit() + 1e-9) close(u, pos, today, "take profit");
                else if (value >= pos.credit() * rules.stopMultiple() - 1e-9) close(u, pos, today, "stop loss");
            }
        }
    }

    private void close(String u, Position pos, LocalDate today, String reason) {
        Executor.Fill f = executor.work(new Broker.Put(u, pos.expiry(), pos.shortStrike()), true, pos.qty(), null);
        if (f.outcome() == Executor.Outcome.STUCK) {
            halter.halt("same-day closing: " + f.note());
            return;
        }
        if (!f.isFilled()) {
            notify.accept(u + ": " + reason + " but the short put didn't fill (" + f.note() + "). Trying again next minute.");
            return;
        }
        Position closed = pos.withShortClosed(f.price(), f.fee());
        stores.get(u).save(closed, f);
        sellLong(u, closed, today, reason);
    }

    private void sellLong(String u, Position pos, LocalDate today, String reason) {
        Optional<OptionQuote> q = find(broker.chain(u, pos.expiry()), pos.longStrike());
        if (pos.status() == Position.Status.PENDING_EXPIRY && (q.isEmpty() || !q.get().hasMarket())) return;
        if (pos.status() == Position.Status.SHORT_CLOSED && (q.isEmpty() || !q.get().hasMarket())) {
            // no bid, or no quote at all. The risk is gone, but a missing quote doesn't prove the put is worthless
            stores.get(u).ending(pos.withStatus(Position.Status.PENDING_EXPIRY), new StateStore.Closing(pos.expiry(), 0, reason), null);
            notify.accept(String.format("%s: %s, short put bought back. No bid for the %s put, so it may expire. About %s if it "
                    + "ends worthless; booked once Tiger's account shows what happened.", u, reason, Position.plain(pos.longStrike()),
                    Trader.money(pos.pnl(0, 0))));
            return;
        }
        Executor.Fill f = executor.work(new Broker.Put(u, pos.expiry(), pos.longStrike()), false, pos.qty(), null);
        if (f.outcome() == Executor.Outcome.STUCK) {
            halter.halt("same-day selling the long put: " + f.note());
            return;
        }
        if (!f.isFilled()) {
            notify.accept(u + ": the long put of " + pos.describe() + " didn't sell (" + f.note() + "); trying again.");
            return;
        }
        stores.get(u).ending(pos.withStatus(Position.Status.SETTLING), new StateStore.Closing(today, f.price(), reason), f);
        settle(u, today, true);
    }

    /**
     * The long put nobody bid for. On its last day it is still sold if a bid turns up. After that it is booked as worthless
     * only when four complete answers agree: the put is gone from the account, no shares are held, no exercise, forced sale or
     * share trade happened since, and the ETF closed above the strike. Anything missing waits; any contradiction stops the bot.
     */
    private void pendingExpiry(String u, Position pos, LocalDate today) {
        StateStore store = stores.get(u);
        StateStore.Closing c = store.closing().orElseThrow();
        if (!today.isAfter(pos.expiry())) {
            Optional<OptionQuote> q = find(broker.chain(u, pos.expiry()), pos.longStrike());
            if (q.isPresent() && q.get().hasMarket()) sellLong(u, pos, today, c.reason());
            return;
        }
        Optional<List<Broker.OptionPosition>> options = broker.confirmedOptionPositions(u);
        java.util.OptionalLong shares = broker.confirmedShares(u);
        Optional<List<String>> events = broker.settlementEvents(u, pos.expiry(), today);
        java.util.OptionalDouble close = broker.closeOn(u, pos.expiry());
        if (close.isPresent() && !(Double.isFinite(close.getAsDouble()) && close.getAsDouble() > 0)) close = java.util.OptionalDouble.empty();
        if (shares.isPresent() && shares.getAsLong() != 0) {
            halter.halt("same-day " + pos.describe() + ": the account holds " + shares.getAsLong() + " " + u
                    + " shares, so the long put may have been exercised");
            return;
        }
        if (events.isPresent() && !events.get().isEmpty()) {
            halter.halt("same-day " + pos.describe() + ": since its expiry the account had " + String.join(", ", events.get())
                    + ". Check in the Tiger app how the long put was settled");
            return;
        }
        if (close.isPresent() && close.getAsDouble() <= pos.longStrike().doubleValue()) {
            halter.halt(String.format("same-day %s: %s closed at %.2f, not above the long put's strike, so it was not worthless. "
                    + "Check in the Tiger app how it was settled", pos.describe(), u, close.getAsDouble()));
            return;
        }
        boolean listed = options.isPresent() && options.get().stream().anyMatch(p -> p.qty() != 0 && p.expiry().equals(pos.expiry())
                && p.strike().compareTo(pos.longStrike()) == 0 && p.right().startsWith("P"));
        String waiting = options.isEmpty() ? "Tiger's list of positions was not complete" : listed ? "Tiger still lists the expired put"
                : shares.isEmpty() ? "Tiger's list of shares was not complete" : events.isEmpty() ? "Tiger's list of filled orders was not complete"
                : close.isEmpty() ? "no closing price for " + pos.expiry() + " yet" : null;
        if (waiting != null) {
            if (!today.equals(pendingNoticeOn.put(u, today))) notify.accept(u + ": still waiting to book " + pos.describe() + " (" + waiting + ").");
            return;
        }
        store.ending(pos.withStatus(Position.Status.SETTLING),
                new StateStore.Closing(pos.expiry(), 0, c.reason() + " (long put expired worthless)"), null);
        settle(u, today, true);
    }

    private void settle(String u, LocalDate today, boolean justEnded) {
        StateStore store = stores.get(u);
        Position pos = store.position().orElseThrow();
        StateStore.Closing c = store.closing().orElseThrow();
        java.util.OptionalDouble pnl;
        try {
            pnl = Settlement.book(store, broker, today);
        } catch (Settlement.Discrepancy e) {
            halter.halt("same-day booking " + pos.describe() + ": " + e.getMessage());
            return;
        }
        if (pnl.isPresent()) {
            notify.accept(String.format("%s CLOSED %s (%s): %s after fees. That day %s.", u, pos.describe(), c.reason(),
                    Trader.money(pnl.getAsDouble()), Trader.money(dayPnl(c.day()))));
        } else if (justEnded || !today.equals(pendingNoticeOn.get(u))) {
            pendingNoticeOn.put(u, today);
            notify.accept(String.format("%s: %s is closed (%s), about %s; booked once Tiger reports every commission.", u,
                    pos.describe(), c.reason(), Trader.money(pos.pnl(c.longClose(), 0))));
        }
    }

    // ---- records -------------------------------------------------------------------------------------------

    /** Same-day positions (expiring within OWNS_DAYS) must match this strategy's state for that symbol. */
    Optional<String> reconcile(String u, LocalDate today) {
        List<String> actual = new ArrayList<>();
        Optional<Position> pending = stores.get(u).position().filter(p -> p.status() == Position.Status.PENDING_EXPIRY);
        List<Broker.OptionPosition> held = broker.confirmedOptionPositions(u).orElseThrow(() ->
                new IllegalStateException("Tiger's list of " + u + " positions was not complete; asking again next minute"));
        for (Broker.OptionPosition p : held) {
            // a put left to expire may or may not still be listed: pendingExpiry() decides about that one
            if (pending.isPresent() && p.qty() == pending.get().qty() && p.expiry().equals(pending.get().expiry())
                    && p.strike().compareTo(pending.get().longStrike()) == 0 && p.right().startsWith("P")) continue;
            if (p.qty() != 0 && !p.expiry().isAfter(today.plusDays(OWNS_DAYS))) {
                actual.add(p.expiry() + " " + Position.plain(p.strike()) + (p.right().startsWith("P") ? "P" : "C") + " x" + p.qty());
            }
        }
        List<String> want = new ArrayList<>();
        stores.get(u).position().ifPresent(p -> {
            if (!p.expiry().isBefore(today) && p.holdsLong() && p.status() != Position.Status.PENDING_EXPIRY) {
                want.add(p.expiry() + " " + Position.plain(p.longStrike()) + "P x" + p.qty());
                if (p.status() == Position.Status.OPEN) want.add(p.expiry() + " " + Position.plain(p.shortStrike()) + "P x" + -p.qty());
            }
        });
        actual.sort(null);
        want.sort(null);
        return actual.equals(want) ? Optional.empty()
                : Optional.of("the account holds " + (actual.isEmpty() ? "no short-dated " + u + " options" : actual)
                + " but the same-day strategy expects " + (want.isEmpty() ? "none" : want));
    }

    List<String[]> tradesOn(LocalDate day) {
        List<String[]> out = new ArrayList<>();
        StateStore any = stores.values().iterator().next();
        for (String line : any.trades()) {
            String[] f = line.split(",");
            if (f.length >= 13 && f[0].equals(day.toString())) out.add(f);
        }
        return out;
    }

    double dayPnl(LocalDate day) {
        return Prices.round(tradesOn(day).stream().mapToDouble(f -> Double.parseDouble(f[12])).sum()
                + stores.values().stream().mapToDouble(s -> s.provisionalPnl(day, day)).sum());
    }

    private boolean tradedToday(LocalDate day) {
        return !tradesOn(day).isEmpty() || stores.values().stream()
                .anyMatch(s -> s.closing().map(c -> c.day().equals(day)).orElse(false));
    }

    private static Optional<OptionQuote> find(List<OptionQuote> chain, BigDecimal strike) {
        return chain.stream().filter(q -> "PUT".equals(q.right()) && q.strike().compareTo(strike) == 0).findFirst();
    }
}
