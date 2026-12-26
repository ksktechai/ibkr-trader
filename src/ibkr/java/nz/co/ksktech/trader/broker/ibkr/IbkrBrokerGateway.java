package nz.co.ksktech.trader.broker.ibkr;

import com.ib.client.Bar;
import com.ib.client.Contract;
import com.ib.client.ContractDetails;
import com.ib.client.Decimal;
import com.ib.client.DefaultEWrapper;
import com.ib.client.EClientSocket;
import com.ib.client.EJavaSignal;
import com.ib.client.EReader;
import com.ib.client.Order;
import com.ib.client.OrderCancel;
import com.ib.client.Types;
import io.quarkus.arc.lookup.LookupIfProperty;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import nz.co.ksktech.trader.broker.BrokerGateway;
import nz.co.ksktech.trader.broker.OrderUpdate;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.core.LedgerParser;
import nz.co.ksktech.trader.core.LiquidHours;
import nz.co.ksktech.trader.core.Position;
import nz.co.ksktech.trader.core.PriceBars;
import nz.co.ksktech.trader.core.WireLog;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * IB Gateway adapter over the official TWS API socket client.
 *
 * <p>NOT YET RUN AGAINST A GATEWAY. Compiles against TWS API 10.50.02; method signatures in EWrapper/EClient change between
 * API versions, so the first compile with -Pibkr may need small fixes. Verify on paper before anything else.
 *
 * <p>Requests are turned into blocking calls with a timeout: the bot makes a handful of calls per minute, so simple
 * request/response is clearer than streaming here. Stops and targets live at IBKR as bracket children, so a crash
 * or disconnect of the bot never leaves a position unprotected.
 */
@ApplicationScoped
@LookupIfProperty(name = "trader.broker", stringValue = "ibkr")
public class IbkrBrokerGateway extends DefaultEWrapper implements BrokerGateway {

    private static final Logger LOG = Logger.getLogger(IbkrBrokerGateway.class);
    private static final long TIMEOUT_SECONDS = 30;
    private static final long QUOTE_TIMEOUT_SECONDS = 10;
    private static final DateTimeFormatter IB_END = DateTimeFormatter.ofPattern("yyyyMMdd HH:mm:ss");
    private static final DateTimeFormatter IB_DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final TraderConfig cfg;
    private final Clock clock;
    private final ZoneId et = ZoneId.of("America/New_York");
    private final EJavaSignal signal = new EJavaSignal();
    private final EClientSocket client = new EClientSocket(this, signal);
    private final AtomicInteger reqIds = new AtomicInteger(1000);
    private final AtomicInteger orderIds = new AtomicInteger(-1);

    private final Map<Integer, CompletableFuture<List<Candle>>> barRequests = new ConcurrentHashMap<>();
    private final Map<Integer, List<Candle>> barBuffers = new ConcurrentHashMap<>();
    private final Map<Integer, CompletableFuture<List<nz.co.ksktech.trader.broker.ScanHit>>> scanRequests =
            new ConcurrentHashMap<>();
    private final Map<Integer, List<nz.co.ksktech.trader.broker.ScanHit>> scanBuffers = new ConcurrentHashMap<>();
    /** The one account summary kept open on this connection; 0 = none. */
    private volatile int openSummaryId;
    /** Base currency per USD from the last balance seen (1 for a USD account), or null before the first. */
    private volatile BigDecimal usdRate;
    private final Map<Integer, CompletableFuture<Map<String, String>>> summaryRequests = new ConcurrentHashMap<>();
    private final Map<Integer, Map<String, String>> summaryBuffers = new ConcurrentHashMap<>();
    private final Map<Integer, CompletableFuture<Double>> pnlRequests = new ConcurrentHashMap<>();
    private final Map<Integer, CompletableFuture<List<ContractDetails>>> detailsRequests = new ConcurrentHashMap<>();
    private final Map<Integer, List<ContractDetails>> detailsBuffers = new ConcurrentHashMap<>();
    private final Map<Integer, nz.co.ksktech.trader.broker.QuoteProbe> quoteProbes = new ConcurrentHashMap<>();
    private volatile CompletableFuture<List<Position>> positionsRequest;
    private final List<Position> positionBuffer = new ArrayList<>();
    private volatile CompletableFuture<Integer> nextIdFuture = new CompletableFuture<>();
    private volatile String account;
    private volatile List<String> accounts = List.of();
    private volatile CompletableFuture<Void> openOrdersRequest;
    /** orderRef on every bot order: how its orders are told apart from anything placed by hand. */
    static final String ORDER_TAG = "taihoro";

    /** Orders this process placed: id -> role and symbol. */
    private record Tracked(OrderUpdate.Role role, String symbol) { }
    private final Map<Integer, Tracked> tracked = new ConcurrentHashMap<>();
    /** Orders already reported as final (filled, cancelled, rejected), so each is reported once. */
    private final Map<Integer, OrderUpdate.Status> finalState = new ConcurrentHashMap<>();
    /**
     * Orders this process still thought were working but that IBKR no longer lists as open: they ended while nobody
     * was listening. Not working any more; what they did is read from the executions. Undone if IBKR mentions the
     * order as working after all.
     */
    private final java.util.Set<Integer> gone = ConcurrentHashMap.newKeySet();
    private final java.util.Set<Integer> listedOpen = ConcurrentHashMap.newKeySet();
    private final Map<Integer, CompletableFuture<List<Raw>>> executionRequests = new ConcurrentHashMap<>();
    private final Map<Integer, List<Raw>> executionBuffers = new ConcurrentHashMap<>();
    /** One execution of a bot order as IBKR sent it. */
    private record Raw(String id, int orderId, String symbol, boolean buy, long quantity, BigDecimal price, String time) { }
    /** How far back to ask. Only TWS can answer that; IB Gateway gives the current day (seen 25 Dec 2026, and in IBKR's docs). */
    private static final int EXECUTION_DAYS = 7;
    /** Shares each order can still trade, as IBKR last said. IBKR sizes a bracket's stop to the shares bought so far. */
    private final Map<Integer, Long> remaining = new ConcurrentHashMap<>();
    /** Last IB error text per order, attached to cancel/reject reports. */
    private final Map<Integer, String> lastError = new ConcurrentHashMap<>();
    private volatile java.util.function.Consumer<OrderUpdate> listener = u -> { };
    /** IB error codes that mean "this order was rejected". */
    private static final java.util.Set<Integer> REJECT_CODES =
            java.util.Set.of(103, 110, 135, 161, 200, 201, 203, 321, 322, 354, 10052);
    private final String endpoint;
    /** Since when the gateway says it has no line to IBKR; null = nothing wrong, as far as it said. */
    private volatile java.time.Instant linkLostSince;
    private final AtomicInteger linkBreaks = new AtomicInteger();
    /** IBKR came back but dropped what this connection had asked to be kept informed of (code 1101). */
    private volatile boolean subscriptionsLost;

    public IbkrBrokerGateway(TraderConfig cfg, Clock clock) {
        this.cfg = cfg;
        this.clock = clock;
        this.endpoint = "tws://" + cfg.gateway().host() + ":" + cfg.gateway().port();
    }

    // ---------------------------------------------------------------- BrokerGateway

    /** Reads the socket, and handles the messages, of the current connection. */
    private Thread readerThread;
    private Thread pumpThread;

    /**
     * Waits until the previous connection's two threads have ended. On a quick reconnect the old reader could still
     * hang up (the new connection, by then), and the old message thread shares its wake-up signal with the new one:
     * it would swallow signals and leave the new connection's answers unread for 30 seconds.
     */
    private void stopReader() {
        Thread old = pumpThread;
        try {
            if (readerThread != null) readerThread.join(2000);
            for (int k = 0; old != null && old.isAlive() && k < 100; k++) {
                signal.issueSignal();
                old.join(20);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (old != null && old.isAlive() || readerThread != null && readerThread.isAlive()) throw new IllegalStateException("the previous IBKR connection is still closing");
        pumpThread = null;
        readerThread = null;
    }

    @Override
    public synchronized void connect() {
        if (client.isConnected()) return;
        forgetSummary();
        client.eDisconnect();  // clear any half-open socket left by a gateway restart
        stopReader();
        nextIdFuture = new CompletableFuture<>();
        linkLostSince = null;          // if the line is still down, the gateway says so again
        subscriptionsLost = false;
        String wid = WireLog.nextId("ibkr");
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " connect clientId=" + cfg.gateway().clientId());
        client.eConnect(cfg.gateway().host(), cfg.gateway().port(), cfg.gateway().clientId());
        if (!client.isConnected()) {
            throw new IllegalStateException("cannot connect to IB Gateway at %s:%d"
                    .formatted(cfg.gateway().host(), cfg.gateway().port()));
        }
        EReader reader = new EReader(client, signal);
        reader.start();
        readerThread = reader;
        Thread pump = new Thread(() -> {
            while (client.isConnected()) {
                signal.waitForSignal();
                try {
                    reader.processMsgs();
                } catch (Exception e) {
                    LOG.errorf(e, "IB message processing failed");
                }
            }
        }, "ib-reader");
        pump.setDaemon(true);
        pump.start();
        pumpThread = pump;
        orderIds.set(await(nextIdFuture, "nextValidId"));
        syncOpenOrders();
        WireLog.in(wid, start, "connected, account %s, next order id %d, server version %d"
                .formatted(WireLog.maskAccount(account), orderIds.get(), client.serverVersion()));
    }

    @Override
    public boolean isConnected() {
        return client.isConnected();
    }

    @Override
    public java.util.Optional<java.time.Instant> linkLostSince() {
        return java.util.Optional.ofNullable(linkLostSince);
    }

    @Override
    public int linkBreaks() {
        return linkBreaks.get();
    }

    /** The gateway's own line to IBKR, from its messages: 1100 and 2110 broken, 1101 and 1102 back. */
    private void followLink(int code) {
        if (code == 1100 || code == 2110) {
            if (linkLostSince == null) {
                linkLostSince = clock.instant();
                linkBreaks.incrementAndGet();
            }
        } else if (code == 1101 || code == 1102) {
            if (code == 1101) subscriptionsLost = true;
            linkLostSince = null;
        }
    }

    /**
     * The account's cash. Asked for once per connection and then kept open: IBKR sends changes by itself, about every
     * three minutes, so after a trade the figure can be a few minutes old. Asking again each time doesn't work: IBKR
     * refuses the third account summary on a connection even when the earlier ones were cancelled (error 322, seen
     * 22, 24 and 25 Dec 2026), and the bot needs the cash before every buy. Account updates are no way round it: the
     * real gateway answered them without cash balances (25 Dec 2026).
     */
    @Override
    public synchronized AccountState account() {
        if (!client.isConnected()) throw new IllegalStateException("not connected to IB Gateway");
        if (subscriptionsLost) {
            // The open balance may never change again, and a connection allows only two: start a new connection.
            WireLog.LOG.infof("IBKR dropped its subscriptions (1101): connecting again before reading the cash");
            client.eDisconnect();
            connect();
        }
        Map<String, String> open = openSummary();
        if (open != null) return remember(Map.copyOf(open));
        try {
            return openAccountSummary();
        } catch (IllegalStateException e) {
            if (e.getMessage() == null || !e.getMessage().contains("IB 322")) throw e;
            LOG.warnf("account summary refused (%s); retrying once in 3 s", e.getMessage());
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw e;
            }
            return openAccountSummary();
        }
    }

    /** The figures of the summary that is still open on this connection, or null. */
    private Map<String, String> openSummary() {
        int id = openSummaryId;
        return id == 0 ? null : summaryBuffers.get(id);
    }

    private AccountState openAccountSummary() {
        // $LEDGER:ALL reports a cash ledger per currency (USD, NZD, ...) plus a BASE total. The bot trades with the
        // USD ledger only; the others are reported so /cash can show what is available to convert.
        // A cash account cannot spend unsettled cash; with one round trip per day the USD cash balance is settled
        // by the next morning (T+1). Verify this value against Client Portal during paper testing.
        int id = reqIds.incrementAndGet();
        CompletableFuture<Map<String, String>> f = new CompletableFuture<>();
        summaryBuffers.put(id, new ConcurrentHashMap<>());
        summaryRequests.put(id, f);
        String wid = "ibkr#req" + id;
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqAccountSummary group=All tags=$LEDGER:ALL (stays open)");
        client.reqAccountSummary(id, "All", "$LEDGER:ALL");
        boolean ok = false;
        try {
            Map<String, String> v = await(f, "account summary");
            WireLog.in(wid, start, "account summary " + LedgerParser.summary(v));
            WireLog.inDebug(wid, start, "account summary (all fields) " + new java.util.TreeMap<>(v));
            openSummaryId = id;
            ok = client.isConnected();
            return remember(v);
        } finally {
            summaryRequests.remove(id);
            if (!ok) {
                openSummaryId = 0;
                summaryBuffers.remove(id);
                client.cancelAccountSummary(id);
            }
        }
    }

    /** The connection or IBKR ended the open summary: the next {@link #account()} asks again. */
    private void forgetSummary() {
        int id = openSummaryId;
        openSummaryId = 0;
        if (id != 0) summaryBuffers.remove(id);
    }

    /** Keeps the exchange rate that comes with every balance, for {@link #realisedPnlToday()}. */
    private AccountState remember(Map<String, String> ledger) {
        LedgerParser.usdRate(ledger).ifPresent(r -> usdRate = r);
        return LedgerParser.parse(ledger);
    }

    @Override
    public List<Candle> dailyBars(Instrument instrument, int days) {
        // Trading days to calendar span, with padding; IBKR wants years for anything over 365 days.
        int calendarDays = (int) Math.ceil(days * 1.5) + 5;
        String duration = calendarDays <= 365 ? Math.max(calendarDays, 10) + " D" : (calendarDays / 365 + 1) + " Y";
        List<Candle> bars = historical(instrument, "", duration, "1 day");
        return bars.subList(Math.max(0, bars.size() - days), bars.size());
    }

    /** Daily bars adjusted for splits and dividends (IBKR ADJUSTED_LAST, which needs an empty end time). */
    @Override
    public List<Candle> dailyBarsAdjusted(Instrument instrument, int years) {
        return historical(instrument, "", Math.max(1, years) + " Y", "1 day", "ADJUSTED_LAST");
    }

    @Override
    public List<Candle> intradayBars(Instrument instrument, LocalDate session) {
        String end = session.atTime(16, 0).format(IB_END) + " US/Eastern";
        Instant now = clock.instant();
        // Drop the bar still forming: only bars whose 5 minutes have fully passed count.
        return historical(instrument, end, "1 D", "5 mins").stream()
                .filter(b -> b.start().plusSeconds(300).compareTo(now) <= 0)
                .toList();
    }

    @Override
    public java.util.Map<LocalDate, List<Candle>> intradayBarsRange(Instrument instrument, LocalDate lastDay,
                                                                   int tradingDays) {
        String end = lastDay.atTime(16, 0).format(IB_END) + " US/Eastern";
        Instant now = clock.instant();
        java.util.Map<LocalDate, List<Candle>> byDay = new java.util.TreeMap<>();
        for (Candle b : historical(instrument, end, tradingDays + " D", "5 mins")) {
            if (b.start().plusSeconds(300).isAfter(now)) continue;   // still forming
            byDay.computeIfAbsent(b.start().atZone(et).toLocalDate(), k -> new ArrayList<>()).add(b);
        }
        return byDay;
    }

    /**
     * That day's 1-minute bars from midnight New York, premarket included; the still-forming bar is dropped. Since 6 December 2026
     * IBKR's answer starts at 21:00 the evening before. The night minutes are kept for our history; the rules use 04:00 on.
     */
    @Override
    public List<Candle> intradayBarsExtended(Instrument instrument, LocalDate session) {
        Instant now = clock.instant();
        // Today: up to now. A past day (the nightly history catch-up): up to the end of its after-hours session.
        String end = session.equals(now.atZone(et).toLocalDate()) ? "" : session.atTime(20, 0).format(IB_END) + " US/Eastern";
        return historical(instrument, end, "1 D", "1 min", "TRADES", false).stream()
                .filter(b -> b.start().atZone(et).toLocalDate().equals(session))
                .filter(b -> b.start().plusSeconds(60).compareTo(now) <= 0)
                .toList();
    }

    /**
     * Asks for one quote and reports whether it is live, then cancels. Data type 2 = live, or the last live values
     * when the market is closed; both need the subscription. The setting applies to this connection's quotes only,
     * and nothing else here uses quotes. Not a paid regulatory snapshot.
     */
    @Override
    public synchronized nz.co.ksktech.trader.broker.QuoteProbe.Result quoteAccess(Instrument i) {
        int id = reqIds.incrementAndGet();
        var probe = new nz.co.ksktech.trader.broker.QuoteProbe();
        quoteProbes.put(id, probe);
        String wid = "ibkr#req" + id;
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqMktData " + i.symbol() + " (live-quote check, data type 2)");
        try {
            client.reqMarketDataType(2);
            client.reqMktData(id, contract(i), "", false, false, null);
            var result = probe.await(QUOTE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            WireLog.in(wid, start, "live quote " + i.symbol() + ": " + result);
            return result;
        } finally {
            quoteProbes.remove(id);
            client.cancelMktData(id);
        }
    }

    @Override
    public void marketDataType(int reqId, int marketDataType) {
        var probe = quoteProbes.get(reqId);
        if (probe != null) probe.dataType(marketDataType);
    }

    @Override
    public void tickPrice(int tickerId, int field, double price, com.ib.client.TickAttrib attribs) {
        var probe = quoteProbes.get(tickerId);
        if (probe != null) probe.price(field, price);
    }

    /** One scanner snapshot: subscribe, collect the rows, cancel. Only US stocks priced in USD are kept. */
    @Override
    public List<nz.co.ksktech.trader.broker.ScanHit> scan(String scanCode, String location, int rows,
                                                         double minPrice, double maxPrice, int minVolume,
                                                         double maxMarketCap) {
        String typeFilter = cfg.smallcap().scanStockTypeFilter();
        try {
            return scanOnce(scanCode, location, rows, minPrice, maxPrice, minVolume, maxMarketCap, typeFilter);
        } catch (IllegalStateException e) {
            if (typeFilter.isBlank() || "ALL".equalsIgnoreCase(typeFilter) || !e.getMessage().startsWith("IB ")) throw e;
            LOG.warnf("scanner refused stock type filter %s (%s); scanning without it", typeFilter, e.getMessage());
            return scanOnce(scanCode, location, rows, minPrice, maxPrice, minVolume, maxMarketCap, "");
        }
    }

    private List<nz.co.ksktech.trader.broker.ScanHit> scanOnce(String scanCode, String location, int rows,
                                                              double minPrice, double maxPrice, int minVolume,
                                                              double maxMarketCap, String typeFilter) {
        int id = reqIds.incrementAndGet();
        CompletableFuture<List<nz.co.ksktech.trader.broker.ScanHit>> f = new CompletableFuture<>();
        scanBuffers.put(id, new ArrayList<>());
        scanRequests.put(id, f);
        com.ib.client.ScannerSubscription sub = new com.ib.client.ScannerSubscription();
        sub.instrument("STK");
        sub.locationCode(location);
        sub.scanCode(scanCode);
        sub.numberOfRows(rows);
        sub.abovePrice(minPrice);
        sub.belowPrice(maxPrice);
        sub.aboveVolume(minVolume);
        sub.marketCapBelow(maxMarketCap / 1_000_000d);  // IBKR's scanner takes market cap in millions of USD
        if (!typeFilter.isBlank()) sub.stockTypeFilter(typeFilter);
        String wid = "ibkr#req" + id;
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqScannerSubscription %s %s rows=%d price %.2f-%.2f volume>%d mktcap<%.0fM type=%s"
                .formatted(scanCode, location, rows, minPrice, maxPrice, minVolume, maxMarketCap / 1_000_000d,
                        typeFilter.isBlank() ? "any" : typeFilter));
        client.reqScannerSubscription(id, sub, null, null);
        try {
            List<nz.co.ksktech.trader.broker.ScanHit> hits = await(f, "scanner " + scanCode);
            WireLog.in(wid, start, hits.size() + " rows: " + hits.stream()
                    .map(h -> h.instrument().symbol() + "@" + h.instrument().primaryExchange()).toList());
            return hits;
        } finally {
            client.cancelScannerSubscription(id);
            scanRequests.remove(id);
            scanBuffers.remove(id);
        }
    }

    @Override
    public void scannerData(int reqId, int rank, ContractDetails details, String distance, String benchmark,
                            String projection, String legs) {
        List<nz.co.ksktech.trader.broker.ScanHit> buf = scanBuffers.get(reqId);
        if (buf == null || details == null || details.contract() == null) return;
        Contract c = details.contract();
        String exch = c.primaryExch() == null ? "" : c.primaryExch().split("\\.")[0].toUpperCase();
        if (!"STK".equals(String.valueOf(c.getSecType())) || !"USD".equals(c.currency())) return;
        buf.add(new nz.co.ksktech.trader.broker.ScanHit(new Instrument(c.symbol(), "SMART", exch, "USD"), rank));
    }

    @Override
    public void scannerDataEnd(int reqId) {
        CompletableFuture<List<nz.co.ksktech.trader.broker.ScanHit>> f = scanRequests.get(reqId);
        if (f != null) f.complete(List.copyOf(scanBuffers.getOrDefault(reqId, List.of())));
    }

    @Override
    public synchronized List<Position> positions() {
        positionBuffer.clear();
        positionsRequest = new CompletableFuture<>();
        String wid = WireLog.nextId("ibkr");
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqPositions");
        client.reqPositions();
        try {
            List<Position> all = await(positionsRequest, "positions");
            WireLog.in(wid, start, "positions " + all);
            return all.stream().filter(p -> p.quantity() != 0).toList();
        } finally {
            client.cancelPositions();
        }
    }

    @Override
    public synchronized String placeBracket(BracketOrder o, java.time.Instant entryExpiry) {
        Contract c = contract(o.instrument());
        int parentId = orderIds.getAndAdd(3);

        Order parent = new Order();
        parent.orderId(parentId);
        parent.action(Types.Action.BUY);
        parent.orderType("LMT");
        parent.lmtPrice(o.entryLimit().doubleValue());
        parent.totalQuantity(Decimal.parse(Long.toString(o.quantity())));
        // GTD: IBKR cancels the entry itself at the end of the entry window, even if the bot is down.
        // Cancelling the parent also cancels its stop and target children.
        parent.tif("GTD");
        parent.goodTillDate(entryExpiry.atZone(et).format(IB_END) + " US/Eastern");
        parent.outsideRth(false);
        parent.transmit(false);

        Order takeProfit = new Order();
        takeProfit.orderId(parentId + 1);
        takeProfit.parentId(parentId);
        takeProfit.action(Types.Action.SELL);
        takeProfit.orderType("LMT");
        takeProfit.lmtPrice(o.target().doubleValue());
        takeProfit.totalQuantity(parent.totalQuantity());
        // Good-till-cancelled: if the bot is offline at the close and can't sell, the position stays protected
        // overnight. The normal close-out cancels both legs before it sells.
        takeProfit.tif("GTC");
        takeProfit.transmit(false);

        Order stopLoss = new Order();
        stopLoss.orderId(parentId + 2);
        stopLoss.parentId(parentId);
        stopLoss.action(Types.Action.SELL);
        stopLoss.orderType("STP");
        stopLoss.auxPrice(o.stop().doubleValue());
        stopLoss.totalQuantity(parent.totalQuantity());
        stopLoss.tif("GTC");
        stopLoss.transmit(true);  // the last child transmits the whole bracket

        place(c, parent, OrderUpdate.Role.ENTRY);
        place(c, takeProfit, OrderUpdate.Role.TAKE_PROFIT);
        place(c, stopLoss, OrderUpdate.Role.STOP_LOSS);
        return Integer.toString(parentId);
    }

    @Override
    public synchronized List<String> cancelUnfilledEntries() {
        List<String> cancelled = new ArrayList<>();
        tracked.forEach((id, t) -> {
            if (t.role() == OrderUpdate.Role.ENTRY && working(id)) {
                WireLog.out("ibkr#order" + id, endpoint + " cancelOrder (entry still unfilled after entry window)");
                client.cancelOrder(id, new OrderCancel());
                cancelled.add(Integer.toString(id));
            }
        });
        return cancelled;
    }

    @Override
    public void setOrderListener(java.util.function.Consumer<OrderUpdate> listener) {
        this.listener = listener;
    }

    @Override
    public List<String> accounts() {
        return accounts;
    }

    @Override
    public void useAccount(String a) {
        if (!a.equals(account)) LOG.infof("trading account set to %s", WireLog.maskAccount(a));
        account = a;
    }

    @Override
    public java.util.Set<String> workingOrderSymbols() {
        java.util.Set<String> out = new java.util.TreeSet<>();
        tracked.forEach((id, t) -> {
            if (working(id)) out.add(t.symbol());
        });
        return out;
    }

    @Override
    public int workingOrders(String symbol) {
        int n = 0;
        for (var e : tracked.entrySet()) {
            if (e.getValue().symbol().equals(symbol) && working(e.getKey())) n++;
        }
        return n;
    }

    @Override
    public long stopQuantity(String symbol) {
        long n = 0;
        for (var e : tracked.entrySet()) {
            if (e.getValue().role() == OrderUpdate.Role.STOP_LOSS && e.getValue().symbol().equals(symbol)
                    && working(e.getKey())) {
                n += remaining.getOrDefault(e.getKey(), 0L);
            }
        }
        return n;
    }

    /** Cancels the bot's own working orders for one symbol. Never a global cancel: other orders are not the bot's. */
    @Override
    public synchronized int cancelBotOrders(String symbol) {
        int n = 0;
        for (var e : tracked.entrySet()) {
            if (!e.getValue().symbol().equals(symbol) || !working(e.getKey())) continue;
            WireLog.out("ibkr#order" + e.getKey(), endpoint + " cancelOrder " + symbol + " "
                    + e.getValue().role().name().toLowerCase());
            client.cancelOrder(e.getKey(), new OrderCancel());
            n++;
        }
        return n;
    }

    @Override
    public synchronized String closePosition(Instrument i, long quantity) {
        // Should an order that IBKR no longer listed be alive after all, it must not sell a second time.
        for (Integer id : gone) {
            Tracked t = tracked.get(id);
            if (t == null || !t.symbol().equals(i.symbol()) || finalState.containsKey(id)) continue;
            WireLog.out("ibkr#order" + id, endpoint + " cancelOrder " + i.symbol() + " (no longer listed; to be sure)");
            client.cancelOrder(id, new OrderCancel());
        }
        Order close = new Order();
        close.orderId(orderIds.getAndIncrement());
        close.action(Types.Action.SELL);
        close.orderType("MKT");
        close.totalQuantity(Decimal.parse(Long.toString(quantity)));
        close.tif("DAY");
        close.transmit(true);
        place(contract(i), close, OrderUpdate.Role.CLOSE);
        return Integer.toString(close.orderId());
    }

    private boolean working(int orderId) {
        return tracked.containsKey(orderId) && !finalState.containsKey(orderId) && !gone.contains(orderId);
    }

    /**
     * The bot's executions: since midnight from IB Gateway, up to {@value #EXECUTION_DAYS} days from TWS. The open orders are read first, so an order
     * that isn't open then has all its executions in the answer that follows.
     */
    @Override
    public synchronized List<nz.co.ksktech.trader.broker.Fill> executions() {
        syncOpenOrders();
        java.util.Set<Integer> open = new java.util.HashSet<>();
        for (Integer id : tracked.keySet()) if (working(id)) open.add(id);
        List<Raw> raw;
        try {
            raw = executionsOnce(EXECUTION_DAYS);
        } catch (IllegalStateException e) {
            if (e.getMessage() == null || !e.getMessage().matches("(?s).*IB \\d+: .*")) throw e;
            // A gateway too old for "last N days" refuses it; the plain request covers today.
            LOG.warnf("executions of the last %d days refused (%s); asking for today's only", EXECUTION_DAYS, e.getMessage());
            raw = executionsOnce(0);
        }
        return raw.stream().map(x -> new nz.co.ksktech.trader.broker.Fill(x.id(), Integer.toString(x.orderId()), x.symbol(),
                x.buy(), x.quantity(), x.price(), nz.co.ksktech.trader.broker.ExecutionTime.parse(x.time()),
                open.contains(x.orderId()))).toList();
    }

    private List<Raw> executionsOnce(int days) {
        int id = reqIds.incrementAndGet();
        CompletableFuture<List<Raw>> f = new CompletableFuture<>();
        executionBuffers.put(id, java.util.Collections.synchronizedList(new ArrayList<>()));
        executionRequests.put(id, f);
        com.ib.client.ExecutionFilter filter = new com.ib.client.ExecutionFilter();
        filter.clientId(cfg.gateway().clientId());
        if (days > 0) filter.lastNDays(days);
        String wid = "ibkr#req" + id;
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqExecutions (IB Gateway: today's only)");
        client.reqExecutions(id, filter);
        try {
            List<Raw> all = await(f, "executions");
            WireLog.in(wid, start, all.size() + " executions of bot orders " + all);
            return all;
        } finally {
            executionRequests.remove(id);
            executionBuffers.remove(id);
        }
    }

    /** Only the bot's own (tagged) stock orders on the account in use. */
    @Override
    public void execDetails(int reqId, Contract contract, com.ib.client.Execution e) {
        List<Raw> buf = executionBuffers.get(reqId);
        if (buf == null || !ORDER_TAG.equals(e.orderRef()) || !"STK".equals(String.valueOf(contract.getSecType()))) return;
        if (account != null && !account.equals(e.acctNumber())) return;
        buf.add(new Raw(e.execId(), e.orderId(), contract.symbol(), "BOT".equals(e.side()),
                new BigDecimal(e.shares().toString()).longValue(), BigDecimal.valueOf(e.price()), e.time()));
    }

    @Override
    public void execDetailsEnd(int reqId) {
        CompletableFuture<List<Raw>> f = executionRequests.get(reqId);
        if (f != null) f.complete(List.copyOf(executionBuffers.getOrDefault(reqId, List.of())));
    }

    /**
     * Asks IBKR for this client's open orders: adopts the bot's (tagged) ones, so a restart knows them, and notes
     * which of the orders it knew are no longer open.
     */
    private void syncOpenOrders() {
        java.util.Set<Integer> before = new java.util.HashSet<>();
        for (Integer id : tracked.keySet()) if (working(id)) before.add(id);
        listedOpen.clear();
        openOrdersRequest = new CompletableFuture<>();
        String wid = WireLog.nextId("ibkr");
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqOpenOrders");
        client.reqOpenOrders();
        await(openOrdersRequest, "open orders");
        for (Integer id : before) {
            if (listedOpen.contains(id) || !working(id)) continue;
            gone.add(id);
            WireLog.LOG.infof("<<< [ibkr#order%d] no longer open at IBKR; what it did is read from the executions", id);
        }
        WireLog.in(wid, start, "open orders synced, bot orders tracked: " + tracked.size());
    }

    private final Map<String, String> stockTypes = new ConcurrentHashMap<>();
    private final Map<String, String> isins = new ConcurrentHashMap<>();

    /** From the same contract-details reply as the stock type (one request per stock, cached). */
    @Override
    public java.util.Optional<String> isin(Instrument i) {
        if (!isins.containsKey(i.key())) stockType(i);
        return java.util.Optional.ofNullable(isins.get(i.key())).filter(v -> !v.isBlank());
    }

    /** From the contract details, cached: a stock's type doesn't change during the day. */
    @Override
    public java.util.Optional<String> stockType(Instrument i) {
        String cached = stockTypes.get(i.key());
        if (cached != null) return java.util.Optional.of(cached).filter(t -> !t.isBlank());
        int id = reqIds.incrementAndGet();
        CompletableFuture<List<ContractDetails>> f = new CompletableFuture<>();
        detailsBuffers.put(id, new ArrayList<>());
        detailsRequests.put(id, f);
        String wid = "ibkr#req" + id;
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqContractDetails " + i.key() + " (stock type)");
        client.reqContractDetails(id, contract(i));
        try {
            List<ContractDetails> d = await(f, "contract details " + i.symbol());
            String type = d.isEmpty() || d.getFirst().stockType() == null ? "" : d.getFirst().stockType().trim();
            String isin = d.isEmpty() || d.getFirst().secIdList() == null ? "" : d.getFirst().secIdList().stream()
                    .filter(t -> "ISIN".equalsIgnoreCase(t.m_tag) && t.m_value != null).map(t -> t.m_value.trim())
                    .findFirst().orElse("");
            isins.put(i.key(), isin);
            WireLog.in(wid, start, "stock type %s: %s, ISIN %s".formatted(i.symbol(), type.isEmpty() ? "unknown" : type,
                    isins.getOrDefault(i.key(), "").isEmpty() ? "unknown" : isins.get(i.key())));
            stockTypes.put(i.key(), type);
            return java.util.Optional.of(type).filter(t -> !t.isBlank());
        } finally {
            detailsRequests.remove(id);
            detailsBuffers.remove(id);
        }
    }

    @Override
    public java.util.Optional<java.time.LocalTime> sessionClose(Instrument i, LocalDate day) {
        int id = reqIds.incrementAndGet();
        CompletableFuture<List<ContractDetails>> f = new CompletableFuture<>();
        detailsBuffers.put(id, new ArrayList<>());
        detailsRequests.put(id, f);
        String wid = "ibkr#req" + id;
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqContractDetails " + i.key() + " (trading hours)");
        client.reqContractDetails(id, contract(i));
        try {
            List<ContractDetails> d = await(f, "contract details " + i.symbol());
            if (d.isEmpty()) throw new IllegalStateException("no contract details for " + i.key());
            String hours = d.getFirst().liquidHours();
            java.util.Optional<java.time.LocalTime> close = LiquidHours.close(hours, day);
            WireLog.in(wid, start, "trading hours tz=%s %s: %s".formatted(d.getFirst().timeZoneId(), day,
                    close.map(t -> "close " + t).orElse("CLOSED")));
            return close;
        } finally {
            detailsRequests.remove(id);
            detailsBuffers.remove(id);
        }
    }

    /** IBKR reports it in the account's base currency, so it is converted at today's rate. */
    @Override
    public BigDecimal realisedPnlToday() {
        try {
            account();   // the exchange rate comes with it
        } catch (IllegalStateException e) {
            LOG.warnf("exchange rate not refreshed (%s)", e.getMessage());
        }
        BigDecimal rate = usdRate;
        if (rate == null) throw new IllegalStateException("no USD exchange rate from IBKR: can't convert the day's result");
        int id = reqIds.incrementAndGet();
        CompletableFuture<Double> f = new CompletableFuture<>();
        pnlRequests.put(id, f);
        String wid = "ibkr#req" + id;
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqPnL account=" + WireLog.maskAccount(account));
        client.reqPnL(id, account, "");
        try {
            BigDecimal base = BigDecimal.valueOf(await(f, "pnl"));
            BigDecimal pnl = LedgerParser.toUsd(base, rate);
            WireLog.in(wid, start, "realised P&L today " + pnl + " USD (" + base.setScale(2, java.math.RoundingMode.HALF_UP)
                    + " in the account's currency, rate " + rate + ")");
            return pnl;
        } finally {
            client.cancelPnL(id);
            pnlRequests.remove(id);
        }
    }

    @PreDestroy
    void close() {
        if (client.isConnected()) client.eDisconnect();
    }

    // ---------------------------------------------------------------- helpers

    private List<Candle> historical(Instrument i, String end, String duration, String barSize) {
        return historical(i, end, duration, barSize, "TRADES");
    }

    private List<Candle> historical(Instrument i, String end, String duration, String barSize, String what) {
        return historical(i, end, duration, barSize, what, true);
    }

    private List<Candle> historical(Instrument i, String end, String duration, String barSize, String what,
                                    boolean regularHoursOnly) {
        int id = reqIds.incrementAndGet();
        CompletableFuture<List<Candle>> f = new CompletableFuture<>();
        barBuffers.put(id, new ArrayList<>());
        barRequests.put(id, f);
        String wid = "ibkr#req" + id;
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqHistoricalData %s end='%s' duration=%s bar=%s %s %s".formatted(
                i.key(), end, duration, barSize, what, regularHoursOnly ? "RTH" : "incl. premarket"));
        client.reqHistoricalData(id, contract(i), end, duration, barSize, what, regularHoursOnly ? 1 : 0, 2, false,
                null);
        try {
            List<Candle> bars = await(f, "historical " + i.symbol() + " " + barSize);
            WireLog.in(wid, start, bars.isEmpty() ? "0 bars" : "%d bars, first %s, last %s"
                    .formatted(bars.size(), bars.getFirst(), bars.getLast()));
            long bad = bars.stream().filter(b -> !PriceBars.usable(b)).count();
            if (bad > 0) WireLog.LOG.warnf("[%s] %s: %d of %d bars have no real price", wid, i.symbol(), bad, bars.size());
            return barSize.equals("1 day") ? PriceBars.daily(bars, clock.instant().atZone(et).toLocalDate(), et) : PriceBars.intraday(bars);
        } finally {
            barRequests.remove(id);
            barBuffers.remove(id);
        }
    }

    private void place(Contract c, Order o, OrderUpdate.Role role) {
        o.orderRef(ORDER_TAG);                 // marks the order as the bot's, for recovery after a restart
        if (account != null) o.account(account);
        tracked.put(o.orderId(), new Tracked(role, c.symbol()));
        remaining.put(o.orderId(), new BigDecimal(o.totalQuantity().toString()).longValue());
        WireLog.out("ibkr#order" + o.orderId(), endpoint + " placeOrder %s %s %s %s qty=%s lmt=%s aux=%s parent=%d tif=%s transmit=%s"
                .formatted(role.name().toLowerCase().replace('_', '-'), o.getAction(), c.symbol() + "@" + c.primaryExch() + "/" + c.currency(), o.getOrderType(),
                        o.totalQuantity(), o.lmtPrice(), o.auxPrice(), o.parentId(), o.getTif(), o.transmit()));
        client.placeOrder(o.orderId(), c, o);
    }

    private static Contract contract(Instrument i) {
        Contract c = new Contract();
        c.symbol(i.symbol());
        c.secType("STK");
        c.exchange(i.exchange());
        c.primaryExch(i.primaryExchange());
        c.currency(i.currency());
        return c;
    }

    private Instant barTime(String raw) {
        String t = raw.trim();
        if (t.length() == 8) {  // daily bars: yyyyMMdd
            return LocalDate.parse(t, IB_DAY).atTime(9, 30).atZone(et).toInstant();
        }
        return Instant.ofEpochSecond(Long.parseLong(t.split(" ")[0]));  // intraday with formatDate=2: epoch seconds
    }

    private static <T> T await(CompletableFuture<T> f, String what) {
        try {
            return f.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted waiting for " + what, e);
        } catch (Exception e) {
            throw new IllegalStateException("IB request failed: " + what + ": " + e.getMessage(), e);
        }
    }

    // ---------------------------------------------------------------- EWrapper callbacks

    @Override
    public void nextValidId(int orderId) {
        nextIdFuture.complete(orderId);
    }

    @Override
    public void managedAccounts(String accountsList) {
        accounts = java.util.Arrays.stream(accountsList.split(",")).map(String::trim).filter(a -> !a.isEmpty()).toList();
        if (account == null || !accounts.contains(account)) account = accounts.isEmpty() ? null : accounts.getFirst();
    }

    /** Orders the bot found still open at IBKR when it (re)connected: its own only (same client id + our tag). */
    @Override
    public void openOrder(int orderId, Contract contract, Order order, com.ib.client.OrderState state) {
        if (!ORDER_TAG.equals(order.orderRef())) return;
        String status = state == null || state.getStatus() == null ? "" : state.getStatus();
        if (status.equals("Filled") || status.equals("Cancelled") || status.equals("ApiCancelled")
                || status.equals("Inactive")) {
            return;
        }
        listedOpen.add(orderId);
        gone.remove(orderId);
        // After a restart: until the status that follows says how much is left.
        remaining.putIfAbsent(orderId, new BigDecimal(order.totalQuantity().toString()).longValue());
        OrderUpdate.Role role = order.getAction().equals("BUY") ? OrderUpdate.Role.ENTRY
                : order.getOrderType().equals("STP") ? OrderUpdate.Role.STOP_LOSS
                : order.getOrderType().equals("MKT") ? OrderUpdate.Role.CLOSE : OrderUpdate.Role.TAKE_PROFIT;
        if (tracked.putIfAbsent(orderId, new Tracked(role, contract.symbol())) == null) {
            WireLog.LOG.infof("<<< [ibkr#order%d] adopted open %s order for %s (%s)", orderId,
                    role.name().toLowerCase(), contract.symbol(), status);
        }
    }

    @Override
    public void openOrderEnd() {
        CompletableFuture<Void> f = openOrdersRequest;
        if (f != null) f.complete(null);
    }

    @Override
    public void historicalData(int reqId, Bar bar) {
        List<Candle> buf = barBuffers.get(reqId);
        if (buf == null) return;
        buf.add(new Candle(barTime(bar.time()), PriceBars.price(bar.open()), PriceBars.price(bar.high()),
                PriceBars.price(bar.low()), PriceBars.price(bar.close()),
                new BigDecimal(bar.volume().toString()).longValue()));
    }

    @Override
    public void historicalDataEnd(int reqId, String startDateStr, String endDateStr) {
        CompletableFuture<List<Candle>> f = barRequests.get(reqId);
        if (f != null) f.complete(List.copyOf(barBuffers.getOrDefault(reqId, List.of())));
    }

    @Override
    public void contractDetails(int reqId, ContractDetails details) {
        List<ContractDetails> buf = detailsBuffers.get(reqId);
        if (buf != null) buf.add(details);
    }

    @Override
    public void contractDetailsEnd(int reqId) {
        CompletableFuture<List<ContractDetails>> f = detailsRequests.get(reqId);
        if (f != null) f.complete(List.copyOf(detailsBuffers.getOrDefault(reqId, List.of())));
    }

    @Override
    public void accountSummary(int reqId, String acct, String tag, String value, String currency) {
        Map<String, String> buf = summaryBuffers.get(reqId);
        if (buf == null || currency == null || currency.isEmpty()) return;
        String before = buf.put(currency + ":" + tag, value);
        if (reqId == openSummaryId && "USD".equals(currency) && tag.endsWith("CashBalance") && !value.equals(before)) {
            WireLog.LOG.infof("<<< [ibkr#req%d] account summary changed: USD cash %s (was %s)", reqId, value, before);
        }
    }

    @Override
    public void accountSummaryEnd(int reqId) {
        CompletableFuture<Map<String, String>> f = summaryRequests.get(reqId);
        if (f != null) f.complete(Map.copyOf(summaryBuffers.getOrDefault(reqId, Map.of())));
    }

    @Override
    public void position(String acct, Contract contract, Decimal pos, double avgCost) {
        if (account != null && acct != null && !acct.equals(account)) return;  // another account's holding
        Instrument i = new Instrument(contract.symbol(), "SMART", contract.primaryExch(), contract.currency());
        synchronized (positionBuffer) {
            positionBuffer.add(new Position(i, new BigDecimal(pos.toString()).longValue(), BigDecimal.valueOf(avgCost)));
        }
    }

    @Override
    public void positionEnd() {
        CompletableFuture<List<Position>> f = positionsRequest;
        if (f != null) {
            synchronized (positionBuffer) {
                f.complete(List.copyOf(positionBuffer));
            }
        }
    }

    @Override
    public void pnl(int reqId, double dailyPnL, double unrealizedPnL, double realizedPnL) {
        CompletableFuture<Double> f = pnlRequests.get(reqId);
        if (f != null) f.complete(Double.isNaN(realizedPnL) || realizedPnL == Double.MAX_VALUE ? 0.0 : realizedPnL);
    }

    @Override
    public void error(int id, long errorTime, int errorCode, String errorMsg, String advancedOrderRejectJson) {
        followLink(errorCode);
        // Among the 2100s: 2103, 2105 and 2157 = a data server can't be reached, 2110 = no line to IBKR. The rest, such
        // as 2104, 2106 and 2158, say that all is well.
        if (errorCode == 2103 || errorCode == 2105 || errorCode == 2110 || errorCode == 2157) {
            WireLog.LOG.warnf("<<< [ibkr#%d] code=%d: %s", id, errorCode, errorMsg);
            return;
        }
        if (errorCode >= 2100 && errorCode < 2200) {
            LOG.debugf("IB info %d: %s", errorCode, errorMsg);
            return;
        }
        WireLog.LOG.warnf("<<< [ibkr#%d] error code=%d: %s", id, errorCode, errorMsg);
        if (tracked.containsKey(id) && (errorCode == 10147 || errorCode == 10148 || errorCode == 161)) {
            // cancel of an order that is already gone (filled, cancelled or unknown): it is no longer working
            finalState.putIfAbsent(id, OrderUpdate.Status.CANCELLED);
        }
        if (tracked.containsKey(id)) {
            lastError.put(id, errorCode + ": " + errorMsg);
            if (REJECT_CODES.contains(errorCode)) {
                report(id, OrderUpdate.Status.REJECTED, 0, BigDecimal.ZERO);
            }
        }
        IllegalStateException ex = new IllegalStateException("IB " + errorCode + ": " + errorMsg);
        var probe = quoteProbes.get(id);
        if (probe != null) probe.error(errorCode, errorMsg);
        failIfPending(barRequests, id, ex);
        failIfPending(scanRequests, id, ex);
        failIfPending(summaryRequests, id, ex);
        if (id != 0 && id == openSummaryId) forgetSummary();
        failIfPending(pnlRequests, id, ex);
        failIfPending(detailsRequests, id, ex);
        failIfPending(executionRequests, id, ex);
    }

    @Override
    public void orderStatus(int orderId, String status, Decimal filled, Decimal leftover, double avgFillPrice,
                            long permId, int parentId, double lastFillPrice, int clientId, String whyHeld,
                            double mktCapPrice) {
        WireLog.LOG.infof("<<< [ibkr#order%d] status=%s filled=%s remaining=%s avgPrice=%s parent=%d%s", orderId, status,
                filled, leftover, avgFillPrice, parentId, whyHeld == null || whyHeld.isEmpty() ? "" : " whyHeld=" + whyHeld);
        long done = new BigDecimal(filled.toString()).longValue();
        long left = new BigDecimal(leftover.toString()).longValue();
        remaining.put(orderId, left);
        switch (status) {
            case "Filled" -> {
                if (left == 0) report(orderId, OrderUpdate.Status.FILLED, done, BigDecimal.valueOf(avgFillPrice));
            }
            case "Cancelled", "ApiCancelled" ->
                    report(orderId, OrderUpdate.Status.CANCELLED, done, BigDecimal.valueOf(avgFillPrice));
            case "Inactive" -> report(orderId, OrderUpdate.Status.REJECTED, done, BigDecimal.ZERO);
            case "Submitted", "PreSubmitted", "PendingSubmit", "PendingCancel" -> gone.remove(orderId);
            default -> { }
        }
    }

    /** Reports the final state of one of our orders to the engine, once. */
    private void report(int orderId, OrderUpdate.Status status, long filled, BigDecimal avgPrice) {
        Tracked t = tracked.get(orderId);
        if (t == null || finalState.putIfAbsent(orderId, status) != null) return;
        OrderUpdate u = new OrderUpdate(Integer.toString(orderId), t.role(), t.symbol(), status, filled,
                avgPrice.setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros(),
                lastError.getOrDefault(orderId, ""));
        try {
            listener.accept(u);
        } catch (RuntimeException e) {
            LOG.errorf(e, "order listener failed for %s", u);
        }
    }

    @Override
    public void connectionClosed() {
        LOG.warn("IB Gateway connection closed");
        // Fail every request still waiting, so callers get an error now instead of a 30 s timeout.
        IllegalStateException ex = new IllegalStateException("IB Gateway connection closed");
        CompletableFuture<Void> oo = openOrdersRequest;
        if (oo != null) oo.completeExceptionally(ex);
        barRequests.values().forEach(f -> f.completeExceptionally(ex));
        scanRequests.values().forEach(f -> f.completeExceptionally(ex));
        summaryRequests.values().forEach(f -> f.completeExceptionally(ex));
        forgetSummary();
        pnlRequests.values().forEach(f -> f.completeExceptionally(ex));
        detailsRequests.values().forEach(f -> f.completeExceptionally(ex));
        executionRequests.values().forEach(f -> f.completeExceptionally(ex));
        CompletableFuture<List<Position>> p = positionsRequest;
        if (p != null) p.completeExceptionally(ex);
        nextIdFuture.completeExceptionally(ex);
    }

    private static <T> void failIfPending(Map<Integer, CompletableFuture<T>> map, int id, Exception ex) {
        CompletableFuture<T> f = map.get(id);
        if (f != null) f.completeExceptionally(ex);
    }
}
