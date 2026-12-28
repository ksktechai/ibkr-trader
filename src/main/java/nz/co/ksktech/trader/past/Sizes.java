package nz.co.ksktech.trader.past;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** What was known on a day: split-converted closes and the number of shares from filings that were already public. Pure. */
public final class Sizes {

    /** Massive's codes for what IBKR calls COMMON. */
    static final Set<String> ORDINARY = Set.of("CS", "OS");

    private Sizes() {
    }

    /** A price of {@code since}, in the shares of {@code day}: after 10 old shares became 1, 0.50 counts as 5.00. */
    static BigDecimal price(BigDecimal p, LocalDate since, LocalDate day, List<PriceFolder.Split> splits) {
        for (var s : splits) if (s.day().isAfter(since) && !s.day().isAfter(day)) p = p.multiply(s.from()).divide(s.to(), MathContext.DECIMAL64);
        return p;
    }

    /** The newest filing published before {@code day}, in the shares of that day. Empty: nobody could know. */
    static Optional<BigDecimal> shares(List<PriceFolder.Filing> filings, LocalDate day, List<PriceFolder.Split> splits) {
        return filings.stream().filter(f -> f.filed().isBefore(day) && f.shares().compareTo(BigDecimal.valueOf(1000)) >= 0)
                .max(Comparator.comparing(PriceFolder.Filing::filed).thenComparing(PriceFolder.Filing::asOf)).map(f -> {
                    BigDecimal n = f.shares();
                    for (var s : splits) if (s.day().isAfter(f.asOf()) && !s.day().isAfter(day)) n = n.multiply(s.to()).divide(s.from(), MathContext.DECIMAL64);
                    return n;
                });
    }
}
