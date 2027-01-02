package nz.co.ksktech.prices;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** count | go | details | dividends | status | delete (docs/PRICE-DOWNLOAD.md). Started by scripts/prices.sh. */
public final class Main {

    /** Fixed on purpose: the key can't be sent anywhere else. */
    private static final URI MASSIVE = URI.create("https://api.massive.com");

    /** The US regulator's free files: no key, at most 10 requests a second. We ask twice a second. */
    private static final URI SEC = URI.create("https://data.sec.gov");

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args, Path.of("/prices"), Path.of("/run/keys/massive_api_key.txt"), new BufferedReader(new InputStreamReader(System.in))));
    }

    static int run(String[] args, Path folder, Path keyFile, BufferedReader in) {
        String what = args.length == 1 ? args[0] : "";
        try {
            if (!List.of("count", "go", "details", "dividends", "status", "delete").contains(what)) {
                Log.say("use: count | go | details | dividends | status | delete");
                return 2;
            }
            Store store = new Store(folder);
            if (what.equals("status")) return status(store);
            FileLock lock = store.lock();
            if (lock == null) {
                Log.say("STOP: the download is already running.");
                return 1;
            }
            try (var channel = lock.acquiredBy()) {
                if (what.equals("delete")) return delete(store, in);
                Gate gate = new Gate(store.root.resolve("last-request.txt"), Clock.systemUTC(), d -> Thread.sleep(d));
                Massive massive = new Massive(MASSIVE, key(keyFile), gate, Duration.ofMinutes(2));
                Download d = new Download(store, massive, gate, Clock.systemUTC());
                if (what.equals("dividends")) return d.dividends() ? 0 : 1;
                if (!what.equals("details")) return d.run(what.equals("go")) ? 0 : 1;
                Gate slow = new Gate(store.root.resolve("last-request-sec.txt"), Clock.systemUTC(), x -> Thread.sleep(x), Duration.ofMillis(500));
                return new Details(store, d, Massive.sec(SEC, contact(keyFile.resolveSibling("sec_contact.txt")), slow, Duration.ofMinutes(1)), slow).run() ? 0 : 1;
            }
        } catch (InterruptedException e) {
            Log.say("Stopped. The same command goes on from here.");
            return 1;
        } catch (IOException | RuntimeException e) {
            Log.say("STOP: " + e.getMessage());
            return 1;
        }
    }

    static String key(Path file) throws IOException {
        String key = Files.isRegularFile(file) ? Files.readString(file).strip() : "";
        if (!key.matches("[A-Za-z0-9_\\-]{16,128}")) throw new IllegalStateException("secrets/massive_api_key.txt must hold the key and nothing else");
        return key;
    }

    /** The SEC asks every program for a name and an e-mail address. */
    static String contact(Path file) throws IOException {
        String c = Files.isRegularFile(file) ? Files.readString(file).strip() : "";
        if (!c.matches("[\\x20-\\x7e]*[A-Za-z0-9._+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}") || c.length() > 120) {
            throw new IllegalStateException("secrets/sec_contact.txt must hold your name and e-mail address on one line (docs/PRICE-DOWNLOAD.md)");
        }
        return c;
    }

    private static int status(Store store) throws IOException {
        Log.say("First month: " + Store.text(store.root.resolve("first-month.txt")) + ". Last request: " + Store.text(store.root.resolve("last-request.txt")));
        for (String name : Store.PRICE_FOLDERS) {
            long[] n = {0, 0};
            for (Path f : files(store, name)) {
                if (f.toString().endsWith(".json.gz") && !f.getParent().toString().endsWith(".part")) {
                    n[0]++;
                    n[1] += Files.size(f);
                }
            }
            Log.say("  %-9s %6d files, %d MB".formatted(name, n[0], n[1] / 1_000_000));
        }
        String failed = Store.text(store.root.resolve("failed.txt"));
        if (!failed.isEmpty()) Log.say("Failed in the last run:\n" + failed);
        return 0;
    }

    private static List<Path> files(Store store, String name) throws IOException {
        Path dir = store.root.resolve(name);
        if (!Files.isDirectory(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return new ArrayList<>();
        try (Stream<Path> s = Files.walk(dir)) {   // doesn't follow links
            return new ArrayList<>(s.toList());
        }
    }

    /** Shows what would go, and deletes only after the word "delete". Only our own folders. */
    private static int delete(Store store, BufferedReader in) throws IOException {
        status(store);
        Log.say("This deletes the folders above in " + store.root + ". It can't be undone. Type delete to go on:");
        String answer = in.readLine();
        if (answer == null || !answer.strip().equals("delete")) {
            Log.say("Nothing deleted.");
            return 1;
        }
        for (String name : Store.PRICE_FOLDERS) {
            List<Path> all = files(store, name);
            all.sort(Comparator.reverseOrder());
            for (Path p : all) Files.delete(p);
        }
        Log.say("Deleted.");
        return 0;
    }
}
