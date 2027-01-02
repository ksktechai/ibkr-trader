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
import nz.co.ksktech.trader.broker.ExecutionTime;
import nz.co.ksktech.trader.broker.Executions;
import nz.co.ksktech.trader.broker.Fill;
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
    /**
     * Numbers of requests (prices, scans, ...) start far above any order's. IBKR names only the number in an error, so a
     * request and an order with the same one could not be told apart.
     */
    private static final int FIRST_REQUEST = 900_000_000;
    private final AtomicInteger reqIds = new AtomicInteger(FIRST_REQUEST);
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
     * was listening. Not working any more as far as IBKR says; what they did is read from the executions. Undone if IBKR
     * mentions the order as working after all.
     */
    private final java.util.Set<Integer> gone = ConcurrentHashMap.newKeySet();
    /**
     * Of those, the ones with proof of their end: all their shares were traded, or IBKR lists them as finished. Being
     * missing is no proof, however often: a list can be incomplete, and an order can come back.
     */
    private final java.util.Set<Integer> settled = ConcurrentHashMap.newKeySet();
    /**
     * Numbers that another order at IBKR has too, and what was seen. What IBKR says about such a number counts for the bot's
     * order only if the lasting number fits, and no cancel is sent: it could hit the other one.
     */
    private final Map<Integer, String> conflicts = new ConcurrentHashMap<>();
    /** Known from the journal only. Whose order has this number now isn't known until IBKR lists it with stock and side. */
    private final java.util.Set<Integer> unverified = ConcurrentHashMap.newKeySet();
    /** Written down with a number that an order of another kind has here: counted as unresolved, and never ended by that one. */
    private final Map<Integer, Tracked> shadowed = new ConcurrentHashMap<>();
    /** The bot's buy orders in IBKR's list of open orders, active or not, whoever a shared number belongs to. */
    private final java.util.Set<Integer> listedBuys = ConcurrentHashMap.newKeySet();
    /** The same, in the answer that is coming in just now. */
    private volatile java.util.Set<Integer> answerBuys = ConcurrentHashMap.newKeySet();
    /** Settled by the owner's word only, and those of them that IBKR mentioned again after all. */
    private final java.util.Set<Integer> endedByOwner = ConcurrentHashMap.newKeySet();
    private final java.util.Set<Integer> turnedUp = ConcurrentHashMap.newKeySet();
    /** IBKR's own number of each order. It lasts, and it is the only one in the list of finished orders. */
    private final Map<Integer, Long> permIds = new ConcurrentHashMap<>();
    /** From when on a trade can be this order's: it wasn't sent before. IBKR's other number of an order can begin again at 1. */
    private final Map<Integer, Instant> since = new ConcurrentHashMap<>();
    /** IBKR's times are in whole seconds, and its clock isn't ours. */
    private static final int CLOCK_SECONDS = 5;
    /** Orders a cancel was sent for. An error text can then be about the cancel: only the order's status tells its end. */
    private final java.util.Set<Integer> cancelSent = ConcurrentHashMap.newKeySet();
    /** Per stock: how often the state of one of its orders has changed. */
    private final Map<String, Long> versions = new ConcurrentHashMap<>();
    /**
     * Held for every change in tracked, finalState, gone and settled, for counting them, and while a sale in their place is
     * checked and sent. Never held while the engine is told something.
     */
    private final Object orderState = new Object();
    /** One finished order as IBKR listed it. */
    private record Finished(long permId, String symbol, boolean buy, String type, long traded, Instant time) { }
    private volatile CompletableFuture<List<Finished>> finishedRequest;
    private final List<Finished> finishedBuffer = java.util.Collections.synchronizedList(new ArrayList<>());
    private static final int FINISHED_TIMEOUT_SECONDS = 5;
    /** The full size of each order. */
    private final Map<Integer, Long> total = new ConcurrentHashMap<>();
    private final java.util.Set<Integer> listedOpen = ConcurrentHashMap.newKeySet();
    private final Map<Integer, CompletableFuture<List<Raw>>> executionRequests = new ConcurrentHashMap<>();
    private final Map<Integer, List<Raw>> executionBuffers = new ConcurrentHashMap<>();
    /** One execution of a bot order as IBKR sent it. */
    private record Raw(String id, int orderId, String symbol, boolean buy, long quantity, BigDecimal price, String time, long permId) { }
    /** How far back to ask. Only TWS can answer that; IB Gateway gives the current day (seen 25 Dec 2026, and in IBKR's docs). */
    private static final int EXECUTION_DAYS = 7;
    /** Shares each order can still trade, as IBKR last said. IBKR sizes a bracket's stop to the shares bought so far. */
    private final Map<Integer, Long> remaining = new ConcurrentHashMap<>();
    /** Last IB error text per order, attached to cancel/reject reports. */
    private final Map<Integer, String> lastError = new ConcurrentHashMap<>();
    private volatile java.util.function.Consumer<OrderUpdate> listener = u -> { };
    /**
     * IB error codes that refuse an order itself: wrong price step, refused, wrong time in force. All others can be about a
     * request or a cancel, or only say that a number is taken (103): they end nothing.
     */
    private static final java.util.Set<Integer> REJECT_CODES = java.util.Set.of(110, 201, 10052);
    /** The most shares IBKR ever reported as traded by each order. Its end must account for them. */
    private final Map<Integer, Long> reportedFill = new ConcurrentHashMap<>();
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
        int next = await(nextIdFuture, "nextValidId");
        if (next >= FIRST_REQUEST) throw new IllegalStateException("IBKR's order numbers have reached the bot's request numbers: " + next);
        orderIds.updateAndGet(known -> Math.max(known, next));    // IBKR's numbers can begin again at 1: never one used before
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
    public String nextEntryId() {
        return Integer.toString(orderIds.getAndAdd(3));
    }

    @Override
    public int entriesNotEnded() {
        synchronized (orderState) {
            java.util.Set<Integer> ids = new java.util.HashSet<>();
            tracked.forEach((id, t) -> {
                if (t.role() == OrderUpdate.Role.ENTRY && (working(id) || unresolved(id))) ids.add(id);
            });
            shadowed.forEach((id, t) -> {
                if (t.role() == OrderUpdate.Role.ENTRY) ids.add(id);
            });
            listedBuys.stream().filter(id -> conflicts.containsKey(id) || !finalState.containsKey(id) && !settled.contains(id)).forEach(ids::add);
            return ids.size();
        }
    }

    @Override
    public synchronized String placeBracket(BracketOrder o, java.time.Instant entryExpiry, String entryId) {
        if (!client.isConnected()) throw new NotSent("not connected to IB Gateway");
        Contract c = contract(o.instrument());
        int parentId = Integer.parseInt(entryId);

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
            if (t.role() == OrderUpdate.Role.ENTRY && (working(id) || unresolved(id)) && mayCancel(id)) {
                cancelSent.add(id);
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

    /**
     * What IBKR said about orders it holds back, by order number. 31 Dec 2026: "404: Order held while securities are
     * located" for the target of shares bought a moment before; it never became active.
     */
    private final Map<Integer, String> onHold = new ConcurrentHashMap<>();

    @Override
    public java.util.Optional<String> orderOnHold(String symbol) {
        return onHold.entrySet().stream().filter(e -> working(e.getKey()) && tracked.get(e.getKey()).symbol().equals(symbol))
                .min(Map.Entry.comparingByKey())
                .map(e -> tracked.get(e.getKey()).role().name().toLowerCase().replace('_', '-') + " order " + e.getKey() + ": " + e.getValue());
    }

    /** Cancels the bot's own working orders for one symbol. Never a global cancel: other orders are not the bot's. */
    @Override
    public synchronized int cancelBotOrders(String symbol) {
        int n = 0;
        for (var e : tracked.entrySet()) {
            if (!e.getValue().symbol().equals(symbol) || !working(e.getKey()) && !unresolved(e.getKey())
                    || !mayCancel(e.getKey())) continue;
            WireLog.out("ibkr#order" + e.getKey(), endpoint + " cancelOrder " + symbol + " "
                    + e.getValue().role().name().toLowerCase());
            cancelSent.add(e.getKey());
            client.cancelOrder(e.getKey(), new OrderCancel());
            n++;
        }
        return n;
    }

    @Override
    public String nextCloseId() {
        return Integer.toString(orderIds.getAndIncrement());
    }

    @Override
    public synchronized String closePosition(Instrument i, long quantity, long version, String orderId) {
        if (!client.isConnected()) throw new NotSent("not connected to IB Gateway");
        synchronized (orderState) {
            OpenOrders now = orders(i.symbol());
            if (now.busy() > 0 || now.version() != version) {
                throw new OrdersChanged("the bot's orders for " + i.symbol() + " changed: " + now.working() + " open, " + now.unresolved() + " unclear");
            }
            return sell(i, quantity, Integer.parseInt(orderId));
        }
    }

    private String sell(Instrument i, long quantity, int orderId) {
        Order close = new Order();
        close.orderId(orderId);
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

    /** No longer listed as open, no report of its end, and no proof of it either. */
    private boolean unresolved(int orderId) {
        return tracked.containsKey(orderId) && !finalState.containsKey(orderId) && gone.contains(orderId) && !settled.contains(orderId);
    }

    @Override
    public OpenOrders orders(String symbol) {
        synchronized (orderState) {
            int working = 0;
            int unresolved = 0;
            for (var e : tracked.entrySet()) {
                if (!e.getValue().symbol().equals(symbol)) continue;
                if (working(e.getKey())) working++;
                else if (unresolved(e.getKey())) unresolved++;
            }
            for (Tracked t : shadowed.values()) if (t.symbol().equals(symbol)) unresolved++;
            return new OpenOrders(working, unresolved, versions.getOrDefault(symbol, 0L));
        }
    }

    /** Only while holding {@link #orderState}. */
    private void changed(int orderId) {
        Tracked t = tracked.get(orderId);
        if (t != null) versions.merge(t.symbol(), 1L, Long::sum);
    }

    /** A bracket's numbers follow each other: entry, target, stop (see {@link #placeBracket}). */
    @Override
    public void expectExits(String symbol, String entryOrderId, Instant boughtAt) {
        int entry;
        try {
            entry = Integer.parseInt(entryOrderId);
        } catch (NumberFormatException e) {
            return;
        }
        synchronized (orderState) {
            expect(entry + 1, OrderUpdate.Role.TAKE_PROFIT, symbol, boughtAt, 0);
            expect(entry + 2, OrderUpdate.Role.STOP_LOSS, symbol, boughtAt, 0);
        }
    }

    @Override
    public void expectClose(String symbol, String orderId, long quantity, Instant sentAt) {
        int id;
        try {
            id = Integer.parseInt(orderId);
        } catch (NumberFormatException e) {
            return;
        }
        synchronized (orderState) {
            total.putIfAbsent(id, quantity);
            expect(id, OrderUpdate.Role.CLOSE, symbol, sentAt, quantity);
        }
    }

    @Override
    public boolean hasEnded(String orderId) {
        try {
            int id = Integer.parseInt(orderId);
            synchronized (orderState) {
                return !shadowed.containsKey(id) && (finalState.containsKey(id) || settled.contains(id));
            }
        } catch (NumberFormatException e) {
            return false;
        }
    }

    @Override
    public void expectEntry(String symbol, String orderId, long quantity, Instant sentAt) {
        int id;
        try {
            id = Integer.parseInt(orderId);
        } catch (NumberFormatException e) {
            return;
        }
        synchronized (orderState) {
            total.putIfAbsent(id, quantity);
            expect(id, OrderUpdate.Role.ENTRY, symbol, sentAt, quantity);
        }
    }

    @Override
    public Map<String, String> numberConflicts() {
        Map<String, String> out = new java.util.TreeMap<>();
        conflicts.forEach((id, what) -> out.put(Integer.toString(id), what));
        return out;
    }

    @Override
    public void expectConflict(String orderId) {
        try {
            int id = Integer.parseInt(orderId);
            neverAgain(id);
            conflicts.putIfAbsent(id, "found before the restart");
        } catch (NumberFormatException e) {
            LOG.debugf("not an IBKR order number: %s", orderId);
        }
    }

    private void neverAgain(int orderId) {
        orderIds.updateAndGet(next -> Math.max(next, orderId + 1));
    }

    /** Another order has this number too. Without the lasting number of its own, the bot's order is unresolved from now on. */
    private void conflict(int orderId, String what) {
        synchronized (orderState) {
            if (!permIds.containsKey(orderId) && !finalState.containsKey(orderId)) {
                gone.add(orderId);
                settled.remove(orderId);
            }
            if (conflicts.putIfAbsent(orderId, what) != null) return;
            changed(orderId);
        }
        WireLog.LOG.warnf("<<< [ibkr#order%d] another order has this number: %s. Nothing about it counts for the bot's without its lasting number",
                orderId, what);
    }

    /** A cancel goes by the number only. It is sent if that certainly means the bot's order. */
    private boolean mayCancel(int orderId) {
        if (!unverified.contains(orderId) && !conflicts.containsKey(orderId)) return true;
        WireLog.LOG.warnf("[ibkr#order%d] no cancel: it isn't certain whose order this is", orderId);
        return false;
    }

    /** A buy order and a market sale are for a fixed number of shares. A stop or target is resized to what was bought. */
    private boolean anotherQuantity(int orderId, OrderUpdate.Role role, long quantity) {
        return (role == OrderUpdate.Role.ENTRY || role == OrderUpdate.Role.CLOSE) && quantity > 0
                && total.getOrDefault(orderId, quantity) != quantity;
    }

    @Override
    public void ownerSaysEnded(String orderId) {
        try {
            int id = Integer.parseInt(orderId);
            synchronized (orderState) {
                if (listedBuys.contains(id) || working(id)) return;      // what IBKR lists, active or not, outweighs anybody's word
                shadowed.remove(id);
                turnedUp.remove(id);
                if (!unresolved(id)) return;
                settle(id);
                endedByOwner.add(id);
            }
        } catch (NumberFormatException e) {
            LOG.debugf("not an IBKR order number: %s", orderId);
        }
    }

    @Override
    public synchronized boolean certainlyNotListed(String orderId) {
        try {
            int id = Integer.parseInt(orderId);
            if (!client.isConnected() || linkLostSince != null) return false;
            syncOpenOrders();
            return !listedBuys.contains(id);
        } catch (RuntimeException e) {
            LOG.warnf("can't tell whether buy order %s is listed: %s", orderId, e.getMessage());
            return false;
        }
    }

    @Override
    public java.util.Set<String> listedEntries() {
        return java.util.stream.Stream.concat(listedBuys.stream(), turnedUp.stream()).map(String::valueOf)
                .collect(java.util.stream.Collectors.toSet());
    }

    /** IBKR mentions an order that only the owner's word had ended: its end isn't known after all. */
    private void mentionedAgain(int orderId) {
        synchronized (orderState) {
            if (!endedByOwner.remove(orderId)) return;
            settled.remove(orderId);
            turnedUp.add(orderId);
            changed(orderId);
        }
    }

    /** {@code quantity}: 0 = not known. */
    private void expect(int orderId, OrderUpdate.Role role, String symbol, Instant from, long quantity) {
        neverAgain(orderId);                                             // perhaps used
        Tracked expected = new Tracked(role, symbol);
        Tracked known = tracked.putIfAbsent(orderId, expected);
        if (known != null) {
            if (known.equals(expected)) {
                since.putIfAbsent(orderId, from);
                if (anotherQuantity(orderId, role, quantity)) {      // what was learned under this number is the other order's
                    String what = role.name().toLowerCase() + " of " + total.get(orderId) + " " + symbol + ", not of " + quantity;
                    total.put(orderId, quantity);
                    permIds.remove(orderId);
                    finalState.remove(orderId);
                    conflict(orderId, what);
                }
                return;
            }
            if (shadowed.putIfAbsent(orderId, expected) != null) return;
            versions.merge(symbol, 1L, Long::sum);
            conflict(orderId, role.name().toLowerCase() + " of " + symbol + ", and " + known.role().name().toLowerCase() + " of " + known.symbol());
            return;
        }
        unverified.add(orderId);
        gone.add(orderId);
        since.put(orderId, from);
        changed(orderId);
        WireLog.LOG.infof("[ibkr#order%d] %s of %s isn't listed by IBKR: unresolved until there is proof of its end", orderId,
                role.name().toLowerCase(), symbol);
    }

    /** IBKR says that the order is open. */
    private void isOpen(int orderId) {
        synchronized (orderState) {
            boolean was = working(orderId);
            gone.remove(orderId);
            settled.remove(orderId);
            // Reported as cancelled or refused, and open after all: open counts, and its real end will be reported.
            if (finalState.get(orderId) != OrderUpdate.Status.FILLED) finalState.remove(orderId);
            if (!was) changed(orderId);
        }
    }

    /**
     * IBKR says that the order isn't active. It may have been refused, and it may come back: not working, but its end isn't
     * proven either. A refusal says so itself (error 201), a cancel ends with "Cancelled".
     */
    private void isInactive(int orderId) {
        synchronized (orderState) {
            if (!working(orderId)) return;
            gone.add(orderId);
            settled.remove(orderId);
            changed(orderId);
        }
    }

    private void settle(int orderId) {
        synchronized (orderState) {
            if (!unresolved(orderId)) return;      // it came back meanwhile
            settled.add(orderId);
            changed(orderId);
        }
    }

    /**
     * Looks for proof of the end of orders that IBKR doesn't list as open any more: all their shares traded, or IBKR's
     * list of the day's finished orders. What a finished order sold must be in the executions too, or the engine would
     * count with too many shares. Without an answer they stay unresolved.
     */
    private void settleFromRecords(List<Fill> fills) {
        Map<Integer, Long> traded = new java.util.HashMap<>();
        for (Integer id : tracked.keySet()) traded(id, fills).ifPresent(n -> traded.put(id, n));
        List<Integer> open = tracked.keySet().stream().filter(this::unresolved).toList();
        for (Integer id : open) if (traded.containsKey(id) && traded.get(id).equals(total.get(id))) settle(id);
        open = open.stream().filter(this::unresolved).toList();
        if (open.isEmpty()) return;
        List<Finished> finished;
        try {
            finished = finishedOrders();
        } catch (IllegalStateException e) {
            LOG.warnf("IBKR's list of finished orders can't be read (%s): orders %s stay unresolved", e.getMessage(), open);
            return;
        }
        // Each finished order once, also if it is listed twice, and each can be the end of one order only.
        Map<Long, Finished> byNumber = new java.util.LinkedHashMap<>();
        finished.stream().filter(f -> f.permId() != 0).forEach(f -> byNumber.put(f.permId(), f));
        for (Integer id : open) {
            Long perm = permIds.get(id);
            Finished f = perm != null ? byNumber.get(perm) : onlyCandidate(id, open, byNumber);
            if (f == null || f.traded() < 0 || !traded.containsKey(id)
                    || traded.get(id) < Math.max(f.traded(), reportedFill.getOrDefault(id, 0L))) continue;
            permIds.putIfAbsent(id, f.permId());    // used: no other order can have it
            settle(id);
        }
    }

    /**
     * Without IBKR's lasting number (after a restart): the one finished order of this kind that belongs to no other order, if
     * this is also the only order of this kind without a number. Never for a market sale: an earlier try looks the same.
     */
    private Finished onlyCandidate(int id, List<Integer> open, Map<Long, Finished> finished) {
        Tracked t = tracked.get(id);
        if (t.role() == OrderUpdate.Role.CLOSE) return null;
        if (open.stream().filter(o -> !permIds.containsKey(o) && tracked.get(o).equals(t)).count() != 1) return null;
        List<Finished> same = finished.values().stream().filter(f -> f.symbol().equals(t.symbol())
                && f.buy() == (t.role() == OrderUpdate.Role.ENTRY) && f.type().equals(type(t.role()))
                && !permIds.containsValue(f.permId()) && since.containsKey(id) && f.time() != null
                && !f.time().isBefore(since.get(id).minusSeconds(CLOCK_SECONDS))).toList();
        return same.size() == 1 ? same.getFirst() : null;
    }

    /**
     * How many shares this order has traded by IBKR's records. Empty if that isn't certain: a trade with its number could be
     * another order's. More than the order was for is a contradiction.
     */
    private java.util.Optional<Long> traded(int id, List<Fill> fills) {
        List<Fill> mine = fills.stream().filter(f -> canBelongTo(id, f)).toList();
        Long perm = permIds.get(id);
        if (conflicts.containsKey(id) && (perm == null || fills.stream().anyMatch(f -> f.permId() == 0 && mayBeAnothers(f)
                && f.orderId().equals(Integer.toString(id))))) return java.util.Optional.empty();
        if (perm == null && (mine.stream().anyMatch(f -> f.time() == null || !since.containsKey(id))
                || mine.stream().map(Fill::permId).distinct().count() > 1)) return java.util.Optional.empty();
        if (perm != null && mine.stream().anyMatch(f -> f.permId() == 0 && (f.time() == null || !since.containsKey(id)))) return java.util.Optional.empty();
        long n = mine.stream().mapToLong(Fill::quantity).sum();
        if (total.containsKey(id) && n > total.get(id)) {
            throw new Executions.Contradiction("%d shares traded by order %d, which is for %d".formatted(n, id, total.get(id)));
        }
        return java.util.Optional.of(n);
    }

    /** Same stock and side, and IBKR's lasting number if both are known; otherwise its own number, and not traded before it was sent. */
    private boolean canBelongTo(int id, Fill f) {
        Tracked t = tracked.get(id);
        if (t == null || !t.symbol().equals(f.symbol()) || f.buy() != (t.role() == OrderUpdate.Role.ENTRY)) return false;
        Long perm = permIds.get(id);
        if (perm != null && f.permId() != 0 || conflicts.containsKey(id)) return perm != null && f.permId() == perm;
        return f.orderId().equals(Integer.toString(id)) && (f.time() == null || !since.containsKey(id)
                || !f.time().isBefore(since.get(id).minusSeconds(CLOCK_SECONDS)));
    }

    @Override
    public boolean mayBeAnothers(Fill f) {
        int id = Integer.parseInt(f.orderId());
        synchronized (orderState) {
            Tracked t = tracked.get(id);
            Long perm = permIds.get(id);
            if (perm != null && f.permId() == perm) return false;
            if (f.time() != null && since.containsKey(id) && f.time().isBefore(since.get(id).minusSeconds(CLOCK_SECONDS))) return false;   // an earlier order's
            return conflicts.containsKey(id) || anothersTrade(t, perm, f);
        }
    }

    /** Same stock and side as the bot's order with this number, and another lasting number. */
    private static boolean anothersTrade(Tracked t, Long perm, Fill f) {
        return t != null && perm != null && f.permId() != 0 && f.permId() != perm && t.symbol().equals(f.symbol())
                && f.buy() == (t.role() == OrderUpdate.Role.ENTRY);
    }

    private static String type(OrderUpdate.Role role) {
        return switch (role) {
            case STOP_LOSS -> "STP";
            case CLOSE -> "MKT";
            case ENTRY, TAKE_PROFIT -> "LMT";
        };
    }

    private List<Finished> finishedOrders() {
        finishedBuffer.clear();
        CompletableFuture<List<Finished>> f = new CompletableFuture<>();
        finishedRequest = f;
        String wid = WireLog.nextId("ibkr");
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqCompletedOrders (from the API only)");
        client.reqCompletedOrders(true);
        try {
            List<Finished> all = f.get(FINISHED_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            WireLog.in(wid, start, all.size() + " finished orders of the bot " + all);
            return all;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("no answer: " + e, e);
        } finally {
            finishedRequest = null;
        }
    }

    /** Only the bot's own (tagged) orders. Every order in this list has ended, whatever the words for it are. */
    @Override
    public void completedOrder(Contract contract, Order order, com.ib.client.OrderState state) {
        if (!ORDER_TAG.equals(order.orderRef()) || order.getAction() == null) return;
        if (account != null && !account.equals(order.account())) return;
        long traded;
        try {
            traded = new BigDecimal(order.filledQuantity().toString()).longValue();
        } catch (RuntimeException e) {
            traded = -1;                           // not said: no proof
        }
        finishedBuffer.add(new Finished(order.permId(), contract.symbol(), "BUY".equals(order.getAction()), order.getOrderType(), traded,
                state == null ? null : ExecutionTime.parse(state.completedTime())));
    }

    @Override
    public void completedOrdersEnd() {
        CompletableFuture<List<Finished>> f = finishedRequest;
        if (f != null) f.complete(List.copyOf(finishedBuffer));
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
        // Each trade once, and the same list for everybody: for the end of an order here, and for the journal.
        List<Fill> fills = Executions.current(raw.stream().map(x -> new Fill(x.id(), Integer.toString(x.orderId()), x.symbol(), x.buy(),
                x.quantity(), x.price(), ExecutionTime.parse(x.time()), false, x.permId())).toList());
        for (Fill f : fills) {
            int id = Integer.parseInt(f.orderId());
            if (since.containsKey(id) && mayBeAnothers(f)) conflict(id, "a trade with the lasting number " + f.permId());
        }
        settleFromRecords(fills);
        return fills.stream().map(f -> open.stream().noneMatch(id -> canBelongTo(id, f)) ? f
                : new Fill(f.id(), f.orderId(), f.symbol(), f.buy(), f.quantity(), f.price(), f.time(), true, f.permId())).toList();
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
        if (account != null && !account.equals(e.acctNumber()) || e.clientId() != cfg.gateway().clientId()) return;
        buf.add(new Raw(e.execId(), e.orderId(), contract.symbol(), "BOT".equals(e.side()),
                new BigDecimal(e.shares().toString()).longValue(), BigDecimal.valueOf(e.price()), e.time(), e.permId()));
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
        answerBuys = ConcurrentHashMap.newKeySet();
        openOrdersRequest = new CompletableFuture<>();
        String wid = WireLog.nextId("ibkr");
        long start = System.nanoTime();
        WireLog.out(wid, endpoint + " reqOpenOrders");
        client.reqOpenOrders();
        await(openOrdersRequest, "open orders");
        listedBuys.retainAll(answerBuys);      // only after a complete answer
        for (Integer id : before) {
            synchronized (orderState) {
                if (listedOpen.contains(id) || !working(id)) continue;
                gone.add(id);
                changed(id);
            }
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
        synchronized (orderState) {
            tracked.put(o.orderId(), new Tracked(role, c.symbol()));
            changed(o.orderId());
        }
        remaining.put(o.orderId(), new BigDecimal(o.totalQuantity().toString()).longValue());
        total.put(o.orderId(), remaining.get(o.orderId()));
        since.put(o.orderId(), clock.instant());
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
        // Numbers belong to a client: another one's order with this number is no conflict. 0 = IBKR didn't say.
        if (order.clientId() != 0 && order.clientId() != cfg.gateway().clientId()) return;
        if (orderId < 0 || orderId >= FIRST_REQUEST || order.getAction() == null) return;
        neverAgain(orderId);
        String status = state == null || state.getStatus() == null ? "" : state.getStatus();
        OrderUpdate.Role role = order.getAction().equals("BUY") ? OrderUpdate.Role.ENTRY
                : "STP".equals(order.getOrderType()) ? OrderUpdate.Role.STOP_LOSS
                : "MKT".equals(order.getOrderType()) ? OrderUpdate.Role.CLOSE : OrderUpdate.Role.TAKE_PROFIT;
        boolean bots = ORDER_TAG.equals(order.orderRef())
                && (account == null || order.account() == null || order.account().isEmpty() || account.equals(order.account()));
        if (bots && role == OrderUpdate.Role.ENTRY && !status.equals("Filled") && !status.equals("Cancelled") && !status.equals("ApiCancelled")) {
            listedBuys.add(orderId);
            answerBuys.add(orderId);
            mentionedAgain(orderId);
        }
        Tracked known = tracked.get(orderId);
        if (known == null && (!bots || conflicts.containsKey(orderId))) return;      // whose it is can't be said: not taken over
        if (known != null) {
            Long perm = permIds.get(orderId);
            if (!bots || !known.equals(new Tracked(role, contract.symbol())) || perm != null && order.permId() != 0 && perm != order.permId()
                    || anotherQuantity(orderId, role, new BigDecimal(order.totalQuantity().toString()).longValue())) {
                conflict(orderId, order.getAction() + " " + order.totalQuantity() + " " + order.getOrderType() + " " + contract.symbol() + (bots ? "" : ", not the bot's")
                        + ", lasting number " + order.permId());
                return;
            }
            if (conflicts.containsKey(orderId) && (perm == null || order.permId() == 0)) return;    // it fits, and that proves nothing any more
        }
        if (order.permId() != 0) permIds.put(orderId, order.permId());
        unverified.remove(orderId);
        if (status.equals("Filled") || status.equals("Cancelled") || status.equals("ApiCancelled")) {
            return;                                                      // its status follows
        }
        listedOpen.add(orderId);
        total.merge(orderId, new BigDecimal(order.totalQuantity().toString()).longValue(), Math::max);   // a stop grows with the purchase
        // After a restart: until the status that follows says how much is left.
        remaining.putIfAbsent(orderId, new BigDecimal(order.totalQuantity().toString()).longValue());
        boolean adopted;
        synchronized (orderState) {
            adopted = tracked.putIfAbsent(orderId, new Tracked(role, contract.symbol())) == null;
            if (adopted) changed(orderId);
            if (status.equals("Inactive")) isInactive(orderId);
            else isOpen(orderId);
        }
        if (adopted) {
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
        // 135, 161, 10147 and 10148 refuse a cancel. They don't say how the order ended, or even that it did: it may have been
        // filled. Its own status, or the next lists of open orders (syncOpenOrders), tell that.
        if (id < FIRST_REQUEST && tracked.containsKey(id)) {
            lastError.put(id, errorCode + ": " + errorMsg);
            if (errorCode == 404) onHold.put(id, errorCode + ": " + errorMsg);
            if (errorCode == 103) conflict(id, "IBKR: " + errorMsg);
            if (REJECT_CODES.contains(errorCode) && !conflicts.containsKey(id) && !unverified.contains(id) && !cancelSent.contains(id) && reportedFill.getOrDefault(id, 0L) == 0) {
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
        if (clientId != cfg.gateway().clientId() || !isOurs(orderId, permId)) return;
        long done = new BigDecimal(filled.toString()).longValue();
        long left = new BigDecimal(leftover.toString()).longValue();
        remaining.put(orderId, left);
        reportedFill.merge(orderId, done, Math::max);
        total.computeIfPresent(orderId, (k, v) -> Math.max(v, done + left));
        if (permId != 0) permIds.put(orderId, permId);
        if (status.equals("Submitted")) onHold.remove(orderId);          // active at the exchange after all
        else if (whyHeld != null && whyHeld.contains("locate")) onHold.putIfAbsent(orderId, "held: " + whyHeld);
        switch (status) {
            case "Filled" -> {
                if (left == 0) report(orderId, OrderUpdate.Status.FILLED, done, BigDecimal.valueOf(avgFillPrice));
            }
            case "Cancelled", "ApiCancelled" ->
                    report(orderId, OrderUpdate.Status.CANCELLED, done, BigDecimal.valueOf(avgFillPrice));
            case "Inactive" -> {
                mentionedAgain(orderId);
                isInactive(orderId);
            }
            case "Submitted", "PreSubmitted", "PendingSubmit" -> isOpen(orderId);
            case "PendingCancel" -> {
                synchronized (orderState) {
                    finalState.remove(orderId, OrderUpdate.Status.REJECTED);      // refused, and being cancelled: it was there after all
                    if (finalState.containsKey(orderId)) break;
                    boolean was = working(orderId);
                    gone.remove(orderId);
                    settled.remove(orderId);
                    if (!was) changed(orderId);
                }
            }
            default -> { }
        }
    }

    /**
     * Is this status about the bot's order with that number? A status has no stock and no side. So another lasting number is
     * another order, and after a restart or a conflict only the right lasting number will do.
     */
    private boolean isOurs(int orderId, long permId) {
        if (!tracked.containsKey(orderId)) return false;
        Long perm = permIds.get(orderId);
        if (perm != null && permId != 0 && perm != permId) {
            conflict(orderId, "a status with the lasting number " + permId + " instead of " + perm);
            return false;
        }
        if (unverified.contains(orderId)) return false;
        return !conflicts.containsKey(orderId) || perm != null && permId != 0;
    }

    /** Reports the final state of one of our orders to the engine, once. */
    private void report(int orderId, OrderUpdate.Status status, long filled, BigDecimal avgPrice) {
        Tracked t = tracked.get(orderId);
        synchronized (orderState) {
            OrderUpdate.Status before = finalState.get(orderId);
            // A refusal can be overruled by what the order did after all. Nothing else is reported twice.
            if (t == null || before != null && (before != OrderUpdate.Status.REJECTED || status == OrderUpdate.Status.REJECTED)) return;
            finalState.put(orderId, status);
            changed(orderId);
        }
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
        CompletableFuture<List<Finished>> fo = finishedRequest;
        if (fo != null) fo.completeExceptionally(ex);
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
