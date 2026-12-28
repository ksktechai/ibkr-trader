package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The strikes of 22 December 2026 on the real saved chains (review D3). Tiger's prices may not be published, so the
 * files are not in the repository: run it with TIGER_CHAINS_DIR=.../options/2026-12-22 (SPY.csv, intraday/SPY-1030.csv, ...).
 */
@EnabledIfEnvironmentVariable(named = "TIGER_CHAINS_DIR", matches = ".+")
class RealChainReplayTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 22);

    static List<OptionQuote> read(Path f, LocalDate expiry) throws IOException {
        List<String> lines = Files.readAllLines(f);
        Map<String, Integer> col = new HashMap<>();
        String[] h = lines.getFirst().split(",");
        for (int i = 0; i < h.length; i++) col.put(h[i], i);
        List<OptionQuote> out = new ArrayList<>();
        for (String l : lines.subList(1, lines.size())) {
            String[] c = l.split(",", -1);
            if (!expiry.toString().equals(c[col.get("expiry")])) continue;
            out.add(new OptionQuote(expiry, new BigDecimal(c[col.get("strike")]), c[col.get("right")], number(c[col.get("bid")]),
                    number(c[col.get("ask")]), number(c[col.get("delta")])));
        }
        return out;
    }

    private static Double number(String s) {
        return s.isBlank() ? null : Double.valueOf(s);
    }

    private static void check(String file, LocalDate expiry, double target, double width, double maxLeg, int strike,
                              String credit, double minCredit) throws IOException {
        LiveDelta.Check k = LiveDelta.assess(read(Path.of(System.getenv("TIGER_CHAINS_DIR")).resolve(file), expiry), expiry, maxLeg);
        assertThat(k.problem()).as(file).isNull();
        OptionQuote s = k.chain().stream().filter(q -> q.delta() != null)
                .min(Comparator.comparingDouble(q -> Math.abs(-q.delta() - target))).orElseThrow();
        assertThat(s.strike().intValue()).as(file).isEqualTo(strike);
        OptionQuote l = k.chain().stream().filter(q -> "PUT".equals(q.right())
                && q.strike().compareTo(s.strike().subtract(BigDecimal.valueOf(width))) == 0).findFirst().orElseThrow();
        assertThat(Prices.text(Prices.midCredit(s, l))).as(file).isEqualTo(credit);
        assertThat(Prices.midCredit(s, l) >= minCredit).as(file + " reaches the minimum").isEqualTo(minCredit == 0.60);
        System.out.println(file + ": " + k.describe(s, target));
    }

    @Test
    void monthly() throws IOException {
        LocalDate exp = DAY.plusDays(38);
        check("SPY.csv", exp, 0.30, 3, 0.30, 712, "0.605", 0.60);
        check("QQQ.csv", exp, 0.30, 3, 0.30, 646, "0.685", 0.60);
        check("IWM.csv", exp, 0.30, 3, 0.30, 259, "0.64", 0.60);
    }

    @Test
    void sameDayAt1030() throws IOException {
        check("intraday/SPY-1030.csv", DAY, 0.175, 5, 0.15, 725, "0.26", 0.55);
        check("intraday/QQQ-1030.csv", DAY, 0.175, 5, 0.15, 664, "0.30", 0.55);
        check("intraday/IWM-1030.csv", DAY, 0.175, 2, 0.15, 265, "0.10", 0.55);
    }
}
