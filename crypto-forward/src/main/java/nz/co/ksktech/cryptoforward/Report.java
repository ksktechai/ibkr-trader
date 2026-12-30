package nz.co.ksktech.cryptoforward;

import nz.co.ksktech.crypto.Registered;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Tables from a journal. It only reads: no figure here goes back into the simulation. */
public final class Report {

    private static final Map<String, List<String>> TABLES = new LinkedHashMap<>();
    static {
        TABLES.put("CLOSE", List.of("venue", "coin", "day", "close", "trades", "missing", "reason", "raw"));
        TABLES.put("DECISION", List.of("book", "coin", "day", "action", "holds", "close", "highest20", "lowest10", "missing", "account", "target", "late"));
        TABLES.put("BAR", List.of("venue", "coin", "day", "time", "open", "trades", "none", "reason", "raw"));
        TABLES.put("LIMITS", List.of("venue", "coin", "day", "step", "minCoins", "minValue", "fee", "feeSource", "raw"));
        TABLES.put("QUOTE", List.of("venue", "coin", "day", "valid", "reason", "bid", "bidSize", "ask", "askSize", "asked", "answered", "serverTime", "newest", "raw"));
        TABLES.put("FILL", List.of("book", "coin", "day", "side", "time", "delaySeconds", "reference", "paid", "coins", "value", "fee", "spread", "cash", "source"));
        TABLES.put("MISS", List.of("book", "coin", "day", "side", "reason"));
        TABLES.put("SKIP", List.of("book", "coin", "day", "side", "reason", "offered", "needed", "source"));
        TABLES.put("DAY", List.of("book", "day", "equity", "cash", "btc", "eth", "btcValue", "ethValue", "shareInCoins", "oldPriceUsed"));
        TABLES.put("ALERT", List.of("text"));
        TABLES.put("LATE_START", List.of("venue", "coin", "day", "kind", "until"));
        TABLES.put("FAILING", List.of("feed", "since", "error"));
        TABLES.put("FAILING_OVER", List.of("feed", "since", "why"));
    }

    /** One account up to the last day it has finished: money, orders and trades of a day that still runs are left out. gross - fees - spread = net, for finished round trips. */
    public record Line(Book book, int finished, LocalDate through, int trips, int fills, int missed, double equity, double fall, double averageShare, double largestShare, double gross, double fees, double spread, double net,
                       double allFees, double allSpread, double btc, double eth, double both, double matched) {}

    private Report() {}

    public static List<Line> lines(List<Event> all) {
        Ledger ledger = new Ledger(Audit.venues(all), Audit.models(all));
        all.forEach(ledger::apply);
        Map<String, List<Event>> days = new TreeMap<>(), fills = new TreeMap<>(), misses = new TreeMap<>();
        for (Event e : all) {
            Map<String, List<Event>> m = switch (e.type()) { case "DAY" -> days; case "FILL" -> fills; case "MISS" -> misses; default -> null; };
            if (m != null) m.computeIfAbsent(e.text("book"), k -> new ArrayList<>()).add(e);
        }
        List<Line> out = new ArrayList<>();
        for (Book b : ledger.books.values()) {
            List<Event> d = days.getOrDefault(b.id, List.of());
            if (d.isEmpty()) continue;
            LocalDate through = d.getLast().day();
            List<Event> f = fills.getOrDefault(b.id, List.of()).stream().filter(e -> !e.day().isAfter(through)).toList();
            int missed = (int) misses.getOrDefault(b.id, List.of()).stream().filter(e -> !e.day().isAfter(through)).count();
            double top = Registered.CAPITAL, fall = 0, sum = 0, most = 0, w0 = 0, w1 = 0;
            for (Event e : d) {
                top = Math.max(top, e.number("equity"));
                fall = Math.max(fall, 1 - e.number("equity") / top);
                sum += e.number("shareInCoins");
                most = Math.max(most, e.number("shareInCoins"));
                w0 += e.number("btcValue") / e.number("equity");
                w1 += e.number("ethValue") / e.number("equity");
            }
            LocalDate before = ledger.start.minusDays(1), last = through;
            double btc = ledger.knownOrNaN(b.venue, 0, last) / ledger.knownOrNaN(b.venue, 0, before), eth = ledger.knownOrNaN(b.venue, 1, last) / ledger.knownOrNaN(b.venue, 1, before);
            double matched = Registered.CAPITAL;
            for (Event e : d) {
                double r0 = ledger.knownOrNaN(b.venue, 0, e.day()) / ledger.knownOrNaN(b.venue, 0, e.day().minusDays(1)) - 1, r1 = ledger.knownOrNaN(b.venue, 1, e.day()) / ledger.knownOrNaN(b.venue, 1, e.day().minusDays(1)) - 1;
                matched *= 1 + w0 / d.size() * r0 + w1 / d.size() * r1;
            }
            List<Event> sold = f.stream().filter(e -> e.text("side").equals("SELL")).toList();
            double cash = Registered.CAPITAL * (1 - b.share), in = Registered.CAPITAL * b.share;
            out.add(new Line(b, d.size(), through, sold.size(), f.size(), missed, d.getLast().number("equity"), fall, sum / d.size(), most,
                    sum(sold, "gross"), sum(sold, "tripFees"), sum(sold, "tripSpread"), sum(sold, "net"), sum(f, "fee"), sum(f, "spread"),
                    cash + in * btc, cash + in * eth, cash + in * (btc + eth) / 2, matched));
        }
        return out;
    }

    private static double sum(List<Event> e, String k) { return e.stream().mapToDouble(x -> x.number(k)).sum(); }

    public static void write(List<Event> all, Path out) throws IOException {
        Files.createDirectories(out);
        for (var t : TABLES.entrySet()) {
            List<String> csv = new ArrayList<>(List.of("recorded," + String.join(",", t.getValue())));
            for (Event e : all) if (e.type().equals(t.getKey())) {
                StringBuilder l = new StringBuilder(e.recorded());
                for (String k : t.getValue()) l.append(',').append(cell(e.data().get(k)));
                csv.add(l.toString());
            }
            Files.write(out.resolve(t.getKey().toLowerCase() + ".csv"), csv);
        }
        List<Line> lines = lines(all);
        Map<String, LocalDate> through = new TreeMap<>();
        for (Line l : lines) through.put(l.book().id, l.through());
        List<String> trips = new ArrayList<>(List.of("book,coin,bought_on,sold_on,gross,fees,spread,net"));
        for (Event e : all) if (e.type().equals("FILL") && e.text("side").equals("SELL") && through.containsKey(e.text("book")) && !e.day().isAfter(through.get(e.text("book"))))
            trips.add(String.join(",", e.text("book"), e.text("coin"), e.text("boughtOn"), e.text("day"), e.text("gross"), e.text("tripFees"), e.text("tripSpread"), e.text("net")));
        Files.write(out.resolve("round-trips.csv"), trips);
        List<String> csv = new ArrayList<>(List.of("book,money,finished_days,last_finished_day,round_trips,fills,missed,equity,net_return,worst_fall,average_share,largest_share,closed_gross,closed_fees,closed_spread,closed_net,all_fees,all_spread,hold_btc_no_costs,hold_eth_no_costs,hold_both_no_costs,matched_calculated_after_the_run"));
        List<String> md = new ArrayList<>(List.of("# C2 forward simulator", "", "**Simulation. No order was sent anywhere.** It began on " + all.getFirst().text("day") + ". Every figure stops at the last finished day of its account. A day that still runs is only in the tables of single events.", ""));
        for (var v : Audit.venues(all)) for (var m : Audit.models(all)) {
            md.addAll(List.of("## " + v + ", " + title(m) + " (" + v.money + ")", "", "| Account | Finished days | Through | Worth | Return | Worst fall | Finished trades | Missed orders | Fees | Price gap | Holding both coins, no costs | Matched holding* |", "|---|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|"));
            for (Line l : lines) {
                if (l.book().venue != v || l.book().model != m) continue;
                md.add(String.format("| %s%s | %d | %s | %.2f | %+.2f%% | %.2f%% | %d | %d | %.2f | %.2f | %.2f | %.2f |", Settings.shareName(l.book().share), l.book().share == Registered.JUDGED_SHARE ? " (primary)" : "", l.finished(), l.through(), l.equity(), l.equity() / 10 - 100, 100 * l.fall(),
                        l.trips(), l.missed(), l.allFees(), l.allSpread(), l.both(), l.matched()));
                csv.add(String.format("%s,%s,%d,%s,%d,%d,%d,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.4f,%.4f,%.4f,%.4f", l.book().id, v.money, l.finished(), l.through(), l.trips(), l.fills(), l.missed(), l.equity(), l.equity() / Registered.CAPITAL - 1, l.fall(), l.averageShare(), l.largestShare(),
                        l.gross(), l.fees(), l.spread(), l.net(), l.allFees(), l.allSpread(), l.btc(), l.eth(), l.both(), l.matched()));
            }
            md.add("");
        }
        md.addAll(List.of("The accounts with past costs repeat the study: sales are booked before purchases, so a purchase can use money of a sale at a later hour. The quote accounts never do.", "", "*The matched holding uses each account's own average share in coins. It is calculated after the run: nobody could have known it. The holdings pay no costs, which makes them harder to beat. NaN: a coin had no price at the start, so nothing can be compared.", "",
                "C2-15 is the primary test. The larger shares are comparisons and are never promoted because of their results. A few months can't prove or disprove the strategy."));
        Files.write(out.resolve("summary.csv"), csv);
        Files.write(out.resolve("REPORT.md"), md);
    }

    static String title(Settings.Model m) {
        return switch (m) { case PAST -> "past costs"; case PAST_DOUBLED -> "past costs, doubled"; case QUOTE -> "quotes"; case QUOTE_STRESS -> "quotes, stress"; };
    }

    private static String cell(Object o) {
        String s = o == null ? "" : o.toString();
        return s.matches(".*[,\"\n].*") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }
}
