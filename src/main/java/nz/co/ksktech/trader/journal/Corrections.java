package nz.co.ksktech.trader.journal;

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
 * Corrections to the records, in a file of their own beside the journal ({@code corrections.csv}). Nothing recorded is ever changed: a line is added
 * here, and the reports read both. The journal keeps its format, so an older version of the bot still reads it.
 *
 * <pre>
 * written,kind,day,symbol,was,is,reason
 * 2026-12-30,RESULT,2026-12-24,,-90.00,-59.94,the day's result was in the account's currency
 * 2026-12-30,UNVERIFIED,2026-12-28,EHGO,,,sold above the day's highest saved price
 * </pre>
 */
public record Corrections(List<Line> lines) {

    public enum Kind { RESULT, UNVERIFIED }

    public record Line(LocalDate written, Kind kind, LocalDate day, String symbol, BigDecimal was, BigDecimal is, String reason) {
    }

    public static final String FILE = "corrections.csv";
    public static final Corrections NONE = new Corrections(List.of());

    /** A line that can't be read is an error: a correction must never be lost silently. */
    public static Corrections load(Path file) {
        if (!Files.exists(file)) return NONE;
        List<Line> out = new ArrayList<>();
        try {
            for (String l : Files.readAllLines(file)) {
                if (l.isBlank() || l.startsWith("written,")) continue;
                String[] f = l.split(",", 7);
                try {
                    Kind kind = Kind.valueOf(f[1]);
                    Line line = new Line(LocalDate.parse(f[0]), kind, LocalDate.parse(f[2]), f[3], number(f[4]), number(f[5]), f[6]);
                    if (kind == Kind.RESULT ? line.was() == null || line.is() == null || !f[3].isEmpty() : f[3].isEmpty()) throw new IllegalArgumentException("incomplete");
                    out.add(line);
                } catch (RuntimeException e) {
                    throw new IllegalStateException("corrections.csv: can't read \"" + l + "\"");
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new Corrections(List.copyOf(out));
    }

    private static BigDecimal number(String s) { return s.isBlank() ? null : new BigDecimal(s); }

    /** The right result of a day. A correction counts only if it names exactly the figure it replaces. */
    public BigDecimal result(LocalDate day, BigDecimal recorded) {
        BigDecimal v = recorded;
        for (Line l : lines) if (l.kind() == Kind.RESULT && l.day().equals(day) && v != null && v.compareTo(l.was()) == 0) v = l.is();
        return v;
    }

    /** The journal as the reports should read it. The file itself stays as it is. */
    public List<JournalEvent> apply(List<JournalEvent> journal, ZoneId zone) {
        if (lines.isEmpty()) return journal;
        return journal.stream().map(e -> {
            if (e.type() != JournalEvent.Type.DAY_SUMMARY || e.pnl() == null) return e;
            BigDecimal right = result(e.time().atZone(zone).toLocalDate(), e.pnl());
            return right.compareTo(e.pnl()) == 0 ? e : new JournalEvent(e.time(), e.type(), e.symbol(), e.quantity(), e.price(), e.stop(), e.target(), right,
                    e.detail() + " (corrected, was " + e.pnl().toPlainString() + ")");
        }).toList();
    }

    public boolean unverified(LocalDate day, String symbol) {
        return lines.stream().anyMatch(l -> l.kind() == Kind.UNVERIFIED && l.day().equals(day) && l.symbol().equals(symbol));
    }

    public List<Line> results() { return lines.stream().filter(l -> l.kind() == Kind.RESULT).toList(); }
}
