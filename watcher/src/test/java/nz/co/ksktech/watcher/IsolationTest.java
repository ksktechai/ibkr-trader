package nz.co.ksktech.watcher;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** It can only read and tell: no trading, no control over a bot, no way in. */
class IsolationTest {
    static final Path SRC = Path.of("src/main/java/nz/co/ksktech/watcher");
    @TempDir Path dir;

    static Map<String, String> sources() throws Exception {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.list(SRC)) { for (Path p : s.toList()) out.put(p.getFileName().toString(), Files.readString(p)); }
        return out;
    }

    @Test void noOtherLibraryAndNoWayToTradeOrControl() throws Exception {
        String pom = Files.readString(Path.of("pom.xml"));
        assertThat(pom.split("<dependency>")).hasSize(3);
        assertThat(pom.lines().filter(l -> l.contains("<dependency>"))).allMatch(l -> l.contains("<scope>test</scope>"));
        for (var e : sources().entrySet()) {
            assertThat(e.getValue()).as(e.getKey()).doesNotContainIgnoringCase("getUpdates").doesNotContainIgnoringCase("webhook").doesNotContain("docker.sock", "ProcessBuilder", "Runtime.get", "placeOrder", "place_order",
                    "ib-gateway", "tigerbrokers", "com.ib.", "ServerSocket", "HttpServer", "telegram_token.txt\"".replace("telegram", "/telegram"));
            if (!e.getKey().equals("Web.java")) assertThat(e.getValue()).as(e.getKey()).doesNotContain("java.net.http");
            if (!e.getKey().equals("Own.java")) assertThat(e.getValue()).as(e.getKey()).doesNotContain("Files.write", "Files.move", "Files.delete", "Files.create", "newOutputStream", "FileWriter", "toFile().delete");
        }
    }

    @Test void theSettingsKeepItApart() throws Exception {
        String c = Files.readString(Path.of("docker-compose.yml"));
        assertThat(c.lines().filter(l -> l.contains(":/source/"))).hasSize(4).allMatch(l -> l.endsWith(":ro"));
        assertThat(c).contains("name: taihoro-watcher", "read_only: true", "cap_drop: [\"ALL\"]", "no-new-privileges", "WATCHER_MESSAGES: \"no\"", "./control:/control:ro")
                .doesNotContain("secrets/", "docker.sock", "ports:", "cap_add", "networks:", "privileged", "backup-data");      // the backup's storage holds Google's key
        assertThat(c.lines().filter(l -> l.contains("external: true"))).hasSize(4);
        String m = Files.readString(Path.of("docker-compose.messages.yml"));
        assertThat(m.lines().filter(l -> l.contains("secrets/"))).hasSize(2).allMatch(l -> l.contains("secrets/watcher_") && l.contains("read_only: true"));
    }

    @Test void aLookChangesNoFileOfAnyBot() throws Exception {
        Instant now = Bots.ny("2026-12-29", "11:00");
        Bots b = new Bots(dir.resolve("bots")).wellAt(now);
        b.write("tiger/HALT", "x");
        Map<String, String> before = tree(dir.resolve("bots"));
        Watcher w = new Watcher(b.checks()::all, dir.resolve("quiet.csv"), new Own(dir.resolve("own")), null, null, java.time.ZoneOffset.UTC, x -> { });
        for (int i = 0; i < 500; i++) w.round(now.plusSeconds(60L * i));
        assertThat(tree(dir.resolve("bots"))).isEqualTo(before);
    }

    private static Map<String, String> tree(Path root) throws Exception {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.walk(root)) { for (Path p : s.toList()) out.put(p.toString(), Files.getLastModifiedTime(p) + (Files.isDirectory(p) ? "" : Files.readString(p))); }
        return out;
    }

    @Test void whatItSaysToTheWorld() throws Exception {
        List<String> asked = new ArrayList<>();
        int[] code = {200};
        String[] body = {"{\"ok\":true}"};
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", x -> {
            asked.add(x.getRequestMethod() + " " + x.getRequestURI() + " " + new String(x.getRequestBody().readAllBytes()));
            byte[] a = body[0].getBytes();
            x.sendResponseHeaders(code[0], a.length);
            x.getResponseBody().write(a);
            x.close();
        });
        s.start();
        try {
            String base = "http://127.0.0.1:" + s.getAddress().getPort();
            Web web = new Web();
            Path key = Files.writeString(dir.resolve("key"), "KEY\n");
            var telegram = web.telegram(base, key, "7");
            assertThat(telegram.send("a & b")).isEqualTo(Outbox.Answer.SENT);
            assertThat(web.health(URI.create(base + "/q/health"))).isEqualTo(200);
            code[0] = 503;
            assertThat(web.health(URI.create(base + "/q/health"))).isEqualTo(503);
            assertThat(asked).containsExactly("POST /botKEY/sendMessage chat_id=7&text=a+%26+b", "GET /q/health ", "GET /q/health ");
            assertThat(telegram.send("x")).isEqualTo(Outbox.Answer.TRY_AGAIN);
            code[0] = 429;
            assertThat(telegram.send("x")).isEqualTo(Outbox.Answer.TRY_AGAIN);
            code[0] = 403;                                                          // the owner has blocked the bot: Healthchecks.io must say it
            assertThat(telegram.send("x")).isEqualTo(Outbox.Answer.TRY_AGAIN);
            code[0] = 401;
            assertThat(telegram.send("x")).isEqualTo(Outbox.Answer.TRY_AGAIN);
            code[0] = 400;
            assertThat(telegram.send("x")).isEqualTo(Outbox.Answer.REFUSED);
            body[0] = "{\"description\":\"Bad Request: chat not found\"}";
            assertThat(telegram.send("x")).isEqualTo(Outbox.Answer.TRY_AGAIN);     // wrong settings, not a wrong text
            code[0] = 200; body[0] = "<html>a hotel's sign-in page</html>";
            assertThat(telegram.send("x")).isEqualTo(Outbox.Answer.TRY_AGAIN);
            assertThatThrownBy(() -> web.health(URI.create(base + "/pause"))).hasMessage("only the health page");
            s.stop(0);
            assertThat(telegram.send("x")).isEqualTo(Outbox.Answer.TRY_AGAIN);
            assertThat(web.health(URI.create(base + "/q/health"))).isZero();
        } finally {
            s.stop(0);
        }
        Path address = Files.writeString(dir.resolve("address"), "https://example.com/x");
        assertThatThrownBy(() -> new Web().here(address)).hasMessageNotContaining("example");
        assertThat(("https://hc-ping.com/" + "0".repeat(8) + "-0000-0000-0000-" + "0".repeat(12)).matches(Web.CHECK)).isTrue();
    }
}
