package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.time.LocalDate;

/** One option's quote. Bid/ask/delta may be null when Tiger has none. Delta is negative for puts. */
public record OptionQuote(LocalDate expiry, BigDecimal strike, String right, Double bid, Double ask, Double delta) {

    public boolean hasMarket() {
        return bid != null && ask != null && bid > 0 && ask >= bid;
    }

    public double mid() {
        return Prices.round((bid + ask) / 2);
    }

    public double width() {
        return ask - bid;
    }
}
