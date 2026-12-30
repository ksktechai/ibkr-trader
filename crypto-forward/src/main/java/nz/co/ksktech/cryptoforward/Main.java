package nz.co.ksktech.cryptoforward;

import nz.co.ksktech.crypto.Registered;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;

/** run, look, audit, export, small or replay. Only run and look open a connection, and only to public prices. */
public final class Main {

    private Main() {}

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        String what = args.length == 0 ? "" : args[0];
        switch (what) {
            case "run" -> run(Path.of(args[1]), "yes".equals(System.getenv("CRYPTO_FORWARD_APPROVED")));
            case "look" -> System.exit(look(new PublicMarket(new PublicHttp(Path.of(args[1]).resolve("raw"), Clock.systemUTC()))) ? 0 : 1);
            case "audit" -> System.exit(audit(Path.of(args[1])) ? 0 : 1);
            case "export" -> { Report.write(Journal.readOnly(Path.of(args[1])), Path.of(args[2])); System.out.println("Written to " + args[2]); }
            case "small" -> { SmallOffers.write(Journal.readOnly(Path.of(args[1])), Path.of(args[2]), Path.of(args[3])); System.out.println("Written to " + args[3]); }
            case "replay" -> replay(Path.of(args[1]), Path.of(args[2]), args.length > 3 ? LocalDate.parse(args[3]) : Registered.START, args.length > 4 ? LocalDate.parse(args[4]) : Registered.END, List.of(Settings.Venue.values()));
            case "healthy" -> System.exit(healthy(Path.of(args[1]), Instant.now()) ? 0 : 1);
            default -> { System.err.println("Use: run DATA | look DATA | audit JOURNAL | export JOURNAL FOLDER | small JOURNAL RAW FOLDER | replay PRICES FOLDER [FROM TO] | healthy DATA"); System.exit(2); }
        }
    }

    static void run(Path data, boolean approved) throws IOException, InterruptedException {
        if (!approved) throw new IllegalStateException("not started: the owner's approval (CRYPTO_FORWARD_APPROVED=yes) is missing");
        Clock clock = Clock.systemUTC();
        Messages messages = new Messages(data.resolve("messages"));
        try (Journal journal = new Journal(data.resolve("journal.jsonl"), true)) {
            if (!journal.events().isEmpty()) {
                Audit.Outcome a = Audit.of(journal.events());
                if (!a.problems().isEmpty()) throw new IllegalStateException("not started: the journal doesn't add up: " + a.problems().getFirst());
            }
            Instant now = clock.instant();
            Engine engine = new Engine(journal, new PublicMarket(new PublicHttp(data.resolve("raw"), clock)), List.of(Settings.Venue.values()), List.of(Settings.Model.values()),
                    now.atZone(ZoneOffset.UTC).toLocalDate().plusDays(1), now, e -> { System.out.println(e.recorded() + " " + e.id()); messages.event(e); });
            System.out.println("C2 SIMULATION, public prices only, first decision for " + engine.ledger().start + " 00:00 UTC");
            while (true) {
                engine.tick(clock.instant());
                LocalDate yesterday = clock.instant().atZone(ZoneOffset.UTC).toLocalDate().minusDays(1);
                if (List.of(Settings.Venue.values()).stream().allMatch(v -> yesterday.plusDays(1).equals(engine.ledger().decided.get(v))) && !yesterday.isBefore(engine.ledger().start)) messages.day(engine.ledger(), journal.events(), yesterday);
                Files.writeString(data.resolve("alive"), clock.instant().toString());
                long step = Settings.SAMPLE.toMillis();
                Thread.sleep(step - clock.millis() % step);
            }
        }
    }

    static boolean healthy(Path data, Instant now) {
        try {
            return Instant.parse(Files.readString(data.resolve("alive")).trim()).isAfter(now.minusSeconds(300));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Asks every question once and says whether the answers are usable. Writes no journal and starts nothing. */
    static boolean look(Market market) {
        boolean ok = true;
        for (var v : Settings.Venue.values()) for (String c : Settings.COINS) {
            try {
                Instant now = Instant.now();
                LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
                var days = market.candles(v, c, Market.Size.DAY, today.minusDays(Settings.WARM_UP).atStartOfDay(ZoneOffset.UTC).toInstant());
                var hours = market.candles(v, c, Market.Size.HOUR, now.minusSeconds(86_400));
                var limits = market.limits(v, c);
                var q = market.quote(v, c);
                String problem = Engine.problem(q, Instant.EPOCH, Instant.MAX);
                System.out.printf("%s %s: %d days, %d hours, step %s, smallest order %s coins and %s %s, trading %s%n", v, c, days.candles().size(), hours.candles().size(), limits.coinStep(), limits.minCoins(), limits.minValue(), v.money, limits.open() ? "open" : "HALTED");
                System.out.printf("    bid %s (%s), ask %s (%s), gap %.4f%%, quote %s%n", q.bid(), q.bidSize(), q.ask(), q.askSize(), problem == null ? 200 * (q.ask() - q.bid()) / (q.ask() + q.bid()) : Double.NaN, problem == null ? "usable" : "NOT usable: " + problem);
                ok &= problem == null && limits.open() && days.candles().size() >= Settings.WARM_UP;
            } catch (IOException | RuntimeException e) {
                System.out.println(v + " " + c + ": NO: " + e.getMessage());
                ok = false;
            }
        }
        System.out.println(ok ? "LOOK OK. Public prices only; nothing was started." : "LOOK: not everything is usable, see above. Nothing was started.");
        return ok;
    }

    static boolean audit(Path journal) throws IOException {
        Audit.Outcome a = Audit.of(Journal.readOnly(journal));
        System.out.println(a.decisions() + " decisions, " + a.fills() + " fills and " + a.days() + " daily balances worked out again: " + (a.problems().isEmpty() ? "all the same" : a.problems().size() + " PROBLEMS"));
        a.problems().stream().limit(20).forEach(System.out::println);
        return a.problems().isEmpty();
    }

    /** The same engine on old files. Only the two past-cost models: old files have no quotes, and none is invented. */
    static List<Event> replay(Path prices, Path out, LocalDate from, LocalDate to, List<Settings.Venue> venues) throws IOException {
        Instant[] now = {from.atStartOfDay(ZoneOffset.UTC).toInstant()};
        Files.createDirectories(out);
        if (Files.exists(out.resolve("journal.jsonl"))) throw new IOException(out + " already holds a journal");
        try (Journal journal = new Journal(out.resolve("journal.jsonl"), false)) {
            Engine engine = new Engine(journal, new FileMarket(prices, venues, () -> now[0]), venues, List.of(Settings.Model.PAST, Settings.Model.PAST_DOUBLED), from, now[0], e -> { });
            for (LocalDate d = from; !d.isAfter(to.plusDays(1)); d = d.plusDays(1)) {
                now[0] = d.atStartOfDay(ZoneOffset.UTC).toInstant().plus(Settings.CLOSE_WAIT);
                engine.tick(now[0]);
            }
            List<Event> all = journal.events();
            Report.write(all, out.resolve("tables"));
            System.out.println("Replayed " + from + " to " + to + ": " + all.size() + " events");
            return all;
        }
    }
}
