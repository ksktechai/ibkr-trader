package nz.co.ksktech.trader;

import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Builds real TraderConfig instances and price bars for plain unit tests. */
public final class TestSupport {

    public static final ZoneId ET = ZoneId.of("America/New_York");
    public static final Instrument SOXL = new Instrument("SOXL", "SMART", "ARCA", "USD");
    public static final Instrument SOXS = new Instrument("SOXS", "SMART", "ARCA", "USD");
    /** A Wednesday. */
    public static final LocalDate DAY = LocalDate.of(2026, 12, 16);

    private TestSupport() {
    }

    public static TraderConfig config(String... overrides) {
        Map<String, String> p = new HashMap<>();
        p.put("trader.mode", "PAPER");
        p.put("trader.broker", "sim");
        p.put("trader.gateway.port", "4002");
        p.put("trader.instruments[0].symbol", "SOXL");
        p.put("trader.instruments[0].primary-exchange", "ARCA");
        p.put("trader.instruments[0].currency", "USD");
        p.put("trader.instruments[1].symbol", "SOXS");
        p.put("trader.instruments[1].primary-exchange", "ARCA");
        p.put("trader.instruments[1].currency", "USD");
        p.put("trader.risk.max-loss-per-trade-usd", "15.00");
        p.put("trader.risk.max-position-usd", "600.00");
        p.put("trader.risk.weekly-loss-limit-usd", "40.00");
        for (int i = 0; i < overrides.length; i += 2) {
            p.put(overrides[i], overrides[i + 1]);
        }
        SmallRyeConfig c = new SmallRyeConfigBuilder()
                .withMapping(TraderConfig.class)
                .withSources(new PropertiesConfigSource(p, "test", 500))
                .build();
        return c.getConfigMapping(TraderConfig.class);
    }

    /** A clock tests can move forward. */
    public static final class MutableClock extends java.time.Clock {
        private Instant now;

        public MutableClock(Instant start) {
            this.now = start;
        }

        public void set(Instant t) {
            now = t;
        }

        @Override
        public java.time.ZoneId getZone() {
            return java.time.ZoneOffset.UTC;
        }

        @Override
        public java.time.Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    public static Instant at(LocalDate day, int hour, int minute) {
        return day.atTime(LocalTime.of(hour, minute)).atZone(ET).toInstant();
    }

    public static Candle bar(Instant start, String o, String h, String l, String c, long vol) {
        return new Candle(start, new BigDecimal(o), new BigDecimal(h), new BigDecimal(l), new BigDecimal(c), vol);
    }

    /**
     * Session bars from 09:30: three opening-range bars (high 31.00, low 30.40, 100k volume each)
     * then {@code after} bars starting 09:45.
     */
    public static List<Candle> session(LocalDate day, String open, List<String[]> after) {
        List<Candle> bars = new ArrayList<>();
        bars.add(bar(at(day, 9, 30), open, "31.00", "30.40", "30.80", 100_000));
        bars.add(bar(at(day, 9, 35), "30.80", "30.95", "30.50", "30.70", 100_000));
        bars.add(bar(at(day, 9, 40), "30.70", "30.90", "30.60", "30.85", 100_000));
        Instant t = at(day, 9, 45);
        for (String[] a : after) {
            bars.add(bar(t, a[0], a[1], a[2], a[3], Long.parseLong(a[4])));
            t = t.plusSeconds(300);
        }
        return bars;
    }
}
