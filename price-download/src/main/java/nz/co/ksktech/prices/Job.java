package nz.co.ksktech.prices;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One question to Massive, where its answer goes, and what a good answer looks like. {@code oldest}: the oldest day it asks for. {@code keepsQuestion}: each saved page also says what was asked for it
 * ({@link #ASKED}), so whoever reads the file can see that no page is missing.
 */
record Job(String name, LocalDate oldest, Path file, String address, Check check, boolean mayBeMissing, boolean keepsQuestion) {

    static final String ASKED = "asked";

    Job(String name, LocalDate oldest, Path file, String address, Check check, boolean mayBeMissing) {
        this(name, oldest, file, address, check, mayBeMissing, false);
    }

    Job(String name, LocalDate oldest, Path file, String address, Check check) {
        this(name, oldest, file, address, check, false);
    }

    /** Looks at all pages together. Returns what is wrong, or null. */
    interface Check {
        String problem(List<JsonNode> pages);
    }

    static final int LEAST_STOCKS_A_DAY = 1_000, LEAST_DIVIDENDS = 100;

    static Job grouped(Store s, LocalDate day) {
        return new Job("all stocks on " + day, day, s.grouped(day), "/v2/aggs/grouped/locale/us/market/stocks/" + day + "?adjusted=false", pages -> {
            String p = prices(pages);
            if (p != null) return p;
            int n = 0;
            long from = Market.ms(day.minusDays(1), LocalTime.of(21, 0)), to = Market.ms(day.plusDays(1), LocalTime.MIDNIGHT);
            for (JsonNode page : pages) {
                for (JsonNode r : page.path("results")) {
                    n++;
                    if (r.path("T").asText().isEmpty() || !(r.path("h").asDouble() > 0) || !(r.path("c").asDouble() > 0) || !r.path("v").isNumber()) return "a stock without a name or price";
                    long t = r.path("t").asLong();
                    if (t < from || t > to) return "prices of another day (" + Market.dayOf(t) + ")";
                }
            }
            return n < LEAST_STOCKS_A_DAY ? "only " + n + " stocks on a trading day" : null;
        });
    }

    static Job splits(Store s, YearMonth m) {
        return new Job("share splits in " + m, m.atDay(1), s.splits(m), "/stocks/v1/splits?execution_date.gte=" + m.atDay(1) + "&execution_date.lte=" + m.atEndOfMonth()
                + "&limit=5000&sort=execution_date.asc", pages -> {
            String p = answers(pages);
            if (p != null) return p;
            for (JsonNode page : pages) {
                for (JsonNode r : page.path("results")) {
                    if (r.path("ticker").asText().isEmpty() || !(r.path("split_from").asDouble() > 0) || !(r.path("split_to").asDouble() > 0)) return "a split without its numbers";
                    if (!r.path("execution_date").asText().startsWith(m.toString())) return "a split of another month";
                }
            }
            return null;
        });
    }

    /**
     * What all stocks and funds paid, by the first day without the dividend. For the dips test. Every page must be the answer to the address the page before it named. Amounts are looked at by the reader
     *, so that an odd one doesn't keep the rest from being saved.
     */
    static Job dividends(Store s, YearMonth m) {
        String address = "/stocks/v1/dividends?ex_dividend_date.gte=" + m.atDay(1) + "&ex_dividend_date.lte=" + m.atEndOfMonth() + "&limit=5000&sort=ex_dividend_date.asc";
        return new Job("dividends in " + m, m.atDay(1), s.dividends(m), address, pages -> {
            String p = answers(pages);
            if (p != null) return p;
            String next = address;
            int n = 0;
            for (JsonNode page : pages) {
                if (next.isEmpty() || !next.equals(page.path(ASKED).asText())) return "a page is missing, twice or in the wrong place";
                next = page.path("next_url").asText("");
                for (JsonNode r : page.path("results")) {
                    if (!r.path("ex_dividend_date").asText().startsWith(m + "-")) return "a dividend of another month";
                    n++;
                }
            }
            if (!next.isEmpty()) return "the last pages are missing";
            return n < LEAST_DIVIDENDS ? "only " + n + " dividends in a month" : null;
        }, false, true);
    }

    /** As of the month's first trading day: companies that vanish later in the month are still in it. */
    static Job tickers(Store s, YearMonth m) {
        LocalDate day = Market.days(m).getFirst();
        return new Job("list of stocks on " + day, day, s.tickers(m), "/v3/reference/tickers?market=stocks&active=true&date=" + day + "&limit=1000&sort=ticker&order=asc", pages -> {
            String p = answers(pages);
            if (p != null) return p;
            Set<String> seen = new HashSet<>();
            for (JsonNode page : pages) for (JsonNode r : page.path("results")) seen.add(r.path("ticker").asText());
            return seen.size() < LEAST_STOCKS_A_DAY ? "only " + seen.size() + " stocks in the list" : null;
        });
    }

    /** With exact times, never a date alone: since December 2026 a date starts at 21:00 the evening before. {@code days}: when it certainly traded. */
    static Job minutes(Store s, YearMonth m, String ticker, Set<LocalDate> days) {
        long from = Market.ms(m.atDay(1), Market.FROM), to = Market.ms(m.atEndOfMonth(), Market.TO) - 1;
        String t = URLEncoder.encode(ticker, StandardCharsets.UTF_8).replace("+", "%20");
        return new Job("minutes of " + ticker + " in " + m, m.atDay(1), s.minutes(m, ticker),
                "/v2/aggs/ticker/" + t + "/range/1/minute/" + from + "/" + to + "?adjusted=false&sort=asc&limit=50000", pages -> {
            String p = prices(pages);
            if (p != null) return p;
            Set<LocalDate> missing = new java.util.TreeSet<>(days);
            long last = Long.MIN_VALUE;
            for (JsonNode page : pages) {
                if (!ticker.equals(page.path("ticker").asText())) return "prices of another stock";
                for (JsonNode r : page.path("results")) {
                    long at = r.path("t").asLong();
                    if (at < from || at > to) return "a minute outside the month";
                    if (at <= last) return "minutes out of order or twice";
                    if (!(r.path("l").asDouble() > 0) || !(r.path("c").asDouble() > 0) || !r.path("v").isNumber()) return "a minute without a price";
                    last = at;
                    missing.remove(Market.dayOf(at));
                }
            }
            return missing.isEmpty() ? null : "no minutes on " + missing.iterator().next() + ", although it traded that day";
        });
    }

    /** All stocks that no longer trade, with their last day. One list, about 30 pages. */
    static Job delisted(Store s) {
        return new Job("list of delisted stocks", LocalDate.MAX, s.delisted(), "/v3/reference/tickers?market=stocks&active=false&limit=1000&sort=ticker&order=asc", pages -> {
            String p = answers(pages);
            if (p != null) return p;
            int n = 0;
            for (JsonNode page : pages) n += page.path("results").size();
            return n < LEAST_STOCKS_A_DAY ? "only " + n + " stocks in the list" : null;
        });
    }

    /** What a stock was on exactly that day. If Massive knows nothing, that is an answer too. */
    static Job details(Store s, LocalDate day, String ticker) {
        String t = URLEncoder.encode(ticker, StandardCharsets.UTF_8).replace("+", "%20");
        return new Job("details of " + ticker + " on " + day, day, s.details(day, ticker), "/v3/reference/tickers/" + t + "?date=" + day, pages -> {
            String p = answers(pages);
            if (p != null) return p;
            return ticker.equals(pages.getFirst().path("results").path("ticker").asText()) ? null : "details of another stock";
        }, true);
    }

    /** The number of shares in a company's filings, each with the day it was published. Many foreign companies have none in this form. */
    static Job filings(Store s, String cik) {
        return new Job("share counts of company " + cik, LocalDate.MAX, s.sec(cik), "/api/xbrl/companyconcept/CIK" + cik + "/dei/EntityCommonStockSharesOutstanding.json", pages -> {
            JsonNode n = pages.getFirst();
            if (n.path("cik").asLong(-1) != Long.parseLong(cik)) return "another company";
            if (!n.path("units").isObject()) return "no numbers of shares";
            for (JsonNode r : n.path("units").path("shares")) {
                if (!r.path("filed").asText().matches("\\d{4}-\\d\\d-\\d\\d") || !r.path("end").asText().matches("\\d{4}-\\d\\d-\\d\\d") || !r.path("val").isNumber()) return "a filing without its day";
            }
            return null;
        }, true);
    }

    private static String prices(List<JsonNode> pages) {
        for (JsonNode p : pages) {
            if (!p.path("adjusted").isBoolean() || p.path("adjusted").asBoolean()) return "the prices are changed for later splits";
            if (!p.path("resultsCount").isInt() || p.path("resultsCount").asInt() != p.path("results").size()) return "the count doesn't match the prices";
        }
        return answers(pages);
    }

    private static String answers(List<JsonNode> pages) {
        for (JsonNode p : pages) {
            String status = p.path("status").asText();
            if (!status.equals("OK") && !status.equals("DELAYED")) return "status " + status;
            if (p.has("results") && !p.path("results").isContainerNode() && !p.path("results").isNull()) return "no list of results";
        }
        return null;
    }
}
