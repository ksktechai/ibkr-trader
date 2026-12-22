package nz.co.ksktech.trader.notify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import nz.co.ksktech.trader.core.WireLog;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * Minimal Telegram Bot API client. Every request and response is wire-logged with the token masked:
 * the token sits in the URL path, so the URL itself is never logged.
 */
public final class TelegramClient {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String base;

    public TelegramClient(String apiBaseUrl, String token) {
        this.base = apiBaseUrl + "/bot" + token;
    }

    /** What the log shows instead of the real path. */
    static String maskedPath(String method) {
        return "/bot***/" + method;
    }

    public void sendMessage(long chatId, String text) throws IOException, InterruptedException {
        String body = json.writeValueAsString(Map.of("chat_id", chatId, "text", text));
        String id = WireLog.nextId("telegram");
        long start = System.nanoTime();
        WireLog.out(id, "POST " + maskedPath("sendMessage") + " " + body);
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/sendMessage"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            WireLog.failed(id, start, e.toString());
            throw e;
        }
        if (res.statusCode() != 200) {
            WireLog.failed(id, start, "HTTP " + res.statusCode() + " " + res.body());
            throw new IOException("telegram sendMessage HTTP " + res.statusCode());
        }
        WireLog.in(id, start, "HTTP 200 " + res.body());
    }

    /**
     * Polls for new updates after {@code offset}. Empty polls (every 15 s) log at DEBUG to keep the log readable;
     * polls that bring messages log at INFO with the full response.
     */
    public JsonNode getUpdates(long offset) throws IOException, InterruptedException {
        String id = WireLog.nextId("telegram");
        long start = System.nanoTime();
        String path = maskedPath("getUpdates") + "?timeout=0&offset=" + offset;
        WireLog.outDebug(id, "GET " + path);
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/getUpdates?timeout=0&offset=" + offset))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();
        HttpResponse<String> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            WireLog.failed(id, start, "GET " + path + " " + e);
            throw e;
        }
        if (res.statusCode() != 200) {
            WireLog.failed(id, start, "GET " + path + " HTTP " + res.statusCode() + " " + res.body());
            throw new IOException("telegram getUpdates HTTP " + res.statusCode());
        }
        JsonNode node = json.readTree(res.body());
        if (node.path("result").isEmpty()) {
            WireLog.inDebug(id, start, "HTTP 200 no new messages");
        } else {
            WireLog.out(id, "GET " + path);
            WireLog.in(id, start, "HTTP 200 " + res.body());
        }
        return node;
    }
}
