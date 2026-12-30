package nz.co.ksktech.crypto;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** check, step0 STRATEGY or run STRATEGY, in that order. Reads files only: this program has no network code and no account. */
public final class Main {

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        if (args.length != 4) { System.err.println("Use: check|step0|run C1|C2|C3 PRICES_FOLDER RESULTS_FOLDER"); System.exit(2); }
        System.exit(work(args[0], Strategy.valueOf(args[1]), Path.of(args[2]), Path.of(args[3])));
    }

    static int work(String what, Strategy strategy, Path data, Path out) throws IOException {
        List<Prices> kraken = List.of(load("BTC/USD", data.resolve("kraken"), "XBTUSD_1440.csv", "XBTUSD_60.csv", true), load("ETH/USD", data.resolve("kraken"), "ETHUSD_1440.csv", "ETHUSD_60.csv", true));
        List<Prices> binance = Files.isDirectory(data.resolve("binance"))
                ? List.of(load("BTC/USDT", data.resolve("binance"), "BTCUSDT-1d-.*\\.csv", "BTCUSDT-1h-.*\\.csv", false), load("ETH/USDT", data.resolve("binance"), "ETHUSDT-1d-.*\\.csv", "ETHUSDT-1h-.*\\.csv", false))
                : null;
        Files.createDirectories(out);
        Check.Outcome check = Check.of(kraken, Registered.DATA_START, Registered.END);
        List<String> lines = new ArrayList<>(check.lines());
        boolean binanceOk = false;
        if (binance != null) {
            Check.Outcome second = Check.of(binance, Registered.DATA_START, Registered.END);
            lines.add(""); lines.add("Second source, Binance (for information):");
            lines.addAll(second.lines());
            binance.forEach(p -> lines.add(p.coin + ": " + p.offTheHour() + " hourly candles don't start on the hour, kept at their true time"));
            lines.addAll(Check.against(kraken, binance, Registered.DATA_START, Registered.END));
            binanceOk = second.ok();
        }
        Files.write(out.resolve("price-check.txt"), lines);
        if (!check.ok() || what.equals("check")) { lines.forEach(System.out::println); return check.ok() ? 0 : 1; }
        Path zero = out.resolve("step0-" + strategy.name().toLowerCase() + ".md"), result = out.resolve(strategy.name().toLowerCase());
        switch (what) {
            case "step0" -> {
                List<String> s = StepZero.of(strategy, kraken);
                Files.write(zero, s);
                s.forEach(System.out::println);
            }
            case "run" -> {
                if (!Files.exists(zero)) { System.err.println("Step 0 comes first."); return 1; }
                if (Files.exists(result)) { System.err.println(strategy + " has been run already: " + result + ". A registered test is run once."); return 1; }
                new Experiment(strategy, kraken, result).run(binanceOk ? binance : null);
                Files.readAllLines(result.resolve("RESULT.md")).forEach(System.out::println);
            }
            default -> { System.err.println("Unknown: " + what); return 2; }
        }
        return 0;
    }

    static Prices load(String coin, Path folder, String daily, String hourly, boolean strict) throws IOException {
        return new Prices(coin, Prices.read(files(folder, daily)), Prices.read(files(folder, hourly)), strict);
    }

    static List<Path> files(Path folder, String name) throws IOException {
        try (var s = Files.list(folder)) {
            List<Path> f = s.filter(p -> p.getFileName().toString().matches(name)).sorted().toList();
            if (f.isEmpty()) throw new IOException("no file " + name + " in " + folder);
            return f;
        }
    }
}
