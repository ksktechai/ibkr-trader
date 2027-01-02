package nz.co.ksktech.trader.past;

import java.math.BigDecimal;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** scripts/past.sh check | stage1. Reads the downloaded prices and the bot's saved files; no broker, no network, no order. */
public final class Main {

    static final String RESULT = "stage1-RESULT.txt";

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.getenv(), Path.of("/prices"), Path.of("/bot"), Path.of("/wanted")));
    }

    static int run(String[] args, Map<String, String> env, Path prices, Path bot, Path wanted) {
        String what = args.length == 1 ? args[0] : "";
        try {
            return switch (what) {
                case "check" -> check(prices, bot, wanted) == CodeCheck.Verdict.FAIL ? 1 : 0;
                case "stage1" -> stageOne(env, prices, bot, wanted);
                default -> {
                    System.out.println("use: check or stage1");
                    yield 2;
                }
            };
        } catch (Exception e) {
            System.out.println("[past] STOP: " + e);
            return 1;
        }
    }

    private static void say(String s) { System.out.println("[past] " + s); }

    private static CodeCheck.Verdict check(Path prices, Path bot, Path wanted) throws Exception {
        CodeCheck.Outcome o = new CodeCheck(prices, bot, RegisteredRules.load(), Main::say).run();
        want(wanted, o.wanted());
        return o.overall();
    }

    /** For scripts/prices.sh details. */
    private static void want(Path folder, Set<String> stocks) throws Exception { write(folder.resolve("stocks.csv"), stocks.isEmpty() ? "" : String.join("\n", stocks) + "\n"); }

    private static void write(Path f, String text) throws Exception {
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        Files.writeString(tmp, text);
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Once, after the owner's yes, and only behind a passed code check. Nothing about money is printed before everything is there. */
    private static int stageOne(Map<String, String> env, Path prices, Path bot, Path wanted) throws Exception {
        if (!"yes".equals(env.get("HISTORY_STAGE1_APPROVED"))) {
            say("NOT STARTED. Stage 1 runs once, after the independent review and the owner's own yes (HISTORY_STAGE1_APPROVED=yes).");
            return 1;
        }
        return once(wanted, () -> stageOneText(env, prices, bot, wanted));
    }

    /** Only one run at a time and only one result, ever. A run that ends without a text, or dies, leaves the way free for the next one. */
    static int once(Path wanted, java.util.concurrent.Callable<Optional<String>> work) throws Exception {
        try (FileChannel c = FileChannel.open(wanted.resolve("stage1.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE); FileLock lock = c.tryLock()) {
            if (lock == null) {
                say("NOT STARTED: stage 1 is already running.");
                return 1;
            }
            Path result = wanted.resolve(RESULT);
            if (Files.exists(result)) {
                say("Stage 1 has been run. It is judged once: see " + RESULT + ".");
                return 1;
            }
            Optional<String> text = work.call();
            if (text.isEmpty()) return 1;
            Path tmp = Files.createTempFile(wanted, "stage1-", ".tmp");
            try {
                Files.writeString(tmp, text.get());
                Files.move(tmp, result);                                        // refuses to replace one
            } finally {
                Files.deleteIfExists(tmp);
            }
            System.out.println(text.get());
            return 0;
        }
    }

    private static Optional<String> stageOneText(Map<String, String> env, Path prices, Path bot, Path wanted) throws Exception {
        if (check(prices, bot, wanted) != CodeCheck.Verdict.PASS) {
            say("NOT STARTED: the code check hasn't passed.");
            return Optional.empty();
        }
        String start = env.getOrDefault("TRADER_REAL_SIZE_START_USD", ""), pct = env.getOrDefault("HISTORY_STAGE1_RISK_PCT", "");
        if (start.isBlank() || pct.isBlank()) {
            say("NOT STARTED: the information account of amendment 2 isn't set (TRADER_REAL_SIZE_START_USD and HISTORY_STAGE1_RISK_PCT in .env).");
            return Optional.empty();
        }
        StageOne stage = new StageOne(new PriceFolder(prices), StageOne.months(), RegisteredRules.load(), Main::say);
        say("Reading " + StageOne.FIRST + " to " + StageOne.LAST + " ...");
        if (!stage.prepare()) {
            say("NOT STARTED: prices are missing.");
            return Optional.empty();
        }
        var text = stage.wanted().isEmpty() ? stage.run(new BigDecimal(start), new BigDecimal(pct)) : Optional.<String>empty();
        if (text.isEmpty()) {
            want(wanted, stage.wanted());
            say("NOT YET: facts are missing for " + stage.wanted().size() + " stock-days. Run scripts/prices.sh details, then this again. No result was shown.");
            return Optional.empty();
        }
        return text;
    }
}
