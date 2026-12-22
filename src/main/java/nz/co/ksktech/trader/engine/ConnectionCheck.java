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
            out("positions: " + b.positions());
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

    private static void out(String s) {
        System.out.println("[check] " + s);
    }
}
