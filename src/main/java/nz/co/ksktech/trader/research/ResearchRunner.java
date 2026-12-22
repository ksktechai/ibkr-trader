package nz.co.ksktech.trader.research;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import nz.co.ksktech.trader.broker.BrokerGateway;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.notify.Notifier;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RESEARCH=true: download dividend-adjusted daily bars for the research universe (cached for a day in
 * data/research-cache), run {@link DailyResearch}, write data/research/report-*.txt, send a summary, exit.
 * Read-only: never places an order. Run it with its own client id next to the live bot.
 */
@ApplicationScoped
public class ResearchRunner {

    private final Config c;
    private final TraderConfig cfg;
    private final Instance<BrokerGateway> brokers;
    private final Notifier notifier;
    private final Clock clock;

    /** The research settings as read from application.yaml. */
    public record Config(boolean enabled, int years, LocalDate trainFrom, LocalDate trainTo, LocalDate testFrom,
                         LocalDate testTo, double accountUsd, double coreWeight, double sleeveWeight, int maxSleeves,
                         double slippage, double feePerShare, double minFee, String engines, String safes,
                         String sleeves) {
    }

    @Inject
    public ResearchRunner(@ConfigProperty(name = "research.run", defaultValue = "false") boolean enabled,
                          @ConfigProperty(name = "research.years", defaultValue = "6") int years,
                          @ConfigProperty(name = "research.train-from", defaultValue = "2022-01-01") String trainFrom,
                          @ConfigProperty(name = "research.train-to", defaultValue = "2024-12-31") String trainTo,
                          @ConfigProperty(name = "research.test-from", defaultValue = "2025-01-01") String testFrom,
                          @ConfigProperty(name = "research.test-to", defaultValue = "2026-12-31") String testTo,
                          @ConfigProperty(name = "research.account-usd", defaultValue = "6000") double accountUsd,
                          @ConfigProperty(name = "research.core-weight", defaultValue = "0.6") double coreWeight,
                          @ConfigProperty(name = "research.sleeve-weight", defaultValue = "0.2") double sleeveWeight,
                          @ConfigProperty(name = "research.max-sleeves", defaultValue = "2") int maxSleeves,
                          @ConfigProperty(name = "research.slippage", defaultValue = "0.0005") double slippage,
                          @ConfigProperty(name = "research.fee-per-share", defaultValue = "0.0065") double feePerShare,
                          @ConfigProperty(name = "research.min-fee", defaultValue = "0.40") double minFee,
                          @ConfigProperty(name = "research.engines", defaultValue = "SPY:ARCA") String engines,
                          @ConfigProperty(name = "research.safes", defaultValue = "GLD:ARCA") String safes,
                          @ConfigProperty(name = "research.sleeves", defaultValue = "SPY:ARCA") String sleeves,
                          TraderConfig cfg, Instance<BrokerGateway> brokers, Notifier notifier, Clock clock) {
        this(new Config(enabled, years, LocalDate.parse(trainFrom), LocalDate.parse(trainTo),
                LocalDate.parse(testFrom), LocalDate.parse(testTo), accountUsd, coreWeight, sleeveWeight, maxSleeves,
                slippage, feePerShare, minFee, engines, safes, sleeves), cfg, brokers, notifier, clock);
    }

    ResearchRunner(Config c, TraderConfig cfg, Instance<BrokerGateway> brokers, Notifier notifier, Clock clock) {
        this.c = c;
        this.cfg = cfg;
        this.brokers = brokers;
        this.notifier = notifier;
        this.clock = clock;
    }

    void onStart(@Observes @Priority(2) StartupEvent ev) {
        if (!c.enabled()) return;
        new Thread(() -> {
            int exit = 0;
            try {
                run(brokers.get());
            } catch (Exception e) {
                System.out.println("[research] FAILED: " + e.getMessage());
                notifier.send("Research failed: " + e.getMessage());
                exit = 1;
            }
            Quarkus.asyncExit(exit);
        }, "research").start();
    }

    DailyResearch.Outcome run(BrokerGateway broker) throws IOException {
        broker.connect();
        ZoneId zone = ZoneId.of(cfg.schedule().timeZone());
        Path dataDir = Path.of(cfg.dataDir());
        Path cacheDir = dataDir.resolve("research-cache");
        Files.createDirectories(cacheDir);

        Map<String, String> universe = new LinkedHashMap<>();
        for (String list : List.of(c.engines(), c.safes(), c.sleeves())) universe.putAll(parse(list));
        notifier.send("Research started: %d symbols, training %s to %s, locked test %s to %s."
                .formatted(universe.size(), c.trainFrom(), c.trainTo(), c.testFrom(), c.testTo()));

        Map<String, DailySeries> data = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, String> e : universe.entrySet()) {
            Path file = cacheDir.resolve(e.getKey() + ".csv");
            try {
                if (!Files.exists(file) || Files.getLastModifiedTime(file).toInstant()
                        .isBefore(clock.instant().minus(Duration.ofHours(20)))) {
                    List<Candle> bars = broker.dailyBarsAdjusted(new Instrument(e.getKey(), "SMART", e.getValue(),
                            "USD"), c.years());
                    if (bars.size() < 300) {   // not enough for a 200-day average plus training: retry next run
                        throw new IllegalStateException("only " + bars.size() + " daily bars returned");
                    }
                    write(file, bars, zone);
                    out("downloaded %s: %d days".formatted(e.getKey(), bars.size()));
                }
                data.put(e.getKey(), read(e.getKey(), file));
            } catch (RuntimeException ex) {
                problems.add(e.getKey() + ": " + ex.getMessage());
                out("SKIPPED " + e.getKey() + ": " + ex.getMessage());
            }
        }

        DailyResearch.Settings s = new DailyResearch.Settings(c.trainFrom(), c.trainTo(), c.testFrom(), c.testTo(),
                List.copyOf(parse(c.engines()).keySet()), List.copyOf(parse(c.safes()).keySet()),
                List.copyOf(parse(c.sleeves()).keySet()), c.coreWeight(), c.sleeveWeight(), c.maxSleeves(),
                c.accountUsd(), c.slippage(), c.feePerShare(), c.minFee());
        DailyResearch.Outcome o = new DailyResearch(s).run(data);

        StringBuilder guard = new StringBuilder("\n=== Look-ahead guard (30 random cut-offs per chosen sleeve) ===\n");
        for (DailyStrategies.SleeveRule rule : o.chosen()) {
            DailySeries ser = data.get(rule.symbol());
            List<LocalDate> bad = DailyResearch.lookAheadFailures(ser, rule, ser.indexOnOrAfter(c.trainFrom()),
                    ser.size() - 1, 30, 42, s.costs(c.sleeveWeight()));
            guard.append("  %s: %s%n".formatted(rule.name(), bad.isEmpty() ? "OK" : "FAILED at " + bad));
        }
        String report = o.report() + guard + (problems.isEmpty() ? "" : "\nProblems:\n  " + String.join("\n  ", problems)
                + "\n");
        String stamp = clock.instant().atZone(zone).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
        Path outDir = dataDir.resolve("research");
        Files.createDirectories(outDir);
        Path reportFile = outDir.resolve("report-" + stamp + ".txt");
        Files.writeString(reportFile, report, StandardCharsets.UTF_8);
        report.lines().forEach(ResearchRunner::out);
        notifier.send("Research finished. Core: %s/%s. Sleeves: %s%nLOCKED account: %s%nTraining: %s%nReport: %s"
                .formatted(o.engine(), o.safe(), o.chosen().isEmpty() ? "none passed"
                                : String.join(", ", o.chosen().stream().map(r -> r.symbol() + " " + r.kind()).toList()),
                        o.accountLocked().line(), o.accountTrain().line(), "data/research/" + reportFile.getFileName()));
        return o;
    }

    /** "SPY:ARCA,QQQ:NASDAQ" to an ordered symbol -> primary exchange map. */
    static Map<String, String> parse(String list) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String item : list.split(",")) {
            String t = item.trim();
            if (t.isEmpty()) continue;
            String[] p = t.split(":");
            m.put(p[0].trim().toUpperCase(), p.length > 1 ? p[1].trim().toUpperCase() : "ARCA");
        }
        return m;
    }

    static void write(Path file, List<Candle> bars, ZoneId zone) throws IOException {
        StringBuilder sb = new StringBuilder("date,open,high,low,close\n");
        Set<LocalDate> seen = new LinkedHashSet<>();
        for (Candle b : bars) {
            LocalDate d = b.start().atZone(zone).toLocalDate();
            if (!seen.add(d)) continue;
            sb.append(d).append(',').append(b.open().toPlainString()).append(',').append(b.high().toPlainString())
                    .append(',').append(b.low().toPlainString()).append(',').append(b.close().toPlainString())
                    .append('\n');
        }
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
    }

    static DailySeries read(String symbol, Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                .filter(l -> !l.isBlank() && !l.startsWith("date")).toList();
        int n = lines.size();
        List<LocalDate> dates = new ArrayList<>(n);
        double[] o = new double[n], h = new double[n], l = new double[n], cl = new double[n];
        for (int i = 0; i < n; i++) {
            String[] p = lines.get(i).split(",");
            dates.add(LocalDate.parse(p[0]));
            o[i] = Double.parseDouble(p[1]);
            h[i] = Double.parseDouble(p[2]);
            l[i] = Double.parseDouble(p[3]);
            cl[i] = Double.parseDouble(p[4]);
        }
        return new DailySeries(symbol, dates, o, h, l, cl);
    }

    private static void out(String s) {
        System.out.println("[research] " + s);
    }
}
