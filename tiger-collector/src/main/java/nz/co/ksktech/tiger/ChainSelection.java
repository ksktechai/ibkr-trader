package nz.co.ksktech.tiger;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Which part of a chain is worth keeping: expiries up to {@code maxDays} away and strikes within
 * {@code strikeRange} (e.g. 0.10 = 10%) of the underlying price. Pure.
 */
public record ChainSelection(int maxDays, double strikeRange) {

    public List<LocalDate> expiries(List<LocalDate> listed, LocalDate today) {
        return listed.stream()
                .filter(d -> !d.isBefore(today) && ChronoUnit.DAYS.between(today, d) <= maxDays)
                .sorted()
                .toList();
    }

    public List<OptionQuote> strikes(List<OptionQuote> chain, double spot) {
        BigDecimal low = BigDecimal.valueOf(spot * (1 - strikeRange));
        BigDecimal high = BigDecimal.valueOf(spot * (1 + strikeRange));
        return chain.stream()
                .filter(q -> q.strike() != null && q.strike().compareTo(low) >= 0 && q.strike().compareTo(high) <= 0)
                .toList();
    }
}
