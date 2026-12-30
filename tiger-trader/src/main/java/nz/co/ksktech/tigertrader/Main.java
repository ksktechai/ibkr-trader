package nz.co.ksktech.tigertrader;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Consumer;

/**
 * Tiger Brokers PAPER options trader (docs/TIGER-TRADER.md).
 *
 * <pre>
 * TIGER_CONFIG_FILE      Tiger's tiger_openapi_config.properties (Demo account), mounted read-only
 * TIGER_TRADER_DATA_DIR  state.properties, trades.csv, HALT (default /app/data/tiger-trader)
 * CHECK_ONLY=true        read-only check (paper account, positions, prices, today's spread), then exit
 * QUOTE_REPORT=true      print the quote study (docs/TIGER-TRADER.md) from the saved records, then exit
 * EXIT_REPORT=true       print the exit study (docs/EXIT-STUDY.md) from the saved records, then exit
 * PREMIUM_REPORT=true    print the premium study (docs/PREMIUM-STUDY.md) from the saved records, then exit
 * TIGER_EXIT_STUDY       false switches the exit and premium studies off (default true; they only ask for prices, never orders)
 * SMOKE_TEST=true        place and cancel two orders outside US market hours, then exit
 * TIGER_TRADER_*         strategy settings, see {@link Rules#fromEnv}
 * TIGER_SCORECARD_CAPITAL_USD (default 10000), TIGER_SCORECARD_STRESS (default 0.03 per share per order):
 *                        Friday 16:10 NY pass/fail scorecard, see {@link Scorecard}
 * </pre>
 */
public final class Main {

    private static final ZoneId NY = ZoneId.of("America/New_York");

    public static void main(String[] args) throws Exception {
        if (Boolean.parseBoolean(env("QUOTE_REPORT", "false"))) {   // reads files only: no Tiger connection
            Path dataDir = Path.of(env("TIGER_TRADER_DATA_DIR", "/app/data/tiger-trader"));
            log("[check] " + quoteReport(dataDir).replace("\n", "\n[check] ") + "\n[check] CHECK OK");
            System.exit(0);
        }
        if (Boolean.parseBoolean(env("EXIT_REPORT", "false"))) {   // reads files only: no Tiger connection
            Path dataDir = Path.of(env("TIGER_TRADER_DATA_DIR", "/app/data/tiger-trader"));
            log("[check] " + ExitStudy.report(dataDir, RulesVersion.monthly(Rules.perSymbol(System.getenv())), ZonedDateTime.now(NY).toLocalDate())
                    .replace("\n", "\n[check] ") + "\n[check] CHECK OK");
            System.exit(0);
        }
        if (Boolean.parseBoolean(env("PREMIUM_REPORT", "false"))) {   // reads files only: no Tiger connection
            Path dataDir = Path.of(env("TIGER_TRADER_DATA_DIR", "/app/data/tiger-trader"));
            log("[check] " + PremiumStudy.report(dataDir, RulesVersion.monthly(Rules.perSymbol(System.getenv())), ZonedDateTime.now(NY).toLocalDate())
                    .replace("\n", "\n[check] ") + "\n[check] CHECK OK");
            System.exit(0);
        }
        Path configFile = Path.of(env("TIGER_CONFIG_FILE", "/run/keys/tiger_openapi_config.properties"));
        if (!Files.isRegularFile(configFile)) {
            log("Tiger config file not found at " + configFile + ": see docs/TIGER.md, step 3");
            System.exit(1);
        }
        Path dir = Path.of(env("TIGER_WORK_DIR", "/tmp/tiger-config"));
        copyConfig(configFile, dir);
        String account = account(configFile);
        TigerApi api = new TigerApi(dir, account, NY);
        spyPrices = api;
        List<Rules> symbols = Rules.perSymbol(System.getenv());
        Rules rules = symbols.getFirst();
        Path data = Path.of(env("TIGER_TRADER_DATA_DIR", "/app/data/tiger-trader"));
        StateStore.migrate(data);
        Consumer<String> notify = telegram();
        boolean sameDayOn = Boolean.parseBoolean(env("TIGER_SAMEDAY_ENABLED", "false"));
        int maxOpen = Integer.parseInt(env("TIGER_TRADER_MAX_OPEN", "1"));
        double capital = Double.parseDouble(env("TIGER_SCORECARD_CAPITAL_USD", "10000"));
        double stress = Double.parseDouble(env("TIGER_SCORECARD_STRESS", "0.03"));
        java.util.function.Function<Boolean, Settings> settings = paperOk -> new Settings(paperOk, symbols, maxOpen, capital, stress,
                sameDayOn, Double.parseDouble(env("TIGER_SAMEDAY_SCORECARD_CAPITAL_USD", Double.toString(capital))),
                RulesVersion.monthly(symbols), RulesVersion.sameDay(SameDayRules.fromEnv(System.getenv(), rules)));

        if (Boolean.parseBoolean(env("CHECK_ONLY", "false"))) {
            boolean ok = true;
            Settings s = settings.apply(PaperCheck.problem(api.account(), api.accountsJson()).isEmpty());
            s.lines().forEach(l -> log("[check] settings: " + l));
            s.surprises().forEach(l -> log("[check] settings: DIFFERENT from the registered test: " + l));
            for (Rules r : symbols) ok &= check(api, r, new StateStore(data, r.underlying()), data);
            log("[check] " + scorecard(data, ZonedDateTime.now(NY).toLocalDate(), capital, stress, RulesVersion.monthly(symbols),
                    RulesVersion.sameDay(SameDayRules.fromEnv(System.getenv(), rules)), true)
                    .replace("\n", "\n[check] "));
            System.exit(ok ? 0 : 1);
        }
        if (Boolean.parseBoolean(env("SMOKE_TEST", "false"))) {
            SmokeTest smoke = new SmokeTest(api, rules, Main::log, NY);
            boolean ok = smoke.run(ZonedDateTime.now(NY));
            notify.accept("Tiger paper smoke test:\n" + smoke.report());
            System.exit(ok ? 0 : 1);
        }

        Executor executor = new Executor(api, Main::sleep, Main::log,
                Integer.parseInt(env("TIGER_TRADER_PRICE_STEPS", "4")),
                Long.parseLong(env("TIGER_TRADER_WAIT_SECONDS", "60")) * 1000, 5000);
        MultiTrader trader = new MultiTrader(symbols, maxOpen, api,
                executor, data, notify, Main::log, NY);
        Optional<String> paper = trader.paperProblem();
        if (paper.isPresent()) {
            log("REFUSING TO START: " + paper.get());
            notify.accept("Tiger trader refused to start: " + paper.get());
            System.exit(1);
        }
        SameDayTrader sameDay = null;
        if (sameDayOn) {
            Executor fast = new Executor(api, Main::sleep, Main::log, 4, 15_000, 3_000);
            sameDay = new SameDayTrader(SameDayRules.fromEnv(System.getenv(), rules), api, fast, data, trader.first(),
                    notify, Main::log, NY);
        }
        Settings inForce = settings.apply(true);   // paperProblem() was empty just above
        QuoteStudy quoteStudy = new QuoteStudy(data, NY);
        boolean[] studying = {false};
        Heartbeat heartbeat = new Heartbeat(data, Instant.now(), Main::log);
        api.onChain(look -> {
            try {   // a sign of life must never get in the way of a price check
                heartbeat.prices(look, openNow(trader, data), studying[0]);
            } catch (RuntimeException e) {
                log("heartbeat: " + e);
            }
            if (!studying[0]) quoteStudy.accept(look);   // the quote study is about the bot's own looks only
        });
        ExitStudy exitStudy = Boolean.parseBoolean(env("TIGER_EXIT_STUDY", "true"))
                ? new ExitStudy(data, symbols, trader.version(), pricesOnly(api), Main::log, NY) : null;
        PremiumStudy premiumStudy = exitStudy == null ? null : new PremiumStudy(data, symbols, closesOnly(api), Main::log, NY);
        if (exitStudy != null) exitStudy.tell(premiumStudy);
        log("premium study: " + (premiumStudy == null ? "off" : "on (log only, no orders; docs/PREMIUM-STUDY.md)"));
        log("exit study: " + (exitStudy == null ? "off" : "on (log only, no orders; docs/EXIT-STUDY.md)"));
        String sameDayLine = sameDay == null ? "Same-day strategy: off (TIGER_SAMEDAY_ENABLED=true to start it)"
                : sameDay.rules().describe() + " (rules " + RulesVersion.sameDay(sameDay.rules()) + ")";
        if (!sameDayOn) for (String u : SameDayRules.defaults().underlyings()) {   // switched off with something unfinished
            Optional<Position> left = new StateStore(data.resolve("sameday"), u).position();
            if (left.isPresent()) sameDayLine += "\nWARNING: same-day is off but has an unfinished " + left.get().describe() + " (" + left.get().status()
                    + "). Nobody is looking after it: switch same-day on, or close it in the Tiger app.";
        }
        log("tiger-trader started on paper account " + PaperCheck.mask(account) + ": " + trader.describe() + ". " + sameDayLine);
        notify.accept("Tiger PAPER trader started.\nMonthly spreads (rules " + trader.version() + "): " + trader.describe() + "\nOpen: " + trader.openSummary()
                + "\n" + sameDayLine + (inForce.surprises().isEmpty() ? "" : "\nSETTINGS DIFFER from the registered test: "
                + String.join("; ", inForce.surprises())) + trader.halted().map(h -> "\nHALTED: " + h).orElse(""));
        long cycleMinutes = Long.parseLong(env("TIGER_TRADER_CYCLE_MINUTES", "5"));
        Map<String, Instant> lastError = new HashMap<>();
        LocalDate scorecardSentOn = null;
        LocalDate settingsLoggedOn = null;
        // "Expected work missing" alerts: a separate thread, so a hung cycle can't silence it
        List<Watchdog.Job> jobs = new java.util.ArrayList<>(List.of(new Watchdog.Job("Tiger monthly-spread check",
                LocalTime.of(9, 46), LocalTime.of(15, 50), Duration.ofMinutes(15))));
        if (sameDay != null) jobs.add(new Watchdog.Job("Tiger same-day check", LocalTime.of(9, 46), LocalTime.of(15, 50),
                Duration.ofMinutes(6)));
        Watchdog watchdog = new Watchdog(NY, Instant.now(), jobs);
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "watchdog");
            t.setDaemon(true);
            return t;
        }).scheduleAtFixedRate(() -> {
            try {
                watchdog.check(Instant.now()).forEach(notify);
            } catch (RuntimeException e) {
                log("watchdog: " + e.getMessage());
            }
        }, 1, 1, java.util.concurrent.TimeUnit.MINUTES);
        while (true) {
            ZonedDateTime now = ZonedDateTime.now(NY);
            List<RuntimeException> errors = new java.util.ArrayList<>();
            heartbeat.started(Instant.now(), openNow(trader, data), trader.halted().isPresent());
            if (!now.toLocalDate().equals(settingsLoggedOn)) {   // at the start and once a day, so every daily report has it
                settingsLoggedOn = now.toLocalDate();
                inForce.lines().forEach(l -> log("[settings] " + l));
                inForce.surprises().forEach(l -> log("[settings] DIFFERENT from the registered test: " + l));
            }
            if (now.getDayOfWeek() == java.time.DayOfWeek.FRIDAY && !now.toLocalTime().isBefore(LocalTime.of(16, 10))
                    && !now.toLocalDate().equals(scorecardSentOn)) {
                scorecardSentOn = now.toLocalDate();
                try {
                    notify.accept(scorecard(data, now.toLocalDate(), capital, stress, trader.version(),
                            RulesVersion.sameDay(SameDayRules.fromEnv(System.getenv(), rules)), sameDay != null));
                    notify.accept(quoteReport(data));   // its own message: together they could pass Telegram's size limit
                    if (exitStudy != null) notify.accept(ExitStudy.report(data, trader.version(), now.toLocalDate()));
                    if (premiumStudy != null) notify.accept(PremiumStudy.report(data, trader.version(), now.toLocalDate()));
                } catch (RuntimeException e) {
                    errors.add(new IllegalStateException("scorecard: " + e.getMessage(), e));
                }
            }
            if (now.getMinute() % cycleMinutes == 0) {
                List<RuntimeException> monthly = trader.cycle(now);
                errors.addAll(monthly);
                if (monthly.isEmpty()) {
                    watchdog.ok("Tiger monthly-spread check", Instant.now());
                    heartbeat.checkOk(Instant.now());
                }
            }
            if (sameDay != null) {
                try {
                    sameDay.cycle(now);
                    watchdog.ok("Tiger same-day check", Instant.now());
                } catch (RuntimeException e) {
                    errors.add(new IllegalStateException("same-day: " + e.getMessage(), e));
                }
            }
            if (exitStudy != null && errors.isEmpty()) {   // last, and only when the trading checks went well
                studying[0] = true;
                try {
                    exitStudy.cycle(ZonedDateTime.now(NY), trader.positions());
                    premiumStudy.cycle(ZonedDateTime.now(NY));
                } finally {
                    studying[0] = false;
                }
            }
            for (RuntimeException e : errors) {
                String msg = e.getMessage();
                log("cycle failed: " + msg);
                Instant last = lastError.get(msg);
                if (last == null || last.isBefore(Instant.now().minus(Duration.ofHours(1)))) {
                    lastError.put(msg, Instant.now());
                    notify.accept("Tiger trader error (will retry): " + msg);
                }
            }
            heartbeat.finished(Instant.now(), openNow(trader, data), trader.halted().isPresent());
            long ms = System.currentTimeMillis();
            sleep(60_000 - ms % 60_000 + 1000);
        }
    }

    /** Every spread either strategy holds now, for the heartbeat; null if they can't be read. */
    private static List<Position> openNow(MultiTrader trader, Path data) {
        try {
            List<Position> all = new java.util.ArrayList<>(trader.positions());
            for (String u : SameDayRules.defaults().underlyings()) new StateStore(data.resolve("sameday"), u).position().ifPresent(all::add);
            return all;
        } catch (RuntimeException e) {
            log("heartbeat: open spreads not readable: " + e.getMessage());
            return null;
        }
    }

    /** The Friday pass/fail scorecard for each strategy, from its trades.csv. Read-only. */
    static String scorecard(Path data, LocalDate today, double capital, double stress, String monthlyVersion,
                            String sameDayVersion, boolean sameDayOn) {
        return scorecard(data, today, capital, Double.parseDouble(env("TIGER_SAMEDAY_SCORECARD_CAPITAL_USD",
                Double.toString(capital))), stress, monthlyVersion, sameDayVersion, sameDayOn);
    }

    /** As above, with the same-day strategy judged against its own capital (it is paper-only, outside the live plan). */
    static String scorecard(Path data, LocalDate today, double capital, double sameDayCapital, double stress,
                            String monthlyVersion, String sameDayVersion, boolean sameDayOn) {
        StringBuilder sb = new StringBuilder("Tiger paper scorecard " + today + " (stressed fills, vs USD "
                + Math.round(capital) + " real capital):\n");
        List<String> unbooked = new java.util.ArrayList<>(StateStore.unbooked(data));
        unbooked.addAll(StateStore.unbooked(data.resolve("sameday")));
        if (!unbooked.isEmpty()) sb.append("Ended but not counted yet: ").append(String.join("; ", unbooked)).append("\n");
        Scorecard.Result monthly = Scorecard.compute(Scorecard.Gates.monthly(), new StateStore(data, "SPY").trades(), new StateStore(data, "SPY").entries(), today,
                capital, stress, monthlyVersion);
        sb.append(monthly.text()).append(holdSpy(monthly, capital, today));
        Path sd = data.resolve("sameday");
        if (sameDayOn || Files.exists(sd.resolve("trades.csv"))) {
            Scorecard.Result same = Scorecard.compute(Scorecard.Gates.sameDay(), new StateStore(sd, "SPY").trades(), new StateStore(sd, "SPY").entries(), today,
                    sameDayCapital, stress, sameDayVersion);
            sb.append("\n").append(same.text()).append(sameDayCapital == capital ? "" : " (vs USD "
                    + Math.round(sameDayCapital) + ", paper only)").append(holdSpy(same, sameDayCapital, today));
        }
        return sb.toString();
    }

    /** Tiger's prices without the rest of {@link Broker}: what gets this can't place or cancel an order. */
    static ExitStudy.Feed pricesOnly(Broker broker) {
        return new ExitStudy.Feed() {
            @Override public Broker.Spot spot(String underlying) { return broker.spot(underlying); }
            @Override public List<Double> dailyCloses(String u, int days, LocalDate today) { return broker.dailyCloses(u, days, today); }
            @Override public List<LocalDate> expirations(String underlying) { return broker.expirations(underlying); }
            @Override public List<OptionQuote> chain(String underlying, LocalDate expiry) { return broker.chain(underlying, expiry); }
        };
    }

    /** As above, for the premium study. */
    static PremiumStudy.Feed closesOnly(Broker broker) {
        return new PremiumStudy.Feed() {
            @Override public Broker.Spot spot(String underlying) { return broker.spot(underlying); }
            @Override public List<Broker.DayClose> closesFrom(String u, LocalDate from, LocalDate today) { return broker.closesFrom(u, from, today); }
        };
    }

    /** The quote study so far, with both strategies' refusals. */
    static String quoteReport(Path data) {
        List<String> entries = new java.util.ArrayList<>(new StateStore(data, "SPY").entries());
        entries.addAll(new StateStore(data.resolve("sameday"), "SPY").entries());
        return new QuoteStudy(data, NY).report(entries);
    }

    /** Set by main: the API, for SPY's closes in the scorecard's hold-SPY line. */
    static Broker spyPrices;

    private static String holdSpy(Scorecard.Result r, double capital, LocalDate today) {
        if (spyPrices == null || r.firstClose() == null) return "";
        try {
            long weekdays = r.firstClose().datesUntil(today).filter(d -> d.getDayOfWeek().getValue() <= 5).count();
            List<Double> closes = spyPrices.dailyCloses("SPY", (int) Math.max(2, weekdays + 1), today);
            String line = Scorecard.holdSpyLine(r, capital, closes);
            return line.isEmpty() ? "" : "\n" + line;
        } catch (RuntimeException e) {
            return "\n  Hold-SPY comparison unavailable: " + e.getMessage();
        }
    }

    /** Read-only: everything the trader would look at, without placing any order. */
    static boolean check(TigerApi api, Rules rules, StateStore store, Path data) {
        try {
            Optional<String> paper = PaperCheck.problem(api.account(), api.accountsJson());
            if (paper.isPresent()) {
                log("[check] NOT A PAPER ACCOUNT: " + paper.get());
                return false;
            }
            log("[check] paper account " + PaperCheck.mask(api.account()) + ": OK");
            log("[check] ---- " + rules.underlying() + " ----");
            log("[check] rules: " + rules.describe());
            api.grabQuotes();
            LocalDate today = ZonedDateTime.now(NY).toLocalDate();
            Broker.Spot spot = api.spot(rules.underlying());
            log("[check] " + rules.underlying() + " " + spot.price() + (spot.delayed() ? " (delayed)" : "") + " at "
                    + (spot.time() == null ? "?" : spot.time().atZone(NY)));
            try {
                List<Double> closes = api.dailyCloses(rules.underlying(), rules.smaDays(), today);
                double sma = closes.stream().mapToDouble(Double::doubleValue).average().orElse(Double.NaN);
                log(String.format("[check] %d daily closes, %d-day average %.2f: %s", closes.size(), rules.smaDays(), sma,
                        closes.size() < rules.smaDays() ? "NOT ENOUGH: no entries until this works"
                                : spot.price() > sma ? "above, entries allowed" : "below, no entries"));
            } catch (RuntimeException e) {
                log("[check] daily bars FAILED (" + e.getMessage() + "): the trader won't open spreads until this works");
            }
            List<Broker.OptionPosition> held = api.optionPositions(rules.underlying());
            log("[check] " + rules.underlying() + " option positions: " + (held.isEmpty() ? "none" : held));
            log("[check] bot state: " + store.position().map(Position::describe).orElse("no spread open")
                    + ", week " + Trader.money(store.weekPnl(today)));
            if (Files.exists(data.resolve("HALT"))) log("[check] HALT file present: " + Files.readString(data.resolve("HALT")).trim());
            SpreadPicker picker = new SpreadPicker(rules);
            Optional<LocalDate> expiry = picker.expiry(api.expirations(rules.underlying()), today);
            if (expiry.isEmpty()) {
                log("[check] no expiry " + rules.minDays() + "-" + rules.maxDays() + " days out");
            } else {
                LiveDelta.Check prices = LiveDelta.assess(api.chain(rules.underlying(), expiry.get()), expiry.get(), rules.maxLegSpread());
                SpreadPicker.Result r = prices.ok() ? picker.pick(prices.chain(), expiry.get())
                        : SpreadPicker.Result.none("option prices can't be trusted: " + prices.problem());
                r.candidate().ifPresent(c -> log("[check] " + prices.describe(c.shortPut(), rules.targetDelta())));
                log("[check] today's spread: " + r.candidate().map(SpreadPicker.Candidate::describe).orElse("none: " + r.reason())
                        + " (prices outside market hours can be stale)");
            }
            log("[check] CHECK OK");
            return true;
        } catch (RuntimeException | IOException e) {
            log("[check] FAILED: " + e.getMessage());
            return false;
        }
    }

    static String account(Path configFile) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(configFile)) {
            p.load(r);
        }
        String a = p.getProperty("account");
        return a == null ? "" : a.trim();
    }

    static Path copyConfig(Path file, Path dir) throws IOException {
        Files.createDirectories(dir);
        Path target = dir.resolve("tiger_openapi_config.properties");
        Files.copy(file, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.setPosixFilePermissions(target, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // not a POSIX file system
        }
        return target;
    }

    private static Consumer<String> telegram() {
        String chat = System.getenv("TELEGRAM_CHAT_ID");
        String tokenFile = System.getenv("TELEGRAM_TOKEN_FILE");
        if (chat == null || chat.isBlank() || tokenFile == null || !Files.exists(Path.of(tokenFile))) return Main::log;
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        return text -> {
            log(text);
            try {
                String token = Files.readString(Path.of(tokenFile)).trim();
                String body = "chat_id=" + URLEncoder.encode(chat, StandardCharsets.UTF_8)
                        + "&text=" + URLEncoder.encode(text, StandardCharsets.UTF_8);
                HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + token + "/sendMessage"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .timeout(Duration.ofSeconds(15)).POST(HttpRequest.BodyPublishers.ofString(body)).build();
                HttpResponse<Void> r = http.send(req, HttpResponse.BodyHandlers.discarding());
                if (r.statusCode() != 200) log("telegram sendMessage HTTP " + r.statusCode());
            } catch (IOException e) {
                log("telegram: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v.trim();
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(Math.max(0, ms));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static void log(String s) {
        System.out.println(Instant.now().atZone(NY).toLocalDateTime().withNano(0) + " " + s);
    }
}
