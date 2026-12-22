package nz.co.ksktech.trader.history;

import nz.co.ksktech.trader.core.Candle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Our own minute-bar history: data/history/DATE/SYMBOL.csv, 1-minute bars including premarket and after-hours,
 * New York time. Written after the close for every stock the scanner showed that day, so that in a few months there
 * are enough real small-cap days to backtest the small-cap rules on. Read-only towards IBKR: market data only.
 */
public final class BarHistory {

    public static final String HEADER = "time_ny,open,high,low,close,volume";

    private final Path dir;
    private final ZoneId zone;

    public BarHistory(Path dir, ZoneId zone) {
        this.dir = dir;
        this.zone = zone;
    }

    public Path file(LocalDate day, String symbol) {
        return dir.resolve(day.toString()).resolve(symbol + ".csv");
    }

    public boolean has(LocalDate day, String symbol) {
        return Files.exists(file(day, symbol));
    }

    /** Saves the bars; an empty list writes nothing, so a later catch-up tries that stock again. */
    public void save(LocalDate day, String symbol, List<Candle> bars) {
        if (bars.isEmpty()) return;
        List<String> out = new ArrayList<>();
        out.add(HEADER);
        for (Candle b : bars) {
            out.add(String.join(",", b.start().atZone(zone).toLocalDateTime().toString(), b.open().toPlainString(),
                    b.high().toPlainString(), b.low().toPlainString(), b.close().toPlainString(),
                    Long.toString(b.volume())));
        }
        Path f = file(day, symbol);
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(symbol + ".csv.tmp");
            Files.write(tmp, out);
            Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads a saved day back, for a future backtest. Empty if the file isn't there. */
    public List<Candle> load(LocalDate day, String symbol) {
        Path f = file(day, symbol);
        List<Candle> out = new ArrayList<>();
        if (!Files.exists(f)) return out;
        try {
            for (String line : Files.readAllLines(f)) {
                if (line.isBlank() || line.startsWith("time_ny")) continue;
                String[] c = line.split(",");
                Instant t = ZonedDateTime.of(java.time.LocalDateTime.parse(c[0]), zone).toInstant();
                out.add(new Candle(t, new BigDecimal(c[1]), new BigDecimal(c[2]), new BigDecimal(c[3]),
                        new BigDecimal(c[4]), Long.parseLong(c[5])));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }
}
