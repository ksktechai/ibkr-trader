package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.research.MonteCarlo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Forward record of one idea found by looking at the range study (docs/STRATEGY.md): SPY, 15-minute range, both
 * ways, out when a bar closes back inside the range. Every trading day the day's 5-minute bars are run through the
 * unchanged study rules and one row is written to a CSV. No orders, ever. The pass mark is fixed here, before the
 * first day: once {@link #JUDGE_AFTER} trades are recorded, PASS needs the average R after the stressed cost AND
 * the Monte Carlo cautious (5%) average of those stressed results above zero. The verdict is final; changing the
 * rules means a new {@link #VERSION} and starting again from zero.
 */
public final class ForwardRecord {

    public static final String VERSION = "spy-chart-exit-v1";
    public static final String SYMBOL = "SPY";
    public static final RangeBreakoutStudy.Variant VARIANT = RangeBreakoutStudy.Variant.preRegistered().get(3);
    public static final double COST = 0.01;          // the study's cost per share, each way
    public static final double STRESSED_COST = 0.03; // what the verdict uses: three times the study's cost
    public static final int JUDGE_AFTER = 125;       // trades, about six months
    /** The study's data ended on 2026-12-21: only days after that are unseen and may be recorded. */
    public static final LocalDate FIRST_DAY = LocalDate.of(2026, 12, 22);

    static final String HEADER = "date,version,direction,entry,stop,exit,reason,r,r_stressed";

    /** One recorded day; {@code direction} is 0 on a day without a trade. */
    public record Row(LocalDate date, String version, int direction, double entry, double stop, double exit,
                      String reason, double r, double rStressed) {
        boolean traded() {
            return direction != 0;
        }
    }

    /** Where the record stands. {@code verdict} is COLLECTING, PASS or FAIL. */
    public record Stats(int days, int trades, double avgR, double avgStressed, double totalStressed,
                        MonteCarlo.Result mc, String verdict) {
        public String line() {
            if (trades == 0) return "SPY forward record (" + VERSION + "): " + days + " day(s), no trades yet.";
            String s = String.format("SPY forward record (%s): %d day(s), %d trade(s), avg %+.3fR (%+.3fR at 3 cents a "
                    + "share), total %+.1fR. ", VERSION, days, trades, avgR, avgStressed, totalStressed);
            return s + switch (verdict) {
                case "PASS" -> "PASS: the pass mark is met (next step only with the owner: paper orders).";
                case "FAIL" -> "FAIL: the pass mark is not met; drop the idea.";
                default -> "Collecting: judged at " + JUDGE_AFTER + " trades.";
            };
        }
    }

    private final Path csv;
    private final ZoneId zone;

    public ForwardRecord(Path csv, ZoneId zone) {
        this.csv = csv;
        this.zone = zone;
    }

    /** True when every bar is from the session's own day. Asked for a holiday, IBKR answers with the day before. */
    public static boolean ownBars(Session s, ZoneId zone) {
        return s.bars().stream().allMatch(b -> b.start().atZone(zone).toLocalDate().equals(s.date()));
    }

    /**
     * Runs the rules on one finished session; returns the row, written unless the day is already there. Bars of any
     * other day are never accepted, not even one.
     */
    public synchronized Optional<Row> record(Session s) {
        if (s.bars().isEmpty() || s.date().isBefore(FIRST_DAY)) return Optional.empty();
        if (!ownBars(s, zone) || has(s.date())) return Optional.empty();
        Row row = compute(s, zone);
        append(row);
        return Optional.of(row);
    }

    static Row compute(Session s, ZoneId zone) {
        var t = RangeBreakoutStudy.simulate(VARIANT, SYMBOL, s, zone, COST);
        if (t.isEmpty()) return new Row(s.date(), VERSION, 0, 0, 0, 0, "no signal", 0, 0);
        var st = RangeBreakoutStudy.simulate(VARIANT, SYMBOL, s, zone, STRESSED_COST).orElseThrow();
        var x = t.get();
        return new Row(s.date(), VERSION, x.direction(), x.entry(), x.stop(), x.exit(), x.reason(), x.r(), st.r());
    }

    public synchronized boolean has(LocalDate date) {
        return rows().stream().anyMatch(r -> r.date().equals(date));
    }

    public synchronized List<Row> rows() {
        if (!Files.exists(csv)) return List.of();
        try {
            List<Row> out = new ArrayList<>();
            for (String line : Files.readAllLines(csv)) {
                if (line.isBlank() || line.startsWith("date,")) continue;
                String[] f = line.split(",", -1);
                if (f.length < 9) continue;
                out.add(new Row(LocalDate.parse(f[0]), f[1], f[2].equals("long") ? 1 : f[2].equals("short") ? -1 : 0,
                        num(f[3]), num(f[4]), num(f[5]), f[6], num(f[7]), num(f[8])));
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Only rows of the current {@link #VERSION} count. */
    public synchronized Stats stats() {
        List<Row> mine = rows().stream().filter(r -> r.version().equals(VERSION)).toList();
        List<Row> trades = mine.stream().filter(Row::traded).toList();
        int n = trades.size();
        double avg = n == 0 ? 0 : trades.stream().mapToDouble(Row::r).average().orElse(0);
        double total = trades.stream().mapToDouble(Row::rStressed).sum();
        double avgS = n == 0 ? 0 : total / n;
        MonteCarlo.Result mc = n == 0 ? null : MonteCarlo.run(
                trades.stream().map(r -> new MonteCarlo.Trade(r.date(), r.rStressed())).toList(), 2000, 20261223L);
        String verdict = n < JUDGE_AFTER ? "COLLECTING"
                : avgS > 0 && mc.p5MeanPerTrade() > 0 ? "PASS" : "FAIL";
        return new Stats(mine.size(), n, avg, avgS, total, mc, verdict);
    }

    private void append(Row r) {
        try {
            Files.createDirectories(csv.getParent());
            if (!Files.exists(csv)) Files.writeString(csv, HEADER + "\n");
            String dir = r.direction() > 0 ? "long" : r.direction() < 0 ? "short" : "none";
            Files.writeString(csv, String.join(",", r.date().toString(), r.version(), dir, fmt(r.entry()),
                    fmt(r.stop()), fmt(r.exit()), r.reason(), fmt(r.r()), fmt(r.rStressed())) + "\n",
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static double num(String s) {
        return s.isBlank() ? 0 : Double.parseDouble(s);
    }

    private static String fmt(double d) {
        return d == 0 ? "" : String.format(java.util.Locale.ROOT, "%.3f", d);
    }
}
