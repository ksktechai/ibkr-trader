package nz.co.ksktech.tiger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * One file per underlying per day: {@code <dir>/DATE/SYMBOL.csv}, one row per option. This is the options history
 * a future backtest reads; nobody keeps it for us, so the collector does.
 */
public final class SnapshotWriter {

    public static final String HEADER = "snapshot_ny,underlying,underlying_price,price_source,expiry,days,strike,right,bid,ask,mid,"
            + "last,volume,open_interest,iv,delta,gamma,theta,vega,multiplier";

    private final Path dir;
    private final ZoneId zone;

    public SnapshotWriter(Path dir, ZoneId zone) {
        this.dir = dir;
        this.zone = zone;
    }

    public Path file(LocalDate day, String symbol) {
        return dir.resolve(day.toString()).resolve(symbol + ".csv");
    }

    public void write(LocalDate day, String symbol, double spot, boolean delayedSpot, Instant at,
                      List<OptionQuote> quotes) {
        List<String> out = new ArrayList<>();
        out.add(HEADER);
        String time = at.atZone(zone).toLocalDateTime().withNano(0).toString();
        quotes.stream()
                .sorted(Comparator.comparing(OptionQuote::expiry).thenComparing(OptionQuote::strike)
                        .thenComparing(OptionQuote::right))
                .forEach(q -> out.add(String.join(",", time, symbol, num(spot), delayedSpot ? "delayed" : "realtime",
                        q.expiry().toString(),
                        Long.toString(ChronoUnit.DAYS.between(day, q.expiry())), q.strike().toPlainString(),
                        q.right(), num(q.bid()), num(q.ask()), num(q.mid()), num(q.last()), num(q.volume()),
                        num(q.openInterest()), num(q.impliedVol()), num(q.delta()), num(q.gamma()), num(q.theta()),
                        num(q.vega()), num(q.multiplier()))));
        Path f = file(day, symbol);
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(symbol + ".csv.tmp");
            Files.write(tmp, out);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String num(Number n) {
        if (n == null) return "";
        if (n instanceof Double d) return d.isNaN() || d.isInfinite() ? "" : java.math.BigDecimal.valueOf(d)
                .stripTrailingZeros().toPlainString();
        return n.toString();
    }
}
