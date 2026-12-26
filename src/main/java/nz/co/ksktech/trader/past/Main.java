package nz.co.ksktech.trader.past;

import java.nio.file.Files;
import java.nio.file.Path;

/** scripts/past.sh check. Reads the downloaded prices and the bot's saved files; no broker, no network, no order. */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args, Path.of("/prices"), Path.of("/bot"), Path.of("/wanted")));
    }

    static int run(String[] args, Path prices, Path bot, Path wanted) {
        if (args.length != 1 || !args[0].equals("check")) {
            System.out.println("use: check");
            return 2;
        }
        try {
            CodeCheck.Outcome o = new CodeCheck(prices, bot, RegisteredRules.load(), s -> System.out.println("[past] " + s)).run();
            Path f = wanted.resolve("stocks.csv"), tmp = wanted.resolve("stocks.csv.tmp");
            Files.writeString(tmp, o.wanted().isEmpty() ? "" : String.join("\n", o.wanted()) + "\n");
            Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            return o.overall() == CodeCheck.Verdict.FAIL ? 1 : 0;
        } catch (Exception e) {
            System.out.println("[past] STOP: " + e);
            return 1;
        }
    }
}
