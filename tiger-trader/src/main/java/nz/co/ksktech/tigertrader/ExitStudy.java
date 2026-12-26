package nz.co.ksktech.tigertrader;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Follows the same spreads under three sets of exits and writes down what each would have made (docs/EXIT-STUDY.md, registered
 * before the first result). Log only: it sees the market through {@link Feed}, which can't send an order.
 */
public final class ExitStudy {

    /** All the study can ask for: prices. */
    public interface Feed {
        /** The latest trade of the symbol, to know that the market is open today. */
        Broker.Spot spot(String underlying);

        List<Double> dailyCloses(String underlying, int days, LocalDate today);

        List<LocalDate> expirations(String underlying);

        List<OptionQuote> chain(String underlying, LocalDate expiry);
    }

    /** Told about a spread on the day it was opened, with the prices the study looked at anyway. Must never throw. */
    public interface Listener {
        /** @param price the fund's price, when the study has just asked for it */
        void opened(Followed f, List<OptionQuote> chain, OptionalDouble price);
    }

    public enum Variant {
        CURRENT("current"), NO_STOP("no stop"), HOLD("hold");

        final String text;

        Variant(String text) {
            this.text = text;
        }
    }

    /** How one variant ended: when, at what cost per share, with how many orders in all. */
    record End(LocalDate day, double cost, int orders, String reason) {
    }

    static final String PRACTICE = "practice", BOT = "bot";
    static final int MIN_SPREADS = 60, MIN_WEEKS = 30, MIN_STOPS = 10, MIN_STOP_WEEKS = 3, BLOCK_WEEKS = 6, RUNS = 10_000;
    static final double CAUTIOUS = 0.025, MAX_DROP_RATIO = 1.25;
    private static final long SEED = 20261224L;
    /** The trading loop waits for a round, so a slow one stops here and goes on at the next look. */
    static final long ROUND_NANOS = 60_000_000_000L;
    private static final int TRIES = 3;
    static final String HEADER = "source,underlying,opened_on,expiry,short_strike,long_strike,credit,rules,looks,worst_cost,"
            + "current_day,current_cost,current_orders,current_reason,no_stop_day,no_stop_cost,no_stop_orders,no_stop_reason,"
            + "hold_day,hold_cost,hold_orders,hold_reason";

    /** One spread and what has become of it under each variant. */
    static final class Followed {
        final String source, underlying, rules;
        final LocalDate openedOn, expiry;
        final BigDecimal shortStrike, longStrike;
        final double credit;
        int looks;
        double worstCost;
        final Map<Variant, End> ends = new EnumMap<>(Variant.class);

        Followed(String source, String underlying, LocalDate openedOn, LocalDate expiry, BigDecimal shortStrike, BigDecimal longStrike,
                 double credit, String rules) {
            this.source = source;
            this.underlying = underlying;
            this.openedOn = openedOn;
            this.expiry = expiry;
            this.shortStrike = shortStrike;
            this.longStrike = longStrike;
            this.credit = credit;
            this.rules = rules;
        }

        String key() {
            return String.join(" ", source, underlying, openedOn.toString(), expiry.toString(), Position.plain(shortStrike), Position.plain(longStrike));
        }

        boolean finished() {
            return ends.size() == Variant.values().length;
        }

        /** Over, but a variant never got its last price. */
        boolean missed(LocalDate today) {
            return !finished() && today.isAfter(expiry);
        }

        LocalDate week() {
            return monday(openedOn);
        }

        double pnl(Variant v) {
            End e = ends.get(v);
            return Prices.round((credit - e.cost()) * 100 - e.orders() * Settlement.ASSUMED_FEE);
        }

        String row() {
            StringBuilder sb = new StringBuilder(String.join(",", source, underlying, openedOn.toString(), expiry.toString(),
                    Position.plain(shortStrike), Position.plain(longStrike), num(credit), rules, Integer.toString(looks), num(worstCost)));
            for (Variant v : Variant.values()) {
                End e = ends.get(v);
                sb.append(e == null ? ",,,," : "," + e.day() + "," + num(e.cost()) + "," + e.orders() + "," + e.reason());
            }
            return sb.toString();
        }

        static Followed parse(String line) {
            String[] f = line.split(",", -1);
            Followed s = new Followed(f[0], f[1], LocalDate.parse(f[2]), LocalDate.parse(f[3]), new BigDecimal(f[4]), new BigDecimal(f[5]),
                    Double.parseDouble(f[6]), f[7]);
            s.looks = Integer.parseInt(f[8]);
            s.worstCost = Double.parseDouble(f[9]);
            for (Variant v : Variant.values()) {
                int i = 10 + 4 * v.ordinal();
                if (!f[i].isEmpty()) s.ends.put(v, new End(LocalDate.parse(f[i]), Double.parseDouble(f[i + 1]), Integer.parseInt(f[i + 2]), f[i + 3]));
            }
            return s;
        }

        private static String num(double v) {
            return String.format(java.util.Locale.ROOT, "%.2f", v);
        }
    }

    private final Path file;
    private final List<Rules> symbols;
    private final String version;
    private final Feed feed;
    private final Consumer<String> log;
    private final ZoneId zone;
    private final Map<String, LocalDate> triedOn = new HashMap<>();
    private Listener listener = (f, chain, price) -> { };
    private LocalDate openOn;
    private String slot = "";
    private int tries;

    public ExitStudy(Path dataDir, List<Rules> symbols, String version, Feed feed, Consumer<String> log, ZoneId zone) {
        this.file = dataDir.resolve("exits").resolve("spreads.csv");
        this.symbols = symbols;
        this.version = version;
        this.feed = feed;
        this.log = log;
        this.zone = zone;
    }

    public ExitStudy tell(Listener listener) {
        this.listener = listener;
        return this;
    }

    static LocalDate monday(LocalDate d) {
        return d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    private static LocalTime lastLook(LocalDate day) {
        return EarlyClose.on(day) ? EarlyClose.CLOSE.minusMinutes(15) : LocalTime.of(15, 45);
    }

    /** The look that is due: 09:45, 10:15 ... 15:45, or null outside them. */
    static LocalTime due(LocalDate day, LocalTime t) {
        LocalTime last = lastLook(day);
        if (day.getDayOfWeek().getValue() > 5 || t.isBefore(LocalTime.of(9, 45)) || t.isAfter(last.plusMinutes(13))) return null;
        LocalTime from = LocalTime.of(9, 45);
        return from.plusMinutes(ChronoUnit.MINUTES.between(from, t) / 30 * 30);
    }

    /**
     * Called every minute after the bot's own check; does something only when a look is due. Never throws, so nothing here can
     * disturb the trading loop. The first failed question ends the round; it is tried again a minute later, three times at most.
     */
    public void cycle(ZonedDateTime now, List<Position> botSpreads) {
        ZonedDateTime ny = now.withZoneSameInstant(zone);
        LocalDate today = ny.toLocalDate();
        LocalTime look = due(today, ny.toLocalTime());
        if (look == null) return;
        String thisSlot = today + " " + look;
        if (!thisSlot.equals(slot)) {
            slot = thisSlot;
            tries = 0;
        }
        if (tries >= TRIES) return;
        tries++;
        try {
            round(today, ny.toLocalTime(), botSpreads);
            tries = TRIES;
        } catch (IOException | RuntimeException e) {
            log.accept("[exits] look " + look + " not finished: " + e.getMessage());
        }
    }

    private void round(LocalDate today, LocalTime t, List<Position> botSpreads) throws IOException {
        long start = System.nanoTime();
        if (!today.equals(openOn)) {
            Broker.Spot s = feed.spot(symbols.getFirst().underlying());
            if (s.time() == null || !s.time().atZone(zone).toLocalDate().equals(today)) return;   // a holiday
            openOn = today;
        }
        List<Followed> all = load();
        for (Position p : botSpreads) {
            if (p.status() != Position.Status.OPEN) continue;
            Followed f = new Followed(BOT, p.underlying(), p.openedOn(), p.expiry(), p.shortStrike(), p.longStrike(), p.credit(), version);
            if (all.stream().noneMatch(x -> x.key().equals(f.key()))) all.add(f);
        }
        // the same prices for every spread of one chain, spreads near their end first
        Map<String, List<Followed>> chains = new TreeMap<>();
        for (Followed f : all) {
            if (!f.finished() && !f.missed(today)) chains.computeIfAbsent(f.expiry + " " + f.underlying, k -> new ArrayList<>()).add(f);
        }
        for (List<Followed> same : chains.values()) {
            if (System.nanoTime() - start > ROUND_NANOS) {
                log.accept("[exits] slow answers: the rest waits for the next look");
                return;
            }
            List<OptionQuote> chain = feed.chain(same.getFirst().underlying, same.getFirst().expiry);
            for (Followed f : same) look(f, chain, today, t);
            save(all);
            for (Followed f : same) if (f.openedOn.equals(today)) listener.opened(f, chain, OptionalDouble.empty());
        }
        if (!t.isBefore(LocalTime.of(10, 15))) {
            for (Rules r : symbols) {
                if (System.nanoTime() - start > ROUND_NANOS) return;
                if (today.equals(triedOn.get(r.underlying())) || all.stream().anyMatch(f -> f.source.equals(PRACTICE)
                        && f.underlying.equals(r.underlying()) && f.week().equals(monday(today)))) continue;
                triedOn.put(r.underlying(), today);
                Optional<Practice> p = practice(r, today);
                if (p.isPresent()) {
                    all.add(p.get().spread());
                    save(all);
                    listener.opened(p.get().spread(), p.get().chain(), OptionalDouble.of(p.get().price()));
                }
            }
        }
        if (!all.isEmpty()) save(all);
    }

    /** A new practice spread and the prices it was picked from. */
    private record Practice(Followed spread, List<OptionQuote> chain, double price) {
    }

    /** The spread the bot's rules would pick now (minimum credit at the mid, like the bot), booked at the worse side of the quotes. */
    private Optional<Practice> practice(Rules r, LocalDate today) {
        String u = r.underlying();
        double price = feed.spot(u).price();
        List<Double> closes = feed.dailyCloses(u, r.smaDays(), today);
        if (closes.size() < r.smaDays()) return none(u, "only " + closes.size() + " daily closes");
        double sma = closes.subList(closes.size() - r.smaDays(), closes.size()).stream().mapToDouble(Double::doubleValue).average().orElseThrow();
        if (price <= sma) return none(u, "below its " + r.smaDays() + "-day average");
        SpreadPicker picker = new SpreadPicker(r);
        Optional<LocalDate> expiry = picker.expiry(feed.expirations(u), today);
        if (expiry.isEmpty()) return none(u, "no fitting expiry");
        LiveDelta.Check check = LiveDelta.assess(feed.chain(u, expiry.get()), expiry.get(), r.maxLegSpread());
        if (!check.ok()) return none(u, "option prices can't be trusted: " + check.problem());
        SpreadPicker.Result picked = picker.pick(check.chain(), expiry.get());
        if (picked.candidate().isEmpty()) return none(u, picked.reason());
        SpreadPicker.Candidate c = picked.candidate().get();
        double credit = CloseCost.realCredit(c.shortPut(), c.longPut());
        Followed f = new Followed(PRACTICE, u, today, c.expiry(), c.shortStrike(), c.longStrike(), credit, version);
        log.accept(String.format("[exits] practice spread (no order): %s %s %s/%s, credit %.2f", u, f.expiry, Position.plain(f.shortStrike),
                Position.plain(f.longStrike), credit));
        return credit > 0 ? Optional.of(new Practice(f, check.chain(), price)) : none(u, "no credit left at bid/ask");
    }

    private Optional<Practice> none(String underlying, String why) {
        log.accept("[exits] no practice spread on " + underlying + " today: " + why);
        return Optional.empty();
    }

    private void look(Followed f, List<OptionQuote> chain, LocalDate today, LocalTime t) {
        OptionQuote s = find(chain, f.shortStrike), l = find(chain, f.longStrike);
        if (s == null || l == null || s.ask() == null || s.ask() <= 0) return;
        Optional<Rules> rules = symbols.stream().filter(r -> r.underlying().equals(f.underlying)).findFirst();
        if (rules.isEmpty()) return;
        boolean longBid = l.bid() != null && l.bid() > 0;
        double cost = Prices.round(s.ask() - (longBid ? l.bid() : 0));
        boolean trusted = CloseCost.of(s, l, rules.get().maxLegSpread()).real();
        f.looks++;
        if (trusted) f.worstCost = Math.max(f.worstCost, cost);
        ExitRule.Exit exit = new ExitRule(rules.get()).decide(f.credit, cost, f.expiry, today);
        int orders = longBid ? 4 : 3;
        if (exit == ExitRule.Exit.TIME || (trusted && exit != ExitRule.Exit.HOLD)) {
            end(f, Variant.CURRENT, new End(today, cost, orders, exit.name().toLowerCase().replace('_', ' ')));
            if (exit != ExitRule.Exit.STOP_LOSS) end(f, Variant.NO_STOP, new End(today, cost, orders, exit.name().toLowerCase().replace('_', ' ')));
        }
        if (today.equals(f.expiry) && !t.isBefore(lastLook(today))) end(f, Variant.HOLD, new End(today, cost, orders, "expiry day"));
    }

    private void end(Followed f, Variant v, End e) {
        if (f.ends.putIfAbsent(v, e) == null) {
            log.accept(String.format("[exits] %s: '%s' would close now (%s) at %.2f, %s", f.key(), v.text, e.reason(), e.cost(), Trader.money(f.pnl(v))));
        }
    }

    private static OptionQuote find(List<OptionQuote> chain, BigDecimal strike) {
        return chain.stream().filter(q -> "PUT".equals(q.right()) && q.strike() != null && q.strike().compareTo(strike) == 0).findFirst().orElse(null);
    }

    // ---- file ----------------------------------------------------------------------------------------------

    /** What is saved, for the premium study's report. */
    static List<Followed> saved(Path dataDir) throws IOException {
        return new ExitStudy(dataDir, List.of(), "", null, s -> { }, ZoneId.of("America/New_York")).load();
    }

    private List<Followed> load() throws IOException {
        List<Followed> out = new ArrayList<>();
        if (Files.exists(file)) for (String line : Files.readAllLines(file)) {
            if (!line.isBlank() && !line.startsWith("source,")) out.add(Followed.parse(line));
        }
        return out;
    }

    /** Replaced in one step, so a stop can't leave half a file. */
    private void save(List<Followed> all) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        List<String> lines = new ArrayList<>(List.of(HEADER));
        all.forEach(f -> lines.add(f.row()));
        Files.write(tmp, lines);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    // ---- report --------------------------------------------------------------------------------------------

    /** The study so far, from the saved file only. */
    static String report(Path dataDir, String version, LocalDate today) {
        try {
            return report(new ExitStudy(dataDir, List.of(), version, null, s -> { }, ZoneId.of("America/New_York")).load(), version, today);
        } catch (IOException | RuntimeException e) {
            return "Exit study: cannot read its file (" + e.getMessage() + ")";
        }
    }

    static String report(List<Followed> all, String version, LocalDate today) {
        StringBuilder sb = new StringBuilder("Exit study (log only, no orders; docs/EXIT-STUDY.md):");
        if (all.isEmpty()) return sb.append(" nothing followed yet.").toString();
        List<Followed> practice = all.stream().filter(f -> f.source.equals(PRACTICE) && f.rules.equals(version))
                .sorted(Comparator.comparing((Followed f) -> f.openedOn).thenComparing(f -> f.underlying)).toList();
        List<Followed> done = practice.stream().filter(Followed::finished).toList();
        long missed = practice.stream().filter(f -> f.missed(today)).count();
        sb.append(String.format("%n  practice spreads: %d finished, %d still followed, %d left out (last look missed)", done.size(),
                practice.size() - done.size() - missed, missed));
        long otherRules = all.stream().filter(f -> f.source.equals(PRACTICE) && !f.rules.equals(version)).count();
        if (otherRules > 0) sb.append(", ").append(otherRules).append(" under other rules (not counted)");
        table(sb, done);
        List<Followed> bot = all.stream().filter(f -> f.source.equals(BOT)).toList();
        if (!bot.isEmpty()) {
            List<Followed> botDone = bot.stream().filter(Followed::finished).toList();
            sb.append(String.format("%n  the bot's own spreads (not judged): %d finished of %d", botDone.size(), bot.size()));
            table(sb, botDone);
        }
        Optional<List<Followed>> sample = sample(practice, today);
        if (sample.isEmpty()) {
            List<Followed> stopped = stopped(done);
            return sb.append(String.format("%n  TOO EARLY to judge: %d of %d spreads, %d of %d entry weeks, stop hit %d of %d times in %d of %d weeks. "
                            + "Don't act on these numbers.", done.size(), MIN_SPREADS, weeks(done), MIN_WEEKS, stopped.size(), MIN_STOPS,
                    weeks(stopped), MIN_STOP_WEEKS)).toString();
        }
        sb.append(String.format("%n  JUDGED ONCE, on the first %d spreads (entered %s to %s):", sample.get().size(),
                sample.get().getFirst().openedOn, sample.get().getLast().openedOn));
        for (Variant v : List.of(Variant.NO_STOP, Variant.HOLD)) sb.append("\n  ").append(judge(sample.get(), v));
        return sb.append("\n  A PASS changes nothing by itself: the owner decides.").toString();
    }

    private static void table(StringBuilder sb, List<Followed> done) {
        if (done.isEmpty()) return;
        for (Variant v : Variant.values()) {
            sb.append(String.format("%n    %-8s average %s, won %d of %d, worst %s, worst drop USD %.2f", v.text, Trader.money(average(done, v)),
                    done.stream().filter(f -> f.pnl(v) > 0).count(), done.size(),
                    Trader.money(done.stream().mapToDouble(f -> f.pnl(v)).min().orElseThrow()), drop(done, v)));
        }
    }

    /** The first whole entry weeks that meet every sample condition, or empty. A later spread never changes them. */
    static Optional<List<Followed>> sample(List<Followed> practice, LocalDate today) {
        Map<LocalDate, List<Followed>> byWeek = new TreeMap<>();
        practice.forEach(f -> byWeek.computeIfAbsent(f.week(), k -> new ArrayList<>()).add(f));
        List<Followed> out = new ArrayList<>();
        for (Map.Entry<LocalDate, List<Followed>> w : byWeek.entrySet()) {
            if (!monday(today).isAfter(w.getKey())) return Optional.empty();   // the week can still get a spread
            for (Followed f : w.getValue()) {
                if (f.finished()) out.add(f);
                else if (!f.missed(today)) return Optional.empty();
            }
            List<Followed> stopped = stopped(out);
            if (out.size() >= MIN_SPREADS && weeks(out) >= MIN_WEEKS && stopped.size() >= MIN_STOPS && weeks(stopped) >= MIN_STOP_WEEKS) {
                return Optional.of(out);
            }
        }
        return Optional.empty();
    }

    static String judge(List<Followed> sample, Variant v) {
        double better = sample.stream().mapToDouble(f -> f.pnl(v) - f.pnl(Variant.CURRENT)).average().orElseThrow();
        double cautious = cautiousDifference(sample, v);
        double own = average(sample, v), drop = drop(sample, v), currentDrop = drop(sample, Variant.CURRENT);
        List<String> fails = new ArrayList<>();
        if (better <= 0 || cautious <= 0) fails.add("not reliably better than the current exits");
        if (own <= 0) fails.add("loses money itself");
        if (drop > currentDrop * MAX_DROP_RATIO) fails.add("worst drop too deep");
        return String.format("%s: %s. Against the current exits %s a spread, cautious end %s; its own average %s; worst drop USD %.2f vs %.2f",
                v.text, fails.isEmpty() ? "PASS" : "FAIL (" + String.join(", ", fails) + ")", Trader.money(better), Trader.money(cautious),
                Trader.money(own), drop, currentDrop);
    }

    /** The mean advantage that 97.5% of the resamples beat: runs of neighbouring entry weeks, drawn with replacement. */
    static double cautiousDifference(List<Followed> sample, Variant v) {
        Map<LocalDate, double[]> byWeek = new TreeMap<>();   // sum of differences, number of spreads
        for (Followed f : sample) {
            double[] w = byWeek.computeIfAbsent(f.week(), k -> new double[2]);
            w[0] += f.pnl(v) - f.pnl(Variant.CURRENT);
            w[1]++;
        }
        List<double[]> weeks = new ArrayList<>(byWeek.values());
        SplittableRandom rnd = new SplittableRandom(SEED);
        double[] means = new double[RUNS];
        for (int r = 0; r < RUNS; r++) {
            double sum = 0, n = 0;
            int taken = 0;
            while (taken < weeks.size()) {
                int from = rnd.nextInt(weeks.size());
                for (int i = 0; i < BLOCK_WEEKS && taken < weeks.size(); i++, taken++) {
                    double[] w = weeks.get((from + i) % weeks.size());
                    sum += w[0];
                    n += w[1];
                }
            }
            means[r] = sum / n;
        }
        Arrays.sort(means);
        return MonteCarlo.percentile(means, CAUTIOUS);
    }

    private static List<Followed> stopped(List<Followed> done) {
        return done.stream().filter(f -> f.ends.get(Variant.CURRENT).reason().equals("stop loss")).toList();
    }

    private static long weeks(List<Followed> l) {
        return l.stream().map(Followed::week).distinct().count();
    }

    private static double average(List<Followed> done, Variant v) {
        return done.stream().mapToDouble(f -> f.pnl(v)).average().orElse(0);
    }

    private static double drop(List<Followed> done, Variant v) {
        return MonteCarlo.maxDrawdown(done.stream().sorted(Comparator.comparing((Followed f) -> f.ends.get(v).day())).map(f -> f.pnl(v)).toList());
    }
}
