package nz.co.ksktech.cryptoforward;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the rule "too few coins at the best price: wait for the next quote" did. It only reads a finished piece of journal and the saved order
 * books. Nothing here goes back into the simulation.
 */
public final class SmallOffers {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * One order that met at least one offer that was too small. atOnce: the average price of taking several levels of the first such book,
     * null when the saved levels hold too few coins. later: the best price at which the order was filled, without the stress. effect: what
     * waiting cost compared with taking it at once; below 0 it saved money. Fees are left out.
     */
    public record Order(String book, String coin, LocalDate day, String side, int rejections, Instant first, double needed, double offered, double best, Double atOnce, String outcome, Long waited, Double later, Double effect) {}

    /** The same order in the plain and the stressed account. Different quotes: then the difference isn't only costs. */
    public record Pair(String market, String coin, LocalDate day, String side, int share, String plain, String stressed, boolean same) {}

    private SmallOffers() {}

    public static List<Order> orders(List<Event> all, Path raw) throws IOException {
        Map<String, Event> byId = new HashMap<>();
        all.forEach(e -> byId.put(e.id(), e));
        Map<String, List<Event>> skips = new LinkedHashMap<>();
        for (Event e : all) if (e.type().equals("SKIP")) skips.computeIfAbsent(e.text("book") + "|" + e.text("coin") + "|" + e.text("day"), k -> new ArrayList<>()).add(e);
        List<Order> out = new ArrayList<>();
        for (var x : skips.entrySet()) {
            Event s = x.getValue().getFirst(), quote = byId.get(s.text("source")), fill = byId.get("FILL|" + x.getKey()), miss = byId.get("MISS|" + x.getKey());
            boolean buy = s.text("side").equals("BUY");
            String price = buy ? "ask" : "bid";
            Instant first = Instant.parse(quote.text("answered"));
            Double atOnce = atOnce(raw.resolve(quote.text("raw")), buy, s.number("needed")), later = null, effect = null;
            if (fill != null) {
                later = byId.get(fill.text("source")).number(price);
                if (atOnce != null) effect = s.number("needed") * (buy ? later - atOnce : atOnce - later);
            }
            out.add(new Order(s.text("book"), s.text("coin"), s.day(), s.text("side"), x.getValue().size(), first, s.number("needed"), s.number("offered"), quote.number(price), atOnce,
                    fill != null ? "filled later" : miss != null ? "missed" : "still waiting", fill == null ? null : Duration.between(first, Instant.parse(fill.text("time"))).toSeconds(), later, effect));
        }
        return out;
    }

    /** Average price of the needed coins through the levels of a saved book, best first. Null when they aren't enough. */
    static Double atOnce(Path file, boolean buy, double needed) throws IOException {
        JsonNode book = JSON.readTree(Files.readAllBytes(file));
        if (book.has("result")) for (var e : book.get("result").properties()) if (!e.getKey().equals("last")) { book = e.getValue(); break; }
        double left = needed, paid = 0;
        for (JsonNode level : book.path(buy ? "asks" : "bids")) {
            double coins = Math.min(left, Double.parseDouble(level.get(1).asText()));
            paid += coins * Double.parseDouble(level.get(0).asText());
            left -= coins;
            if (left <= 1e-12) return paid / needed;
        }
        return null;
    }

    public static List<Pair> pairs(List<Event> all) {
        Map<String, Event> fills = new LinkedHashMap<>();
        for (Event e : all) if (e.type().equals("FILL")) fills.put(e.id(), e);
        List<Pair> out = new ArrayList<>();
        for (Event e : fills.values()) {
            String[] b = e.text("book").split("\\.");
            Event s = b[1].equals("QUOTE") ? fills.get(e.id().replace(".QUOTE.", ".QUOTE_STRESS.")) : null;
            if (s != null && s.text("side").equals(e.text("side"))) out.add(new Pair(b[0], e.text("coin"), e.day(), e.text("side"), Integer.parseInt(b[2].substring(3)), e.text("source"), s.text("source"), e.text("source").equals(s.text("source"))));
        }
        return out;
    }

    public static void write(List<Event> all, Path raw, Path out) throws IOException {
        Files.createDirectories(out);
        List<Order> orders = orders(all, raw);
        List<Pair> pairs = pairs(all);
        List<String> csv = new ArrayList<>(List.of("book,coin,day,side,rejections,first_rejection,needed,offered,best_price_then,average_price_at_once,outcome,waited_seconds,price_later,cost_of_waiting"));
        for (Order o : orders) csv.add(String.join(",", o.book(), o.coin(), o.day().toString(), o.side(), "" + o.rejections(), o.first().toString(), "" + o.needed(), "" + o.offered(), "" + o.best(), o.atOnce() == null ? "too few saved levels" : "" + o.atOnce(),
                o.outcome(), text(o.waited()), text(o.later()), text(o.effect())));
        Files.write(out.resolve("small-offers.csv"), csv);
        List<String> two = new ArrayList<>(List.of("market,coin,day,side,share,quote_plain,quote_stressed,same_quote"));
        for (Pair p : pairs) two.add(String.join(",", p.market(), p.coin(), p.day().toString(), p.side(), "" + p.share(), p.plain(), p.stressed(), "" + p.same()));
        Files.write(out.resolve("plain-and-stressed.csv"), two);
        List<String> md = new ArrayList<>(List.of("# Offers that were too small", "", "The rule: when the best price offers fewer coins than the order needs, the quote is skipped and the next one is read 30 seconds later. This page shows what that did. It is made after the run and changes nothing.", "",
                "| Account | Orders | Met a small offer | Rejected quotes | Filled later | Missed | Still waiting | Longest wait (s) | Compared | Waiting cost, in all |", "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|"));
        Ledger ledger = new Ledger(Audit.venues(all), Audit.models(all));
        for (Book b : ledger.books.values()) {
            if (!b.model.quotes) continue;
            long n = all.stream().filter(e -> e.type().equals("DECISION") && e.yes("order") && e.text("book").equals(b.id)).count();
            List<Order> mine = orders.stream().filter(o -> o.book().equals(b.id)).toList(), compared = mine.stream().filter(o -> o.effect() != null).toList();
            md.add(String.format("| %s | %d | %d | %d | %d | %d | %d | %s | %d | %s |", b.id, n, mine.size(), mine.stream().mapToInt(Order::rejections).sum(), count(mine, "filled later"), count(mine, "missed"), count(mine, "still waiting"),
                    mine.stream().filter(o -> o.waited() != null).mapToLong(Order::waited).max().stream().mapToObj(Long::toString).findFirst().orElse("-"),
                    compared.size(), compared.isEmpty() ? "-" : String.format("%+.4f %s", compared.stream().mapToDouble(Order::effect).sum(), b.venue.money)));
        }
        md.addAll(List.of("", "**Waiting cost:** the price at which the order was filled later, against the average price of taking several levels of the first book at once. Above 0: waiting was dearer. Below 0: waiting saved money, so the simulation looks better than an order sent at once. Fees are left out. "
                + "Missed orders and books with too few saved levels can't be compared and are not in it.", "", String.format("**Plain and stressed accounts:** %d of %d orders filled in both used different quotes. For those, the difference between the two isn't only costs.", pairs.stream().filter(p -> !p.same()).count(), pairs.size())));
        Files.write(out.resolve("SMALL-OFFERS.md"), md);
    }

    private static long count(List<Order> o, String outcome) { return o.stream().filter(x -> x.outcome().equals(outcome)).count(); }

    private static String text(Object o) { return o == null ? "" : o.toString(); }
}
