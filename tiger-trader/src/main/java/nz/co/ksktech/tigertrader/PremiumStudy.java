package nz.co.ksktech.tigertrader;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;

/**
 * Was the premium worth it? For every spread the exit study follows: the swing the options expected when it was opened, and the
 * swing that came (docs/PREMIUM-STUDY.md, registered before the first result). Log only: it sees the market through {@link Feed},
 * which can't send an order.
 *
 * <p>A swing is volatility x sqrt(time) as a fraction of the price, so expected and real compare without a calendar.
 */
public final class PremiumStudy implements ExitStudy.Listener {

    /** All the study can ask for: prices. */
    public interface Feed {
        Broker.Spot spot(String underlying);

        List<Broker.DayClose> closesFrom(String underlying, LocalDate from, LocalDate today);
    }

    static final int MIN_SPREADS = 60, MIN_WEEKS = 30, MIN_HALF = 10, BLOCK_WEEKS = 6, RUNS = 10_000;
    static final double CAUTIOUS = 0.025;
    /** After this many days without usable closes a spread is left out. */
    static final int GIVE_UP_DAYS = 30;
    private static final long SEED = 20261226L;
    private static final int TRIES = 3;
    /** The longest normal pause between two sessions: a weekend with a holiday next to it. */
    private static final int MAX_GAP_DAYS = 4;
    /** A bigger first move means the entry price and the closes are not on the same footing (a share split). */
    private static final double MAX_FIRST_MOVE = 0.20;
    /** The strikes either side of the price must be this close to it. */
    private static final double MAX_STRIKE_AWAY = 0.01;
    static final String HEADER = "source,underlying,opened_on,expiry,short_strike,long_strike,rules,price,expected,expected_short_put,real,last_close";

    /** What the options expected: at today's price, and at the strike of the put that is sold. */
    record Expected(double atPrice, double atShortPut) {
    }

    /** One spread. {@code real} and {@code lastClose} are null until its expiry is over. */
    record Row(String source, String underlying, LocalDate openedOn, LocalDate expiry, BigDecimal shortStrike, BigDecimal longStrike,
               String rules, double price, double expected, double expectedShort, Double real, Double lastClose) {

        String key() {
            return String.join(" ", source, underlying, openedOn.toString(), expiry.toString(), Position.plain(shortStrike), Position.plain(longStrike));
        }

        boolean finished() {
            return real != null;
        }

        boolean leftOut(LocalDate today) {
            return !finished() && today.isAfter(expiry.plusDays(GIVE_UP_DAYS));
        }

        LocalDate week() {
            return ExitStudy.monday(openedOn);
        }

        /** Expected minus real: above zero, the premium paid for more swing than came. */
        double margin() {
            return expected - real;
        }

        double yearly() {
            return expected / Math.sqrt(ChronoUnit.DAYS.between(openedOn, expiry) / 365.0);
        }

        Row ended(double swing, double close) {
            return new Row(source, underlying, openedOn, expiry, shortStrike, longStrike, rules, price, expected, expectedShort, swing, close);
        }

        String line() {
            return String.join(",", source, underlying, openedOn.toString(), expiry.toString(), Position.plain(shortStrike), Position.plain(longStrike),
                    rules, num(price, 2), num(expected, 5), num(expectedShort, 5), real == null ? "" : num(real, 5), lastClose == null ? "" : num(lastClose, 2));
        }

        static Row parse(String line) {
            String[] f = line.split(",", -1);
            return new Row(f[0], f[1], LocalDate.parse(f[2]), LocalDate.parse(f[3]), new BigDecimal(f[4]), new BigDecimal(f[5]), f[6],
                    Double.parseDouble(f[7]), Double.parseDouble(f[8]), Double.parseDouble(f[9]), f[10].isEmpty() ? null : Double.valueOf(f[10]),
                    f[11].isEmpty() ? null : Double.valueOf(f[11]));
        }

        private static String num(double v, int digits) {
            return String.format(Locale.ROOT, "%." + digits + "f", v);
        }
    }

    private final Path file;
    private final List<Rules> symbols;
    private final Feed feed;
    private final Consumer<String> log;
    private final ZoneId zone;
    private LocalDate day;
    private int tries;
    private final Set<String> asked = new HashSet<>();

    public PremiumStudy(Path dataDir, List<Rules> symbols, Feed feed, Consumer<String> log, ZoneId zone) {
        this.file = dataDir.resolve("premium").resolve("spreads.csv");
        this.symbols = symbols;
        this.feed = feed;
        this.log = log;
        this.zone = zone;
    }

    // ---- when a spread opens -------------------------------------------------------------------------------

    /** Called by the exit study on a spread's first day, at every look; the first look with trusted prices counts. Never throws. */
    @Override
    public void opened(ExitStudy.Followed f, List<OptionQuote> chain, OptionalDouble price) {
        try {
            List<Row> all = load();
            if (all.stream().anyMatch(r -> r.key().equals(f.key()))) return;
            Optional<Rules> rules = symbols.stream().filter(r -> r.underlying().equals(f.underlying)).findFirst();
            if (rules.isEmpty()) return;
            Optional<Expected> e = expected(chain, f.expiry, f.shortStrike, rules.get().maxLegSpread());
            if (e.isEmpty()) {
                log.accept("[premium] " + f.key() + ": no expected swing from these option prices, next look tries again");
                return;
            }
            double now = price.isPresent() ? price.getAsDouble() : feed.spot(f.underlying).price();
            if (!Double.isFinite(now) || now <= 0) return;
            all.add(new Row(f.source, f.underlying, f.openedOn, f.expiry, f.shortStrike, f.longStrike, f.rules, now, e.get().atPrice(),
                    e.get().atShortPut(), null, null));
            save(all);
            log.accept(String.format("[premium] %s: the options expect a swing of %s until expiry (%s at the put we sell)", f.key(),
                    percent(e.get().atPrice()), percent(e.get().atShortPut())));
        } catch (IOException | RuntimeException e) {
            log.accept("[premium] " + f.key() + " not written down: " + e.getMessage());
        }
    }

    /** Empty unless the whole chain can be trusted ({@link LiveDelta#assess}) and has clean puts on both sides of the price. */
    static Optional<Expected> expected(List<OptionQuote> chain, LocalDate expiry, BigDecimal shortStrike, double maxWidth) {
        LiveDelta.Check check = LiveDelta.assess(chain, expiry, maxWidth);
        if (!check.ok()) return Optional.empty();
        double f = check.forward();
        OptionQuote below = null, above = null, sold = null;
        for (OptionQuote q : check.chain()) {
            if (!"PUT".equals(q.right()) || !expiry.equals(q.expiry()) || q.strike() == null || !q.hasMarket() || q.width() > maxWidth + 1e-9) continue;
            double k = q.strike().doubleValue();
            if (q.strike().compareTo(shortStrike) == 0) sold = q;
            if (Math.abs(k - f) > f * MAX_STRIKE_AWAY) continue;
            if (k <= f && (below == null || k > below.strike().doubleValue())) below = q;
            if (k >= f && (above == null || k < above.strike().doubleValue())) above = q;
        }
        if (below == null || above == null || sold == null) return Optional.empty();
        OptionalDouble lo = swing(f, below), hi = swing(f, above), s = swing(f, sold);
        if (lo.isEmpty() || hi.isEmpty() || s.isEmpty()) return Optional.empty();
        double from = below.strike().doubleValue(), to = above.strike().doubleValue();
        double share = to > from ? (f - from) / (to - from) : 0;
        return Optional.of(new Expected(lo.getAsDouble() + share * (hi.getAsDouble() - lo.getAsDouble()), s.getAsDouble()));
    }

    /** The volatility x sqrt(time) that gives this put its price. Kept apart from LiveDelta's own search, which picks real strikes. */
    private static OptionalDouble swing(double forward, OptionQuote put) {
        double strike = put.strike().doubleValue(), price = (put.bid() + put.ask()) / 2;
        double lo = 1e-6, hi = 3.0;
        if (price <= Math.max(strike - forward, 0) || LiveDelta.putPrice(forward, strike, hi) < price) return OptionalDouble.empty();
        for (int i = 0; i < 100; i++) {
            double mid = (lo + hi) / 2;
            if (LiveDelta.putPrice(forward, strike, mid) > price) hi = mid;
            else lo = mid;
        }
        return OptionalDouble.of((lo + hi) / 2);
    }

    // ---- after its expiry ----------------------------------------------------------------------------------

    /** Called every minute, last; asks for closes once a day, and only when a spread's expiry is over. Never throws. */
    public void cycle(ZonedDateTime now) {
        ZonedDateTime ny = now.withZoneSameInstant(zone);
        LocalDate today = ny.toLocalDate();
        if (today.getDayOfWeek().getValue() > 5 || ny.toLocalTime().isBefore(LocalTime.of(9, 50))) return;
        if (!today.equals(day)) {
            day = today;
            tries = 0;
            asked.clear();
        }
        if (tries >= TRIES) return;
        tries++;
        try {
            finish(today);
            tries = TRIES;
        } catch (IOException | RuntimeException e) {
            log.accept("[premium] closes not read: " + e.getMessage());
        }
    }

    private void finish(LocalDate today) throws IOException {
        List<Row> all = load();
        Map<String, List<Row>> due = new TreeMap<>();
        for (Row r : all) {
            if (!r.finished() && today.isAfter(r.expiry()) && !r.leftOut(today) && !asked.contains(r.underlying())) {
                due.computeIfAbsent(r.underlying(), k -> new ArrayList<>()).add(r);
            }
        }
        for (Map.Entry<String, List<Row>> d : due.entrySet()) {
            LocalDate from = d.getValue().stream().map(Row::openedOn).min(Comparator.naturalOrder()).orElseThrow();
            List<Broker.DayClose> closes = feed.closesFrom(d.getKey(), from, today);
            asked.add(d.getKey());
            for (Row r : d.getValue()) {
                List<Broker.DayClose> own = closes.stream().filter(c -> !c.day().isBefore(r.openedOn()) && !c.day().isAfter(r.expiry()))
                        .sorted(Comparator.comparing(Broker.DayClose::day)).toList();
                OptionalDouble real = real(r.price(), own, r.openedOn(), r.expiry());
                if (real.isEmpty()) {
                    log.accept("[premium] " + r.key() + ": the daily closes are incomplete or don't fit, trying again tomorrow");
                    continue;
                }
                Row done = r.ended(real.getAsDouble(), own.getLast().close());
                all.set(all.indexOf(r), done);
                log.accept(String.format("[premium] %s: expected %s, real %s", r.key(), percent(done.expected()), percent(done.real())));
            }
            save(all);
        }
    }

    /** The swing from {@code price} through every close to the expiry day's, or empty when the closes don't cover those days. */
    static OptionalDouble real(double price, List<Broker.DayClose> closes, LocalDate from, LocalDate expiry) {
        if (closes.isEmpty() || !closes.getFirst().day().equals(from) || !closes.getLast().day().equals(expiry)) return OptionalDouble.empty();
        double sum = 0, last = price;
        LocalDate before = from;
        for (Broker.DayClose c : closes) {
            if (!Double.isFinite(c.close()) || c.close() <= 0 || ChronoUnit.DAYS.between(before, c.day()) > MAX_GAP_DAYS) return OptionalDouble.empty();
            double move = Math.log(c.close() / last);
            if (c.day().equals(from) && Math.abs(move) > MAX_FIRST_MOVE) return OptionalDouble.empty();
            sum += move * move;
            last = c.close();
            before = c.day();
        }
        return OptionalDouble.of(Math.sqrt(sum));
    }

    // ---- file ----------------------------------------------------------------------------------------------

    private List<Row> load() throws IOException {
        List<Row> out = new ArrayList<>();
        if (Files.exists(file)) for (String line : Files.readAllLines(file)) {
            if (!line.isBlank() && !line.startsWith("source,")) out.add(Row.parse(line));
        }
        return out;
    }

    /** Replaced in one step, so a stop can't leave half a file. */
    private void save(List<Row> all) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        List<String> lines = new ArrayList<>(List.of(HEADER));
        all.forEach(r -> lines.add(r.line()));
        Files.write(tmp, lines);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    // ---- report --------------------------------------------------------------------------------------------

    /** The study so far, from the saved files only. */
    static String report(Path dataDir, String version, LocalDate today) {
        try {
            Map<String, Double> results = new HashMap<>();
            for (ExitStudy.Followed f : ExitStudy.saved(dataDir)) {
                if (f.ends.containsKey(ExitStudy.Variant.CURRENT)) results.put(f.key(), f.pnl(ExitStudy.Variant.CURRENT));
            }
            return report(new PremiumStudy(dataDir, List.of(), null, s -> { }, ZoneId.of("America/New_York")).load(), results, version, today);
        } catch (IOException | RuntimeException e) {
            return "Premium study: cannot read its files (" + e.getMessage() + ")";
        }
    }

    /** @param results what each spread made under the bot's present exits, by {@link Row#key()} */
    static String report(List<Row> all, Map<String, Double> results, String version, LocalDate today) {
        StringBuilder sb = new StringBuilder("Premium study: was the premium worth it? (log only, no orders; docs/PREMIUM-STUDY.md):");
        if (all.isEmpty()) return sb.append(" nothing written down yet.").toString();
        List<Row> practice = all.stream().filter(r -> r.source().equals(ExitStudy.PRACTICE) && r.rules().equals(version))
                .sorted(Comparator.comparing(Row::openedOn).thenComparing(Row::underlying)).toList();
        List<Row> done = practice.stream().filter(Row::finished).toList();
        long out = practice.stream().filter(r -> r.leftOut(today)).count();
        sb.append(String.format("%n  practice spreads: %d finished, %d waiting for their expiry, %d left out (no usable closes)", done.size(),
                practice.size() - done.size() - out, out));
        long other = all.stream().filter(r -> r.source().equals(ExitStudy.PRACTICE) && !r.rules().equals(version)).count();
        if (other > 0) sb.append(", ").append(other).append(" under other rules (not counted)");
        swings(sb, done);
        List<Row> bot = all.stream().filter(r -> r.source().equals(ExitStudy.BOT)).toList();
        if (!bot.isEmpty()) {
            List<Row> botDone = bot.stream().filter(Row::finished).toList();
            sb.append(String.format("%n  the bot's own spreads (not judged): %d finished of %d", botDone.size(), bot.size()));
            swings(sb, botDone);
        }
        Optional<List<Row>> sample = sample(practice, today);
        if (sample.isEmpty()) {
            return sb.append(String.format("%n  TOO EARLY to judge: %d of %d spreads, %d of %d entry weeks. Don't act on these numbers.",
                    done.size(), MIN_SPREADS, weeks(done), MIN_WEEKS)).toString();
        }
        List<Row> judged = sample.get();
        sb.append(String.format("%n  JUDGED ONCE, on the first %d spreads (entered %s to %s):", judged.size(), judged.getFirst().openedOn(),
                judged.getLast().openedOn()));
        sb.append("\n  ").append(judgePremium(judged)).append("\n  ").append(judgeCalm(judged, results));
        return sb.append("\n  No rule changes because of this: the owner decides.").toString();
    }

    private static void swings(StringBuilder sb, List<Row> done) {
        if (done.isEmpty()) return;
        sb.append(String.format("%n    average swing to expiry: expected %s (%s at the put we sell), real %s; expected was bigger in %d of %d; worst: real %s "
                        + "where %s was expected", percent(mean(done, Row::expected)), percent(mean(done, Row::expectedShort)), percent(mean(done, Row::real)),
                done.stream().filter(r -> r.margin() > 0).count(), done.size(),
                percent(worst(done).real()), percent(worst(done).expected())));
    }

    private static Row worst(List<Row> done) {
        return done.stream().min(Comparator.comparingDouble(Row::margin)).orElseThrow();
    }

    /** The first whole entry weeks that meet the sample conditions, or empty. A later spread never changes them. */
    static Optional<List<Row>> sample(List<Row> practice, LocalDate today) {
        Map<LocalDate, List<Row>> byWeek = new TreeMap<>();
        practice.forEach(r -> byWeek.computeIfAbsent(r.week(), k -> new ArrayList<>()).add(r));
        List<Row> out = new ArrayList<>();
        for (Map.Entry<LocalDate, List<Row>> w : byWeek.entrySet()) {
            if (!ExitStudy.monday(today).isAfter(w.getKey())) return Optional.empty();   // the week can still get a spread
            for (Row r : w.getValue()) {
                if (r.finished()) out.add(r);
                else if (!r.leftOut(today)) return Optional.empty();
            }
            if (out.size() >= MIN_SPREADS && weeks(out) >= MIN_WEEKS) return Optional.of(out);
        }
        return Optional.empty();
    }

    static String judgePremium(List<Row> sample) {
        double better = mean(sample, Row::margin);
        double cautious = cautious(sample, l -> mean(l, Row::margin));
        return String.format("Was the premium worth it? %s. Expected minus real: %+.2f points on average, cautious end %+.2f",
                better > 0 && cautious > 0 ? "YES (this is before fees; the scorecard judges the money)" : "NOT SHOWN", better * 100, cautious * 100);
    }

    static String judgeCalm(List<Row> sample, Map<String, Double> results) {
        Set<String> calm = calm(sample);
        List<Row> known = sample.stream().filter(r -> results.containsKey(r.key())).toList();
        long quiet = known.stream().filter(r -> calm.contains(r.key())).count();
        if (quiet < MIN_HALF || known.size() - quiet < MIN_HALF) return "Are calm markets worse? NOT SHOWN: too few spreads with a result";
        ToDoubleFunction<List<Row>> gap = l -> {
            List<Row> a = l.stream().filter(r -> calm.contains(r.key())).toList(), b = l.stream().filter(r -> !calm.contains(r.key())).toList();
            // a resample of one kind only says nothing about the difference
            return a.isEmpty() || b.isEmpty() ? 0 : mean(b, r -> results.get(r.key())) - mean(a, r -> results.get(r.key()));
        };
        double worse = gap.applyAsDouble(known), cautious = cautious(known, gap);
        return String.format("Are calm markets worse? %s. Average result calm %s, lively %s; difference %s, cautious end %s",
                worse > 0 && cautious > 0 ? "YES" : "NOT SHOWN", Trader.money(mean(known.stream().filter(r -> calm.contains(r.key())).toList(), r -> results.get(r.key()))),
                Trader.money(mean(known.stream().filter(r -> !calm.contains(r.key())).toList(), r -> results.get(r.key()))), Trader.money(worse), Trader.money(cautious));
    }

    /** The lower half of each symbol's spreads by expected swing at a yearly rate; with an odd number the middle one is calm. */
    static Set<String> calm(List<Row> sample) {
        Map<String, List<Row>> bySymbol = new TreeMap<>();
        sample.forEach(r -> bySymbol.computeIfAbsent(r.underlying(), k -> new ArrayList<>()).add(r));
        Set<String> out = new HashSet<>();
        for (List<Row> l : bySymbol.values()) {
            l.sort(Comparator.comparingDouble(Row::yearly).thenComparing(Row::openedOn));
            l.subList(0, (l.size() + 1) / 2).forEach(r -> out.add(r.key()));
        }
        return out;
    }

    /** What 97.5% of the resamples beat: runs of neighbouring entry weeks, drawn with replacement. */
    static double cautious(List<Row> sample, ToDoubleFunction<List<Row>> measure) {
        Map<LocalDate, List<Row>> byWeek = new TreeMap<>();
        sample.forEach(r -> byWeek.computeIfAbsent(r.week(), k -> new ArrayList<>()).add(r));
        List<List<Row>> weeks = new ArrayList<>(byWeek.values());
        SplittableRandom rnd = new SplittableRandom(SEED);
        double[] values = new double[RUNS];
        for (int run = 0; run < RUNS; run++) {
            List<Row> drawn = new ArrayList<>();
            int taken = 0;
            while (taken < weeks.size()) {
                int from = rnd.nextInt(weeks.size());
                for (int i = 0; i < BLOCK_WEEKS && taken < weeks.size(); i++, taken++) drawn.addAll(weeks.get((from + i) % weeks.size()));
            }
            values[run] = measure.applyAsDouble(drawn);
        }
        Arrays.sort(values);
        return MonteCarlo.percentile(values, CAUTIOUS);
    }

    private static long weeks(List<Row> l) {
        return l.stream().map(Row::week).distinct().count();
    }

    private static double mean(List<Row> l, ToDoubleFunction<Row> v) {
        return l.stream().mapToDouble(v).average().orElse(0);
    }

    private static String percent(double v) {
        return String.format("%.1f%%", v * 100);
    }
}
