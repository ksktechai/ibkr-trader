package nz.co.ksktech.cryptoforward;

import nz.co.ksktech.crypto.Prices;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/** Old candle files as a market, at a pretend time: it never shows a candle that hadn't begun. It has no quotes and never invents one. */
public final class FileMarket implements Market {

    private final Map<Settings.Venue, List<Map<Size, TreeMap<Long, Prices.Candle>>>> all = new EnumMap<>(Settings.Venue.class);
    private final Supplier<Instant> now;

    /** The folders that scripts/crypto-download.sh fills. */
    public FileMarket(Path folder, List<Settings.Venue> venues, Supplier<Instant> now) throws IOException {
        this.now = now;
        for (var v : venues) {
            boolean kraken = v == Settings.Venue.KRAKEN;
            List<Map<Size, TreeMap<Long, Prices.Candle>>> coins = new ArrayList<>();
            for (String c : Settings.COINS) {
                String p = PublicMarket.pair(v, c);
                Map<Size, TreeMap<Long, Prices.Candle>> m = new EnumMap<>(Size.class);
                m.put(Size.DAY, read(folder.resolve(kraken ? "kraken" : "binance"), kraken ? p + "_1440\\.csv" : p + "-1d-.*\\.csv"));
                m.put(Size.HOUR, read(folder.resolve(kraken ? "kraken" : "binance"), kraken ? p + "_60\\.csv" : p + "-1h-.*\\.csv"));
                coins.add(m);
            }
            all.put(v, coins);
        }
    }

    private static TreeMap<Long, Prices.Candle> read(Path folder, String name) throws IOException {
        TreeMap<Long, Prices.Candle> m = new TreeMap<>();
        try (var s = Files.list(folder)) {
            List<Path> f = s.filter(p -> p.getFileName().toString().matches(name)).sorted().toList();
            if (f.isEmpty()) throw new IOException("no file " + name + " in " + folder);
            for (var c : Prices.read(f)) m.put(c.epochSecond(), c);
        }
        return m;
    }

    @Override public Candles candles(Settings.Venue venue, String coin, Size size, Instant from) {
        List<Candle> out = new ArrayList<>();
        for (var c : all.get(venue).get(Settings.COINS.indexOf(coin)).get(size).subMap(from.getEpochSecond(), true, now.get().getEpochSecond(), true).values())
            out.add(new Candle(c.epochSecond(), c.open(), c.close(), 1));   // the files leave out candles without trades
        return new Candles(out, now.get(), null);
    }

    @Override public Quote quote(Settings.Venue venue, String coin) throws IOException { throw new IOException("old files have no quotes"); }

    @Override public Limits limits(Settings.Venue venue, String coin) throws IOException { throw new IOException("old files have no order limits"); }
}
