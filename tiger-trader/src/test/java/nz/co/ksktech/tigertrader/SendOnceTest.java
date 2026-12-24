package nz.co.ksktech.tigertrader;

import com.tigerbrokers.stock.openapi.client.struct.enums.MethodName;
import com.tigerbrokers.stock.openapi.client.util.HttpUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tiger's library sends through an HTTP client that repeats a request by itself when a reused connection drops. For an order
 * that could mean two orders. A local server counts what really arrives.
 */
class SendOnceTest {

    private final AtomicInteger arrived = new AtomicInteger();
    private volatile String answerAfterTheFirst;   // null: read the request, then drop the connection
    private ServerSocket server;
    private String url;

    @BeforeEach
    void start() throws IOException {
        SendOnce.install();
        SendOnce.install();   // twice does no harm
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        url = "http://127.0.0.1:" + server.getLocalPort() + "/";
        thread(() -> {
            while (true) {
                Socket s = server.accept();
                thread(() -> serve(s));
            }
        });
    }

    @AfterEach
    void stop() throws IOException {
        server.close();
    }

    private interface Work {
        void run() throws IOException;
    }

    private static void thread(Work w) {
        Thread t = new Thread(() -> {
            try {
                w.run();
            } catch (IOException e) {
                // the test is over, or the client hung up
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void serve(Socket s) throws IOException {
        try (s) {
            while (true) {
                read(s.getInputStream());
                String answer = arrived.incrementAndGet() == 1 ? "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}" : answerAfterTheFirst;
                if (answer == null) return;
                s.getOutputStream().write(answer.getBytes());
                s.getOutputStream().flush();
            }
        }
    }

    private static void read(InputStream in) throws IOException {
        StringBuilder head = new StringBuilder();
        while (!head.toString().endsWith("\r\n\r\n")) {
            int c = in.read();
            if (c < 0) throw new EOFException();
            head.append((char) c);
        }
        Matcher m = Pattern.compile("(?i)content-length: (\\d+)").matcher(head);
        if (m.find()) in.readNBytes(Integer.parseInt(m.group(1)));
    }

    private static String request(MethodName method) {
        return "{\"method\":\"" + method.getValue() + "\",\"biz_content\":\"{}\"}";
    }

    private int timesSent(MethodName method) throws Exception {
        HttpUtils.postForResult(url, request(MethodName.ACCOUNTS), null, 0);   // opens the connection that is then reused
        int before = arrived.get();
        assertThatThrownBy(() -> {
            if (HttpUtils.postForResult(url, request(method), null, 0).getStatus() != 200) throw new IOException("not OK");
        }).isInstanceOf(IOException.class);
        return arrived.get() - before;
    }

    @Test
    void anOrderIsSentOnceWhenTheConnectionDrops() throws Exception {
        assertThat(timesSent(MethodName.PLACE_ORDER)).isEqualTo(1);
    }

    @Test
    void anOrderIsSentOnceWhenTheServerAsksForARepeat() throws Exception {
        answerAfterTheFirst = "HTTP/1.1 503 Busy\r\nRetry-After: 0\r\nContent-Length: 0\r\n\r\n";
        assertThat(timesSent(MethodName.PLACE_ORDER)).isEqualTo(1);
    }

    /** The guard recognises an order by its method name: the bot's own order request must carry it. */
    @Test
    void theBotsOrdersAreRecognised() {
        assertThat(com.tigerbrokers.stock.openapi.client.https.request.trade.TradeOrderRequest.buildLimitOrder("1",
                com.tigerbrokers.stock.openapi.client.https.domain.contract.item.ContractItem.buildOptionContract("SPY", "20270129", 690.0, "PUT"),
                com.tigerbrokers.stock.openapi.client.struct.enums.ActionType.BUY, 1, 2.0).getApiMethodName()).isEqualTo(MethodName.PLACE_ORDER);
    }

    @Test
    void questionsMayStillBeRepeated() throws Exception {
        assertThat(timesSent(MethodName.ORDERS)).isGreaterThan(1);
    }

    @Test
    void theNextOrderStillGoesOut() throws Exception {
        assertThat(timesSent(MethodName.PLACE_ORDER)).isEqualTo(1);
        answerAfterTheFirst = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}";
        assertThat(HttpUtils.postForResult(url, request(MethodName.PLACE_ORDER), null, 0).getStatus()).isEqualTo(200);
    }
}
