package nz.co.ksktech.cryptoforward;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Reads Kraken's and Binance's public answers. Anything unexpected is an error, never a guess. */
public final class PublicMarket implements Market {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, String> KRAKEN_PAIR = Map.of("BTC", "XBTUSD", "ETH", "ETHUSD");

    private final PublicHttp http;

    public PublicMarket(PublicHttp http) { this.http = http; }

    static String pair(Settings.Venue v, String coin) { return v == Settings.Venue.KRAKEN ? KRAKEN_PAIR.get(coin) : coin + "USDT"; }

    @Override public Candles candles(Settings.Venue venue, String coin, Size size, Instant from) throws IOException {
        List<Candle> out = new ArrayList<>();
        PublicHttp.Reply r;
        if (venue == Settings.Venue.KRAKEN) {
            r = http.get(PublicHttp.KRAKEN, "/0/public/OHLC", "pair=" + pair(venue, coin) + "&interval=" + size.seconds / 60 + "&since=" + (from.getEpochSecond() - 1));
            for (JsonNode c : kraken(r)) {   // time, open, high, low, close, vwap, volume, count
                if (c.size() != 8) throw new IOException("Kraken: a candle has " + c.size() + " fields");
                out.add(candle(c.get(0).asLong(), c.get(1), c.get(4), c.get(7).asLong(-1)));
            }
        } else {
            r = http.get(PublicHttp.BINANCE, "/api/v3/klines", "symbol=" + pair(venue, coin) + "&interval=" + (size == Size.DAY ? "1d" : "1h") + "&startTime=" + from.toEpochMilli() + "&limit=1000");
            JsonNode all = JSON.readTree(r.body());
            if (!all.isArray()) throw new IOException("Binance: no list of candles");
            for (JsonNode c : all) {         // open time, open, high, low, close, volume, close time, value, trades, ...
                if (c.size() != 12) throw new IOException("Binance: a candle has " + c.size() + " fields");
                out.add(candle(c.get(0).asLong() / 1000, c.get(1), c.get(4), c.get(8).asLong(-1)));
            }
        }
        long before = Long.MIN_VALUE;
        for (Candle c : out) {
            if (c.start() <= before || c.start() % size.seconds != 0) throw new IOException(venue + ": candles out of order or not on the hour: " + c.start());
            before = c.start();
        }
        return new Candles(out, r.serverTime(), r.raw());
    }

    private static Candle candle(long start, JsonNode open, JsonNode close, long trades) throws IOException {
        Candle c = new Candle(start, number(open), number(close), trades);
        if (trades < 0 || !(c.open() > 0) || !(c.close() > 0)) throw new IOException("an impossible candle at " + start);
        return c;
    }

    @Override public Quote quote(Settings.Venue venue, String coin) throws IOException {
        PublicHttp.Reply r;
        JsonNode book;
        Instant newest = null;
        if (venue == Settings.Venue.KRAKEN) {
            r = http.get(PublicHttp.KRAKEN, "/0/public/Depth", "pair=" + pair(venue, coin) + "&count=100");
            book = kraken(r);
            long t = 0;
            for (String side : List.of("bids", "asks")) for (JsonNode level : book.path(side)) t = Math.max(t, level.path(2).asLong(0));
            newest = Instant.ofEpochSecond(t);   // 0 when there is none: that is far too old, so the quote is rejected
        } else {
            r = http.get(PublicHttp.BINANCE, "/api/v3/depth", "symbol=" + pair(venue, coin) + "&limit=5");
            book = JSON.readTree(r.body());
        }
        if (!book.path("bids").isArray() || !book.path("asks").isArray()) throw new IOException(venue + ": no order book");
        JsonNode bid = book.get("bids").path(0), ask = book.get("asks").path(0);
        return new Quote(bid.isMissingNode() ? null : number(bid.get(0)), bid.isMissingNode() ? null : number(bid.get(1)),
                ask.isMissingNode() ? null : number(ask.get(0)), ask.isMissingNode() ? null : number(ask.get(1)),
                r.asked(), r.answered(), r.serverTime(), newest, r.fromCache(), r.raw());
    }

    @Override public Limits limits(Settings.Venue venue, String coin) throws IOException {
        if (venue == Settings.Venue.KRAKEN) {
            PublicHttp.Reply r = http.get(PublicHttp.KRAKEN, "/0/public/AssetPairs", "pair=" + pair(venue, coin));
            JsonNode p = kraken(r);
            if (!p.has("lot_decimals") || !p.has("ordermin") || !p.has("costmin")) throw new IOException("Kraken: no order limits");
            return new Limits(p.path("status").asText().equals("online"), BigDecimal.ONE.movePointLeft(p.get("lot_decimals").asInt()).toPlainString(), number(p.get("ordermin")), number(p.get("costmin")), r.raw());
        }
        PublicHttp.Reply r = http.get(PublicHttp.BINANCE, "/api/v3/exchangeInfo", "symbol=" + pair(venue, coin));
        JsonNode s = JSON.readTree(r.body()).path("symbols").path(0);
        String step = null;
        double min = Double.NaN, value = Double.NaN;
        for (JsonNode f : s.path("filters")) switch (f.path("filterType").asText()) {
            case "LOT_SIZE" -> { step = new BigDecimal(f.path("stepSize").asText()).stripTrailingZeros().toPlainString(); min = number(f.get("minQty")); }
            case "NOTIONAL", "MIN_NOTIONAL" -> value = number(f.get("minNotional"));
            default -> { }
        }
        if (step == null || Double.isNaN(min) || Double.isNaN(value)) throw new IOException("Binance: no order limits");
        return new Limits(s.path("status").asText().equals("TRADING"), step, min, value, r.raw());
    }

    /** The one pair in Kraken's answer; its errors come with status 200. */
    private static JsonNode kraken(PublicHttp.Reply r) throws IOException {
        JsonNode all = JSON.readTree(r.body());
        if (!all.path("error").isArray() || !all.path("error").isEmpty()) throw new IOException("Kraken says: " + all.path("error"));
        JsonNode found = null;
        for (var e : all.path("result").properties()) {
            if (e.getKey().equals("last")) continue;
            if (found != null) throw new IOException("Kraken: more than one pair in the answer");
            found = e.getValue();
        }
        if (found == null) throw new IOException("Kraken: no pair in the answer");
        return found;
    }

    private static double number(JsonNode n) throws IOException {
        try {
            double d = Double.parseDouble(n.asText());
            if (Double.isFinite(d) && d >= 0) return d;
        } catch (NumberFormatException | NullPointerException e) { /* below */ }
        throw new IOException("not a number: " + n);
    }
}
