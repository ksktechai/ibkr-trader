package nz.co.ksktech.fillcheck;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** One evening's work: ask the broker for its executions, Nasdaq for the halts of those days, the broker for the quotes and trades around each fill, and write the report. What fails is said and tried again next time. */
final class Run {

    interface Broker extends AutoCloseable {
        /** The executions of the bot's own orders that the broker still has. */
        List<Fills.Execution> executions() throws Exception;
        /** Which question the last answer belongs to. */
        default String asked() { return ""; }
        Ticks.All<Ticks.Quote> quotes(Fills.Execution of, Instant from, Instant until) throws Exception;
        Ticks.All<Ticks.Trade> trades(Fills.Execution of, Instant from, Instant until) throws Exception;
        @Override void close();
    }

    interface Connect { Broker open() throws Exception; }
    interface HaltList { String of(LocalDate day) throws Exception; }
    interface Sleeper { void sleep(Duration d) throws InterruptedException; }

    /** Nasdaq asks for no more than one question a minute. */
    static final Duration NASDAQ = Duration.ofSeconds(61);
    static final int SECONDS_AROUND = 5;

    record Outcome(String text, List<String> problems) { }

    private Run() { }

    /** The bot shares IBKR's limit for old prices, so nothing is asked from 07:00 to 18:00 New York on weekdays. */
    static boolean allowed(Instant now) {
        var t = now.atZone(Halts.NY);
        return t.getDayOfWeek().getValue() > 5 || t.toLocalTime().isBefore(LocalTime.of(7, 0)) || !t.toLocalTime().isBefore(LocalTime.of(18, 0));
    }

    static Outcome once(Path journal, Store store, Connect connect, HaltList list, java.util.function.Supplier<Instant> clock, Sleeper sleeper) throws IOException, InterruptedException {
        List<String> problems = new ArrayList<>();
        List<String> lines = Files.exists(journal) ? finished(Files.readString(journal)) : List.of();
        if (lines.isEmpty()) problems.add("the bot's journal isn't there or is empty");
        Broker b = null;
        String records = "Broker's records: no answer now. Kept from earlier: " + store.executions().size();
        try {
            b = connect.open();
            List<Fills.Execution> now = b.executions();
            store.add(now);
            List<Fills.Execution> kept = store.executions().stream().filter(e -> now.stream().noneMatch(n -> n.id().equals(e.id()))).toList();
            records = "Broker's records: asked for " + b.asked() + ", " + now.size() + " executions came. Kept from earlier and not in this answer: " + kept.size()
                    + (kept.isEmpty() ? "" : " (" + String.join(", ", kept.stream().map(e -> e.symbol() + " " + e.at().atZone(Halts.NY).toLocalDate()).distinct().toList()) + ")");
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            problems.add("the broker's executions: " + said(e));
        }
        try {
            List<Fills.Trade> trades = Fills.trades(lines, store.executions());
            LocalDate today = clock.get().atZone(Halts.NY).toLocalDate();
            boolean over = !clock.get().atZone(Halts.NY).toLocalTime().isBefore(LocalTime.of(18, 0));
            TreeSet<LocalDate> days = new TreeSet<>();
            for (Fills.Trade t : trades) for (Fills.Part p : t.parts()) days.add(day(p));
            for (LocalDate d : days) if (halts(store, d) == null && (d.isBefore(today) || over)) {
                try {
                    Duration wait = store.asked().map(x -> Duration.between(clock.get(), x.plus(NASDAQ))).orElse(Duration.ZERO);
                    if (wait.isPositive()) sleeper.sleep(wait.compareTo(NASDAQ) > 0 ? NASDAQ : wait);
                    store.asked(clock.get());
                    String xml = list.of(d);
                    Halts.parse(xml, d);                                                       // must be readable before it is kept
                    store.halts(d, xml);
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    problems.add("the trading halts of " + d + ": " + said(e));
                }
            }
            Map<Fills.Part, Store.Records> found = new HashMap<>();
            for (Fills.Trade t : trades) for (Fills.Part p : t.parts()) {
                Store.Records r = store.records(p).orElse(null);
                if (r == null && b != null) r = ask(b, store, p, problems);
                if (r != null) found.put(p, r);
            }
            // All fills together: a traded share can stand for one of them only.
            Map<Fills.Part, Ticks.All<Ticks.Trade>> traded = new HashMap<>();
            found.forEach((p, r) -> traded.put(p, r.trades()));
            Map<Fills.Part, Shares.Answer> shares = Shares.of(traded);
            List<Report.Checked> checked = new ArrayList<>();
            for (Fills.Trade t : trades) {
                Map<Fills.Part, Check.Finding> parts = new LinkedHashMap<>();
                for (Fills.Part p : t.parts()) {
                    Store.Records r = found.get(p);
                    parts.put(p, Check.of(p, halts(store, day(p)), r == null ? null : r.quotes(), r == null ? null : r.trades(), shares.get(p)));
                }
                checked.add(new Report.Checked(t, parts));
            }
            String text = Report.text(checked, problems, records, clock.get());
            store.report(today, text);
            return new Outcome(text, problems);
        } finally {
            if (b != null) b.close();
        }
    }

    private static Store.Records ask(Broker b, Store store, Fills.Part p, List<String> problems) throws InterruptedException, IOException {
        Instant from = p.first().at().minusSeconds(SECONDS_AROUND), until = p.first().at().plusSeconds(SECONDS_AROUND + 1);
        try {
            Store.Records r = new Store.Records(b.quotes(p.first(), from, until), b.trades(p.first(), from, until));
            if (!r.quotes().complete() || !r.trades().complete() || r.quotes().ticks().isEmpty()) throw new IllegalStateException("not whole");
            store.records(p, r);
            return r;
        } catch (InterruptedException | IOException e) {
            throw e;
        } catch (Exception e) {
            problems.add("quotes and trades of " + p.first().symbol() + " at " + Report.time(p.first().at(), false) + ": " + said(e));
            return null;
        }
    }

    private static List<Halts.Halt> halts(Store store, LocalDate d) throws IOException { return store.halts(d).orElse(null); }

    private static LocalDate day(Fills.Part p) { return p.first().at().atZone(Halts.NY).toLocalDate(); }

    private static String said(Exception e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }

    /** The last line is left out while it has no end: the bot may be writing it. */
    private static List<String> finished(String s) { return s.substring(0, s.lastIndexOf('\n') + 1).lines().toList(); }
}
