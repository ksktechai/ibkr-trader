package nz.co.ksktech.trader.broker.sim;

import io.quarkus.arc.lookup.LookupIfProperty;
import jakarta.enterprise.context.ApplicationScoped;
import nz.co.ksktech.trader.broker.BrokerGateway;
import nz.co.ksktech.trader.broker.OrderUpdate;
import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.core.Position;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * In-memory broker for dry runs and tests. Records orders and fills nothing on its own; tests feed bars,
 * emit order updates and simulate disconnects explicitly. Never sends anything anywhere.
 */
@ApplicationScoped
@LookupIfProperty(name = "trader.broker", stringValue = "sim", lookupIfMissing = true)
public class SimulatedBroker implements BrokerGateway {

    private final Map<String, List<Candle>> daily = new HashMap<>();
    private final Map<String, List<Candle>> intraday = new HashMap<>();
    private final List<BracketOrder> orders = new CopyOnWriteArrayList<>();
    private final List<Instant> expiries = new CopyOnWriteArrayList<>();
    private final List<String> openEntries = new CopyOnWriteArrayList<>();
    private final List<Position> positions = new CopyOnWriteArrayList<>();
    private volatile AccountState account = new AccountState(new BigDecimal("1000.00"), new BigDecimal("1000.00"));
    private volatile BigDecimal realisedToday = BigDecimal.ZERO;
    private volatile boolean connected;
    private volatile boolean refuseConnect;
    private volatile Consumer<OrderUpdate> listener = u -> { };
    private int flattenCalls;
    private int connectCalls;

    @Override
    public void connect() {
        connectCalls++;
        if (refuseConnect) throw new IllegalStateException("cannot connect to IB Gateway (simulated)");
        connected = true;
        linkLostSince = null;
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public AccountState account() {
        if (accountFails) throw new IllegalStateException("IB 322: Maximum number of account summary requests exceeded");
        return account;
    }

    @Override
    public List<Candle> dailyBars(Instrument instrument, int days) {
        List<Candle> all = daily.getOrDefault(instrument.key(), List.of());
        return all.subList(Math.max(0, all.size() - days), all.size());
    }

    @Override
    public List<Candle> intradayBars(Instrument instrument, LocalDate session) {
        return intraday.getOrDefault(instrument.key() + "|" + session, List.of());
    }

    @Override
    public List<Position> positions() {
        return List.copyOf(positions);
    }

    @Override
    public String placeBracket(BracketOrder order, Instant entryExpiry) {
        orders.add(order);
        expiries.add(entryExpiry);
        positions.add(new Position(order.instrument(), order.quantity(), order.entryLimit()));
        working.merge(order.instrument().symbol(), 2, Integer::sum);  // its stop and target
        String id = "SIM-" + orders.size();
        openEntries.add(id);
        return id;
    }

    @Override
    public List<String> cancelUnfilledEntries() {
        List<String> cancelled = List.copyOf(openEntries);
        openEntries.clear();
        return cancelled;
    }

    // ---- accounts and the bot's own working orders (stop + target per bracket in this simulator)
    private volatile List<String> accounts = List.of("DU0000001");
    private volatile String usedAccount;
    private final Map<String, Integer> working = new java.util.concurrent.ConcurrentHashMap<>();
    private final List<String> cancelRequests = new CopyOnWriteArrayList<>();
    private final List<String> closeOrders = new CopyOnWriteArrayList<>();
    private volatile boolean cancelsConfirmAtOnce = true;
    private volatile boolean closesFillAtOnce = true;
    private final java.util.Set<String> pendingCancels = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @Override
    public List<String> accounts() {
        return accounts;
    }

    public void setAccounts(List<String> a) {
        accounts = List.copyOf(a);
    }

    @Override
    public void useAccount(String account) {
        usedAccount = account;
    }

    public String usedAccount() {
        return usedAccount;
    }

    @Override
    public java.util.Set<String> workingOrderSymbols() {
        return new java.util.TreeSet<>(working.keySet());
    }

    /** Test helper: a bot order left working at IBKR (e.g. a good-till-cancelled stop from an earlier day). */
    public void setWorking(String symbol, int orders) {
        if (orders == 0) working.remove(symbol); else working.put(symbol, orders);
    }

    @Override
    public int workingOrders(String symbol) {
        return working.getOrDefault(symbol, 0);
    }

    private final Map<String, Long> stops = new java.util.concurrent.ConcurrentHashMap<>();

    /** The stop covers what is held, unless a test says otherwise. */
    @Override
    public long stopQuantity(String symbol) {
        if (stops.containsKey(symbol)) return stops.get(symbol);
        return workingOrders(symbol) == 0 ? 0 : positions.stream()
                .filter(p -> p.instrument().symbol().equals(symbol)).mapToLong(Position::quantity).sum();
    }

    public void setStopQuantity(String symbol, long shares) {
        stops.put(symbol, shares);
    }

    @Override
    public int cancelBotOrders(String symbol) {
        int n = working.getOrDefault(symbol, 0);
        if (n == 0) return 0;
        cancelRequests.add(symbol);
        flattenCalls++;
        if (cancelsConfirmAtOnce) working.remove(symbol); else pendingCancels.add(symbol);
        return n;
    }

    @Override
    public String closePosition(Instrument instrument, long quantity) {
        if (nextCloseFails) {
            nextCloseFails = false;
            throw new IllegalStateException("not connected (simulated)");
        }
        closeOrders.add(quantity + " " + instrument.symbol());
        if (closesFillAtOnce) {
            reduce(instrument.symbol(), quantity);
        } else {
            working.merge(instrument.symbol(), 1, Integer::sum);
        }
        return "SIM-CLOSE-" + closeOrders.size();
    }

    private void reduce(String symbol, long quantity) {
        for (Position p : positions) {
            if (!p.instrument().symbol().equals(symbol)) continue;
            positions.remove(p);
            long left = p.quantity() - quantity;
            if (left != 0) positions.add(new Position(p.instrument(), left, p.averageCost()));
            return;
        }
        positions.add(new Position(new Instrument(symbol, "SMART", "NASDAQ", "USD"), -quantity, BigDecimal.ZERO));
    }

    /** Test helpers: delayed cancel confirmations and close fills, a stop filling, someone else's holding. */
    public void cancelsConfirmAtOnce(boolean b) {
        cancelsConfirmAtOnce = b;
    }

    public void confirmCancels() {
        pendingCancels.forEach(working::remove);
        pendingCancels.clear();
    }

    public void closesFillAtOnce(boolean b) {
        closesFillAtOnce = b;
    }

    private volatile boolean nextCloseFails;

    /** The next closing order isn't sent: the call fails. */
    public void nextCloseFails() {
        nextCloseFails = true;
    }

    /** A pending close ends: filled (shares sold) or not (rejected). */
    public void finishClose(Instrument i, long soldQuantity) {
        working.computeIfPresent(i.symbol(), (k, v) -> v > 1 ? v - 1 : null);
        if (soldQuantity > 0) reduce(i.symbol(), soldQuantity);
    }

    public void stopFilled(Instrument i, long quantity) {
        working.remove(i.symbol());
        pendingCancels.remove(i.symbol());
        reduce(i.symbol(), quantity);
    }

    public void setPosition(Instrument i, long quantity) {
        positions.removeIf(p -> p.instrument().symbol().equals(i.symbol()));
        if (quantity != 0) positions.add(new Position(i, quantity, BigDecimal.ONE));
    }

    public void clearPositions() {
        positions.clear();
    }

    public List<String> cancelRequests() {
        return List.copyOf(cancelRequests);
    }

    public List<String> closes() {
        return List.copyOf(closeOrders);
    }

    private final Map<LocalDate, java.util.Optional<java.time.LocalTime>> closes = new HashMap<>();

    @Override
    public java.util.Optional<java.time.LocalTime> sessionClose(Instrument instrument, LocalDate day) {
        if (closeLookupFails) throw new IllegalStateException("contract details timed out");
        return closes.getOrDefault(day, java.util.Optional.of(java.time.LocalTime.of(16, 0)));
    }

    private final List<nz.co.ksktech.trader.broker.Fill> fills = new CopyOnWriteArrayList<>();
    private volatile boolean executionsFail;
    private int executionCalls;

    @Override
    public List<nz.co.ksktech.trader.broker.Fill> executions() {
        executionCalls++;
        if (executionsFail || !connected) throw new IllegalStateException("executions timed out (simulated)");
        var answer = fills.stream().filter(f -> f.time() == null || !f.time().isBefore(recordsFrom)).toList();
        if (fillAfterAnswer != null) {
            fills.add(fillAfterAnswer);
            reduce(fillAfterAnswer.symbol(), fillAfterAnswer.quantity());
            fillAfterAnswer = null;
        }
        return answer;
    }

    private nz.co.ksktech.trader.broker.Fill fillAfterAnswer;

    /** This sale happens just after the next answer, so that answer doesn't have it. */
    public void fillAfterNextAnswer(nz.co.ksktech.trader.broker.Fill f) {
        fillAfterAnswer = f;
    }

    private volatile Instant recordsFrom = Instant.MIN;

    /** As the real IB Gateway: it only gives the executions since midnight. */
    public void recordsFrom(Instant midnight) {
        recordsFrom = midnight;
    }

    /** Test helper: an execution in the broker's own records, whether or not the bot was told about it. */
    public void addFill(nz.co.ksktech.trader.broker.Fill f) {
        fills.add(f);
    }

    public void executionsFail(boolean b) {
        executionsFail = b;
    }

    public int executionCalls() {
        return executionCalls;
    }

    private volatile boolean closeLookupFails;
    private volatile boolean accountFails;

    public void accountFails(boolean b) {
        accountFails = b;
    }

    public void closeLookupFails(boolean b) {
        closeLookupFails = b;
    }

    /** Test helper: a half day (e.g. 13:00) or, with null, a holiday. */
    public void setClose(LocalDate day, java.time.LocalTime close) {
        closes.put(day, java.util.Optional.ofNullable(close));
    }

    @Override
    public BigDecimal realisedPnlToday() {
        return realisedToday;
    }

    @Override
    public void setOrderListener(Consumer<OrderUpdate> listener) {
        this.listener = listener;
    }

    // ---- test and dry-run helpers ----

    public void emit(OrderUpdate update) {
        if (update.role() == OrderUpdate.Role.ENTRY) openEntries.remove(update.orderId());
        listener.accept(update);
    }

    public void disconnect() {
        connected = false;
    }

    private volatile Instant linkLostSince;
    private volatile int linkBreaks;

    /** The gateway still answers, but says it has lost IBKR. */
    public void loseLink(Instant since) {
        if (linkLostSince == null) linkBreaks++;
        linkLostSince = since;
    }

    public void restoreLink() {
        linkLostSince = null;
    }

    @Override
    public java.util.Optional<Instant> linkLostSince() {
        return java.util.Optional.ofNullable(linkLostSince);
    }

    @Override
    public int linkBreaks() {
        return linkBreaks;
    }

    public void refuseConnect(boolean refuse) {
        refuseConnect = refuse;
    }

    public int connectCalls() {
        return connectCalls;
    }

    public void setDaily(Instrument i, List<Candle> bars) {
        daily.put(i.key(), new ArrayList<>(bars));
    }

    public void setIntraday(Instrument i, LocalDate session, List<Candle> bars) {
        intraday.put(i.key() + "|" + session, new ArrayList<>(bars));
    }

    public void setAccount(AccountState a) {
        account = a;
    }

    public void setRealisedToday(BigDecimal pnl) {
        realisedToday = pnl;
    }

    public List<BracketOrder> orders() {
        return List.copyOf(orders);
    }

    public List<Instant> expiries() {
        return List.copyOf(expiries);
    }

    public List<String> openEntries() {
        return List.copyOf(openEntries);
    }

    public int flattenCalls() {
        return flattenCalls;
    }

    public void reset() {
        daily.clear();
        intraday.clear();
        orders.clear();
        expiries.clear();
        openEntries.clear();
        positions.clear();
        working.clear();
        cancelRequests.clear();
        closeOrders.clear();
        fills.clear();
        executionsFail = false;
        recordsFrom = Instant.MIN;
        realisedToday = BigDecimal.ZERO;
        flattenCalls = 0;
        connectCalls = 0;
        refuseConnect = false;
        linkLostSince = null;
    }

    // ---- small-cap support for tests: a canned scan and extended-hours bars
    private volatile List<nz.co.ksktech.trader.broker.ScanHit> scanHits = List.of();
    private final java.util.Map<String, List<Candle>> extended = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile int scans;

    public void setScan(List<nz.co.ksktech.trader.broker.ScanHit> hits) {
        this.scanHits = List.copyOf(hits);
    }

    public void setExtended(Instrument i, LocalDate day, List<Candle> bars) {
        extended.put(i.key() + "|" + day, List.copyOf(bars));
    }

    private final Map<String, String> stockTypes = new java.util.concurrent.ConcurrentHashMap<>();

    private final Map<String, String> isins = new java.util.concurrent.ConcurrentHashMap<>();

    public void setIsin(Instrument i, String isin) {
        isins.put(i.key(), isin);
    }

    @Override
    public java.util.Optional<String> isin(Instrument i) {
        return java.util.Optional.ofNullable(isins.get(i.key()));
    }

    public void setStockType(Instrument i, String type) {
        stockTypes.put(i.key(), type);
    }

    @Override
    public java.util.Optional<String> stockType(Instrument i) {
        return java.util.Optional.ofNullable(stockTypes.get(i.key()));
    }

    public int scans() {
        return scans;
    }

    @Override
    public List<nz.co.ksktech.trader.broker.ScanHit> scan(String scanCode, String location, int rows,
                                                         double minPrice, double maxPrice, int minVolume,
                                                         double maxMarketCap) {
        scans++;
        return scanHits.stream().limit(rows).toList();
    }

    @Override
    public List<Candle> intradayBarsExtended(Instrument i, LocalDate day) {
        List<Candle> bars = extended.get(i.key() + "|" + day);
        return bars != null ? bars : intradayBars(i, day);
    }
}
