package nz.co.ksktech.trader.broker;

import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.core.Position;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

/**
 * The trading half of a broker: the account, positions and the bot's own orders. Only the live engine (through
 * {@link BrokerGateway}) holds this; research and shadow code get {@link MarketData} only.
 */
public interface OrderGateway {

    AccountState account();

    List<Position> positions();

    /**
     * Sends entry, take-profit and stop as one bracket. The entry expires at the broker at {@code entryExpiry}
     * if it has not filled, so a late fill cannot happen even if the bot is down. Returns the entry order's id.
     */
    String placeBracket(BracketOrder order, Instant entryExpiry);

    /** Cancels entry orders that have not filled (backup for the broker-side expiry). Returns their ids. */
    List<String> cancelUnfilledEntries();

    /** The accounts this connection can trade (IBKR's managed accounts); empty until the broker reports them. */
    List<String> accounts();

    /** Use this account for every order and account query from now on. */
    void useAccount(String account);

    /** Symbols with at least one of the bot's own orders still working. */
    java.util.Set<String> workingOrderSymbols();

    /** The bot's OWN orders for this symbol that are still working: not filled, cancelled or rejected. */
    int workingOrders(String symbol);

    /** How many shares the bot's own working stop-loss orders for this symbol would sell; 0 = no stop. */
    long stopQuantity(String symbol);

    /** Cancels the bot's own working orders for this symbol, and nothing else. Returns how many cancels were sent. */
    int cancelBotOrders(String symbol);

    /** Sells exactly {@code quantity} shares at market as a bot order (reported with role CLOSE). Returns its id. */
    String closePosition(Instrument instrument, long quantity);

    /**
     * What the bot's own orders really did, from the broker's records: every execution the
     * broker still has. IB Gateway: only those of the current day. Read-only. Used after a restart or a lost connection, to find fills the bot didn't see.
     * Throws if the broker can't answer: an empty list always means "nothing was traded".
     */
    List<Fill> executions();

    /** Realised P&amp;L for today's session in USD, whatever the account's own currency. Throws if it isn't known. */
    BigDecimal realisedPnlToday();

    /** Receives fills, cancellations and rejections. Called on a broker thread: hand work off quickly. */
    void setOrderListener(Consumer<OrderUpdate> listener);
}
