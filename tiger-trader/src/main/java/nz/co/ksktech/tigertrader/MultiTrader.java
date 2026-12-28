package nz.co.ksktech.tigertrader;

import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * One {@link Trader} per symbol (SPY, QQQ, IWM), each with its own state file and at most one spread, sharing the
 * account, the HALT file, trades.csv (so the weekly loss limit counts every symbol) and a cap on open spreads.
 */
public final class MultiTrader {

    private final List<Trader> traders = new ArrayList<>();
    private final int maxOpen;
    private final String version;
    private final OpenMarks marks = new OpenMarks();

    public MultiTrader(List<Rules> perSymbol, int maxOpen, Broker broker, Executor executor, Path dataDir,
                       Consumer<String> notify, Consumer<String> log, ZoneId zone) {
        if (perSymbol.isEmpty()) throw new IllegalArgumentException("no symbols to trade");
        if (maxOpen < 1) throw new IllegalArgumentException("max open spreads must be at least 1");
        this.maxOpen = maxOpen;
        StateStore.migrate(dataDir);
        this.version = RulesVersion.monthly(perSymbol);
        for (Rules r : perSymbol) {
            String sym = r.underlying();
            Consumer<String> tagged = s -> notify.accept(s.replaceFirst("^Tiger trader", "Tiger trader " + sym));
            traders.add(new Trader(r, broker, new StateStore(dataDir, sym).rulesVersion(version), executor, dataDir, tagged, log, zone,
                    () -> openSpreads() < this.maxOpen, marks, () -> unpricedOpenSpreads(sym)));
        }
    }

    /** The rules fingerprint written on this strategy's trades. */
    public String version() {
        return version;
    }

    /** For the same-day strategy: shares this trader's HALT file. */
    public Trader first() {
        return traders.getFirst();
    }

    public int openSpreads() {
        return (int) traders.stream().filter(t -> t.position().isPresent()).count();
    }

    public Optional<String> paperProblem() {
        return traders.getFirst().paperProblem();
    }

    public Optional<String> halted() {
        return traders.getFirst().halted();
    }

    /** True when a symbol other than {@code except} has a fully open spread without a current price mark. */
    boolean unpricedOpenSpreads(String except) {
        return traders.stream().filter(t -> !t.rules().underlying().equals(except))
                .anyMatch(t -> t.position().filter(p -> p.status() == Position.Status.OPEN).isPresent()
                        && !marks.has(t.rules().underlying()));
    }

    /**
     * Every symbol in turn; a failure on one doesn't stop the others. Symbols with an open spread go first, so their
     * open P&L is fresh before any symbol considers a new spread.
     */
    public List<RuntimeException> cycle(ZonedDateTime now) {
        List<RuntimeException> errors = new ArrayList<>();
        List<Trader> order = new ArrayList<>(traders);
        order.sort(java.util.Comparator.comparing((Trader t) -> t.position().isEmpty()));
        for (Trader t : order) {
            try {
                t.cycle(now);
            } catch (RuntimeException e) {
                errors.add(new IllegalStateException(t.rules().underlying() + ": " + e.getMessage(), e));
            }
        }
        return errors;
    }

    public String describe() {
        StringBuilder sb = new StringBuilder();
        for (Trader t : traders) {
            Rules r = t.rules();
            sb.append(String.format("%s: %.0f wide, credit >= %.2f; ", r.underlying(), r.width(), r.minCredit()));
        }
        Rules r = traders.getFirst().rules();
        return sb + String.format("at most %d open, one per symbol. Sell ~%.0f delta, %d-%d days, max loss USD %.0f a "
                        + "spread, take profit %.0f%%, stop at %.1fx credit, exit at %d days, only above the %d-day "
                        + "average, weekly loss limit USD %.0f for all symbols (closed trades + open spreads)", maxOpen, r.targetDelta() * 100,
                r.minDays(), r.maxDays(), r.maxLossUsd(), r.takeProfit() * 100, r.stopMultiple(), r.exitDays(),
                r.smaDays(), r.weeklyLossUsd())
                + (r.pauseFrom() == null ? "" : String.format("; no new spreads %s to %s", r.pauseFrom(), r.pauseUntil()));
    }

    /** The spreads held now, for the exit study (read-only). */
    public List<Position> positions() {
        return traders.stream().flatMap(t -> t.position().stream()).toList();
    }

    public String openSummary() {
        List<String> open = traders.stream().flatMap(t -> t.position().stream()).map(Position::describe).toList();
        return open.isEmpty() ? "none" : String.join("; ", open);
    }
}
