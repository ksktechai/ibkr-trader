package nz.co.ksktech.cryptoforward;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** An invented market with a clock that the test moves. Prices have one value a day; hours open at that day's opening price plus the hour. */
class Pretend implements Market {
    interface Close { double of(Settings.Venue v, int coin, LocalDate d); }

    Instant now;
    Close close;
    double gap = 0.002, size = 1e9;
    boolean down;
    Settings.Venue downOnly;
    boolean zeroCandles = true;
    final Set<String> noTrades = new HashSet<>();   // "BTC 2027-01-05" or "BTC 2027-01-05T01"
    final Set<String> absent = new HashSet<>();
    java.util.function.UnaryOperator<Quote> bend = q -> q;
    Limits limits = new Limits(true, "0.00000001", 0.00001, 0.5, "raw-limits");
    int quotes;
    /** Requests that fail: "quote ETH", "limits ETH", "DAY BTC", "HOUR BTC". */
    final Set<String> failing = new HashSet<>();
    /** Answers whose own clock stands still: "DAY ETH", "HOUR BTC". */
    final java.util.Map<String, Instant> stuck = new java.util.HashMap<>();
    /** How long after the start of a round each coin is asked for its quote. The real program asks one after the other too. */
    final java.util.Map<String, java.time.Duration> later = new java.util.HashMap<>(java.util.Map.of("BTC", java.time.Duration.ZERO, "ETH", java.time.Duration.ofMillis(300)));

    Pretend(Close close) { this.close = close; }

    static double open(double close, int hour) { return close * (1 + hour * 0.001); }

    @Override public Candles candles(Settings.Venue v, String coin, Size size, Instant from) throws IOException {
        fail(v, size + " " + coin);
        int c = Settings.COINS.indexOf(coin);
        List<Candle> out = new ArrayList<>();
        for (Instant t = from; !t.isAfter(now); t = t.plusSeconds(size.seconds)) {
            LocalDate d = t.atZone(ZoneOffset.UTC).toLocalDate();
            int h = t.atZone(ZoneOffset.UTC).getHour();
            String name = coin + " " + (size == Size.DAY ? d.toString() : d + "T" + String.format("%02d", h));
            if (absent.contains(name)) continue;
            double p = close.of(v, c, d);
            boolean none = Double.isNaN(p) || noTrades.contains(name);
            if (none && !zeroCandles) continue;
            if (Double.isNaN(p)) p = 1;
            out.add(new Candle(t.getEpochSecond(), size == Size.DAY ? p : open(p, h), p, none ? 0 : 5));
        }
        return new Candles(out, stuck.getOrDefault(size + " " + coin, now), "raw-candles");
    }

    @Override public Quote quote(Settings.Venue v, String coin) throws IOException {
        fail(v, "quote " + coin);
        quotes++;
        Instant asked = now.plus(later.get(coin));
        double p = close.of(v, Settings.COINS.indexOf(coin), now.atZone(ZoneOffset.UTC).toLocalDate());
        return bend.apply(new Quote(p * (1 - gap / 2), size, p * (1 + gap / 2), size, asked, asked.plusMillis(200), asked, asked, false, "raw-quote"));
    }

    @Override public Limits limits(Settings.Venue v, String coin) throws IOException { fail(v, "limits " + coin); return limits; }

    private void fail(Settings.Venue v, String what) throws IOException { if (down || v == downOnly || failing.contains(what)) throw new IOException("no answer"); }
}
