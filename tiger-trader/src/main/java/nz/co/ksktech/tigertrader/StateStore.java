package nz.co.ksktech.tigertrader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/**
 * The bot's memory, in its data volume: {@code state.properties} (the open spread, written atomically after every
 * fill) and {@code trades.csv} (one row per finished trade, appended). One writer: this container.
 */
public final class StateStore {

    static final String TRADES_HEADER = "closed_on,underlying,expiry,short_strike,long_strike,qty,long_open,short_open,"
            + "short_close,long_close,credit,fees,pnl,reason,rules,settlement_id";
    private static final int RULES_COLUMN = 14, ID_COLUMN = 15;

    /** entries.csv: what happened when the bot looked for a new spread. Costs are in trades.csv, never here. */
    static final String ENTRIES_HEADER = "day,underlying,event,expiry,short_strike,long_strike,detail,rules";
    /** The first order of a chosen spread is about to go out. */
    static final String TRIED = "tried";
    /** Both legs are in. */
    static final String OPENED = "opened";
    /** No order was sent; the detail says why. */
    static final String REFUSED = "refused";

    private final Path dir;
    private final String stateFile;
    private String rulesVersion = "";

    public StateStore(Path dir) {
        this(dir, null);
    }

    /** One state file per symbol ({@code state-SPY.properties}); trades.csv is shared, so the weekly limit is global. */
    public StateStore(Path dir, String symbol) {
        this.dir = dir;
        this.stateFile = symbol == null ? "state.properties" : "state-" + symbol + ".properties";
    }

    /** Written on trades whose spread was opened before rules versions were recorded at entry (2026-12-23). */
    public static final String OPENED_BEFORE_RECORDING = "opened-before-2026-12-23";

    /**
     * The current {@link RulesVersion}. A spread records the version in force when it OPENS, and its trade row
     * carries that version when it closes, so changing the rules while a spread is open can't count it under the new
     * rules.
     */
    public StateStore rulesVersion(String version) {
        this.rulesVersion = version == null ? "" : version;
        return this;
    }

    /** Before 23 Dec 2026 the bot traded SPY only and kept {@code state.properties}: that becomes SPY's file. */
    public static void migrate(Path dir) {
        Path old = dir.resolve("state.properties");
        Path spy = dir.resolve("state-SPY.properties");
        try {
            if (Files.exists(old) && !Files.exists(spy)) Files.move(old, spy);
        } catch (IOException e) {
            throw new IllegalStateException("cannot move " + old + " to " + spy, e);
        }
    }

    public Optional<Position> position() {
        return position(load());
    }

    private static Optional<Position> position(Properties p) {
        String status = p.getProperty("status");
        if (status == null || status.isBlank()) return Optional.empty();
        return Optional.of(new Position(p.getProperty("underlying"), LocalDate.parse(p.getProperty("expiry")),
                new BigDecimal(p.getProperty("short_strike")), new BigDecimal(p.getProperty("long_strike")),
                Integer.parseInt(p.getProperty("qty")), Position.Status.valueOf(status),
                Double.parseDouble(p.getProperty("long_open")), dbl(p, "short_open"), dbl(p, "short_close"),
                Double.parseDouble(p.getProperty("fees", "0")), LocalDate.parse(p.getProperty("opened_on"))));
    }

    public void save(Position pos) {
        write(pos, orderFees(), closing().orElse(null));
    }

    private void write(Position pos, List<Settlement.OrderFee> fees, Closing closing) {
        Properties p = load();
        if (fees.isEmpty()) p.remove("order_fees");
        else p.setProperty("order_fees", String.join(";", fees.stream()
                .map(f -> f.id() + ":" + f.counted() + ":" + (f.known() ? "known" : "unknown") + (f.zeroSeen() == null ? "" : ":" + f.zeroSeen())).toList()));
        if (closing != null) {
            p.setProperty("ended_on", closing.day().toString());
            p.setProperty("ended_long_close", Double.toString(closing.longClose()));
            p.setProperty("ended_reason", closing.reason());
        }
        boolean newPosition = p.getProperty("status") == null || p.getProperty("status").isBlank();
        if (newPosition) p.setProperty("opened_rules", rulesVersion);
        else if (p.getProperty("opened_rules") == null) p.setProperty("opened_rules", OPENED_BEFORE_RECORDING);
        p.setProperty("underlying", pos.underlying());
        p.setProperty("expiry", pos.expiry().toString());
        p.setProperty("short_strike", pos.shortStrike().toPlainString());
        p.setProperty("long_strike", pos.longStrike().toPlainString());
        p.setProperty("qty", Integer.toString(pos.qty()));
        p.setProperty("status", pos.status().name());
        p.setProperty("long_open", Double.toString(pos.longOpen()));
        set(p, "short_open", pos.shortOpen());
        set(p, "short_close", pos.shortClose());
        p.setProperty("fees", Double.toString(pos.fees()));
        p.setProperty("opened_on", pos.openedOn().toString());
        if (p.getProperty("settlement_id") == null) p.setProperty("settlement_id", newId(pos, fees));
        store(p);
    }

    // ---- which spread is this? -----------------------------------------------------------------------------------

    /**
     * Names one spread for good: given once, when it is first saved (or, for a spread saved before 24 Dec 2026, at its next
     * change), kept in the state file and written on its trades.csv row. It has no price, fee, result or reason in it, so
     * a later correction of any of those can't make the same spread look like another one. It ends in the first order's number,
     * or in random characters when that isn't known, so two spreads can't share one either. It is never worked out again.
     */
    private static String newId(Position pos, List<Settlement.OrderFee> fees) {
        return String.join("_", pos.underlying(), pos.openedOn().toString(), pos.expiry().toString(), Position.plain(pos.shortStrike()),
                Position.plain(pos.longStrike()), fees.isEmpty() ? "x" + java.util.UUID.randomUUID().toString().substring(0, 8)
                        : Long.toString(fees.getFirst().id()));
    }

    Optional<String> settlementId() {
        return Optional.ofNullable(load().getProperty("settlement_id"));
    }

    /** The trades.csv row of the spread in this state file, if it was booked and the bot stopped before clearing it. */
    private Optional<String[]> bookedRow(Properties p, List<String> trades) {
        String id = p.getProperty("settlement_id");
        for (String line : trades) {
            String[] f = line.split(",", -1);
            if (f.length < 13 || f[0].equals("closed_on")) continue;
            boolean rowHasId = f.length > ID_COLUMN && !f[ID_COLUMN].isBlank();
            // by id, or, only when both sides are from before ids existed, by what the row says about the spread itself
            if (id != null ? rowHasId && f[ID_COLUMN].equals(id) : !rowHasId && sameSpread(p, f)) return Optional.of(f);
        }
        return Optional.empty();
    }

    /**
     * For a state file and a row that both come from before ids: the day, contracts, quantity, rules version and all four leg
     * prices. Never fees or the result. A spread that has an id is never matched this way: an old row that looks like it is
     * another spread, and dropping one silently would be worse than asking.
     */
    private static boolean sameSpread(Properties p, String[] f) {
        Optional<Closing> c = closing(p);
        Optional<Position> pos = position(p);
        if (c.isEmpty() || pos.isEmpty()) return false;
        Position q = pos.get();
        String rules = p.getProperty("opened_rules", OPENED_BEFORE_RECORDING);
        if (!f[5].equals(Integer.toString(q.qty())) || (f.length > RULES_COLUMN && !f[RULES_COLUMN].equals(rules))) return false;
        return f[0].equals(c.get().day().toString()) && f[1].equals(q.underlying()) && f[2].equals(q.expiry().toString())
                && new BigDecimal(f[3]).compareTo(q.shortStrike()) == 0 && new BigDecimal(f[4]).compareTo(q.longStrike()) == 0
                && f[6].equals(num(q.longOpen())) && f[7].equals(num(q.shortOpen())) && f[8].equals(num(q.shortClose()))
                && f[9].equals(num(c.get().longClose()));
    }

    /** The booked result, when this spread is already in trades.csv: only the state file still has to be cleared. */
    java.util.OptionalDouble alreadyBooked() {
        Optional<String[]> row = bookedRow(load(), trades());
        return row.isPresent() ? java.util.OptionalDouble.of(Double.parseDouble(row.get()[12])) : java.util.OptionalDouble.empty();
    }

    /** Forgets the spread. Only once it is booked. */
    void clear() {
        Properties p = load();
        for (String k : List.of("underlying", "expiry", "short_strike", "long_strike", "qty", "status", "long_open",
                "short_open", "short_close", "fees", "opened_on", "opened_rules", "order_fees", "ended_on", "ended_long_close",
                "ended_reason", "settlement_id")) {
            p.remove(k);
        }
        store(p);
    }

    // ---- closing in steps ----------------------------------------------------------------------------------------

    /** How a spread ended that is not booked yet. {@code day} is when it ended, not when it gets booked. */
    public record Closing(LocalDate day, double longClose, String reason) {
    }

    /** Saves the position together with the fill that made it, so an order and its fee can't be lost between writes. */
    public void save(Position pos, Executor.Fill fill) {
        List<Settlement.OrderFee> fees = new ArrayList<>(orderFees());
        fees.add(new Settlement.OrderFee(fill.orderId(), fill.fee(), fill.feeKnown()));
        save(pos, fees);
    }

    public void save(Position pos, List<Settlement.OrderFee> fees) {
        write(pos, fees, closing().orElse(null));
    }

    /**
     * The spread ended ({@code SETTLING}) or its long put is left to expire ({@code PENDING_EXPIRY}). Not booked yet:
     * see {@link Settlement}. {@code lastFill} is null when no order was needed.
     */
    public void ending(Position pos, Closing closing, Executor.Fill lastFill) {
        List<Settlement.OrderFee> fees = new ArrayList<>(orderFees());
        if (lastFill != null) {
            fees.add(new Settlement.OrderFee(lastFill.orderId(), lastFill.fee(), lastFill.feeKnown()));
            pos = pos.withFees(pos.fees() + lastFill.fee());
        }
        write(pos, fees, closing);
    }

    public Optional<Closing> closing() {
        return closing(load());
    }

    private static Optional<Closing> closing(Properties p) {
        String day = p.getProperty("ended_on");
        return day == null ? Optional.empty() : Optional.of(new Closing(LocalDate.parse(day),
                Double.parseDouble(p.getProperty("ended_long_close")), p.getProperty("ended_reason")));
    }

    /** Orders of the open spread, oldest first. Empty for legs filled before 24 Dec 2026: their fee is in the total. */
    public List<Settlement.OrderFee> orderFees() {
        String v = load().getProperty("order_fees", "");
        List<Settlement.OrderFee> out = new ArrayList<>();
        for (String o : v.split(";")) {
            if (o.isBlank()) continue;
            String[] f = o.split(":");
            out.add(new Settlement.OrderFee(Long.parseLong(f[0]), Double.parseDouble(f[1]), f[2].equals("known"),
                    f.length > 3 ? LocalDate.parse(f[3]) : null));
        }
        return out;
    }

    /** What an ended but unbooked spread made or lost as far as known; a put left to expire counts as worthless. */
    static Optional<Double> provisionalPnl(Position pos, Closing c) {
        return pos.status() == Position.Status.SETTLING || pos.status() == Position.Status.PENDING_EXPIRY
                ? Optional.of(pos.pnl(c.longClose(), 0)) : Optional.empty();
    }

    /** The same for this symbol, if it ended on one of these days. */
    double provisionalPnl(LocalDate from, LocalDate to) {
        return provisionalPnl(load(), trades(), from, to);
    }

    private double provisionalPnl(Properties p, List<String> trades, LocalDate from, LocalDate to) {
        Optional<Closing> c = closing(p);
        if (c.isEmpty() || c.get().day().isBefore(from) || c.get().day().isAfter(to)) return 0;
        if (bookedRow(p, trades).isPresent()) return 0;   // its money is in trades.csv already
        return position(p).flatMap(pos -> provisionalPnl(pos, c.get())).orElse(0.0);
    }

    /** Spreads of any symbol in this folder that ended but are not in trades.csv yet, in words. */
    static List<String> unbooked(Path dir) {
        List<String> out = new ArrayList<>();
        StateStore store = new StateStore(dir);
        for (Properties p : states(dir)) {
            if (store.bookedRow(p, store.trades()).isPresent()) continue;
            closing(p).ifPresent(c -> position(p).ifPresent(pos -> out.add(pos.describe() + (pos.status() == Position.Status.PENDING_EXPIRY
                    ? ": long put left to expire, outcome not known yet" : ": waiting for Tiger's commission"))));
        }
        return out;
    }

    private static List<Properties> states(Path dir) {
        List<Properties> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(x -> x.getFileName().toString().matches("state.*\\.properties")).sorted().toList()) out.add(read(f));
        } catch (IOException e) {
            throw new IllegalStateException("cannot list " + dir, e);
        }
        return out;
    }

    /** The spread is gone: append it to trades.csv and clear it. */
    public void close(Position pos, LocalDate day, double longClose, double lastFee, String reason) {
        Properties before = load();
        if (before.getProperty("settlement_id") == null) {   // the name goes to disk before the row that carries it
            before.setProperty("settlement_id", newId(pos, orderFees()));
            store(before);
        }
        if (alreadyBooked().isPresent()) {
            clear();
            return;
        }
        double pnl = pos.pnl(longClose, lastFee);
        String row = String.join(",", day.toString(), pos.underlying(), pos.expiry().toString(),
                pos.shortStrike().toPlainString(), pos.longStrike().toPlainString(), Integer.toString(pos.qty()),
                num(pos.longOpen()), num(pos.shortOpen()), num(pos.shortClose()), num(longClose), num(pos.credit()),
                num(pos.fees() + lastFee), num(pnl), reason.replace(',', ';'), openedRules(), settlementId().orElseThrow());
        appendTrade(row);
        clear();   // a stop before this line is found again by the id at the next start
    }

    /** The rules version the open spread was opened under (see {@link #rulesVersion(String)}). */
    String openedRules() {
        String v = load().getProperty("opened_rules");
        return v == null ? OPENED_BEFORE_RECORDING : v;
    }

    public Optional<LocalDate> lastEntryAttempt() {
        String v = load().getProperty("last_entry_attempt");
        return v == null ? Optional.empty() : Optional.of(LocalDate.parse(v));
    }

    public void entryAttempted(LocalDate day) {
        Properties p = load();
        p.setProperty("last_entry_attempt", day.toString());
        store(p);
    }

    /** Realised P&L, booked or not yet, of spreads that ended in the Monday-Sunday week containing {@code day}. */
    public double weekPnl(LocalDate day) {
        LocalDate monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        double sum = 0;
        for (String line : trades()) {
            String[] f = line.split(",");
            if (f.length < 13 || f[0].equals("closed_on")) continue;
            LocalDate d = LocalDate.parse(f[0]);
            if (!d.isBefore(monday) && !d.isAfter(day)) sum += Double.parseDouble(f[12]);
        }
        List<String> booked = trades();
        for (Properties p : states(dir)) sum += provisionalPnl(p, booked, monday, day);   // ended, not booked yet: the loss is real
        return Prices.round(sum);
    }

    public List<String> trades() {
        return lines("trades.csv");
    }

    private List<String> lines(String file) {
        Path f = dir.resolve(file);
        try {
            return Files.exists(f) ? Files.readAllLines(f) : List.of();
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + f, e);
        }
    }

    /** Adds a line to entries.csv (kept from 24 Dec 2026 on). A failure here must never stop or undo a trade. */
    public void entryEvent(LocalDate day, String underlying, String event, LocalDate expiry, BigDecimal shortStrike,
                           BigDecimal longStrike, String detail) {
        try {
            append("entries.csv", ENTRIES_HEADER, String.join(",", day.toString(), underlying, event,
                    expiry == null ? "" : expiry.toString(), shortStrike == null ? "" : Position.plain(shortStrike),
                    longStrike == null ? "" : Position.plain(longStrike), detail.replace(',', ';').replace('\n', ' '), rulesVersion));
        } catch (RuntimeException e) {
            System.out.println("entries.csv: " + e.getMessage());
        }
    }

    public List<String> entries() {
        return lines("entries.csv");
    }

    /** All or nothing: a stop in the middle leaves the old file, never half a row. Existing trades are copied unchanged. */
    private void appendTrade(String row) {
        Path f = dir.resolve("trades.csv"), tmp = dir.resolve("trades.csv.tmp");
        try {
            Files.createDirectories(dir);
            String old = Files.exists(f) ? Files.readString(f) : TRADES_HEADER + "\n";
            if (!old.endsWith("\n")) old += "\n";
            // a file from before the id column: only its header line gets the new name; no trade row is touched
            String header = old.substring(0, old.indexOf('\n')).stripTrailing();
            if (header.startsWith("closed_on") && TRADES_HEADER.startsWith(header + ",")) old = TRADES_HEADER + old.substring(old.indexOf('\n'));
            try (java.nio.channels.FileChannel c = java.nio.channels.FileChannel.open(tmp, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                java.nio.ByteBuffer b = java.nio.charset.StandardCharsets.UTF_8.encode(old + row + "\n");
                while (b.hasRemaining()) c.write(b);
                c.force(true);
            }
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("cannot write " + f, e);
        }
    }

    private void append(String file, String header, String row) {
        Path f = dir.resolve(file);
        try {
            Files.createDirectories(dir);
            if (!Files.exists(f)) Files.writeString(f, header + "\n");
            Files.writeString(f, row + "\n", StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("cannot write " + f, e);
        }
    }

    private Properties load() {
        return read(dir.resolve(stateFile));
    }

    private static Properties read(Path f) {
        Properties p = new Properties();
        if (!Files.exists(f)) return p;
        try (Reader r = Files.newBufferedReader(f)) {
            p.load(r);
            return p;
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + f, e);
        }
    }

    private void store(Properties p) {
        Path f = dir.resolve(stateFile);
        Path tmp = dir.resolve(stateFile + ".tmp");
        try {
            Files.createDirectories(dir);
            try (Writer w = Files.newBufferedWriter(tmp)) {
                p.store(w, "taihoro tiger-trader state: do not edit while the bot runs");
            }
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("cannot write " + f, e);
        }
    }

    private static Double dbl(Properties p, String k) {
        String v = p.getProperty(k);
        return v == null || v.isBlank() ? null : Double.valueOf(v);
    }

    private static void set(Properties p, String k, Double v) {
        if (v == null) p.remove(k);
        else p.setProperty(k, Double.toString(v));
    }

    private static String num(Double v) {
        return v == null ? "" : String.format("%.2f", v);
    }
}
