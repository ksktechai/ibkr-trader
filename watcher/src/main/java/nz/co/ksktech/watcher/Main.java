package nz.co.ksktech.watcher;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;

/**
 * The independent watcher (docs/WATCHER.md). It only reads, and only talks: it can't trade, restart or change any bot.
 *
 * <pre>
 * run       for ever, one round a minute
 * check     one look at everything, printed; writes nothing and sends nothing
 * healthy   exit 0 if a round ended in the last 5 minutes
 * </pre>
 */
public final class Main {

    public static void main(String[] args) throws Exception {
        String what = args.length == 0 ? "" : args[0];
        Path own = Path.of(env("WATCHER_OWN", "/own"));
        switch (what) {
            case "healthy" -> System.exit(Watcher.healthy(own, Instant.now()) ? 0 : 1);
            case "check" -> checks(new Web()).all(Instant.now()).forEach(f -> System.out.println(f.state() + " " + f.id() + (f.state() == Finding.State.BAD || f.state() == Finding.State.EVENT ? ": " + f.text() : "")));
            case "run" -> run(own);
            default -> { System.err.println("Use: run | check | healthy"); System.exit(2); }
        }
    }

    private static void run(Path own) throws IOException, InterruptedException {
        Web web = new Web();
        Path key = Path.of("/run/keys/watcher_telegram_token.txt"), address = Path.of("/run/keys/watcher_healthchecks_url.txt");
        boolean messages = "yes".equals(env("WATCHER_MESSAGES", "no"));
        if (messages && (!Files.isRegularFile(key) || !Files.isRegularFile(address) || env("WATCHER_CHAT_ID", "").isBlank())) {
            throw new IllegalStateException("not started: messages are on, but the key, the check's address or the chat is missing (docs/WATCHER.md)");
        }
        Watcher w = new Watcher(checks(web)::all, Path.of(env("WATCHER_QUIET", "/control/quiet.csv")), new Own(own), messages ? web.telegram(key, env("WATCHER_CHAT_ID", "")) : null,
                messages ? web.here(address) : null, ZoneId.of(env("WATCHER_ZONE", "UTC")), System.out::println);
        System.out.println("watcher started; messages are " + (messages ? "on" : "off: what it would send is only written down"));
        while (true) {
            try {
                w.round(Instant.now());
            } catch (IOException | RuntimeException e) {                // its own storage: say it in the log and go on; "healthy" shows it
                System.out.println("round failed: " + e.getClass().getSimpleName());
            }
            Thread.sleep(60_000 - System.currentTimeMillis() % 60_000);
        }
    }

    private static Checks checks(Web web) {
        Path in = Path.of(env("WATCHER_SOURCES", "/source"));
        URI page = URI.create(env("WATCHER_HEALTH_PAGE", "http://host.docker.internal:8080/q/health"));
        return new Checks(new Checks.Places(in.resolve("trader"), in.resolve("tiger-trader/tiger-trader"), in.resolve("tiger-collector"), in.resolve("crypto-forward"),
                () -> web.health(page), () -> Path.of(env("WATCHER_OWN", "/own")).toFile().getUsableSpace()));
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v.trim();
    }
}
