package nz.co.ksktech.crypto;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/** One coin's daily and hourly candles in UTC. A time without trades has no candle: it is missing, never zero. */
public final class Prices {

    public record Candle(long epochSecond, double open, double high, double low, double close, double volume) {}

    public final String coin;
    public final TreeMap<LocalDate, Candle> days;
    public final TreeMap<Long, Candle> hours;

    public Prices(String coin, List<Candle> daily, List<Candle> hourly) { this(coin, daily, hourly, true); }

    /** Not strict: hourly candles that don't start on the hour keep their true time (Binance after its restart of 9 February 2018). */
    public Prices(String coin, List<Candle> daily, List<Candle> hourly, boolean strict) {
        this.coin = coin;
        this.days = new TreeMap<>();
        this.hours = new TreeMap<>();
        for (Candle c : daily) {
            if (Math.floorMod(c.epochSecond(), 86_400L) != 0) throw new IllegalArgumentException(coin + ": a daily candle doesn't start at 00:00 UTC: " + c.epochSecond());
            if (days.put(LocalDate.ofEpochDay(c.epochSecond() / 86_400), c) != null) throw new IllegalArgumentException(coin + ": two candles for one day: " + c.epochSecond());
        }
        for (Candle c : hourly) {
            if (strict && Math.floorMod(c.epochSecond(), 3_600L) != 0) throw new IllegalArgumentException(coin + ": an hourly candle doesn't start on the hour: " + c.epochSecond());
            if (hours.put(c.epochSecond(), c) != null) throw new IllegalArgumentException(coin + ": two candles for one hour: " + c.epochSecond());
        }
    }

    public long offTheHour() { return hours.keySet().stream().filter(t -> Math.floorMod(t, 3_600L) != 0).count(); }

    /** The day's close, or NaN when the day is missing. */
    public double close(LocalDate day) {
        Candle c = days.get(day);
        return c == null ? Double.NaN : c.close();
    }

    /** Opening price of the first hourly candle of that day from the given hour on, or null. */
    public Candle firstHour(LocalDate day, int fromHour) {
        long start = day.toEpochDay() * 86_400;
        var e = hours.ceilingEntry(start + fromHour * 3_600L);
        return e == null || e.getKey() >= start + 86_400 ? null : e.getValue();
    }

    /**
     * Kraken: time, open, high, low, close, volume, trades. Binance: open time, open, high, low, close, volume, ... Times in seconds,
     * milliseconds or (Binance from 2025) microseconds. A header line is skipped; any other unreadable line stops the run.
     */
    public static List<Candle> read(List<Path> files) throws IOException {
        List<Candle> all = new ArrayList<>();
        for (Path f : files) {
            int n = 0;
            for (String line : Files.readAllLines(f)) {
                n++;
                if (line.isBlank() || (n == 1 && !Character.isDigit(line.charAt(0)))) continue;
                String[] p = line.split(",");
                if (p.length < 6) throw new IOException(f.getFileName() + " line " + n + " has too few columns");
                try {
                    all.add(new Candle(seconds(Long.parseLong(p[0].trim())), Double.parseDouble(p[1]), Double.parseDouble(p[2]),
                            Double.parseDouble(p[3]), Double.parseDouble(p[4]), Double.parseDouble(p[5])));
                } catch (NumberFormatException e) {
                    throw new IOException(f.getFileName() + " line " + n + " can't be read");
                }
            }
        }
        for (Candle c : all) {
            if (!(c.low() > 0) || c.high() < Math.max(c.open(), c.close()) || c.low() > Math.min(c.open(), c.close()))
                throw new IOException("an impossible candle at " + c.epochSecond());
        }
        return all;
    }

    static long seconds(long t) {
        if (t >= 100_000_000_000_000L) return t / 1_000_000;
        if (t >= 100_000_000_000L) return t / 1_000;
        return t;
    }
}
