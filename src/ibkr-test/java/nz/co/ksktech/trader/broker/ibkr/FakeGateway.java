package nz.co.ksktech.trader.broker.ibkr;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A stand-in for IB Gateway on this computer, speaking IBKR's own protocol (server version 176, plain text messages).
 * It copies what the real one was SEEN doing, not what one would expect. When the real gateway surprises us, add the
 * surprise here first:
 * <ul>
 *   <li>the third account summary on a connection is refused with error 322, cancelled or not (22, 24, 25 Dec 2026)</li>
 *   <li>account updates come without cash balances (25 Dec 2026)</li>
 *   <li>the day's P&amp;L is in the account's own currency (24 Dec 2026)</li>
 * </ul>
 */
final class FakeGateway implements AutoCloseable {

    static final String ACCOUNT = "DU0000001";

    private final ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
    private volatile DataOutputStream out;
    private volatile Socket socket;
    volatile String usdCash = "5012.40";
    volatile String usdRate = "1.25";
    volatile String basePnl = "-90.00";
    /** Summary requests per connection, the newest connection last. */
    final List<Integer> summariesPerConnection = new CopyOnWriteArrayList<>();
    /** Order number to the fields of the bot's order message. */
    final Map<String, String[]> orders = new ConcurrentHashMap<>();
    final List<String> cancels = new CopyOnWriteArrayList<>();
    private volatile String summaryId;

    FakeGateway() throws IOException {
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket s = server.accept()) {
                    serve(s);
                } catch (IOException e) {
                    // the bot hung up, or the test is over
                }
            }
        }, "fake-gateway");
        t.setDaemon(true);
        t.start();
    }

    int port() {
        return server.getLocalPort();
    }

    /** The connection drops, as in a gateway restart. */
    void drop() throws IOException {
        socket.close();
    }

    /** IBKR sends a changed balance by itself on the open summary. */
    void cashChanges(String usd) throws IOException {
        usdCash = usd;
        send("63", "1", summaryId, ACCOUNT, "$LEDGER-CashBalance", usd, "USD");
        send("64", "1", summaryId);
    }

    void status(int order, String status, long filled, long remaining, String avgPrice, int parent) throws IOException {
        status(order, status, filled, remaining, avgPrice, parent, 0);
    }

    void status(int order, String status, long filled, long remaining, String avgPrice, int parent, long permId) throws IOException {
        status(order, status, filled, remaining, avgPrice, parent, permId, 17);
    }

    void status(int order, String status, long filled, long remaining, String avgPrice, int parent, long permId, int client) throws IOException {
        send("3", "" + order, status, "" + filled, "" + remaining, avgPrice, "" + permId, "" + parent, avgPrice, "" + client, "", "0");
    }

    /** A message about the gateway itself, not about a request, such as 1100 "connectivity lost". */
    void says(int code, String text) throws IOException {
        send("4", "2", "-1", "" + code, text, "");
    }

    /** A message about one order, such as 404 "Order held while securities are located" (31 Dec 2026). */
    void saysAbout(int order, int code, String text) throws IOException {
        send("4", "2", "" + order, "" + code, text, "");
    }

    /** Called before the end of every list of open orders: a test reports the orders that are still open here. */
    volatile Runnable listOpenOrders = () -> { };
    /** The same for the day's finished orders; or no answer at all. */
    volatile Runnable listFinishedOrders = () -> { };
    volatile boolean answersFinishedOrders = true;

    private void serve(Socket s) throws IOException {
        socket = s;
        DataInputStream in = new DataInputStream(s.getInputStream());
        out = new DataOutputStream(s.getOutputStream());
        in.readNBytes(4);                       // "API\0"
        in.readNBytes(in.readInt());            // the versions the client speaks
        send("176", "20261228 09:20:00 EST");
        summariesPerConnection.add(0);
        while (true) {
            String[] f = new String(in.readNBytes(in.readInt()), StandardCharsets.UTF_8).split("\0", -1);
            switch (f[0]) {
                case "71" -> {
                    send("15", "1", ACCOUNT);
                    send("9", "1", "1");
                }
                case "5" -> {
                    listOpenOrders.run();
                    send("53", "1");
                }
                case "99" -> {
                    listFinishedOrders.run();
                    if (answersFinishedOrders) send("102");
                }
                case "3" -> orders.put(f[1], f);
                case "4" -> cancels.add(f[1].equals("1") && f.length > 3 ? f[2] : f[1]);
                case "6" -> {
                    if (f[2].equals("1")) {
                        send("6", "2", "NetLiquidation", "999826.37", "EUR", ACCOUNT);
                        send("54", "1", ACCOUNT);
                    }
                }
                case "62" -> summary(f[2]);
                case "20" -> bars(f[1]);
                case "7" -> executions(f[2]);
                case "92" -> send("94", f[1], basePnl, "0", basePnl);
                default -> { }
            }
        }
    }

    /** A trade in IBKR's records: day (yyyymmdd), order number, BOT or SLD, shares, price. */
    record Trade(String day, int order, String side, String shares, String price, String id, String symbol, String time, long permId) {

        Trade(String day, int order, String side, String shares, String price) {
            this(day, order, side, shares, price, "0001." + order + ".01.01", "RGP",
                    java.time.LocalTime.now(java.time.ZoneId.of("America/New_York")).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")), 0);
        }

        Trade id(String other) {
            return new Trade(day, order, side, shares, price, other, symbol, time, permId);
        }

        Trade of(String stock) {
            return new Trade(day, order, side, shares, price, id, stock, time, permId);
        }

        Trade at(String clock) {
            return new Trade(day, order, side, shares, price, id, symbol, clock, permId);
        }

        Trade lasting(long number) {
            return new Trade(day, order, side, shares, price, id, symbol, time, number);
        }
    }

    /** As TWS, which can answer with several days. */
    volatile boolean earlierDaysToo;

    final List<Trade> trades = new CopyOnWriteArrayList<>();

    /** The real IB Gateway answers with the current day only, whatever number of days is asked for (25 Dec 2026). */
    private void executions(String id) throws IOException {
        String today = java.time.LocalDate.now(java.time.ZoneId.of("America/New_York")).toString().replace("-", "");
        for (Trade t : trades) {
            if (!earlierDaysToo && !t.day().equals(today)) continue;
            send("11", id, "" + t.order(), "1", t.symbol(), "STK", "", "0", "", "", "SMART", "USD", t.symbol(), "NMS",
                    t.id(), t.day() + " " + t.time() + " US/Eastern", ACCOUNT, "NASDAQ", t.side(), t.shares(),
                    t.price(), "" + t.permId(), "17", "0", t.shares(), t.price(), "taihoro", "", "", "", "1");
        }
        send("55", "1", id);
    }

    /** The answer to every request for bars: time, open, high, low, close, volume. */
    volatile String[][] bars = {};

    /** Instead of bars: this error, about the request. */
    volatile int barsError;

    private void bars(String id) throws IOException {
        if (barsError != 0) {
            saysAbout(Integer.parseInt(id), barsError, "about a request for prices");
            return;
        }
        List<String> m = new java.util.ArrayList<>(List.of("17", id, "", "", "" + bars.length));
        for (String[] b : bars) {
            m.addAll(List.of(b));
            m.addAll(List.of("0", "1"));        // average price, number of trades
        }
        send(m.toArray(String[]::new));
    }

    private void summary(String id) throws IOException {
        int last = summariesPerConnection.size() - 1;
        int n = summariesPerConnection.get(last) + 1;
        summariesPerConnection.set(last, n);
        if (n > 2) {
            send("4", "2", id, "322", "Error processing request.-'Q' : cause - Maximum number of account summary "
                    + "requests exceeded; desubscribe to previous request first", "");
            return;
        }
        summaryId = id;
        String[][] rows = {{"CashBalance", "988242.5256", "EUR"}, {"ExchangeRate", "1.00", "EUR"},
                {"CashBalance", usdCash, "USD"}, {"NetLiquidationByCurrency", usdCash, "USD"},
                {"ExchangeRate", usdRate, "USD"}};
        for (String[] r : rows) send("63", "1", id, ACCOUNT, "$LEDGER-" + r[0], r[1], r[2]);
        send("64", "1", id);
    }

    private synchronized void send(String... fields) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (String f : fields) {
            b.write(f.getBytes(StandardCharsets.UTF_8));
            b.write(0);
        }
        out.writeInt(b.size());
        out.write(b.toByteArray());
        out.flush();
    }

    @Override
    public void close() throws IOException {
        server.close();
        if (socket != null) socket.close();
    }
}
