package nz.co.ksktech.prices;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Step 6 of the plan: type and exchange on the exact day, for the stocks scripts/past.sh asks for (wanted/stocks.csv), the list of delisted stocks,
 * and share counts from company filings at the SEC (free, no key).
 */
final class Details {

    /** More than this wasn't planned: stop and talk. */
    static final int TOO_MANY = 10_000;

    private final Store store;
    private final Download download;
    private final Massive sec;
    private final Gate pace;

    Details(Store store, Download download, Massive sec, Gate pace) {
        this.store = store;
        this.download = download;
        this.sec = sec;
        this.pace = pace;
    }

    boolean run() throws IOException, InterruptedException {
        Path wanted = store.root.resolve("wanted").resolve("stocks.csv");
        if (!Files.exists(wanted)) {
            Log.say("Nothing is asked for yet. Run scripts/past.sh check first.");
            return false;
        }
        List<Job> jobs = new ArrayList<>();
        jobs.add(Job.delisted(store));
        List<String[]> lines = new ArrayList<>();
        for (String line : Files.readAllLines(wanted)) {
            if (line.isBlank()) continue;
            String[] f = line.split(",", 2);
            if (f.length != 2 || !f[0].matches("\\d{4}-\\d\\d-\\d\\d") || f[1].isBlank()) throw new IllegalStateException("a line in wanted/stocks.csv isn't \"date,stock\"");
            lines.add(f);
            jobs.add(Job.details(store, LocalDate.parse(f[0]), f[1]));
        }
        long todo = jobs.stream().filter(j -> !Files.exists(j.file())).count();
        if (todo > TOO_MANY) {
            Log.say("STOP: " + todo + " questions, more than " + TOO_MANY + ". Talk about it first.");
            return false;
        }
        if (!download.extra("details", jobs, download.massive(), download.gate())) return false;

        // The newest day each company is needed for: an older answer may not have the filings up to then.
        Map<String, LocalDate> companies = new TreeMap<>();
        for (String[] f : lines) {
            LocalDate day = LocalDate.parse(f[0]);
            JsonNode r = Store.load(store.details(day, f[1])).getFirst().path("results");
            String cik = r.path("cik").asText("");
            if (cik.matches("\\d{10}") && !Candidates.NOT_SHARES.contains(r.path("type").asText())) companies.merge(cik, day, (a, b) -> a.isAfter(b) ? a : b);
        }
        for (var e : companies.entrySet()) {
            Path f = store.sec(e.getKey());
            if (Files.exists(f) && !Market.dayOf(Files.getLastModifiedTime(f).toMillis()).isAfter(e.getValue())) Files.delete(f);
        }
        return download.extra("share counts from the SEC", companies.keySet().stream().map(c -> Job.filings(store, c)).toList(), sec, pace);
    }
}
