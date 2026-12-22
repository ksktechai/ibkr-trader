package nz.co.ksktech.trader.safety;

import nz.co.ksktech.trader.config.TraderConfig;

import java.util.Map;
import java.util.Set;

/**
 * Refuses to start when paper/live settings disagree. Live trading needs three things to line up:
 * mode LIVE, a live gateway port, and the environment variable TRADER_LIVE_CONFIRM=I_UNDERSTAND.
 */
public final class ModeGuard {

    public static final String LIVE_CONFIRM_VAR = "TRADER_LIVE_CONFIRM";
    public static final String LIVE_CONFIRM_VALUE = "I_UNDERSTAND";
    /** US primary listings only. Anything else (TSE, LSE, ...) is refused, even in USD. */
    public static final Set<String> US_EXCHANGES = Set.of("ARCA", "NASDAQ", "NYSE");

    private ModeGuard() {
    }

    public static void verify(TraderConfig cfg, Map<String, String> env) {
        int port = cfg.gateway().port();
        boolean paperPort = cfg.gateway().paperPorts().contains(port);
        boolean livePort = cfg.gateway().livePorts().contains(port);

        switch (cfg.mode()) {
            case PAPER -> {
                if (!paperPort) {
                    throw new IllegalStateException("mode PAPER but port " + port + " is not a paper port "
                            + cfg.gateway().paperPorts());
                }
            }
            case LIVE -> {
                if (!livePort) {
                    throw new IllegalStateException("mode LIVE but port " + port + " is not a live port "
                            + cfg.gateway().livePorts());
                }
                if (!LIVE_CONFIRM_VALUE.equals(env.get(LIVE_CONFIRM_VAR))) {
                    throw new IllegalStateException("mode LIVE needs " + LIVE_CONFIRM_VAR + "=" + LIVE_CONFIRM_VALUE);
                }
                if ("sim".equals(cfg.broker())) {
                    throw new IllegalStateException("mode LIVE cannot use the simulated broker");
                }
                // The scanner trades symbols nobody listed in advance. Paper only until the owner decides otherwise
                // after the forward test (docs/SMALLCAP.md); that decision is a code change, not a setting.
                if ("smallcap".equals(cfg.strategy().kind())) {
                    throw new IllegalStateException("strategy smallcap is paper-only; it cannot run in mode LIVE");
                }
            }
        }
        for (TraderConfig.InstrumentConfig i : cfg.instruments()) {
            if (!"USD".equals(i.currency()) || !US_EXCHANGES.contains(i.primaryExchange())) {
                throw new IllegalStateException("instrument " + i.symbol()
                        + " must be the US listing (primaryExchange one of " + US_EXCHANGES + ", currency USD)");
            }
        }
        if (cfg.instruments().stream().noneMatch(TraderConfig.InstrumentConfig::live)) {
            throw new IllegalStateException("no instrument has live: true, so the bot would have nothing to trade");
        }
    }
}
