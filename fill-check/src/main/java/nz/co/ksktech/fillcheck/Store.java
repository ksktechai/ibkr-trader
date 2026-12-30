package nz.co.ksktech.fillcheck;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The evidence, in this program's own folder: the broker's executions, Nasdaq's lists as they came, and the quotes and trades around each fill. The report is worked out anew from them every time. */
final class Store {

    private final Path dir;

    Store(Path dir) { this.dir = dir; }

    /** The broker keeps executions only for some days, so each one is written down once. A correction by the broker has a number of its own and takes the place of the old one when read. */
    void add(List<Fills.Execution> seen) throws IOException {
        Map<String, Fills.Execution> all = new LinkedHashMap<>();
        for (Fills.Execution e : read()) all.put(e.id(), e);
        boolean more = false;
        for (Fills.Execution e : seen) more |= all.putIfAbsent(e.id(), e) == null;
        if (more) write("executions.csv", all.values().stream().map(e -> String.join(",", e.id(), "" + e.order(), e.symbol(), "" + e.contract(), e.buy() ? "BUY" : "SELL", "" + e.shares(), e.price().toPlainString(), "" + e.at())).toList());
    }

    private List<Fills.Execution> read() throws IOException {
        List<Fills.Execution> out = new ArrayList<>();
        Path f = dir.resolve("executions.csv");
        if (Files.exists(f)) for (String l : Files.readAllLines(f)) {
            String[] x = l.split(",");
            out.add(new Fills.Execution(x[0], Integer.parseInt(x[1]), x[2], Integer.parseInt(x[3]), x[4].equals("BUY"), Long.parseLong(x[5]), new BigDecimal(x[6]), Instant.parse(x[7])));
        }
        return out;
    }

    /** "0000dc8f.6c3c1e81.01.01": the last part counts the broker's corrections; the highest one is valid. */
    List<Fills.Execution> executions() throws IOException {
        Map<String, Fills.Execution> valid = new LinkedHashMap<>();
        for (Fills.Execution e : read()) valid.merge(e.id().replaceFirst("\\.[^.]*$", ""), e, (a, b) -> b.id().compareTo(a.id()) > 0 ? b : a);
        return List.copyOf(valid.values());
    }

    void halts(LocalDate day, String xml) throws IOException { write("halts/" + day + ".xml", List.of(xml)); }

    Optional<List<Halts.Halt>> halts(LocalDate day) throws IOException {
        Path f = dir.resolve("halts/" + day + ".xml");
        return Files.exists(f) ? Optional.of(Halts.parse(Files.readString(f), day)) : Optional.empty();
    }

    record Records(Ticks.All<Ticks.Quote> quotes, Ticks.All<Ticks.Trade> trades) { }

    void records(Fills.Part p, Records r) throws IOException {
        List<String> l = new ArrayList<>();
        for (Ticks.Quote q : r.quotes().ticks()) l.add("Q," + q.at() + "," + q.bid() + "," + q.ask());
        for (Ticks.Trade t : r.trades().ticks()) l.add("T," + t.at() + "," + t.price() + "," + t.shares());
        write(name(p), l);
    }

    /** Only whole records are ever saved. */
    Optional<Records> records(Fills.Part p) throws IOException {
        Path f = dir.resolve(name(p));
        if (!Files.exists(f)) return Optional.empty();
        List<Ticks.Quote> q = new ArrayList<>();
        List<Ticks.Trade> t = new ArrayList<>();
        for (String l : Files.readAllLines(f)) {
            String[] x = l.split(",");
            if (x[0].equals("Q")) q.add(new Ticks.Quote(Instant.parse(x[1]), Double.parseDouble(x[2]), Double.parseDouble(x[3])));
            else t.add(new Ticks.Trade(Instant.parse(x[1]), Double.parseDouble(x[2]), Double.parseDouble(x[3])));
        }
        return Optional.of(new Records(new Ticks.All<>(q, true), new Ticks.All<>(t, true)));
    }

    private static String name(Fills.Part p) {
        return "ticks/" + p.first().symbol().replaceAll("[^A-Za-z0-9]", "_") + "-" + p.first().contract() + "-" + p.first().at().getEpochSecond() + ".csv";
    }

    Optional<Instant> asked() throws IOException {
        Path f = dir.resolve("nasdaq-asked.txt");
        return Files.exists(f) ? Optional.of(Instant.parse(Files.readString(f).strip())) : Optional.empty();
    }

    void asked(Instant t) throws IOException { write("nasdaq-asked.txt", List.of(t.toString())); }

    void report(LocalDate day, String text) throws IOException {
        write("report-" + day + ".txt", List.of(text));
        write("report.txt", List.of(text));
    }

    /** All or nothing. */
    private void write(String name, List<String> lines) throws IOException {
        Path f = dir.resolve(name), tmp = dir.resolve(name + ".tmp");
        Files.createDirectories(f.getParent());
        Files.write(tmp, lines);
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
