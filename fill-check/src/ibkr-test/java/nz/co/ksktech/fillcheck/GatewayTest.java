package nz.co.ksktech.fillcheck;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Through IBKR's own library against a stand-in gateway that speaks its protocol (server version 176). */
class GatewayTest {
    final List<String[]> asked = new CopyOnWriteArrayList<>();
    String account = "D" + "U000", refuse, tag = "taihoro";
    static final Instant SOLD = FillCheckTest.ny("09:35:47");

    @Test void theBotsExecutionsAndThePricesAroundThem() throws Exception {
        try (ServerSocket s = start(); Gateway g = new Gateway("127.0.0.1", s.getLocalPort(), 0)) {
            var e = g.executions();
            assertThat(e).containsExactly(new Fills.Execution("0001.2.01.01", 2, "EHGO", 777, false, 75, new java.math.BigDecimal("5.45"), SOLD));
            // This server version can't be asked for days, so IBKR's library refuses, and today's list is asked for: that must be said.
            assertThat(g.asked()).startsWith("today only, because the last 7 days were refused");
            assertThat(g.quotes(e.getFirst(), SOLD.minusSeconds(5), SOLD.plusSeconds(6)).ticks()).containsExactly(new Ticks.Quote(SOLD, 5.46, 5.46));
            assertThat(g.trades(e.getFirst(), SOLD.minusSeconds(5), SOLD.plusSeconds(6)).ticks()).containsExactly(new Ticks.Trade(SOLD, 5.06, 100), new Ticks.Trade(SOLD, 5.07, 0));   // the second one is unreported
        }
        assertThat(asked).extracting(f -> f[0]).containsOnly("71", "7", "96");
        assertThat(asked.stream().filter(f -> f[0].equals("71")).findFirst().orElseThrow()[2]).isEqualTo("20");
        assertThat(asked.stream().filter(f -> f[0].equals("7")).findFirst().orElseThrow()[3]).as("only what the bot's own connection ordered").isEqualTo("17");
        assertThat(String.join("|", asked.stream().filter(f -> f[0].equals("96")).findFirst().orElseThrow())).contains("|777|").contains("|20261228-14:35:42||1000|BID_ASK|0|0|");
    }

    @Test void somebodyElsesOrdersAreLeftOut() throws Exception {
        tag = "";
        try (ServerSocket s = start(); Gateway g = new Gateway("127.0.0.1", s.getLocalPort(), 0)) { assertThat(g.executions()).isEmpty(); }
    }

    @Test void neverOnALiveAccount() throws Exception {
        for (String a : List.of("U" + "000", "D" + "U000,U" + "000", "D" + "U000,D" + "U001")) {
            account = a;
            asked.clear();
            try (ServerSocket s = start()) { assertThatThrownBy(() -> new Gateway("127.0.0.1", s.getLocalPort(), 0)).hasMessageContaining("not exactly one paper account"); }
            assertThat(asked).extracting(f -> f[0]).containsOnly("71");
        }
    }

    @Test void noPermission() throws Exception {
        refuse = "Historical Market Data Service error message:No market data permissions";
        try (ServerSocket s = start(); Gateway g = new Gateway("127.0.0.1", s.getLocalPort(), 0)) {
            var e = g.executions().getFirst();
            assertThatThrownBy(() -> g.quotes(e, SOLD, SOLD.plusSeconds(1))).hasMessageContaining("IBKR says 162");
        }
    }

    @Test void theBrokersTimes() {
        assertThat(Gateway.time("20261228 09:35:47 US/Eastern")).isEqualTo(SOLD).isEqualTo(Gateway.time("20261228  09:35:47 America/New_York"));
        assertThatThrownBy(() -> Gateway.time("20261228 09:35:47")).hasMessageContaining("without a time zone");
    }

    ServerSocket start() throws IOException {
        ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            try (Socket s = server.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                DataOutputStream out = new DataOutputStream(s.getOutputStream());
                in.readNBytes(4);
                in.readNBytes(in.readInt());
                send(out, "176", "20261229 02:00:00 EST");
                while (true) {
                    String[] f = new String(in.readNBytes(in.readInt()), StandardCharsets.UTF_8).split("\0", -1);
                    asked.add(f);
                    switch (f[0]) {
                        case "71" -> { send(out, "9", "1", "1"); send(out, "15", "1", account); send(out, "4", "2", "-1", "2104", "Market data farm connection is OK:usfarm", ""); }
                        case "7" -> {
                            send(out, "11", f[2], "2", "777", "EHGO", "STK", "", "0", "", "", "SMART", "USD", "EHGO", "SCM", "0001.2.01.01", "20261228 09:35:47 US/Eastern", account, "NASDAQ", "SLD", "75", "5.45", "1", "17", "0", "75", "5.45", tag, "", "", "", "1");
                            send(out, "55", "1", f[2]);
                        }
                        case "96" -> {
                            if (refuse != null) send(out, "4", "2", f[1], "162", refuse, "");
                            else if (String.join("|", f).contains("BID_ASK")) send(out, "97", f[1], "2", "" + (SOLD.getEpochSecond() - 6), "0", "5.05", "5.06", "1", "1", "" + SOLD.getEpochSecond(), "0", "5.46", "5.46", "100", "100", "1");
                            else send(out, "98", f[1], "2", "" + SOLD.getEpochSecond(), "0", "5.06", "100", "NASDAQ", "", "" + SOLD.getEpochSecond(), "2", "5.07", "9", "NASDAQ", "I", "1");
                        }
                        default -> { }
                    }
                }
            } catch (IOException e) {
                // over
            }
        });
        t.setDaemon(true);
        t.start();
        return server;
    }

    static void send(DataOutputStream out, String... fields) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (String f : fields) { b.write(f.getBytes(StandardCharsets.UTF_8)); b.write(0); }
        out.writeInt(b.size());
        out.write(b.toByteArray());
        out.flush();
    }
}
