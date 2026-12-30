package nz.co.ksktech.tigertrader;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * "Still here", written every minute into {@code heartbeat.txt}, also with no spread open and outside market hours. Something outside the bot can then
 * tell quiet from stuck. The bot itself never reads the file, and a file that can't be written changes nothing in trading.
 *
 * <pre>
 * program_started    when this run of the trader began
 * round_started      the loop began a round
 * round_finished     ... and ended it (a round with orders can take minutes)
 * check_ok           the last check of the monthly spreads without an error
 * last_answer        Tiger last answered a question for option prices, of whatever option and with whatever in it
 * open               how many spreads are open and need a price, and which (symbol and expiry only); "unknown" if the records can't be read
 * ending             the others: only being settled, or a long put without a buyer that is left to expire. Nobody asks for their price any more
 * open_prices        for each open spread, when its own options last had a usable bid and ask in the trader's own check
 * open_moved         ... and when one of those four prices was last different from the time before
 * quote_age          always "unknown": Tiger's times are of trades and mid prices, and don't prove how old a quote is
 * halted             yes or no
 * </pre>
 * Looks of the exit and premium studies don't count for open_prices: fresh practice prices must not hide that the real spread has none.
 */
public final class Heartbeat {

    static final String FILE = "heartbeat.txt";

    private final Path dir;
    private final Consumer<String> log;
    private final Instant program;
    private final Map<String, Instant> usable = new HashMap<>(), moved = new HashMap<>();
    private final Map<String, String> last = new HashMap<>();
    private Instant started, finished, checkOk, answered;
    private boolean failing;

    public Heartbeat(Path dir, Instant program, Consumer<String> log) {
        this.dir = dir;
        this.program = program;
        this.log = log;
    }

    /** @param study a look of the studies, not of the trader's own check */
    public void prices(QuoteLook.Look look, List<Position> open, boolean study) {
        answered = look.received();
        if (study || open == null) return;
        for (Position p : open) {
            if (!needsPrice(p) || !p.underlying().equals(look.underlying()) || !p.expiry().equals(look.expiry())) continue;
            String longPut = price(look, p.longStrike()), shortPut = p.status() == Position.Status.OPEN ? price(look, p.shortStrike()) : "";
            if (longPut == null || shortPut == null) continue;
            String key = name(p), now = longPut + " " + shortPut;
            usable.put(key, look.received());
            if (!now.equals(last.put(key, now))) moved.put(key, look.received());
        }
    }

    /** Bid and ask of one put, or null if they can't be used: no bid is fine for a nearly worthless option, no ask isn't. */
    private static String price(QuoteLook.Look look, BigDecimal strike) {
        for (QuoteLook.Timed o : look.options()) {
            OptionQuote q = o.quote();
            if (q == null || !"PUT".equals(q.right()) || q.strike() == null || q.strike().compareTo(strike) != 0) continue;
            return q.bid() == null || q.ask() == null || q.bid() < 0 || q.ask() <= 0 || q.ask() < q.bid() ? null : q.bid() + "/" + q.ask();
        }
        return null;
    }

    /** One rule for every line of the file, so that "open" never names a spread that the price lines leave out. */
    private static boolean needsPrice(Position p) { return p.status() != Position.Status.SETTLING && p.status() != Position.Status.PENDING_EXPIRY; }

    private static String list(List<Position> all, boolean priced) {
        if (all == null) return "unknown";
        List<Position> some = all.stream().filter(p -> needsPrice(p) == priced).toList();
        return some.size() + some.stream().map(p -> " " + name(p)).reduce("", String::concat);
    }

    private static String name(Position p) { return p.underlying() + ":" + p.expiry(); }

    public void checkOk(Instant at) { checkOk = at; }

    public void started(Instant at, List<Position> open, boolean halted) {
        started = at;
        write(open, halted);
    }

    public void finished(Instant at, List<Position> open, boolean halted) {
        finished = at;
        write(open, halted);
    }

    private void write(List<Position> open, boolean halted) {
        try {
            String text = "program_started=" + show(program) + "\nround_started=" + show(started) + "\nround_finished=" + show(finished) + "\ncheck_ok=" + show(checkOk) + "\nlast_answer=" + show(answered) + "\nopen=" + list(open, true) + "\nending=" + list(open, false)
                    + "\nopen_prices=" + of(open, usable) + "\nopen_moved=" + of(open, moved) + "\nquote_age=unknown"
                    + "\nhalted=" + (halted ? "yes" : "no") + "\n";
            Path tmp = dir.resolve(FILE + ".tmp");
            Files.createDirectories(dir);
            Files.writeString(tmp, text);
            Files.move(tmp, dir.resolve(FILE), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            if (failing) log.accept("heartbeat: written again");
            failing = false;
        } catch (IOException | RuntimeException e) {
            if (!failing) log.accept("heartbeat not written (trading is not affected): " + e);
            failing = true;
        }
    }

    /** {@code QQQ:2027-01-29=TIME ...}; "never" since the start of the program. Only for the spreads under "open". */
    private static String of(List<Position> open, Map<String, Instant> times) {
        return open == null ? "" : open.stream().filter(Heartbeat::needsPrice)
                .map(p -> name(p) + "=" + (times.get(name(p)) == null ? "never" : times.get(name(p)))).collect(java.util.stream.Collectors.joining(" "));
    }

    private static String show(Instant t) { return t == null ? "" : t.toString(); }
}
