package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Pure: picks today's put credit spread from the option chain, or says why there is none. */
public final class SpreadPicker {

    /** The spread to try: sell {@code shortPut}, buy {@code longPut} (same expiry, {@code width} lower). */
    public record Candidate(LocalDate expiry, OptionQuote shortPut, OptionQuote longPut, double midCredit,
                            double maxLossUsd) {
        public BigDecimal shortStrike() { return shortPut.strike(); }
        public BigDecimal longStrike() { return longPut.strike(); }

        public String describe() {
            return String.format("%s %s/%s put spread, credit about %s (max loss USD %.0f)", expiry,
                    shortStrike().stripTrailingZeros().toPlainString(), longStrike().stripTrailingZeros().toPlainString(),
                    Prices.text(midCredit), maxLossUsd);
        }
    }

    public record Result(Optional<Candidate> candidate, String reason) {
        static Result none(String reason) { return new Result(Optional.empty(), reason); }
    }

    private final Rules rules;

    public SpreadPicker(Rules rules) {
        this.rules = rules;
    }

    /** A refusal without its numbers, for counting. */
    static String category(String reason) {
        return reason.startsWith("credit") ? "credit too small" : reason.startsWith("quotes too wide") ? "quotes too wide"
                : reason.startsWith("max loss") ? "max loss too big" : "no fitting strikes";
    }

    /** The expiry to trade: within [minDays, maxDays], nearest to targetDays. */
    public Optional<LocalDate> expiry(List<LocalDate> expiries, LocalDate today) {
        return expiries.stream()
                .filter(d -> {
                    long days = ChronoUnit.DAYS.between(today, d);
                    return days >= rules.minDays() && days <= rules.maxDays();
                })
                .min(Comparator.comparingLong((LocalDate d) -> Math.abs(ChronoUnit.DAYS.between(today, d) - rules.targetDays()))
                        .thenComparing(Comparator.naturalOrder()));
    }

    /** From the puts of one expiry. */
    public Result pick(List<OptionQuote> chain, LocalDate expiry) {
        List<OptionQuote> puts = chain.stream()
                .filter(q -> "PUT".equals(q.right()) && expiry.equals(q.expiry()) && q.strike() != null)
                .toList();
        if (puts.isEmpty()) return Result.none("no puts for " + expiry);
        Optional<OptionQuote> shortPut = puts.stream()
                .filter(q -> q.delta() != null && q.delta() < 0 && q.hasMarket())
                .min(Comparator.comparingDouble((OptionQuote q) -> Math.abs(Math.abs(q.delta()) - rules.targetDelta()))
                        .thenComparing(OptionQuote::strike));
        if (shortPut.isEmpty()) return Result.none("no put with a delta and a market for " + expiry);
        OptionQuote s = shortPut.get();
        if (Math.abs(Math.abs(s.delta()) - rules.targetDelta()) > 0.07) {
            return Result.none(String.format("nearest put delta %.2f is too far from %.2f", s.delta(), rules.targetDelta()));
        }
        BigDecimal longStrike = s.strike().subtract(BigDecimal.valueOf(rules.width()));
        Optional<OptionQuote> longPut = puts.stream().filter(q -> q.strike().compareTo(longStrike) == 0).findFirst();
        if (longPut.isEmpty()) return Result.none("no " + longStrike.toPlainString() + " put to buy");
        OptionQuote l = longPut.get();
        if (!l.hasMarket()) return Result.none("no market in the " + longStrike.toPlainString() + " put");
        if (s.width() > rules.maxLegSpread() || l.width() > rules.maxLegSpread()) {
            return Result.none(String.format("quotes too wide (%.2f and %.2f)", s.width(), l.width()));
        }
        double credit = Prices.midCredit(s, l);
        double maxLoss = Prices.round((rules.width() - credit) * 100 * rules.contracts());
        Candidate c = new Candidate(expiry, s, l, credit, maxLoss);
        if (credit < rules.minCredit() - 1e-9) {
            return Result.none(String.format("credit %s below the minimum %.2f (%s)", Prices.text(credit), rules.minCredit(), c.describe()));
        }
        if (maxLoss > rules.maxLossUsd()) {
            return Result.none(String.format("max loss USD %.0f above the cap USD %.0f", maxLoss, rules.maxLossUsd()));
        }
        return new Result(Optional.of(c), "ok");
    }
}
