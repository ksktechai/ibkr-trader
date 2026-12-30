package nz.co.ksktech.trader.history;

import nz.co.ksktech.trader.reconcile.SmallCapReplay.Virtual;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Virtual trades, one file per day: data/virtual/DATE.csv. Every stock the scanner offered, its first signal under
 * the small-cap rules and what the bracket would have done, with none of the bot's daily limits. Read-only towards
 * IBKR: built from saved minute bars after the close. It measures how often the rules fire and whether they pay.
 */
public final class VirtualLog {

    public static final String HEADER = "symbol,exchange,first_seen,in_watch_list,signal_time,entry_limit,stop,target,"
            + "qty,filled,entry_time,entry,exit_time,exit,reason,fees,pnl,r";

    /** Totals over some days of virtual trades. */
    public record Stats(int checked, int signals, int filled, int wins, BigDecimal pnl, int outsideWatchList) {

        static Stats empty() {
            return new Stats(0, 0, 0, 0, BigDecimal.ZERO, 0);
        }

        Stats plus(Stats o) {
            return new Stats(checked + o.checked, signals + o.signals, filled + o.filled, wins + o.wins,
                    pnl.add(o.pnl), outsideWatchList + o.outsideWatchList);
        }
    }

    private final Path dir;
    private final ZoneId zone;

    public VirtualLog(Path dir, ZoneId zone) {
        this.dir = dir;
        this.zone = zone;
    }

    public Path file(LocalDate day) {
        return dir.resolve(day + ".csv");
    }

    public boolean has(LocalDate day) {
        return Files.exists(file(day));
    }

    /** Writes (or rewrites) the day's file. */
    public void save(LocalDate day, List<Virtual> trades) {
        List<String> out = new ArrayList<>();
        out.add(HEADER);
        for (Virtual v : trades) {
            var o = v.order();
            var t = v.trade();
            out.add(String.join(",", v.instrument().symbol(), v.instrument().primaryExchange(), v.firstSeen().toString(),
                    v.watched() ? "yes" : "no", v.signalAt() == null ? "" : time(v.signalAt()),
                    o == null ? "" : o.entryLimit().toPlainString(), o == null ? "" : o.stop().toPlainString(),
                    o == null ? "" : o.target().toPlainString(), o == null ? "" : Long.toString(o.quantity()),
                    o == null ? "" : (t == null ? "no" : "yes"), t == null ? "" : time(t.entryTime()),
                    t == null ? "" : t.entryPrice().toPlainString(), t == null ? "" : time(t.exitTime()),
                    t == null ? "" : t.exitPrice().toPlainString(), t == null ? "" : t.exitReason(),
                    t == null ? "" : t.fees().toPlainString(), t == null ? "" : t.pnl().toPlainString(),
                    v.rMultiple() == null ? "" : v.rMultiple().toPlainString()));
        }
        try {
            Files.createDirectories(dir);
            Files.write(file(day), out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Stats stats(List<Virtual> trades) {
        int signals = 0, filled = 0, wins = 0, outside = 0;
        BigDecimal pnl = BigDecimal.ZERO;
        for (Virtual v : trades) {
            if (v.order() == null) continue;
            signals++;
            if (!v.watched()) outside++;
            if (v.trade() == null) continue;
            filled++;
            pnl = pnl.add(v.trade().pnl());
            if (v.trade().pnl().signum() > 0) wins++;
        }
        return new Stats(trades.size(), signals, filled, wins, pnl, outside);
    }

    /** Totals read back from the saved files for {@code from}..{@code to}. */
    public Stats stats(LocalDate from, LocalDate to) {
        Stats total = Stats.empty();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (!has(d)) continue;
            try {
                int checked = 0, signals = 0, filled = 0, wins = 0, outside = 0;
                BigDecimal pnl = BigDecimal.ZERO;
                for (String line : Files.readAllLines(file(d))) {
                    if (line.isBlank() || line.startsWith("symbol,")) continue;
                    String[] c = line.split(",", -1);
                    checked++;
                    if (c[4].isEmpty()) continue;
                    signals++;
                    if ("no".equals(c[3])) outside++;
                    if (!"yes".equals(c[9])) continue;
                    filled++;
                    BigDecimal p = new BigDecimal(c[16]);
                    pnl = pnl.add(p);
                    if (p.signum() > 0) wins++;
                }
                total = total.plus(new Stats(checked, signals, filled, wins, pnl, outside));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return total;
    }

    /** One saved line. Without a signal only the symbol is set; without a fill {@code reason}, {@code fees} and {@code pnl} are null. */
    public record Row(LocalDate day, String symbol, java.time.LocalTime signalAt, BigDecimal stop, BigDecimal target, long quantity,
                      String reason, BigDecimal fees, BigDecimal pnl, java.time.LocalTime firstSeen, BigDecimal limit) {
    }

    /** Every line of every saved day, oldest day first. */
    public List<Row> rows() {
        List<Row> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (var files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.getFileName().toString().matches("\\d{4}-\\d{2}-\\d{2}\\.csv")).sorted().toList()) {
                LocalDate day = LocalDate.parse(f.getFileName().toString().substring(0, 10));
                for (String line : Files.readAllLines(f)) {
                    if (line.isBlank() || line.startsWith("symbol,")) continue;
                    String[] c = line.split(",", -1);
                    boolean signal = !c[4].isEmpty(), filled = signal && "yes".equals(c[9]);
                    out.add(new Row(day, c[0], signal ? java.time.LocalTime.parse(c[4]) : null, signal ? new BigDecimal(c[6]) : null,
                            signal ? new BigDecimal(c[7]) : null, signal ? Long.parseLong(c[8]) : 0, filled ? c[14] : null,
                            filled ? new BigDecimal(c[15]) : null, filled ? new BigDecimal(c[16]) : null,
                            java.time.LocalTime.parse(c[2]), signal ? new BigDecimal(c[5]) : null));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    /** The Telegram line for one day. */
    public static String message(LocalDate day, Stats s) {
        if (s.signals() == 0) {
            return "Virtual trades %s: %d stock%s checked, no signals.".formatted(day, s.checked(),
                    s.checked() == 1 ? "" : "s");
        }
        int lost = s.filled() - s.wins();
        return ("Virtual trades %s (every scanned stock, same rules, no daily limits): %d checked, %d signal%s, "
                + "%d filled: %d won, %d lost, %s USD after fees.%s").formatted(day, s.checked(), s.signals(),
                s.signals() == 1 ? "" : "s", s.filled(), s.wins(), lost, money(s.pnl()),
                s.outsideWatchList() == 0 ? "" : " " + s.outsideWatchList() + " of the signals came from stocks "
                        + "outside the bot's watch list.");
    }

    static String money(BigDecimal v) {
        BigDecimal r = v.setScale(2, java.math.RoundingMode.HALF_UP);
        return (r.signum() > 0 ? "+" : "") + r.toPlainString();
    }

    private String time(java.time.Instant i) {
        return i.atZone(zone).toLocalTime().withSecond(0).withNano(0).toString();
    }
}
