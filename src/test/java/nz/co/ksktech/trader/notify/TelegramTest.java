package nz.co.ksktech.trader.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import nz.co.ksktech.trader.TestSupport;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.engine.TradingEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

class TelegramTest {

    private WireMockServer server;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void sendsToTheConfiguredChat() throws Exception {
        server.stubFor(post("/botTOKEN/sendMessage").willReturn(okJson("{\"ok\":true}")));
        new TelegramClient(server.baseUrl(), "TOKEN").sendMessage(42L, "hello");
        server.verify(postRequestedFor(urlEqualTo("/botTOKEN/sendMessage"))
                .withRequestBody(equalToJson("{\"chat_id\":42,\"text\":\"hello\"}")));
    }

    @Test
    void notifierNeverThrowsWhenTelegramIsDown() {
        server.stubFor(post("/botTOKEN/sendMessage").willReturn(serverError()));
        new TelegramNotifier(new TelegramClient(server.baseUrl(), "TOKEN"), 42L).send("hello");
    }

    @Test
    void commandsFromOtherChatsAreIgnored(@TempDir Path dir) throws Exception {
        var cfg = TestSupport.config("trader.data-dir", dir.toString(), "trader.telegram.chat-id", "42");
        List<String> sent = new ArrayList<>();
        Notifier notifier = sent::add;
        SimulatedBroker broker = new SimulatedBroker();
        TradingEngine engine = new TradingEngine(cfg, broker, notifier, Clock.systemUTC());
        TelegramCommands commands = new TelegramCommands(Optional.empty(), cfg, engine, notifier);
        ObjectMapper json = new ObjectMapper();

        commands.handle(json.readTree("{\"chat\":{\"id\":999},\"text\":\"/pause\"}"));
        assertThat(engine.status()).doesNotContain("PAUSED");

        commands.handle(json.readTree("{\"chat\":{\"id\":42},\"text\":\"/pause\"}"));
        assertThat(engine.status()).contains("PAUSED");
        commands.handle(json.readTree("{\"chat\":{\"id\":42},\"text\":\"/resume\"}"));
        assertThat(engine.status()).doesNotContain("PAUSED");
    }

    @Test
    void loggedPathNeverContainsTheToken() {
        assertThat(TelegramClient.maskedPath("sendMessage")).isEqualTo("/bot***/sendMessage").doesNotContain("TOKEN");
    }

    @Test
    void accountNumbersAreMasked() {
        assertThat(nz.co.ksktech.trader.core.WireLog.maskAccount("DU1234567")).isEqualTo("***4567");
        assertThat(nz.co.ksktech.trader.core.WireLog.maskAccount(null)).isEqualTo("***");
    }
}
