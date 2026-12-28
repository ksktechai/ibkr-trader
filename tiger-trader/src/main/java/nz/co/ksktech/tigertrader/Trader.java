package nz.co.ksktech.tigertrader;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * One put credit spread at a time on one index ETF (SPY, QQQ or IWM; {@link MultiTrader} runs one per symbol) on a Tiger <b>paper</b> account. Called every few minutes; all decisions are
 * plain rules ({@link SpreadPicker}, {@link ExitRule}), no AI. Every order goes through {@link Executor} with a
 * limit price, and legs are traded in the safe order (long first in, short first out).
 */
public final class Trader {

    private final Rules rules;
    private final Broker broker;
    private final StateStore store;
    private final Executor executor;
    private final Consumer<String> notify;
    private final Consumer<String> log;
    private final ZoneId zone;
    private final Path haltFile;
    private final SpreadPicker picker;
    private final ExitRule exits;
    private final java.util.function.BooleanSupplier roomForAnother;
    private LocalDate reconciledOn;
    private LocalDate statusSentOn;
    private LocalDate closedNoticeOn;
    private LocalDate settleNoticeOn;

    public Trader(Rules rules, Broker broker, StateStore store, Executor executor, Path dataDir,
                  Consumer<String> notify, Consumer<String> log, ZoneId zone) {
        this(rules, broker, store, executor, dataDir, notify, log, zone, () -> true);
    }

    public Trader(Rules rules, Broker broker, StateStore store, Executor executor, Path dataDir,
                  Consumer<String> notify, Consumer<String> log, ZoneId zone,
                  java.util.function.BooleanSupplier roomForAnother) {
        this(rules, broker, store, executor, dataDir, notify, log, zone, roomForAnother, new OpenMarks(), () -> false);
    }

    /**
     * {@code roomForAnother}: false when the bot-wide cap on open spreads is reached (see {@link MultiTrader}).
     * {@code marks}: open P&L of every symbol's spread, shared by the symbols. {@code unpricedOthers}: true when another
     * symbol has an open spread that couldn't be priced this cycle (then no new spread: its loss is unknown).
     */
    public Trader(Rules rules, Broker broker, StateStore store, Executor executor, Path dataDir,
                  Consumer<String> notify, Consumer<String> log, ZoneId zone,
                  java.util.function.BooleanSupplier roomForAnother, OpenMarks marks,
                  java.util.function.BooleanSupplier unpricedOthers) {
        this.roomForAnother = roomForAnother;
        this.marks = marks;
        this.unpricedOthers = unpricedOthers;
        this.rules = rules;
        this.broker = broker;
        this.store = store;
        this.executor = executor;
        this.notify = notify;
        this.log = log;
        this.zone = zone;
        this.haltFile = dataDir.resolve("HALT");
        this.picker = new SpreadPicker(rules);
        this.exits = new ExitRule(rules);
    }

    /** Refuses anything but a paper account. Returns the problem, if any; the caller must then stop. */
    private final OpenMarks marks;
    private final java.util.function.BooleanSupplier unpricedOthers;

    public Rules rules() {
        return rules;
    }

    public Optional<Position> position() {
        return store.position();
    }

    public Optional<String> paperProblem() {
        return PaperCheck.problem(broker.account(), broker.accountsJson());
    }

    public Optional<String> halted() {
        if (!Files.exists(haltFile)) return Optional.empty();
        try {
            return Optional.of(Files.readString(haltFile).trim());
        } catch (IOException e) {
            return Optional.of("HALT file present");
        }
    }

    public void halt(String reason) {
        try {
            Files.createDirectories(haltFile.getParent());
            Files.writeString(haltFile, reason + "\n");
        } catch (IOException e) {
            log.accept("cannot write HALT file: " + e.getMessage());
        }
        notify.accept("Tiger trader HALTED: " + reason + "\nNo new orders until you check the Tiger app and remove "
                + "the HALT file (docs/TIGER-TRADER.md).");
    }

    public void cycle(ZonedDateTime now) {
        ZonedDateTime ny = now.withZoneSameInstant(zone);
        LocalDate today = ny.toLocalDate();
        LocalTime t = ny.toLocalTime();
        if (ny.getDayOfWeek() == DayOfWeek.SATURDAY || ny.getDayOfWeek() == DayOfWeek.SUNDAY) return;
        if (t.isBefore(rules.checkFrom()) || t.isAfter(rules.checkUntil())) return;
        if (EarlyClose.on(today) && !t.isBefore(EarlyClose.CLOSE)) return;   // half day: no orders into a closed market
        Optional<String> halt = halted();
        if (halt.isPresent()) {
            log.accept("halted: " + halt.get());
            reconciledOn = null;   // once you remove the HALT file, the account is compared again before anything else
            return;
        }
        broker.grabQuotes();
        Broker.Spot spot = broker.spot(rules.underlying());
        if (spot.time() == null || !spot.time().atZone(zone).toLocalDate().equals(today)) {
            if (!today.equals(closedNoticeOn)) {
                closedNoticeOn = today;
                notify.accept("Tiger trader: no " + rules.underlying() + " trade today (market closed?)");
            }
            return;
        }
        if (spot.time().isBefore(now.toInstant().minus(java.time.Duration.ofMinutes(40)))) {
            log.accept("last " + rules.underlying() + " price is from " + spot.time().atZone(zone).toLocalTime()
                    + ": market not trading now (early close?)");
            return;
        }
        if (!today.equals(reconciledOn)) {
            Optional<String> mismatch = reconcile(today);
            if (mismatch.isPresent()) {
                halt(mismatch.get());
                return;
            }
            reconciledOn = today;
        }
        Optional<Position> pos = store.position();
        if (pos.isEmpty()) marks.clear(rules.underlying());
        if (pos.isPresent()) {
            manage(pos.get(), today, t);
        } else if (!t.isBefore(rules.entryFrom()) && !t.isAfter(rules.entryUntil())
                && !store.lastEntryAttempt().map(today::equals).orElse(false)) {
            tryEntry(today, spot);
        } else if (!t.isBefore(rules.checkUntil().minusMinutes(5)) && !today.equals(statusSentOn)) {
            statusSentOn = today;
            notify.accept("Tiger trader " + today + ": no spread open. Week " + money(store.weekPnl(today)) + ".");
        }
    }

    // ---- entry ---------------------------------------------------------------------------------------------

    void tryEntry(LocalDate today, Broker.Spot spot) {
        store.entryAttempted(today);
        if (!roomForAnother.getAsBoolean()) {
            refuse(today, "open-spread limit", "Tiger trader: no new spread today, the limit on open spreads is reached.");
            return;
        }
        if (rules.paused(today)) {
            refuse(today, "paused", "Tiger trader: no new spread today, paused " + rules.pauseFrom() + " to " + rules.pauseUntil()
                    + " (exits still checked).");
            return;
        }
        double week = store.weekPnl(today);
        if (week <= -rules.weeklyLossUsd()) {
            refuse(today, "weekly loss limit", String.format("Tiger trader: no new spread, weekly loss limit reached (%s).", money(week)));
            return;
        }
        if (unpricedOthers.getAsBoolean()) {
            refuse(today, "another spread has no price", "Tiger trader: no new spread, another open spread couldn't be priced this check (its loss is unknown).");
            return;
        }
        double openLoss = marks.total(rules.underlying());
        if (week + openLoss <= -rules.weeklyLossUsd()) {
            refuse(today, "weekly loss limit", String.format("Tiger trader: no new spread, weekly loss limit reached counting open spreads "
                    + "(closed this week %s, open now %s).", money(week), money(openLoss)));
            return;
        }
        List<Double> closes;
        try {
            closes = broker.dailyCloses(rules.underlying(), rules.smaDays(), today);
        } catch (RuntimeException e) {
            refuse(today, "no daily bars", "Tiger trader: no new spread today, daily bars unavailable (" + e.getMessage() + ")");
            return;
        }
        if (closes.size() < rules.smaDays()) {
            refuse(today, "no daily bars", "Tiger trader: no new spread today, only " + closes.size() + " daily closes");
            return;
        }
        double sma = closes.subList(closes.size() - rules.smaDays(), closes.size()).stream()
                .mapToDouble(Double::doubleValue).average().orElseThrow();
        if (spot.price() <= sma) {
            refuse(today, "below the average", String.format("Tiger trader: no new spread, %s %.2f is below its %d-day average %.2f.",
                    rules.underlying(), spot.price(), rules.smaDays(), sma));
            return;
        }
        Optional<LocalDate> expiry = picker.expiry(broker.expirations(rules.underlying()), today);
        if (expiry.isEmpty()) {
            refuse(today, "no expiry", "Tiger trader: no expiry " + rules.minDays() + "-" + rules.maxDays() + " days out");
            return;
        }
        List<OptionQuote> before = broker.chain(rules.underlying(), expiry.get());
        executor.pause(ChainMoves.WAIT_MILLIS);
        List<OptionQuote> chain = broker.chain(rules.underlying(), expiry.get());
        if (!ChainMoves.moved(before, chain)) {
            refuse(today, "frozen prices", "Tiger trader: no new spread, no option price moved in " + ChainMoves.WAIT_MILLIS / 1000
                    + " s (frozen quotes?).");
            return;
        }
        LiveDelta.Check check = LiveDelta.assess(chain, expiry.get(), rules.maxLegSpread());
        if (!check.ok()) {
            refuse(today, "untrusted prices", "Tiger trader: no new spread, option prices can't be trusted: " + check.problem() + ".");
            return;
        }
        SpreadPicker.Result r = picker.pick(check.chain(), expiry.get());
        if (r.candidate().isEmpty()) {
            refuse(today, SpreadPicker.category(r.reason()), "Tiger trader: no new spread, " + r.reason());
            return;
        }
        SpreadPicker.Candidate c = r.candidate().get();
        log.accept(String.format("entry: %s %.2f above its %d-day average %.2f; %s; short delta %.2f; at bid/ask the credit would be %.2f; %s; stock price from %s",
                rules.underlying(), spot.price(), rules.smaDays(), sma, c.describe(), c.shortPut().delta(),
                CloseCost.realCredit(c.shortPut(), c.longPut()), check.describe(c.shortPut(), rules.targetDelta()),
                spot.time().atZone(zone).toLocalTime()));

        // 1. buy the long put first: from here on the risk is defined
        Broker.Put longPut = new Broker.Put(rules.underlying(), c.expiry(), c.longStrike());
        store.entryEvent(today, rules.underlying(), StateStore.TRIED, c.expiry(), c.shortStrike(), c.longStrike(), "");
        Executor.Fill longFill = executor.work(longPut, true, rules.contracts(), c.longPut().ask());
        if (longFill.outcome() == Executor.Outcome.STUCK) {
            halt("entry: " + longFill.note());
            return;
        }
        if (!longFill.isFilled()) {
            notify.accept("Tiger trader: no new spread, the long put didn't fill (" + longFill.note() + ")");
            return;
        }
        Position pos = new Position(rules.underlying(), c.expiry(), c.shortStrike(), c.longStrike(),
                rules.contracts(), Position.Status.LONG_ONLY, longFill.price(), null, null, longFill.fee(), today);
        store.save(pos, longFill);

        // 2. sell the short put: the credit actually received (short fill - long fill) must reach the minimum
        double floor = Prices.round(longFill.price() + Math.max(rules.minCredit(),
                rules.width() - rules.maxLossUsd() / (100.0 * rules.contracts())));
        Broker.Put shortPut = new Broker.Put(rules.underlying(), c.expiry(), c.shortStrike());
        Executor.Fill shortFill = openShort(pos, shortPut, floor);
        if (shortFill.outcome() == Executor.Outcome.STUCK) {
            halt("entry: " + shortFill.note() + " (long put held)");
            return;
        }
        if (shortFill.isFilled()) {
            Position open = pos.withShortOpen(shortFill.price(), shortFill.fee());
            store.save(open, shortFill);
            store.entryEvent(today, rules.underlying(), StateStore.OPENED, c.expiry(), c.shortStrike(), c.longStrike(), "");
            marks.mark(open.underlying(), -open.fees());   // known so far: the fees; priced at the next check
            notify.accept(String.format("Tiger trader OPENED %s for a credit of %.2f (USD %.0f). Max loss USD %.0f. "
                            + "Take profit at %.2f, stop at %.2f, close by %s.", open.describe(), open.credit(),
                    open.credit() * 100 * open.qty(), (rules.width() - open.credit()) * 100 * open.qty(),
                    open.credit() * rules.takeProfit(), open.credit() * (1 + rules.stopMultiple()),
                    open.expiry().minusDays(rules.exitDays())));
            return;
        }
        notify.accept("Tiger trader: short put didn't fill (" + shortFill.note() + "), selling the long put back.");
        sellLong(pos, today, "entry abandoned");
    }

    /** No new spread today: tells the owner why and counts the reason. */
    private void refuse(LocalDate today, String category, String message) {
        store.entryEvent(today, rules.underlying(), StateStore.REFUSED, null, null, null, category);
        notify.accept(message);
    }

    /** The only place a put is sold to open, and only while the long put is held. */
    private Executor.Fill openShort(Position pos, Broker.Put shortPut, double floor) {
        if (pos.status() != Position.Status.LONG_ONLY) throw new IllegalStateException("short put without the long put");
        if (shortPut.strike().compareTo(pos.longStrike()) <= 0 || !shortPut.expiry().equals(pos.expiry())) {
            throw new IllegalStateException("short put must be above the long put, same expiry");
        }
        return executor.work(shortPut, false, pos.qty(), floor);
    }

    // ---- open spread ---------------------------------------------------------------------------------------

    void manage(Position pos, LocalDate today, LocalTime t) {
        switch (pos.status()) {
            case LONG_ONLY -> sellLong(pos, today, "entry abandoned");
            case SHORT_CLOSED -> sellLong(pos, today, "closed");
            case SETTLING -> settle(pos, today, false);
            case PENDING_EXPIRY -> halt("a monthly spread is marked as left to expire, which this strategy never does");
            case OPEN -> {
                List<OptionQuote> chain = broker.chain(pos.underlying(), pos.expiry());
                Optional<OptionQuote> s = find(chain, pos.shortStrike());
                Optional<OptionQuote> l = find(chain, pos.longStrike());
                if (s.isEmpty() || l.isEmpty() || !s.get().hasMarket() || !l.get().hasMarket()) {
                    log.accept("no market for " + pos.describe() + " right now");
                    return;
                }
                CloseCost cost = CloseCost.of(s.get(), l.get(), rules.maxLegSpread());
                double value = cost.value();
                ExitRule.Exit exit = exits.decide(pos.credit(), value, pos.expiry(), today);
                double openPnl = Prices.round((pos.credit() - value) * 100 * pos.qty() - pos.fees());
                marks.mark(pos.underlying(), openPnl);
                log.accept(String.format("%s: cost to close %s vs credit %.2f, open P&L %s, %d days left: %s",
                        pos.describe(), cost.describe(), pos.credit(), money(openPnl),
                        ChronoUnit.DAYS.between(today, pos.expiry()), exit));
                if (exit == ExitRule.Exit.HOLD) {
                    if (!t.isBefore(rules.checkUntil().minusMinutes(5)) && !today.equals(statusSentOn)) {
                        statusSentOn = today;
                        notify.accept(String.format("Tiger trader %s: %s open, cost to close %.2f vs credit %.2f, open P&L %s, "
                                        + "%d days left.", today, pos.describe(), value, pos.credit(), money(openPnl),
                                ChronoUnit.DAYS.between(today, pos.expiry())));
                    }
                    return;
                }
                closeSpread(pos, today, exit.name().toLowerCase().replace('_', ' '));
            }
        }
    }

    private void closeSpread(Position pos, LocalDate today, String reason) {
        // 1. buy back the short put first: after that only the long put is left, which can't lose more
        Broker.Put shortPut = new Broker.Put(pos.underlying(), pos.expiry(), pos.shortStrike());
        Executor.Fill f = executor.work(shortPut, true, pos.qty(), null);
        if (f.outcome() == Executor.Outcome.STUCK) {
            halt("closing: " + f.note());
            return;
        }
        if (!f.isFilled()) {
            notify.accept("Tiger trader: " + reason + " on " + pos.describe() + " but the short put didn't fill ("
                    + f.note() + "). Trying again next check.");
            return;
        }
        Position closed = pos.withShortClosed(f.price(), f.fee());
        store.save(closed, f);
        sellLong(closed, today, reason);
    }

    private void sellLong(Position pos, LocalDate today, String reason) {
        Broker.Put longPut = new Broker.Put(pos.underlying(), pos.expiry(), pos.longStrike());
        Executor.Fill f = executor.work(longPut, false, pos.qty(), null);
        if (f.outcome() == Executor.Outcome.STUCK) {
            halt("selling the long put: " + f.note());
            return;
        }
        if (!f.isFilled()) {
            notify.accept("Tiger trader: the long put of " + pos.describe() + " didn't sell (" + f.note()
                    + "). Only the long put is held, so no further risk; trying again next check.");
            return;
        }
        store.ending(pos.withStatus(Position.Status.SETTLING), new StateStore.Closing(today, f.price(), reason), f);
        marks.clear(pos.underlying());
        settle(store.position().orElseThrow(), today, true);
    }

    /** Books the ended spread, or says once a day what it is waiting for. No order is possible from here. */
    private void settle(Position pos, LocalDate today, boolean justEnded) {
        StateStore.Closing c = store.closing().orElseThrow();
        java.util.OptionalDouble pnl;
        try {
            pnl = Settlement.book(store, broker, today);
        } catch (Settlement.Discrepancy e) {
            halt("booking " + pos.describe() + ": " + e.getMessage());
            return;
        }
        if (pnl.isPresent()) {
            notify.accept(String.format("Tiger trader CLOSED %s (%s): %s after fees. Week %s.", pos.describe(), c.reason(),
                    money(pnl.getAsDouble()), money(store.weekPnl(today))));
        } else if (justEnded || !today.equals(settleNoticeOn)) {
            settleNoticeOn = today;
            notify.accept(String.format("Tiger trader: %s is closed (%s), about %s. Tiger hasn't reported every commission yet, so it "
                    + "isn't booked and no new spread opens until it is.", pos.describe(), c.reason(), money(pos.pnl(c.longClose(), 0))));
        }
    }

    // ---- reconcile -----------------------------------------------------------------------------------------

    /** The account must hold exactly what the state file says (nothing when no spread is open). */
    Optional<String> reconcile(LocalDate today) {
        List<Broker.OptionPosition> held = new ArrayList<>();
        for (Broker.OptionPosition p : broker.optionPositions(rules.underlying())) {
            // expiries within 3 days belong to the same-day strategy (SameDayTrader), which checks those itself
            if (p.qty() != 0 && p.expiry().isAfter(today.plusDays(SameDayTrader.OWNS_DAYS))) held.add(p);
        }
        List<String> expected = new ArrayList<>();
        Optional<Position> pos = store.position();
        if (pos.isPresent()) {
            Position p = pos.get();
            if (p.holdsLong()) expected.add(key(p.expiry(), p.longStrike(), p.qty()));
            if (p.status() == Position.Status.OPEN) expected.add(key(p.expiry(), p.shortStrike(), -p.qty()));
        }
        List<String> actual = held.stream()
                .map(h -> ("PUT".equalsIgnoreCase(h.right()) || "P".equalsIgnoreCase(h.right()) ? "" : h.right() + " ")
                        + key(h.expiry(), h.strike(), h.qty()))
                .sorted().toList();
        List<String> want = expected.stream().sorted().toList();
        if (actual.equals(want)) return Optional.empty();
        return Optional.of("the account holds " + (actual.isEmpty() ? "no " + rules.underlying() + " options" : actual)
                + " but the bot expects " + (want.isEmpty() ? "none" : want));
    }

    private static String key(LocalDate expiry, BigDecimal strike, long qty) {
        return expiry + " " + Position.plain(strike) + "P x" + qty;
    }

    private static Optional<OptionQuote> find(List<OptionQuote> chain, BigDecimal strike) {
        return chain.stream().filter(q -> "PUT".equals(q.right()) && q.strike().compareTo(strike) == 0).findFirst();
    }

    static String money(double v) {
        return String.format("%sUSD %.2f", v < 0 ? "-" : "+", Math.abs(v));
    }
}
