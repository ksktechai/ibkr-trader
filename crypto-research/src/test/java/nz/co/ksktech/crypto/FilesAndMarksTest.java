package nz.co.ksktech.crypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FilesAndMarksTest {
    @TempDir Path dir;

    /** The page and the program must say the same. */
    @Test void theRegisteredFiguresAreUnchanged() {
        assertThat(Registered.AVERAGE_DAYS).isEqualTo(100);
        assertThat(Registered.DATA_START).isEqualTo(LocalDate.of(2017, 9, 23));
        assertThat(List.of(Registered.HIGH_DAYS, Registered.LOW_DAYS, Registered.RETURN_DAYS, Registered.TIME_LIMIT_DAYS)).containsExactly(20, 10, 20, 20);
        assertThat(Registered.DEVIATIONS).isEqualTo(2);
        assertThat(Strategy.values()).hasSize(3);
        assertThat(Registered.SHARES).containsExactly(0.15, 0.25, 0.5, 1.0);
        assertThat(List.of(Registered.MAIN.fee(), Registered.MAIN.gap(), Registered.DOUBLED.fee(), Registered.DOUBLED.gap())).containsExactly(0.001, 0.0005, 0.002, 0.001);
        assertThat(Registered.SENSITIVITY).hasSize(10);
        assertThat(List.of(Registered.MAX_FALL, Registered.LEVEL)).containsExactly(0.15, 0.025 / 3);
        assertThat(List.of(Registered.BLOCK_DAYS, Registered.DRAWS, Registered.MIN_YEARS_AHEAD)).containsExactly(60, 10_000, 5);
        assertThat(Registered.SEED).isEqualTo(20261228L);
        assertThat(Experiment.years()).hasSize(9);
    }

    @Test void readsBothFormatsAndAllThreeTimeUnits() throws IOException {
        Path f = Files.writeString(dir.resolve("a.csv"), "1514764800,1,3,1,2,5.5,10\n");
        Path g = Files.writeString(dir.resolve("b.csv"), "open_time,open\n1514851200000,1,3,1,2,5,1514937599999,1\n1735689600000000,1,3,1,2,5,1,1\n");
        assertThat(Prices.read(List.of(f, g)).stream().map(Prices.Candle::epochSecond)).containsExactly(1514764800L, 1514851200L, 1735689600L);
    }

    @Test void badLinesStopTheRun() throws IOException {
        for (String bad : List.of("1514764800,1,3,1,x,5\n", "1514764800,1,3\n", "1514764800,1,3,0,2,5\n", "1514764800,1,1.5,1,2,5\n")) {
            Path f = Files.writeString(dir.resolve("bad.csv"), bad);
            assertThatThrownBy(() -> Prices.read(List.of(f))).isInstanceOf(IOException.class);
        }
        var c = new Prices.Candle(86_400, 1, 1, 1, 1, 1);
        assertThatThrownBy(() -> new Prices("A", List.of(c, c), List.of())).hasMessageContaining("two candles");
        assertThatThrownBy(() -> new Prices("A", List.of(new Prices.Candle(3600, 1, 1, 1, 1, 1)), List.of())).hasMessageContaining("00:00 UTC");
    }

    @Test void aShiftedHourStopsTheFirstSourceAndIsKeptInTheSecond() {
        var c = new Prices.Candle(86_400 + 3600 + 1694, 7, 7, 7, 7, 1);
        assertThatThrownBy(() -> new Prices("A", List.of(), List.of(c))).hasMessageContaining("on the hour");
        Prices p = new Prices("A", List.of(), List.of(c), false);
        assertThat(p.offTheHour()).isEqualTo(1);
        assertThat(p.firstHour(LocalDate.of(1970, 1, 2), 1)).isEqualTo(c);
    }

    @Test void theCheckFindsHolesAndDisagreement() {
        LocalDate a = LocalDate.of(2020, 1, 1), b = a.plusDays(99);
        assertThat(Check.of(List.of(Made.prices("A", a, b, d -> 5)), a, b).ok()).isTrue();
        assertThat(Check.of(List.of(Made.prices("A", a, b, d -> d.getDayOfYear() <= 10 ? Double.NaN : 5)), a, b).ok()).isTrue();
        assertThat(Check.of(List.of(Made.prices("A", a, b, d -> d.getDayOfYear() <= 11 ? Double.NaN : 5)), a, b).ok()).isFalse();
        Prices p = Made.prices("A", a, b, d -> 5);
        for (int i = 0; i < 6; i++) { long t = a.plusDays(i).toEpochDay() * 86_400 + 23 * 3600; p.hours.put(t, new Prices.Candle(t, 6, 6, 6, 6, 1)); }
        assertThat(Check.of(List.of(p), a, b).ok()).isFalse();
    }

    @Test void aRuleWithRealSkillPassesAndLuckAloneDoesNot() {
        // Long rises and falls: following the trend must win here.
        var good = List.of(waves("BTC/USD", 0), waves("ETH/USD", 40));
        Experiment.Verdict v = verdict(good);
        assertThat(v.screen()).containsExactly(true, true, true, true, true);
        assertThat(v.shown()).isTrue();
        int passed = 0;
        for (int i = 0; i < 20; i++) if (verdict(List.of(Made.walk("BTC/USD", 100 + i, 0, 0.03), Made.walk("ETH/USD", 200 + i, 0, 0.04))).shown()) passed++;
        assertThat(passed).isLessThanOrEqualTo(1);
    }

    static Prices waves(String coin, int shift) {
        return Made.prices(coin, Registered.DATA_START, Registered.END, d -> 1000 * Math.exp(0.7 * Math.sin((d.toEpochDay() + shift) * 2 * Math.PI / 400)));
    }

    static Experiment.Verdict verdict(List<Prices> p) {
        var m = Simulator.run(p, Rule.C1, 0.15, Registered.MAIN, Registered.START, Registered.END, Simulator.Variant.NORMAL);
        var d = Simulator.run(p, Rule.C1, 0.15, Registered.DOUBLED, Registered.START, Registered.END, Simulator.Variant.NORMAL);
        return Experiment.judge(m, d, p);
    }

    @Test void theWholeOrderOfWorkOnInventedPrices() throws IOException {
        Path data = dir.resolve("data"), out = dir.resolve("out");
        write(data.resolve("kraken"), "XBTUSD", Made.walk("a", 1, 0.0003, 0.03));
        write(data.resolve("kraken"), "ETHUSD", Made.walk("b", 2, 0.0003, 0.04));
        assertThat(Main.work("run", Strategy.C1, data, out)).isEqualTo(1);           // step 0 first
        assertThat(Main.work("check", Strategy.C1, data, out)).isZero();
        assertThat(Main.work("step0", Strategy.C1, data, out)).isZero();
        String zero = Files.readString(out.resolve("step0-c1.md"));
        assertThat(zero).contains("round trips in all").doesNotContain("Ends at").doesNotContain("Worst fall");
        assertThat(Main.work("run", Strategy.C1, data, out)).isZero();
        assertThat(Files.readString(out.resolve("c1/RESULT.md"))).contains("Synthetic execution", "Verdict at 15%", "not run, no files").doesNotContain("NaN", "Infinity");
        assertThat(Files.readAllLines(out.resolve("c1/daily-share-15.csv"))).hasSize(3196);
        assertThat(Files.readAllLines(out.resolve("c1/months.csv"))).hasSize(106);
        assertThat(Files.readAllLines(out.resolve("c1/sensitivity.csv"))).hasSize(41);
        assertThat(Main.work("run", Strategy.C1, data, out)).isEqualTo(1);           // once only
    }

    static void write(Path folder, String name, Prices p) throws IOException {
        Files.createDirectories(folder);
        Files.write(folder.resolve(name + "_1440.csv"), p.days.values().stream().map(FilesAndMarksTest::line).toList());
        Files.write(folder.resolve(name + "_60.csv"), p.hours.values().stream().map(FilesAndMarksTest::line).toList());
    }

    static String line(Prices.Candle c) { return c.epochSecond() + "," + c.open() + "," + c.high() + "," + c.low() + "," + c.close() + "," + c.volume() + ",1"; }

    /** Research on files: nothing here may reach a broker or the network. */
    @Test void noNetworkNoBroker() throws IOException {
        try (Stream<Path> s = Files.walk(Path.of("src/main/java"))) {
            String all = s.filter(p -> p.toString().endsWith(".java")).map(p -> { try { return Files.readString(p); } catch (IOException e) { throw new RuntimeException(e); } }).collect(Collectors.joining());
            assertThat(all).doesNotContain("java.net", "HttpClient", "tigerbrokers", "com.ib.", "secrets/", "getenv");
        }
    }
}
