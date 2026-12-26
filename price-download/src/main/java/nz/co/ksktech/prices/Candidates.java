package nz.co.ksktech.prices;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Which stocks could pass the bot's rules on some day of a month (docs/SMALLCAP-HISTORY-TEST.md). It only decides what is downloaded, so it keeps
 * whatever it can't be sure about.
 */
final class Candidates {

    static final double RISE = 1.10;
    static final double VOLUME = 500_000;
    /** The month also downloaded without the 10% shortcut. */
    static final YearMonth CHECK_MONTH = YearMonth.of(2026, 11);
    /** Funds, notes, warrants and the like: never ordinary shares. Any other type, and an unknown one, is kept. */
    static final Set<String> NOT_SHARES = Set.of("ETF", "ETN", "ETV", "ETS", "WARRANT", "RIGHT", "UNIT", "PFD", "FUND", "SP", "INDEX", "BOND",
            "BASKET", "LT", "AGEN", "EQLK", "ADRW", "ADRP", "ADRR");

    /** {@code risers}: per month, each stock with the days it could pass. {@code busy}: the same for the check month without the 10%. */
    record Found(Map<YearMonth, TreeMap<String, Set<LocalDate>>> risers, TreeMap<String, Set<LocalDate>> busy) {
        int stocks() {
            return risers.values().stream().mapToInt(Map::size).sum() + busy.size();
        }
    }

    private record Close(LocalDate day, double price) {
    }

    private record Split(LocalDate day, double from, double to) {
    }

    private Candidates() {
    }

    static Found find(Store store, List<YearMonth> months) throws IOException {
        Map<YearMonth, TreeMap<String, Set<LocalDate>>> risers = new TreeMap<>();
        TreeMap<String, Set<LocalDate>> busy = new TreeMap<>();
        if (months.isEmpty()) return new Found(risers, busy);
        Map<String, List<Split>> splits = new HashMap<>();
        for (YearMonth m : months) {
            for (JsonNode page : Store.load(store.splits(m))) {
                for (JsonNode r : page.path("results")) {
                    splits.computeIfAbsent(r.path("ticker").asText(), k -> new ArrayList<>()).add(new Split(LocalDate.parse(r.path("execution_date").asText()),
                            r.path("split_from").asDouble(), r.path("split_to").asDouble()));
                }
            }
        }
        Map<String, Close> closes = new HashMap<>();
        LocalDate before = Market.dayBefore(months.getFirst().atDay(1));
        for (JsonNode page : Store.load(store.grouped(before))) {
            for (JsonNode r : page.path("results")) closes.put(r.path("T").asText(), new Close(before, r.path("c").asDouble()));
        }
        for (YearMonth m : months) {
            Set<String> notShares = notShares(store, m);
            TreeMap<String, Set<LocalDate>> up = new TreeMap<>();
            for (LocalDate day : Market.days(m)) {
                for (JsonNode page : Store.load(store.grouped(day))) {
                    for (JsonNode r : page.path("results")) {
                        String t = r.path("T").asText();
                        Close c = closes.put(t, new Close(day, r.path("c").asDouble()));
                        if (r.path("v").asDouble() < VOLUME || notShares.contains(t)) continue;
                        if (m.equals(CHECK_MONTH)) busy.computeIfAbsent(t, k -> new TreeSet<>()).add(day);
                        if (c == null || r.path("h").asDouble() >= RISE * converted(c, day, splits.getOrDefault(t, List.of())) - 1e-9) {
                            up.computeIfAbsent(t, k -> new TreeSet<>()).add(day);
                        }
                    }
                }
            }
            risers.put(m, up);
        }
        if (risers.containsKey(CHECK_MONTH)) busy.keySet().removeAll(risers.get(CHECK_MONTH).keySet());
        // One file per stock and month: a stock in both lists must have minutes on all its busy days.
        return new Found(risers, busy);
    }

    /** The last close, in today's shares: after 10 old shares became 1, a close of 0.50 counts as 5.00. */
    private static double converted(Close c, LocalDate day, List<Split> splits) {
        double p = c.price();
        for (Split s : splits) if (s.day().isAfter(c.day()) && !s.day().isAfter(day)) p = p * s.from() / s.to();
        return p;
    }

    private static Set<String> notShares(Store store, YearMonth m) throws IOException {
        Set<String> out = new java.util.HashSet<>();
        for (JsonNode page : Store.load(store.tickers(m))) {
            for (JsonNode r : page.path("results")) if (NOT_SHARES.contains(r.path("type").asText())) out.add(r.path("ticker").asText());
        }
        return out;
    }

    static List<Job> jobs(Store s, Found f) {
        List<Job> out = new ArrayList<>();
        f.risers().forEach((m, stocks) -> stocks.forEach((t, days) -> out.add(Job.minutes(s, m, t, days))));
        f.busy().forEach((t, days) -> out.add(Job.minutes(s, CHECK_MONTH, t, days)));
        return out;
    }

    static long missing(List<Job> jobs) {
        return jobs.stream().filter(j -> !Files.exists(j.file())).count();
    }
}
