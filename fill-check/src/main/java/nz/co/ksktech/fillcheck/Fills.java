package nz.co.ksktech.fillcheck;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The small-cap trades of the bot's journal, each with the broker's own executions. The journal says what was traded and the result; when it was executed only the broker knows. */
final class Fills {

    /** One execution as the broker recorded it, to the second. */
    record Execution(String id, int order, String symbol, int contract, boolean buy, long shares, BigDecimal price, Instant at) { }

    enum Kind { ENTRY, STOP, TARGET, OTHER_SALE }

    /** All executions of one order in one second at one price: they are checked together. */
    record Part(Kind kind, Execution first, long shares) {
        String key() { return first.symbol() + " " + first.order() + " " + first.at() + " " + first.price().toPlainString() + " " + shares; }
    }

    /** @param result null: still open, or a result is missing. @param parts only executions that carry an order number of this trade. @param open why the broker's records and the journal can't be matched; empty: every order agrees in number, side, stock, shares and average price */
    record Trade(String symbol, Instant sent, long bought, long sold, BigDecimal result, List<Part> parts, List<String> open) {
        boolean matched() { return open.isEmpty(); }
    }

    private record Line(Instant at, String type, String symbol, Long shares, BigDecimal price, BigDecimal pnl, String detail) {
        /** The broker's order number, or -1. */
        int order() {
            Matcher m = detail == null ? null : ORDER.matcher(detail);
            return m != null && m.find() ? Integer.parseInt(m.group(2)) : -1;
        }

        boolean booked() { return (type.equals("ENTRY_FILLED") || type.equals("EXITED")) && shares != null && shares > 0; }
    }

    /** One journal order with all its lines, and the stretch of time its executions can lie in. */
    private record Order(List<Line> lines, Instant from, Instant until) {
        boolean covers(Execution e) { return !e.at().isBefore(from) && e.at().isBefore(until); }

        boolean names(int order) { return lines.stream().anyMatch(l -> l.booked() && l.order() == order); }
    }

    private static final Pattern ORDER = Pattern.compile("^(?:([A-Za-z_-]+) )?order (\\d+)");

    private Fills() { }

    static List<Trade> trades(List<String> journal, List<Execution> executions) {
        List<Line> lines = journal.stream().filter(l -> !l.isBlank()).map(Fills::line).filter(l -> l.symbol() != null).sorted(Comparator.comparing(Line::at)).toList();
        Map<String, List<List<Line>>> orders = new LinkedHashMap<>();
        for (Line l : lines) {
            List<List<Line>> of = orders.computeIfAbsent(l.symbol(), k -> new ArrayList<>());
            if (l.type().equals("ENTRY_SUBMITTED")) of.add(new ArrayList<>());
            if (!of.isEmpty()) of.getLast().add(l);
        }
        List<Trade> out = new ArrayList<>();
        for (var e : orders.entrySet()) {
            List<Order> of = new ArrayList<>();
            // The journal's line is written just before the order goes out, and the broker's time is a whole second: so the stretches of two orders can overlap a little.
            for (int i = 0; i < e.getValue().size(); i++) of.add(new Order(e.getValue().get(i), e.getValue().get(i).getFirst().at().minusSeconds(1), i + 1 < e.getValue().size() ? e.getValue().get(i + 1).getFirst().at() : Instant.MAX));
            List<Execution> done = executions.stream().filter(x -> x.symbol().equals(e.getKey())).sorted(Comparator.comparing(Execution::at)).toList();
            for (Order o : of) {
                Line sent = o.lines().getFirst();
                if (shares(o.lines(), "ENTRY_FILLED") > 0 && sent.detail() != null && sent.detail().contains("SMALLCAP ")) out.add(trade(o, of, done));
            }
        }
        out.sort(Comparator.comparing(Trade::sent));
        return out;
    }

    /** Matches order by order. Nothing is matched by force: what doesn't agree is said, and the booked result stays as it is. */
    private static Trade trade(Order o, List<Order> all, List<Execution> done) {
        Line sent = o.lines().getFirst();
        List<String> open = new ArrayList<>();
        Map<Integer, List<Line>> booked = new LinkedHashMap<>();
        for (Line l : o.lines()) if (l.booked()) {
            if (l.order() < 0) open.add("a line of the journal has no order number");
            else booked.computeIfAbsent(l.order(), k -> new ArrayList<>()).add(l);
            if (l.detail() != null && l.detail().contains("price not certain")) open.add("a price isn't certain in the journal itself");
        }
        List<Execution> mine = new ArrayList<>();
        for (Execution x : done) if (o.covers(x)) {
            List<Order> others = all.stream().filter(y -> y != o && y.covers(x) && y.names(x.order())).toList();
            if (o.names(x.order()) && !others.isEmpty()) open.add("an execution of order " + x.order() + " could belong to two orders of the journal");
            else if (o.names(x.order())) mine.add(x);
            else if (others.isEmpty()) open.add("order " + x.order() + " is in the broker's records but not in the journal");
        }
        if (mine.stream().map(Execution::contract).distinct().count() > 1) open.add("the broker's records name more than one contract");
        booked.forEach((number, lines) -> {
            List<Execution> x = mine.stream().filter(y -> y.order() == number).toList();
            boolean buy = lines.getFirst().type().equals("ENTRY_FILLED");
            long here = lines.stream().mapToLong(Line::shares).sum(), there = x.stream().mapToLong(Execution::shares).sum();
            if (lines.stream().anyMatch(l -> l.type().equals("ENTRY_FILLED") != buy)) open.add("order " + number + " is a purchase and a sale in the journal");
            else if (x.isEmpty()) open.add("order " + number + " is in the journal but not in the broker's records");
            else if (x.stream().anyMatch(y -> y.buy() != buy)) open.add("order " + number + " isn't a " + (buy ? "purchase" : "sale") + " at the broker");
            else if (here != there) open.add("order " + number + ": " + here + " shares in the journal, " + there + " at the broker");
            else if (lines.stream().anyMatch(l -> l.price() == null)) open.add("order " + number + " has no price in the journal");
            else {
                BigDecimal a = average(lines.stream().map(l -> l.price().multiply(BigDecimal.valueOf(l.shares()))).toList(), here), b = average(x.stream().map(y -> y.price().multiply(BigDecimal.valueOf(y.shares()))).toList(), there);
                if (a.subtract(b).abs().compareTo(ROUNDING) > 0) open.add("order " + number + ": " + shown(a) + " in the journal, " + shown(b) + " at the broker");
            }
        });
        Map<String, Part> parts = new LinkedHashMap<>();
        for (Execution e : mine) {
            Kind k = e.buy() ? Kind.ENTRY : kind(booked.get(e.order()).getFirst());
            parts.merge(e.contract() + " " + e.buy() + " " + e.order() + " " + e.at() + " " + e.price().stripTrailingZeros(), new Part(k, e, e.shares()), (a, b) -> new Part(a.kind(), a.first(), a.shares() + b.shares()));
        }
        long bought = shares(o.lines(), "ENTRY_FILLED"), sold = shares(o.lines(), "EXITED");
        return new Trade(sent.symbol(), sent.at(), bought, sold, bought == sold ? result(o.lines()) : null, List.copyOf(parts.values()), open.stream().distinct().toList());
    }

    /** The journal keeps the broker's average of an order with 4 decimals, and the price of shares booked later with 6 (FillRecovery in the bot): half of the fourth decimal and a little for the second rounding. */
    private static final BigDecimal ROUNDING = new BigDecimal("0.000051");

    private static BigDecimal average(List<BigDecimal> values, long shares) { return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal.valueOf(shares), 8, java.math.RoundingMode.HALF_UP); }

    private static String shown(BigDecimal p) {
        BigDecimal x = p.setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros();
        return (x.scale() < 2 ? x.setScale(2) : x).toPlainString();
    }

    private static Kind kind(Line sale) {
        Matcher m = ORDER.matcher(sale.detail());
        String role = m.find() ? m.group(1) : null;
        return "stop-loss".equals(role) ? Kind.STOP : "take-profit".equals(role) ? Kind.TARGET : Kind.OTHER_SALE;
    }

    /** Null if a sale has no result yet. A sale booked before the purchase was over gets its result later, in one line of 0 shares for the whole order. */
    private static BigDecimal result(List<Line> lines) {
        List<Line> sales = lines.stream().filter(l -> l.type().equals("EXITED")).toList();
        for (Line l : sales) if (l.booked() && l.pnl() == null && sales.stream().noneMatch(r -> r.pnl() != null && r.shares() != null && r.shares() == 0
                && (r.order() >= 0 ? r.order() == l.order() : (l.detail() + ", result").equals(r.detail())))) return null;
        return sales.stream().anyMatch(l -> l.pnl() != null) ? sales.stream().filter(l -> l.pnl() != null).map(Line::pnl).reduce(BigDecimal.ZERO, BigDecimal::add) : null;
    }

    private static long shares(List<Line> o, String type) { return o.stream().filter(l -> l.type().equals(type) && l.shares() != null).mapToLong(Line::shares).sum(); }

    private static Line line(String s) {
        String at = field(s, "time"), type = field(s, "type"), q = number(s, "quantity"), price = number(s, "price"), pnl = number(s, "pnl");
        if (at == null || type == null) throw new IllegalStateException("a line of the journal can't be read");
        return new Line(Instant.parse(at), type, field(s, "symbol"), q == null ? null : Long.valueOf(q), price == null ? null : new BigDecimal(price), pnl == null ? null : new BigDecimal(pnl), field(s, "detail"));
    }

    /** Quotes inside a text are escaped in the journal, so they can't look like a field. */
    private static String field(String l, String name) {
        Matcher m = Pattern.compile("(?<!\\\\)\"" + name + "\":\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(l);
        return m.find() ? m.group(1) : null;
    }

    private static String number(String l, String name) {
        Matcher m = Pattern.compile("(?<!\\\\)\"" + name + "\":(-?[0-9.]+)").matcher(l);
        return m.find() ? m.group(1) : null;
    }
}
