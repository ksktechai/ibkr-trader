package nz.co.ksktech.tiger;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The daily snapshot: for each underlying, its price, the expiries worth keeping and their strikes near the money,
 * saved by {@link SnapshotWriter}. Skips a day the underlying didn't trade (holiday). Read-only.
 */
public final class Collector {

    /** What one run did, per underlying. */
    public record Result(String symbol, String outcome, int expiries, int options) {
    }

    private final OptionSource source;
    private final SnapshotWriter writer;
    private final ChainSelection selection;
    private final ZoneId zone;
    private final Consumer<String> notifier;

    public Collector(OptionSource source, SnapshotWriter writer, ChainSelection selection, ZoneId zone,
                     Consumer<String> notifier) {
        this.source = source;
        this.writer = writer;
        this.selection = selection;
        this.zone = zone;
        this.notifier = notifier;
    }

    public List<Result> run(List<String> symbols, Instant now) {
        LocalDate today = now.atZone(zone).toLocalDate();
        List<Result> out = new ArrayList<>();
        for (String symbol : symbols) {
            try {
                OptionSource.Spot spot = source.spot(symbol);
                if (spot.time() == null || !spot.time().atZone(zone).toLocalDate().equals(today)) {
                    out.add(new Result(symbol, "skipped: no trade today (market closed?)", 0, 0));
                    continue;
                }
                List<LocalDate> expiries = selection.expiries(source.expirations(symbol), today);
                if (expiries.isEmpty()) {
                    out.add(new Result(symbol, "skipped: no expiries within " + selection.maxDays() + " days", 0, 0));
                    continue;
                }
                List<OptionQuote> kept = selection.strikes(source.chain(symbol, expiries), spot.price());
                writer.write(today, symbol, spot.price(), spot.delayed(), now, kept);
                out.add(new Result(symbol, "saved", expiries.size(), kept.size()));
            } catch (RuntimeException e) {
                out.add(new Result(symbol, "failed: " + e.getMessage(), 0, 0));
            }
        }
        notifier.accept(message(today, out));
        return out;
    }

    static String message(LocalDate day, List<Result> results) {
        StringBuilder sb = new StringBuilder("Tiger options " + day + ":");
        for (Result r : results) {
            sb.append(' ').append(r.symbol()).append(' ');
            sb.append("saved".equals(r.outcome())
                    ? r.options() + " options, " + r.expiries() + " expiries;"
                    : r.outcome() + ";");
        }
        return sb.substring(0, sb.length() - 1);
    }
}
