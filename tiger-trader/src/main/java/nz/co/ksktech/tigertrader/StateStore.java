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
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/**
 * The bot's memory, in its data volume: {@code state.properties} (the open spread, written atomically after every
 * fill) and {@code trades.csv} (one row per finished trade, appended). One writer: this container.
 */
public final class StateStore {

    static final String TRADES_HEADER = "closed_on,underlying,expiry,short_strike,long_strike,qty,long_open,short_open,"
            + "short_close,long_close,credit,fees,pnl,reason,rules";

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
        Properties p = load();
        String status = p.getProperty("status");
        if (status == null || status.isBlank()) return Optional.empty();
        return Optional.of(new Position(p.getProperty("underlying"), LocalDate.parse(p.getProperty("expiry")),
                new BigDecimal(p.getProperty("short_strike")), new BigDecimal(p.getProperty("long_strike")),
                Integer.parseInt(p.getProperty("qty")), Position.Status.valueOf(status),
                Double.parseDouble(p.getProperty("long_open")), dbl(p, "short_open"), dbl(p, "short_close"),
                Double.parseDouble(p.getProperty("fees", "0")), LocalDate.parse(p.getProperty("opened_on"))));
    }

    public void save(Position pos) {
        Properties p = load();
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
        store(p);
    }

    /** The spread is gone: append it to trades.csv and clear it. */
    public void close(Position pos, LocalDate day, double longClose, double lastFee, String reason) {
        double pnl = pos.pnl(longClose, lastFee);
        String row = String.join(",", day.toString(), pos.underlying(), pos.expiry().toString(),
                pos.shortStrike().toPlainString(), pos.longStrike().toPlainString(), Integer.toString(pos.qty()),
                num(pos.longOpen()), num(pos.shortOpen()), num(pos.shortClose()), num(longClose), num(pos.credit()),
                num(pos.fees() + lastFee), num(pnl), reason.replace(',', ';'), openedRules());
        appendTrade(row);
        Properties p = load();
        for (String k : List.of("underlying", "expiry", "short_strike", "long_strike", "qty", "status", "long_open",
                "short_open", "short_close", "fees", "opened_on", "opened_rules")) {
            p.remove(k);
        }
        store(p);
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

    /** Realised P&L of trades closed in the Monday-Sunday week containing {@code day}. */
    public double weekPnl(LocalDate day) {
        LocalDate monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        double sum = 0;
        for (String line : trades()) {
            String[] f = line.split(",");
            if (f.length < 13 || f[0].equals("closed_on")) continue;
            LocalDate d = LocalDate.parse(f[0]);
            if (!d.isBefore(monday) && !d.isAfter(day)) sum += Double.parseDouble(f[12]);
        }
        return Prices.round(sum);
    }

    public List<String> trades() {
        Path f = dir.resolve("trades.csv");
        try {
            return Files.exists(f) ? Files.readAllLines(f) : List.of();
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + f, e);
        }
    }

    private void appendTrade(String row) {
        Path f = dir.resolve("trades.csv");
        try {
            Files.createDirectories(dir);
            if (!Files.exists(f)) Files.writeString(f, TRADES_HEADER + "\n");
            Files.writeString(f, row + "\n", StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("cannot write " + f, e);
        }
    }

    private Properties load() {
        Properties p = new Properties();
        Path f = dir.resolve(stateFile);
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
