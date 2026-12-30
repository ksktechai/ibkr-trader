package nz.co.ksktech.cryptoforward;

import nz.co.ksktech.crypto.Prices;
import nz.co.ksktech.crypto.Registered;
import nz.co.ksktech.crypto.Rule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * All accounts, rebuilt from events, and the pure sums: what to decide, what a fill costs, what an account is worth. No clock, no network,
 * no file. The program and the check of a finished journal both use it.
 */
public final class Ledger {

    final Map<String, Book> books = new LinkedHashMap<>();
    /** Closes by market and coin; NaN is a day that counts as missing. */
    private final Map<Settings.Venue, List<TreeMap<LocalDate, Double>>> closes = new EnumMap<>(Settings.Venue.class);
    /** The last day that was decided completely. */
    final Map<Settings.Venue, LocalDate> decided = new EnumMap<>(Settings.Venue.class);
    LocalDate start;

    Ledger(List<Settings.Venue> venues, List<Settings.Model> models) {
        for (var v : venues) {
            closes.put(v, Settings.COINS.stream().map(c -> new TreeMap<LocalDate, Double>()).toList());
            for (var m : models) for (double s : Registered.SHARES) { Book b = new Book(v, m, s); books.put(b.id, b); }
        }
    }

    List<Book> of(Settings.Venue v) { return books.values().stream().filter(b -> b.venue == v).toList(); }

    void apply(Event e) {
        switch (e.type()) {
            case "START" -> start = e.day();
            case "CLOSE" -> closes.get(e.venue()).get(e.coin()).put(e.day(), e.yes("missing") ? Double.NaN : e.number("close"));
            case "DECIDED" -> decided.put(e.venue(), e.day());
            case "DECISION", "FILL", "MISS" -> books.get(e.text("book")).apply(e);
            default -> { }
        }
    }

    boolean hasClose(Settings.Venue v, int coin, LocalDate d) { return closes.get(v).get(coin).containsKey(d); }

    /** The last known close up to a day. */
    double known(Settings.Venue v, int coin, LocalDate d) {
        for (var e : closes.get(v).get(coin).headMap(d, true).descendingMap().entrySet()) if (!Double.isNaN(e.getValue())) return e.getValue();
        throw new IllegalStateException(v + " " + Settings.COINS.get(coin) + ": no close up to " + d);
    }

    /** The same for the comparisons in a report: NaN when there is no close at all yet. */
    double knownOrNaN(Settings.Venue v, int coin, LocalDate d) {
        return closes.get(v).get(coin).headMap(d, true).values().stream().allMatch(x -> Double.isNaN(x)) ? Double.NaN : known(v, coin, d);
    }

    private Prices prices(Settings.Venue v, int coin) {
        List<Prices.Candle> c = new ArrayList<>();
        var last = closes.get(v).get(coin);
        for (var e : last.tailMap(last.lastKey().minusDays(Settings.WARM_UP + 5), true).entrySet()) {
            double p = e.getValue();
            if (!Double.isNaN(p)) c.add(new Prices.Candle(e.getKey().toEpochDay() * 86_400, p, p, p, p, 1));
        }
        return new Prices(Settings.COINS.get(coin), c, List.of());
    }

    /** What is held of a coin, at its last known close. Nothing held needs no price: at the very start there may be none yet. */
    private double worth(Book b, int coin, LocalDate day) { return b.held[coin] == 0 ? 0 : b.held[coin] * known(b.venue, coin, day); }

    double account(Book b, LocalDate lastClose) {
        double a = b.cash;
        for (int i = 0; i < b.held.length; i++) a += worth(b, i, lastClose);
        return a;
    }

    /** C2 itself comes from crypto-research. Here it only gets its prices and what the account holds. */
    Event decide(Book b, int coin, LocalDate day, String recorded, boolean late) {
        boolean holds = b.held[coin] > 0;
        Rule.Decision d = Rule.C2.decide(prices(b.venue, coin), day, new Rule.State(b.boughtOn[coin], null));
        String action = d == Rule.Decision.NONE ? "NO DECISION" : holds ? d == Rule.Decision.CASH ? "SELL" : "HOLD" : d == Rule.Decision.HOLD ? "BUY" : "WAIT";
        double account = account(b, day.minusDays(1)), close = closes.get(b.venue).get(coin).get(day.minusDays(1));
        double[] window = window(b.venue, coin, day, holds ? Registered.LOW_DAYS : Registered.HIGH_DAYS);
        return Event.of(recorded, "DECISION", new String[]{b.id, Settings.COINS.get(coin), day.toString()}, "book", b.id, "coin", Settings.COINS.get(coin), "day", day.toString(),
                "action", action, "order", action.equals("BUY") || action.equals("SELL"), "holds", holds, "close", Double.isNaN(close) ? null : (Object) close,
                holds ? "lowest10" : "highest20", Double.isNaN(window[0]) ? null : (Object) window[0], "missing", (int) window[1], "account", account,
                "target", action.equals("BUY") ? (Object) (b.share / Settings.COINS.size() * account) : null, "late", late ? true : null);
    }

    /** For the record only: the edge of the window and how many days are missing. The decision doesn't use it. */
    private double[] window(Settings.Venue v, int coin, LocalDate day, int days) {
        double edge = Double.NaN;
        int missing = 0;
        for (int i = 2; i < days + 2; i++) {
            Double c = closes.get(v).get(coin).get(day.minusDays(i));
            if (c == null || Double.isNaN(c)) { missing++; continue; }
            edge = Double.isNaN(edge) ? c : days == Registered.HIGH_DAYS ? Math.max(edge, c) : Math.min(edge, c);
        }
        return new double[]{edge, missing};
    }

    /** What a price source allows: the price without costs, the price paid, the fee and the steps. */
    record Terms(double reference, double paid, double fee, String step, double minCoins, double minValue, Double offered, String source, Instant time, String asked) {}

    static Terms past(Settings.Model m, String side, Event bar) {
        double p = bar.number("open");
        return new Terms(p, side.equals("BUY") ? m.costs.buyPrice(p) : m.costs.sellPrice(p), m.costs.fee(), null, 0, Registered.MIN_ORDER, null, bar.id(), Instant.parse(bar.text("time")), null);
    }

    static Terms quote(Settings.Venue v, Settings.Model m, String side, Event quote, Event limits) {
        double bid = quote.number("bid"), ask = quote.number("ask"), middle = (bid + ask) / 2, away = (ask - bid) / 2 * m.stress;
        boolean buy = side.equals("BUY");
        return new Terms(middle, buy ? middle + away : middle - away, v.fee * m.stress, limits.text("step"), limits.number("minCoins"), limits.number("minValue"),
                quote.number(buy ? "askSize" : "bidSize"), quote.id(), Instant.parse(quote.text("answered")), quote.text("asked"));
    }

    /**
     * True when a purchase needs the money of a sale that isn't done yet, or that was done after this quote was asked for. It then waits for a
     * quote asked for later. With enough money of its own it waits for nothing.
     */
    static boolean mustWait(Book b, int coin, Event quote) {
        double target = b.waiting[coin].number("target");
        if (b.saleWaiting()) return b.cash < target;
        return b.sale != null && Instant.parse(quote.text("asked")).isBefore(Instant.parse(b.sale.text("time"))) && b.cashBeforeSale < target;
    }

    static String skipId(Book b, int coin, LocalDate day, Event quote) { return String.join("|", "SKIP", b.id, Settings.COINS.get(coin), day.toString(), quote.text("asked")); }

    /** A FILL, a MISS (below the smallest order) or a SKIP (too few coins offered, try the next quote). */
    Event fill(Book b, int coin, Terms t, String recorded) {
        Event order = b.waiting[coin];
        LocalDate day = order.day();
        String side = order.text("action"), name = Settings.COINS.get(coin);
        String[] key = {b.id, name, day.toString()};
        boolean buy = side.equals("BUY");
        double coins = b.held[coin];
        if (buy) {
            double money = Math.min(order.number("target"), b.cash);
            coins = t.step() == null ? b.model.costs.coinsFor(money, t.reference()) : down(money / (1 + t.fee()) / t.paid(), t.step());
        }
        double value = coins * t.paid(), fee = value * t.fee(), spread = coins * Math.abs(t.paid() - t.reference());
        if (buy && (value < t.minValue() || coins < t.minCoins()) || !buy && t.step() != null && (value < t.minValue() || coins < t.minCoins()))
            return miss(b, coin, day, "below the smallest order", recorded);
        if (t.offered() != null && t.offered() < coins)
            return Event.of(recorded, "SKIP", new String[]{b.id, name, day.toString(), t.asked()}, "book", b.id, "coin", name, "day", day.toString(), "side", side, "reason", "fewer coins offered than needed", "offered", t.offered(), "needed", coins, "source", t.source());
        double cash = buy ? b.cash - (value + fee) : b.cash + (value - fee);   // in the same order as the study, to the last digit
        Event in = b.bought[coin];
        Double gross = buy ? null : coins * (t.reference() - in.number("reference"));
        return Event.of(recorded, "FILL", key, "book", b.id, "coin", name, "day", day.toString(), "side", side, "time", t.time().toString(),
                "delaySeconds", t.time().getEpochSecond() - day.atStartOfDay(ZoneOffset.UTC).plus(Settings.ELIGIBLE).toEpochSecond(),
                "reference", t.reference(), "paid", t.paid(), "coins", coins, "value", value, "fee", fee, "spread", spread, "cash", cash, "source", t.source(),
                "gross", gross, "tripFees", buy ? null : (Object) (in.number("fee") + fee), "tripSpread", buy ? null : (Object) (in.number("spread") + spread),
                "net", buy ? null : (Object) (value - fee - in.number("value") - in.number("fee")), "boughtOn", buy ? null : in.text("day"));
    }

    static double down(double coins, String step) {
        if (!(coins > 0)) return 0;
        BigDecimal s = new BigDecimal(step);
        return BigDecimal.valueOf(coins).divide(s, 0, RoundingMode.DOWN).multiply(s).doubleValue();
    }

    static Event miss(Book b, int coin, LocalDate day, String reason, String recorded) {
        String name = Settings.COINS.get(coin);
        return Event.of(recorded, "MISS", new String[]{b.id, name, day.toString()}, "book", b.id, "coin", name, "day", day.toString(), "side", b.waiting[coin].text("action"), "reason", reason);
    }

    /** The account at a day's close. */
    Event day(Book b, LocalDate day, String recorded) {
        double equity = account(b, day), btc = worth(b, 0, day), eth = worth(b, 1, day);
        boolean carried = Double.isNaN(closes.get(b.venue).get(0).get(day)) || Double.isNaN(closes.get(b.venue).get(1).get(day));
        return Event.of(recorded, "DAY", new String[]{b.id, day.toString()}, "book", b.id, "day", day.toString(), "equity", equity, "cash", b.cash, "btc", b.held[0], "eth", b.held[1],
                "btcValue", btc, "ethValue", eth, "shareInCoins", (btc + eth) / equity, "oldPriceUsed", carried ? true : null);
    }
}
