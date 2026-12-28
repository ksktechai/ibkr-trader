package nz.co.ksktech.trader.core;

import nz.co.ksktech.trader.config.TraderConfig;

/** A tradable listing, pinned by exchange and currency so the bot can never pick the wrong fund. */
public record Instrument(String symbol, String exchange, String primaryExchange, String currency) {

    public static Instrument from(TraderConfig.InstrumentConfig c) {
        return new Instrument(c.symbol(), c.exchange(), c.primaryExchange(), c.currency());
    }

    public String key() {
        return symbol + "@" + primaryExchange + "/" + currency;
    }
}
