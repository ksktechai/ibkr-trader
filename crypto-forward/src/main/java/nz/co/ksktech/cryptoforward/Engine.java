package nz.co.ksktech.cryptoforward;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Does what is due at a moment, and only that. Everything is written to the journal first and then applied, so a restart at any point goes on
 * where the journal ends. Every request stands alone: when one fails, the answers of the others are still used. Trouble with the journal or
 * the disk is never taken for that: it stops the program.
 */
public final class Engine {

    private final Journal journal;
    private final Market market;
    private final Ledger ledger;
    private final List<Settings.Venue> venues;
    private final Consumer<Event> listener;
    /** Requests that something waits for and that have only failed since a moment. From the journal, so a restart doesn't start the count again. */
    private final Map<String, Event> failing = new LinkedHashMap<>();
    private final Map<String, Instant> nextAsk = new HashMap<>();
    /** When this run of the program first asked for the closes a day needs. */
    private final Map<String, Instant> firstAsk = new HashMap<>();

    public Engine(Journal journal, Market market, List<Settings.Venue> venues, List<Settings.Model> models, LocalDate start, Instant now, Consumer<Event> listener) throws IOException {
        this.journal = journal;
        this.market = market;
        this.venues = venues;
        this.listener = listener;
        ledger = new Ledger(venues, models);
        String settings = Settings.fingerprint() + venues + models;
        List<Event> before = journal.events();
        if (before.isEmpty()) {
            write(Event.of(now.toString(), "START", new String[]{"1"}, "day", start.toString(), "settings", settings, "version", Settings.VERSION));
        } else {
            if (!before.getFirst().type().equals("START") || !settings.equals(before.getFirst().text("settings"))) throw new IOException("this journal was started with other settings");
            before.forEach(e -> { ledger.apply(e); remember(e); });
            if (journal.setAside() != null) alert(now, "torn-" + journal.setAside(), "A torn last line of the journal was set aside: " + journal.setAside());
        }
    }

    public Ledger ledger() { return ledger; }

    private boolean write(Event e) throws IOException {
        if (!journal.add(e)) return false;
        ledger.apply(e);
        remember(e);
        listener.accept(e);
        return true;
    }

    private void alert(Instant now, String key, String text) throws IOException { write(Event.of(now.toString(), "ALERT", new String[]{key}, "text", text)); }

    private void remember(Event e) {
        if (e.type().equals("FAILING")) failing.put(e.text("feed"), e);
        if (e.type().equals("FAILING_OVER")) failing.remove(e.text("feed"));
    }

    public void tick(Instant now) throws IOException {
        for (var v : venues) while (step(v, now)) { /* the next day, if we are behind */ }
        for (Event f : List.copyOf(failing.values())) {
            Instant since = Instant.parse(f.text("since"));
            if (Duration.between(since, now).compareTo(Settings.SILENT_MARKET) >= 0)
                alert(now, "silent|" + f.text("feed") + "|" + since, f.text("feed") + " has given no usable answer since " + since + ". First error: " + f.text("error"));
        }
    }

    private interface Question<T> { T ask() throws IOException; }

    private static String feed(Settings.Venue v, String coin, String what) { return v + " " + coin + " " + what; }

    /** Null when the market didn't answer, or not usefully. Only the request itself is inside: errors of the journal and the disk go through. */
    private <T> T ask(String feed, Instant now, Question<T> q) throws IOException {
        T answer;
        try {
            answer = q.ask();
        } catch (IOException e) {
            if (!failing.containsKey(feed)) write(Event.of(now.toString(), "FAILING", new String[]{feed, now.toString()}, "feed", feed, "since", now.toString(), "error", String.valueOf(e.getMessage())));
            return null;
        }
        over(feed, now, "answered");
        return answer;
    }

    /** The request was answered, or nothing waits for it any more. */
    private void over(String feed, Instant now, String why) throws IOException {
        Event f = failing.get(feed);
        if (f != null) write(Event.of(now.toString(), "FAILING_OVER", new String[]{feed, f.text("since")}, "feed", feed, "since", f.text("since"), "why", why));
    }

    private static Instant at(LocalDate d) { return d.atStartOfDay(ZoneOffset.UTC).toInstant(); }

    /** True when a day is finished and the next one may be due. */
    private boolean step(Settings.Venue v, Instant now) throws IOException {
        LocalDate done = ledger.decided.get(v), next = done == null ? ledger.start : done.plusDays(1);
        boolean over = !now.isBefore(at(next).plus(Settings.SETTLE));
        if (done != null) {
            past(v, done, now, over);
            quotes(v, done, now, !now.isBefore(at(next)));
        }
        if (!over) return false;
        boolean closes = closes(v, next, now);   // asked for even while an order still waits, so that both waits end together
        if (!closes || done != null && ledger.of(v).stream().anyMatch(b -> b.order(0, done) != null || b.order(1, done) != null)) return false;
        if (done != null) for (Book b : ledger.of(v)) write(ledger.day(b, done, now.toString()));
        boolean late = !now.isBefore(at(next).plus(Settings.ELIGIBLE));
        for (Book b : ledger.of(v)) for (int c = 0; c < b.held.length; c++) {
            Event e = ledger.decide(b, c, next, now.toString(), late);
            if (journal.get(e.id()) == null) write(e);
        }
        write(Event.of(now.toString(), "DECIDED", new String[]{v.name(), next.toString()}, "venue", v.name(), "day", next.toString(), "late", late ? true : null));
        return true;
    }

    /**
     * Makes sure that all closes before a day are in the journal. False: yesterday's isn't there yet and may still come. From 00:55 UTC it counts as
     * missing, whether the market answers without it, not usefully or not at all: one coin never holds back the other for longer. After a late start a market
     * without a usable answer gets 15 minutes first, so that one bad request can't turn a good close into a missing one.
     */
    private boolean closes(Settings.Venue v, LocalDate day, Instant now) throws IOException {
        boolean all = true;
        for (int c = 0; c < Settings.COINS.size(); c++) {
            String coin = Settings.COINS.get(c);
            LocalDate first = null;
            for (int i = Settings.WARM_UP; i >= 1 && first == null; i--) if (!ledger.hasClose(v, c, day.minusDays(i))) first = day.minusDays(i);
            if (first == null) continue;
            boolean giveUp = !now.isBefore(at(day).plus(Settings.CLOSE_WAIT));
            if (waits(v + coin + "day" + (giveUp ? "last" : ""), now)) { all = false; continue; }   // at 00:55 it is asked once more
            Instant began = firstAsk.computeIfAbsent(v + coin + "day" + day, x -> now);
            LocalDate from = first, yesterday = day.minusDays(1);
            Market.Candles got = ask(feed(v, coin, "daily candles"), now, () -> market.candles(v, coin, Market.Size.DAY, at(from)));
            // an answer older than the day's end can't know its close, and says nothing about the days before either
            if (got == null || got.serverTime().isBefore(at(day).plus(Settings.SETTLE).minus(Settings.CLOCKS_APART))) {
                if (!passed(v, coin, "day", day, at(day).plus(Settings.CLOSE_WAIT), began, now)) { all = false; continue; }
                write(Event.of(now.toString(), "CLOSE", new String[]{v.name(), coin, yesterday.toString()}, "venue", v.name(), "coin", coin, "day", yesterday.toString(), "missing", true, "reason", got == null ? "no answer" : "no usable answer",
                        "raw", got == null ? null : got.raw()));
                alert(now, v + "|close|" + coin + "|" + yesterday, v + " " + coin + ": no usable close for " + yesterday + ", no usable answer. No decision for this coin on " + day);
                over(feed(v, coin, "daily candles"), now, "the deadline has passed");
                asked(v + coin + "day");
                continue;   // older closes that are still needed have no deadline: they are asked for again the next night
            }
            Map<Long, Market.Candle> byStart = new HashMap<>();
            for (var x : got.candles()) byStart.put(x.start(), x);
            if (!giveUp && !byStart.containsKey(at(yesterday).getEpochSecond())) { all = false; continue; }
            for (LocalDate d = first; d.isBefore(day); d = d.plusDays(1)) {
                Market.Candle x = byStart.get(at(d).getEpochSecond());
                boolean newest = d.equals(yesterday), missing = x == null || x.trades() == 0;
                write(Event.of(now.toString(), "CLOSE", new String[]{v.name(), coin, d.toString()}, "venue", v.name(), "coin", coin, "day", d.toString(),
                        "close", missing ? null : (Object) x.close(), "trades", x == null ? null : (Object) x.trades(), "missing", missing ? true : null, "raw", got.raw()));
                if (missing) alert(now, v + "|close|" + coin + "|" + d, v + " " + coin + ": no usable close for " + d + (newest ? ". No decision for this coin on " + day : ""));
            }
            asked(v + coin + "day");
        }
        return all;
    }

    /**
     * Whether a market without a usable answer has had its time: until the deadline, or 15 minutes when this run only began to ask after it. The end of
     * those 15 minutes is written down once for each coin, day and kind of price. A later restart goes on with it and never gets new ones.
     */
    private boolean passed(Settings.Venue v, String coin, String kind, LocalDate day, Instant deadline, Instant began, Instant now) throws IOException {
        if (now.isBefore(deadline)) return false;
        if (began.isBefore(deadline)) return true;
        String[] key = {v.name(), coin, kind, day.toString()};
        write(Event.of(now.toString(), "LATE_START", key, "venue", v.name(), "coin", coin, "day", day.toString(), "kind", kind, "until", began.plus(Settings.LATE_START).toString()));
        return !now.isBefore(Instant.parse(journal.get("LATE_START|" + String.join("|", key)).text("until")));
    }

    /** These prices are settled: the next question may come at any time. */
    private void asked(String what) {
        nextAsk.keySet().removeIf(k -> k.startsWith(what));
        firstAsk.keySet().removeIf(k -> k.startsWith(what));
    }

    /** At most one question for the same candles every few minutes. */
    private boolean waits(String what, Instant now) {
        Instant next = nextAsk.get(what);
        if (next != null && now.isBefore(next)) return true;
        nextAsk.put(what, now.plus(Settings.CANDLE_POLL));
        return false;
    }

    /**
     * The registered model: the opening price of the first hourly candle with trades, 01:00 to 23:00 UTC. It repeats the study, which books sales
     * before purchases whatever their hours: a purchase can use money of a sale at a later hour. The quote models never do.
     */
    private void past(Settings.Venue v, LocalDate day, Instant now, boolean over) throws IOException {
        for (int c = 0; c < Settings.COINS.size(); c++) {
            int coin = c;
            if (ledger.of(v).stream().noneMatch(b -> !b.model.quotes && b.order(coin, day) != null)) { over(feed(v, Settings.COINS.get(c), "hourly candles"), now, "nothing waits for it"); continue; }
            if (now.isBefore(at(day).plus(Settings.ELIGIBLE).plusSeconds(Market.Size.HOUR.seconds).plus(Settings.SETTLE))) continue;
            if (journal.get("BAR|" + v + "|" + Settings.COINS.get(c) + "|" + day) == null && !waits(v + Settings.COINS.get(c) + "hour" + (!now.isBefore(at(day.plusDays(1)).plus(Settings.CLOSE_WAIT)) ? "last" : over ? "over" : ""), now)) bar(v, c, day, now, over);
        }
        for (Book b : ledger.of(v)) {
            if (b.model.quotes) continue;
            for (String side : List.of("SELL", "BUY")) for (int c = 0; c < b.waiting.length; c++) {   // sales first, as registered
                Event order = b.order(c, day);
                if (order == null || !order.text("action").equals(side) || side.equals("BUY") && b.saleWaiting()) continue;
                Event bar = journal.get("BAR|" + v + "|" + Settings.COINS.get(c) + "|" + day);
                if (bar == null) continue;
                write(bar.yes("none") ? Ledger.miss(b, c, day, bar.text("reason"), now.toString()) : ledger.fill(b, c, Ledger.past(b.model, side, bar), now.toString()));
            }
        }
    }

    private void bar(Settings.Venue v, int c, LocalDate day, Instant now, boolean over) throws IOException {
        String coin = Settings.COINS.get(c);
        Instant first = at(day).plus(Settings.ELIGIBLE);
        Market.Candles got = ask(feed(v, coin, "hourly candles"), now, () -> market.candles(v, coin, Market.Size.HOUR, first));
        Instant began = firstAsk.computeIfAbsent(v + coin + "hour" + day, x -> now);
        if (got != null && read(v, coin, day, now, over, first, got)) { asked(v + coin + "hour"); return; }
        // no usable answer: the next day's decisions wait for this order, and no longer than for a close
        if (!passed(v, coin, "hour", day, at(day.plusDays(1)).plus(Settings.CLOSE_WAIT), began, now)) return;
        write(Event.of(now.toString(), "BAR", new String[]{v.name(), coin, day.toString()}, "venue", v.name(), "coin", coin, "day", day.toString(), "none", true, "reason", "no usable answer until 00:55 of the next day", "raw", got == null ? null : got.raw()));
        alert(now, v + "|hours|" + coin + "|" + day, v + " " + coin + ": no hourly prices for " + day + ", no usable answer. The orders at past prices of that day are missed");
        over(feed(v, coin, "hourly candles"), now, "the deadline has passed");
        asked(v + coin + "hour");
    }

    /** True when the answer settles the day: the first hour with trades, or that there was none. */
    private boolean read(Settings.Venue v, String coin, LocalDate day, Instant now, boolean over, Instant first, Market.Candles got) throws IOException {
        String[] key = {v.name(), coin, day.toString()};
        long end = at(day.plusDays(1)).getEpochSecond();
        boolean gone = !now.isBefore(first.plus(Settings.HOURS_KEPT));
        if (!gone) for (var x : got.candles()) {
            if (x.start() < first.getEpochSecond()) continue;
            if (x.start() >= end) break;
            boolean complete = got.serverTime().getEpochSecond() >= x.start() + Market.Size.HOUR.seconds + Settings.SETTLE.minus(Settings.CLOCKS_APART).toSeconds();
            if (!complete) return false;
            if (x.trades() == 0) continue;
            write(Event.of(now.toString(), "BAR", key, "venue", v.name(), "coin", coin, "day", day.toString(), "time", Instant.ofEpochSecond(x.start()).toString(), "open", x.open(), "trades", x.trades(), "raw", got.raw()));
            return true;
        }
        if (!over || got.serverTime().isBefore(at(day.plusDays(1)))) return false;
        String reason = gone ? "the hourly prices of that day can't be read any more" : "no hour with trades from 01:00 to 23:00";
        write(Event.of(now.toString(), "BAR", key, "venue", v.name(), "coin", coin, "day", day.toString(), "none", true, "reason", reason, "raw", got.raw()));
        return true;
    }

    /**
     * The quote models: the first valid quote from 01:00 UTC to the end of the day. Each quote is used at once, before the next question, and
     * never again, not even after a restart. So trouble with the next question can't cost it, and fills are booked in the order of their prices.
     */
    private void quotes(Settings.Venue v, LocalDate day, Instant now, boolean dayOver) throws IOException {
        for (int c = 0; c < Settings.COINS.size(); c++) {
            int coin = c;
            String name = Settings.COINS.get(c), day_ = day.toString();
            List<Book> waiting = ledger.of(v).stream().filter(b -> b.model.quotes && b.order(coin, day) != null).toList();
            if (waiting.isEmpty() || dayOver) for (String what : List.of("limits", "quotes")) over(feed(v, name, what), now, "nothing waits for it");
            if (waiting.isEmpty()) continue;
            if (dayOver) {
                List<Event> tries = journal.events().stream().filter(e -> e.type().equals("QUOTE") && e.text("venue").equals(v.name()) && e.text("coin").equals(name) && e.text("day").equals(day_)).toList();
                for (Book b : waiting) {
                    boolean thin = !tries.isEmpty() && journal.get(Ledger.skipId(b, c, day, tries.getLast())) != null;
                    String why = tries.isEmpty() ? "no quote was read that day" : thin ? "fewer coins offered than needed" : tries.getLast().yes("valid") ? "waited for a sale in the same account" : "no valid quote, last reason: " + tries.getLast().text("reason");
                    if (write(Ledger.miss(b, c, day, why, now.toString()))) alert(now, "missed|" + b.id + "|" + name + "|" + day, b.id + " " + name + ": order of " + day + " missed: " + why);
                }
                continue;
            }
            if (now.isBefore(at(day).plus(Settings.ELIGIBLE))) continue;
            Event limits = journal.get("LIMITS|" + v + "|" + name + "|" + day);
            if (limits == null) {
                Market.Limits l = ask(feed(v, name, "limits"), now, () -> market.limits(v, name));
                if (l == null) continue;
                if (l.open()) {
                    write(Event.of(now.toString(), "LIMITS", new String[]{v.name(), name, day_}, "venue", v.name(), "coin", name, "day", day_, "step", l.coinStep(), "minCoins", l.minCoins(), "minValue", l.minValue(),
                            "fee", v.fee, "feeSource", v.feeSource, "raw", l.raw()));
                    limits = journal.get("LIMITS|" + v + "|" + name + "|" + day);
                } else {
                    write(Event.of(now.toString(), "QUOTE", new String[]{v.name(), name, now.toString()}, "venue", v.name(), "coin", name, "day", day_, "valid", false, "reason", "trading is halted", "raw", l.raw()));
                    continue;
                }
            }
            Market.Quote q = ask(feed(v, name, "quotes"), now, () -> market.quote(v, name));
            if (q == null) continue;
            String reason = problem(q, at(day).plus(Settings.ELIGIBLE), at(day.plusDays(1)));
            Event quote = Event.of(now.toString(), "QUOTE", new String[]{v.name(), name, q.asked().toString()}, "venue", v.name(), "coin", name, "day", day_, "valid", reason == null, "reason", reason,
                    "bid", q.bid(), "bidSize", q.bidSize(), "ask", q.ask(), "askSize", q.askSize(), "asked", q.asked().toString(), "answered", q.answered().toString(), "serverTime", q.serverTime().toString(),
                    "newest", q.newest() == null ? null : q.newest().toString(), "raw", q.raw());
            write(quote);
            if (reason != null) continue;
            for (Book b : waiting) {
                String side = b.order(c, day).text("action");
                if (side.equals("BUY") && Ledger.mustWait(b, c, quote)) continue;
                write(ledger.fill(b, c, Ledger.quote(v, b.model, side, quote, limits), now.toString()));
            }
        }
    }

    /** Null when a quote is good enough, else the reason. */
    static String problem(Market.Quote q, Instant from, Instant end) {
        if (q.asked().isBefore(from) || q.serverTime().isBefore(from)) return "before 01:00 UTC";
        if (!q.answered().isBefore(end)) return "after the end of the day";
        if (q.bid() == null || q.ask() == null || q.bidSize() == null || q.askSize() == null || !(q.bid() > 0) || !(q.ask() > 0) || !(q.bidSize() > 0) || !(q.askSize() > 0)) return "only one side";
        if (q.bid() >= q.ask()) return "crossed or equal prices";
        if (q.fromCache()) return "stale: an answer from a cache";
        if (Duration.between(q.asked(), q.answered()).compareTo(Settings.SLOWEST_QUOTE) > 0) return "stale: the answer took too long";
        if (Duration.between(q.serverTime(), q.answered()).abs().compareTo(Settings.CLOCKS_APART) > 0) return "the clocks don't agree";
        if (q.newest() != null && Duration.between(q.newest(), q.serverTime()).compareTo(Settings.QUIET_BOOK) > 0) return "stale: the order book hasn't changed for a minute";
        return null;
    }
}
