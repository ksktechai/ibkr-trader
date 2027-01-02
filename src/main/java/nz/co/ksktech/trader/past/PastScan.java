package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.risk.RiskGuard;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One morning scan over old prices, with only what was known at that second: finished minutes, that day's share type and exchange, and filings
 * already public. Stands in for IBKR's scanner (docs/SMALLCAP-HISTORY-TEST.md).
 */
public final class PastScan {

    static final BigDecimal LEAST_RISE = new BigDecimal("0.10");

    /** What the scan sees of one stock: its last finished price, the rise since yesterday's close, the shares traded since 04:00. */
    public record Seen(String ticker, BigDecimal last, BigDecimal rise, long volume) {
    }

    /** Where the scan looks up what a stock was on that day. */
    public interface Facts {
        /** Null: not downloaded yet. */
        PriceFolder.Listing listing(String ticker) throws IOException;

        /** Null: not downloaded yet. Empty: unknown. */
        Optional<BigDecimal> shares(PriceFolder.Listing listing, String ticker) throws IOException;
    }

    /**
     * @param watched     the first stocks that pass, in order
     * @param unknownSize those of them whose company size nobody could know (kept, as the plan says)
     * @param unknownType those of them whose kind of share nobody could know (kept too)
     * @param wanted      stocks whose facts must be downloaded before this scan is certain
     * @param why         for each stock that didn't make it, the reason; never a price
     */
    public record Result(List<Instrument> watched, List<String> unknownSize, List<String> unknownType, List<String> wanted, Map<String, String> why) {
    }

    private final TraderConfig.SmallCap cfg;

    public PastScan(TraderConfig cfg) {
        this.cfg = cfg.smallcap();
    }

    static Seen see(String ticker, BigDecimal prevClose, List<Candle> day, Instant now) {
        BigDecimal last = null;
        long volume = 0;
        for (Candle b : day) {
            if (b.start().plusSeconds(60).isAfter(now)) break;
            last = b.close();
            volume += b.volume();
        }
        if (last == null) return new Seen(ticker, null, null, 0);
        return new Seen(ticker, last, prevClose == null || prevClose.signum() <= 0 ? null : last.divide(prevClose, MathContext.DECIMAL64).subtract(BigDecimal.ONE), volume);
    }

    /** Why the scanner wouldn't show it, or null. */
    String outside(Seen s) {
        if (s.last() == null) return "no finished minute yet";
        if (s.rise() == null) return "no earlier close known";
        if (s.last().compareTo(cfg.minPrice()) < 0 || s.last().compareTo(cfg.maxPrice()) > 0) return "price outside the band";
        if (s.volume() <= cfg.minPremarketVolume()) return "too few shares traded";
        if (s.rise().compareTo(LEAST_RISE) < 0) return "up less than 10%";
        return null;
    }

    Result scan(List<Seen> all, Facts facts) throws IOException {
        List<Instrument> watched = new ArrayList<>();
        List<String> unknown = new ArrayList<>(), untyped = new ArrayList<>(), wanted = new ArrayList<>();
        Map<String, String> why = new LinkedHashMap<>();
        int sure = 0;
        for (Seen s : all.stream().filter(x -> {
            String no = outside(x);
            if (no != null) why.put(x.ticker(), no);
            return no == null;
        }).sorted(Comparator.comparing(Seen::rise).reversed().thenComparing(Seen::ticker)).toList()) {
            if (sure >= cfg.maxWatched()) {
                why.put(s.ticker(), "five others were up more");
                continue;
            }
            PriceFolder.Listing l = facts.listing(s.ticker());
            if (l == null) {
                // Look a few further down, in case some of these turn out to be funds.
                if (watched.size() + wanted.size() < cfg.maxWatched() + 3) wanted.add(s.ticker());
                continue;
            }
            if (!l.type().isEmpty() && !Sizes.ORDINARY.contains(l.type())) {
                why.put(s.ticker(), "not ordinary shares (" + l.type() + ")");
                continue;
            }
            if (!RiskGuard.SCANNER_EXCHANGES.contains(l.exchange())) {
                why.put(s.ticker(), "not on NASDAQ, NYSE or ARCA (" + (l.exchange().isEmpty() ? "unknown" : l.exchange()) + ")");
                continue;
            }
            Optional<BigDecimal> shares = facts.shares(l, s.ticker());
            if (shares == null) {
                if (watched.size() + wanted.size() < cfg.maxWatched() + 3) wanted.add(s.ticker());
                continue;
            }
            if (shares.isPresent() && shares.get().multiply(s.last()).compareTo(BigDecimal.valueOf(cfg.maxMarketCapUsd())) >= 0) {
                why.put(s.ticker(), "company too big");
                continue;
            }
            if (shares.isEmpty()) unknown.add(s.ticker());
            if (l.type().isEmpty()) untyped.add(s.ticker());
            watched.add(new Instrument(s.ticker(), "SMART", l.exchange(), "USD"));
            sure++;
        }
        return new Result(List.copyOf(watched), List.copyOf(unknown), List.copyOf(untyped), List.copyOf(wanted), why);
    }
}
