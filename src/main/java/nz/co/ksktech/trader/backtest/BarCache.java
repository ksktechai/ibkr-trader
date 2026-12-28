package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.core.Candle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** One CSV per symbol and session under the data folder, so history is fetched from IBKR only once. */
public final class BarCache {

    private final Path root;

    public BarCache(Path root) {
        this.root = root;
    }

    public Optional<List<Candle>> read(String symbol, LocalDate day) {
        Path f = file(symbol, day);
        if (!Files.exists(f)) return Optional.empty();
        try {
            List<Candle> bars = new ArrayList<>();
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                if (line.isBlank() || line.startsWith("start")) continue;
                String[] c = line.split(",");
                bars.add(new Candle(Instant.ofEpochSecond(Long.parseLong(c[0])), new BigDecimal(c[1]),
                        new BigDecimal(c[2]), new BigDecimal(c[3]), new BigDecimal(c[4]), Long.parseLong(c[5])));
            }
            return Optional.of(bars);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void write(String symbol, LocalDate day, List<Candle> bars) {
        Path f = file(symbol, day);
        StringBuilder sb = new StringBuilder("start_epoch,open,high,low,close,volume\n");
        for (Candle b : bars) {
            sb.append(b.start().getEpochSecond()).append(',').append(b.open().toPlainString()).append(',')
                    .append(b.high().toPlainString()).append(',').append(b.low().toPlainString()).append(',')
                    .append(b.close().toPlainString()).append(',').append(b.volume()).append('\n');
        }
        try {
            Files.createDirectories(f.getParent());
            Files.writeString(f, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Path file(String symbol, LocalDate day) {
        return root.resolve(symbol).resolve(day + ".csv");
    }
}
