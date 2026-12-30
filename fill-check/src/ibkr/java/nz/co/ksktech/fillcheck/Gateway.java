package nz.co.ksktech.fillcheck;

import com.ib.client.Contract;
import com.ib.client.DefaultEWrapper;
import com.ib.client.EClientSocket;
import com.ib.client.EJavaSignal;
import com.ib.client.EReader;
import com.ib.client.Execution;
import com.ib.client.ExecutionFilter;
import com.ib.client.HistoricalTickBidAsk;
import com.ib.client.HistoricalTickLast;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** A connection of its own to the paper gateway that knows two questions: what did the bot's orders do, and what were the quotes and trades then. IsolationTest checks that there is no third. */
final class Gateway extends DefaultEWrapper implements Run.Broker {

    /** The bot is 17, its checks 18, the EHGO question 19. */
    static final int CLIENT = 20, BOT = 17, DAYS = 7;
    static final String TAG = "taihoro";
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyyMMdd-HH:mm:ss").withZone(ZoneOffset.UTC);

    private final EJavaSignal signal = new EJavaSignal();
    private final EClientSocket client = new EClientSocket(this, signal);
    private final long pause;
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private volatile CompletableFuture<Object> answer;
    private final List<Fills.Execution> found = new ArrayList<>();
    private volatile String account = "";
    private int id = 100;
    private long lastAsked;

    Gateway(String host, int port, long pauseMillis) throws Exception {
        pause = pauseMillis;
        client.eConnect(host, port, CLIENT);
        if (!client.isConnected()) throw new IllegalStateException("can't connect to IB Gateway");
        EReader reader = new EReader(client, signal);
        reader.start();
        Thread t = new Thread(() -> {
            while (client.isConnected()) {
                signal.waitForSignal();
                try {
                    reader.processMsgs();
                } catch (Exception e) {
                    fail("a message couldn't be read: " + e.getClass().getSimpleName());
                }
            }
        }, "reader");
        t.setDaemon(true);
        t.start();
        try {
            ready.get(20, TimeUnit.SECONDS);
            // Paper accounts begin with a D. Anything else, or not exactly one account: nothing is asked.
            if (!account.matches("D[^,]+,?")) throw new IllegalStateException("not exactly one paper account behind this gateway");
        } catch (Exception e) {
            close();
            throw e instanceof TimeoutException ? new IllegalStateException("IB Gateway doesn't answer") : e;
        }
    }

    private String asked = "";

    @Override public String asked() { return asked; }

    @Override public List<Fills.Execution> executions() throws Exception {
        try {
            asked = "the last " + DAYS + " days";
            return executions(DAYS);
        } catch (IllegalStateException e) {
            if (e.getMessage() == null || !e.getMessage().contains("IBKR says")) throw e;
            asked = "today only, because the last " + DAYS + " days were refused (" + e.getMessage() + ")";
            return executions(0);                                                // a gateway too old for "the last days": today's
        }
    }

    private List<Fills.Execution> executions(int days) throws Exception {
        ExecutionFilter f = new ExecutionFilter();
        f.clientId(BOT);
        if (days > 0) f.lastNDays(days);
        found.clear();
        answer = new CompletableFuture<>();
        client.reqExecutions(++id, f);
        wait("executions");
        return List.copyOf(found);
    }

    @Override public Ticks.All<Ticks.Quote> quotes(Fills.Execution of, Instant from, Instant until) throws Exception { return Ticks.fetch(t -> this.<Ticks.Quote>ask(of, t, "BID_ASK"), from, until); }

    @Override public Ticks.All<Ticks.Trade> trades(Fills.Execution of, Instant from, Instant until) throws Exception { return Ticks.fetch(t -> this.<Ticks.Trade>ask(of, t, "TRADES"), from, until); }

    @SuppressWarnings("unchecked")
    private <T> List<T> ask(Fills.Execution of, Instant from, String what) throws Exception {
        long wait = lastAsked + pause - System.currentTimeMillis();
        if (wait > 0) Thread.sleep(wait);
        lastAsked = System.currentTimeMillis();
        Contract c = new Contract();
        c.conid(of.contract());                                                 // IBKR's own number, from the execution itself: never another stock of the same name
        c.exchange("SMART");
        answer = new CompletableFuture<>();
        client.reqHistoricalTicks(++id, c, UTC.format(from), "", Ticks.PAGE, what, 0, false, null);
        return (List<T>) wait(what);
    }

    private Object wait(String what) throws Exception {
        try {
            return answer.get(60, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new IllegalStateException("no answer in 60 seconds: " + what);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException(what + ": " + e.getCause().getMessage());
        }
    }

    private void fail(String why) {
        CompletableFuture<Object> a = answer;
        if (a != null) a.completeExceptionally(new IllegalStateException(why));
        ready.completeExceptionally(new IllegalStateException(why));
    }

    @Override public void managedAccounts(String list) { account = list.strip(); if (idKnown) ready.complete(null); }

    private volatile boolean idKnown;

    @Override public void nextValidId(int first) { idKnown = true; if (!account.isEmpty()) ready.complete(null); }

    @Override public void execDetails(int reqId, Contract c, Execution e) {
        if (reqId != id || !TAG.equals(e.orderRef()) || !"STK".equals(c.getSecType())) return;
        found.add(new Fills.Execution(e.execId(), e.orderId(), c.symbol(), c.conid(), "BOT".equals(e.side()), new BigDecimal(e.shares().toString()).longValueExact(), BigDecimal.valueOf(e.price()), time(e.time())));
    }

    /** "20261228 09:35:47 US/Eastern" or with "America/New_York": both were seen. Without a zone it isn't guessed. */
    static Instant time(String s) {
        String[] p = s.trim().split("\\s+");
        if (p.length != 3) throw new IllegalStateException("an execution without a time zone");
        return LocalDateTime.parse(p[0] + " " + p[1], DateTimeFormatter.ofPattern("yyyyMMdd HH:mm:ss")).atZone(ZoneId.of(p[2])).toInstant();
    }

    @Override public void execDetailsEnd(int reqId) { if (reqId == id) answer.complete(found); }

    @Override public void historicalTicksBidAsk(int reqId, List<HistoricalTickBidAsk> l, boolean done) {
        if (reqId == id) answer.complete(l.stream().map(x -> new Ticks.Quote(Instant.ofEpochSecond(x.time()), x.priceBid(), x.priceAsk())).toList());
    }

    @Override public void historicalTicksLast(int reqId, List<HistoricalTickLast> l, boolean done) {
        // Unreported ones (odd lots and trades that don't count for the day's prices) are left out: the stricter way.
        if (reqId == id) answer.complete(l.stream().map(x -> new Ticks.Trade(Instant.ofEpochSecond(x.time()), x.price(), x.tickAttribLast().unreported() ? 0 : Double.parseDouble(x.size().toString()))).toList());
    }

    @Override public void error(int reqId, long when, int code, String text, String more) {
        if (code >= 2100 && code < 2200) return;                            // news about IBKR's data servers
        fail("IBKR says " + code + ": " + text);
    }

    @Override public void error(Exception e) { fail(e.getClass().getSimpleName()); }

    @Override public void error(String s) { fail("the connection reports an error"); }

    @Override public void close() { client.eDisconnect(); }
}
