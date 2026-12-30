package nz.co.ksktech.cryptoforward;

import nz.co.ksktech.crypto.Prices;
import nz.co.ksktech.crypto.Registered;
import nz.co.ksktech.crypto.Rule;
import nz.co.ksktech.crypto.Simulator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/** The day-by-day program must give exactly what the registered study gives: same rule, same order of work, same cents. */
class ReplayTest {
    @TempDir Path dir;
    static final LocalDate FROM = LocalDate.of(2020, 1, 1), TO = LocalDate.of(2022, 12, 31);

    @Test void sameAsTheRegisteredSimulatorOnEveryDay() throws Exception {
        List<Prices> coins = new ArrayList<>();
        Files.createDirectories(dir.resolve("prices/kraken"));
        for (int c = 0; c < 2; c++) {
            Random r = new Random(40 + c);
            List<Prices.Candle> days = new ArrayList<>(), hours = new ArrayList<>();
            List<String> dayLines = new ArrayList<>(), hourLines = new ArrayList<>();
            double p = 1000;
            for (LocalDate d = FROM.minusDays(40); !d.isAfter(TO.plusDays(1)); d = d.plusDays(1)) {
                boolean gone = r.nextInt(60) == 0, quiet = r.nextInt(80) == 0;
                long t = d.toEpochDay() * 86_400;
                double open = p;
                for (int h = 0; h < 24; h++) {
                    double o = p;
                    p *= Math.exp(0.009 * r.nextGaussian());
                    if (gone || quiet && h > 0 || r.nextInt(12) == 0 && h < 23) continue;   // missing days, days without a usable hour, missing hours
                    hours.add(new Prices.Candle(t + h * 3600L, o, Math.max(o, p), Math.min(o, p), p, 1));
                    hourLines.add((t + h * 3600L) + "," + o + "," + Math.max(o, p) + "," + Math.min(o, p) + "," + p + ",1,1");
                }
                if (gone) continue;
                days.add(new Prices.Candle(t, open, Math.max(open, p), Math.min(open, p), p, 1));
                dayLines.add(t + "," + open + "," + Math.max(open, p) + "," + Math.min(open, p) + "," + p + ",1,1");
            }
            String name = c == 0 ? "XBTUSD" : "ETHUSD";
            Files.write(dir.resolve("prices/kraken/" + name + "_1440.csv"), dayLines);
            Files.write(dir.resolve("prices/kraken/" + name + "_60.csv"), hourLines);
            coins.add(new Prices(Settings.COINS.get(c), days, hours));
        }
        List<Event> all = Main.replay(dir.resolve("prices"), dir.resolve("out"), FROM, TO, List.of(Settings.Venue.KRAKEN));
        int fills = 0, misses = 0;
        for (var m : List.of(Settings.Model.PAST, Settings.Model.PAST_DOUBLED)) for (double share : Registered.SHARES) {
            var old = Simulator.run(coins, Rule.C2, share, m.costs, FROM, TO, Simulator.Variant.NORMAL);
            String book = "KRAKEN." + m + "." + Settings.shareName(share);
            List<Event> days = all.stream().filter(e -> e.type().equals("DAY") && e.text("book").equals(book)).toList();
            assertThat(days).hasSize(old.days().size());
            for (int i = 0; i < days.size() - 1; i++) {   // the study sells everything on its last day
                assertThat(days.get(i).day()).isEqualTo(old.days().get(i).date());
                assertThat(days.get(i).number("equity")).isEqualTo(old.days().get(i).equity());
                assertThat(days.get(i).number("cash")).isEqualTo(old.days().get(i).cash());
            }
            List<String> a = all.stream().filter(e -> e.type().equals("FILL") && e.text("book").equals(book) && !e.day().isAfter(TO)).map(e -> e.text("coin") + e.text("side") + e.text("time") + e.number("coins") + e.number("fee")).sorted().toList();
            assertThat(a).isEqualTo(old.orders().stream().filter(o -> !o.why().equals("end of the test")).map(o -> o.coin() + o.side() + o.time() + o.coins() + o.fee()).sorted().toList());
            long missed = all.stream().filter(e -> e.type().equals("MISS") && e.text("book").equals(book) && !e.day().isAfter(TO)).count();
            assertThat(missed).isEqualTo(old.noCandle() + old.tooSmall());
            fills += a.size();
            misses += (int) missed;
        }
        assertThat(fills).isGreaterThan(300);
        assertThat(misses).isPositive();
        assertThat(Audit.of(all).problems()).isEmpty();
        assertThat(all.stream().map(Event::type)).doesNotContain("QUOTE");
    }
}
