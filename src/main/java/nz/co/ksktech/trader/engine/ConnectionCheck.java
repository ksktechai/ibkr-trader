package nz.co.ksktech.trader.engine;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import nz.co.ksktech.trader.broker.BrokerGateway;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * Read-only smoke test: with CHECK_ONLY=true the app connects, prints account, positions and recent bars
 * for each instrument, then exits. It never places or cancels an order.
 */
@ApplicationScoped
public class ConnectionCheck {

    private final boolean checkOnly;
    private final TraderConfig cfg;
    private final Instance<BrokerGateway> brokers;
    private final Clock clock;

    public ConnectionCheck(@ConfigProperty(name = "check.only", defaultValue = "false") boolean checkOnly,
                           TraderConfig cfg, Instance<BrokerGateway> brokers, Clock clock) {
        this.checkOnly = checkOnly;
        this.cfg = cfg;
        this.brokers = brokers;
        this.clock = clock;
    }

    void onStart(@Observes @Priority(1) StartupEvent ev) {
        if (!checkOnly) return;
        int exit = 0;
        try {
            BrokerGateway b = brokers.get();
            b.connect();
            out("connected: " + b.isConnected() + " (mode " + cfg.mode() + ", port " + cfg.gateway().port() + ")");
            var acct = nz.co.ksktech.trader.safety.AccountCheck.check(cfg.mode(), b.accounts(),
                    cfg.gateway().allowedAccounts());
            out("account check: " + (acct.ok() ? "OK, trades " + nz.co.ksktech.trader.core.WireLog.maskAccount(acct.account())
                    : "NO TRADES: " + acct.problem()));
            out("account (USD): " + b.account());
            // The bot asks before every buy. IBKR used to refuse the third time on one connection (24 Dec 2026).
            for (int k = 2; k <= ACCOUNT_READS; k++) b.account();
            out("account read " + ACCOUNT_READS + " times in a row: OK");
            out("positions: " + b.positions());
            ZoneId ny = ZoneId.of(cfg.schedule().timeZone());
            try {
                List<Candle> spy = b.intradayBarsExtended(SPY, clock.instant().atZone(ny).toLocalDate());
                out("market data: " + freshness(spy, clock.instant(), ny));
            } catch (RuntimeException e) {
                out("market data: could not test (" + e.getMessage() + ")");
            }
            for (Instrument i : QUOTE_CHECKS) out("live quote " + i.symbol() + " (" + i.primaryExchange() + "): " + quote(b, i));
            LocalDate lastSession = clock.instant().atZone(ZoneId.of(cfg.schedule().timeZone())).toLocalDate();
            for (Instrument i : cfg.instruments().stream().map(Instrument::from).toList()) {
                List<Candle> daily = b.dailyBars(i, 3);
                out(i.key() + " last daily bars: " + daily);
                if (!daily.isEmpty()) {
                    LocalDate d = daily.getLast().start().atZone(ZoneId.of(cfg.schedule().timeZone())).toLocalDate();
                    List<Candle> intraday = b.intradayBars(i, d.isAfter(lastSession) ? lastSession : d);
                    out(i.key() + " 5-min bars on " + d + ": " + intraday.size()
                            + (intraday.isEmpty() ? "" : ", first " + intraday.getFirst()));
                }
            }
            out("CHECK OK");
        } catch (RuntimeException e) {
            out("CHECK FAILED: " + e.getMessage());
            exit = 1;
        }
        Quarkus.asyncExit(exit);
    }

    private static final int ACCOUNT_READS = 5;

    static final Instrument SPY = new Instrument("SPY", "SMART", "ARCA", "USD");

    /** One stock per US data network (B, C, A): the small-cap scanner finds stocks on all three. */
    static final List<Instrument> QUOTE_CHECKS = List.of(SPY, new Instrument("AAPL", "SMART", "NASDAQ", "USD"),
            new Instrument("IBM", "SMART", "NYSE", "USD"));

    /** Does this login get real-time quotes? Never fails the check: the bot trades on bars, not on quotes. */
    static String quote(nz.co.ksktech.trader.broker.MarketData b, Instrument i) {
        try {
            var r = b.quoteAccess(i);
            return r.access() + " (" + r.detail() + ")";
        } catch (RuntimeException e) {
            return "UNKNOWN (" + e.getMessage() + ")";
        }
    }

    /**
     * Pure: is IBKR sending real-time or delayed bars? Compares the newest completed 1-minute SPY bar (premarket
     * included) with the clock, using the same limit as the bot's own refusal to trade on delayed data
     * ({@link nz.co.ksktech.trader.strategy.SmallCapMomentum#MAX_DELAY_MINUTES}). Works from 04:00 New York.
     */
    static String freshness(List<Candle> bars, java.time.Instant now, ZoneId zone) {
        List<Candle> done = bars.stream().filter(c -> !c.start().plusSeconds(60).isAfter(now)).toList();
        if (done.isEmpty()) {
            return "no SPY bars yet today (market closed: run this between 04:00 and 20:00 New York on a trading day)";
        }
        long late = nz.co.ksktech.trader.strategy.SmallCapMomentum.delayMinutes(done, now);
        String end = done.getLast().start().plusSeconds(60).atZone(zone).toLocalTime().toString();
        if (late > 60) {
            return "no recent SPY bars (newest ends %s New York, %d min ago): market closed or quiet, try again in trading hours"
                    .formatted(end, late);
        }
        return late <= nz.co.ksktech.trader.strategy.SmallCapMomentum.MAX_DELAY_MINUTES
                ? "REAL-TIME (newest 1-min SPY bar ends %s New York, %d min ago)".formatted(end, late)
                : ("DELAYED (newest 1-min SPY bar ends %s New York, %d min ago): the paper account isn't getting the "
                + "real-time subscription yet, or the live account is logged in elsewhere (docs/MARKETDATA.md)")
                .formatted(end, late);
    }

    private static void out(String s) {
        System.out.println("[check] " + s);
    }
}
