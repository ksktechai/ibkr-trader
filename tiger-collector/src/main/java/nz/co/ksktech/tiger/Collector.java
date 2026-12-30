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
        return run(symbols, now, r -> { });
    }

    /** As above; {@code each} is called after every symbol, so that a restart knows what is done. */
    public List<Result> run(List<String> symbols, Instant now, Consumer<Result> each) {
        LocalDate today = now.atZone(zone).toLocalDate();
        List<Result> out = reporting(each);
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

    /**
     * A small intraday snapshot for same-day research: only options expiring today, strikes near the money, saved as
     * {@code DATE/intraday/SYMBOL-HHMM.csv}. No Telegram message (it runs several times a day); failures are returned.
     * Quote permission is not grabbed up front: the paper trader may be using it, and the source takes it back
     * only if a call is refused.
     */
    public List<Result> runSameDay(List<String> symbols, Instant now) {
        return runSameDay(symbols, now, r -> { });
    }

    public List<Result> runSameDay(List<String> symbols, Instant now, Consumer<Result> each) {
        return runSameDay(symbols, now.atZone(zone).toLocalTime(), now, each);
    }

    /** The file is named after the planned time, so it is found again after a crash. When it was really taken stands in every row. */
    public List<Result> runSameDay(List<String> symbols, java.time.LocalTime planned, Instant now, Consumer<Result> each) {
        LocalDate today = now.atZone(zone).toLocalDate();
        String hhmm = SnapshotWriter.hhmm(planned);
        List<Result> out = reporting(each);
        for (String symbol : symbols) {
            try {
                OptionSource.Spot spot = source.spot(symbol);
                if (spot.time() == null || !spot.time().atZone(zone).toLocalDate().equals(today)) {
                    out.add(new Result(symbol, "skipped: no trade today (market closed?)", 0, 0));
                    continue;
                }
                if (!source.expirations(symbol).contains(today)) {
                    out.add(new Result(symbol, "skipped: no expiry today", 0, 0));
                    continue;
                }
                List<OptionQuote> kept = selection.strikes(source.chain(symbol, List.of(today)), spot.price());
                writer.writeIntraday(today, symbol, hhmm, spot.price(), spot.delayed(), now, kept);
                out.add(new Result(symbol, "saved", 1, kept.size()));
            } catch (RuntimeException e) {
                out.add(new Result(symbol, "failed: " + e.getMessage(), 0, 0));
            }
        }
        List<Result> failed = out.stream().filter(r -> r.outcome().startsWith("failed")).toList();
        if (!failed.isEmpty()) {   // silent on success; a miss is worth a message
            notifier.accept(String.format("WARNING: collector same-day snapshot %s saved %d of %d: %s", hhmm,
                    out.size() - failed.size(), out.size(),
                    String.join("; ", failed.stream().map(r -> r.symbol() + " " + r.outcome()).toList())));
        }
        return out;
    }

    private static List<Result> reporting(Consumer<Result> each) {
        return new ArrayList<>() {
            @Override
            public boolean add(Result r) {
                super.add(r);
                each.accept(r);
                return true;
            }
        };
    }

    static String message(LocalDate day, List<Result> results) {
        long failed = results.stream().filter(r -> r.outcome().startsWith("failed")).count();
        StringBuilder sb = new StringBuilder(failed == 0 ? "" : String.format("WARNING: collector saved %d of %d symbols"
                + " (%d failed). ", results.size() - failed, results.size(), failed));
        sb.append("Tiger options ").append(day).append(':');
        for (Result r : results) {
            sb.append(' ').append(r.symbol()).append(' ');
            sb.append("saved".equals(r.outcome())
                    ? r.options() + " options, " + r.expiries() + " expiries;"
                    : r.outcome() + ";");
        }
        return sb.substring(0, sb.length() - 1);
    }
}
