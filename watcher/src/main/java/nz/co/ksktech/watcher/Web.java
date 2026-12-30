package nz.co.ksktech.watcher;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** The only three places the watcher ever talks to. It asks the bot for its health page, and it never reads a message from Telegram. No error text is passed on: it could hold a key. */
final class Web {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();

    /** 200: well. 503: not connected to IBKR. 0: no answer. */
    int health(URI page) {
        if (!page.getPath().equals("/q/health")) throw new IllegalArgumentException("only the health page");
        try {
            return http.send(HttpRequest.newBuilder(page).timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException e) {
            return 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        }
    }

    Outbox.Sender telegram(Path keyFile, String chat) {
        return telegram("https://api.telegram.org", keyFile, chat);
    }

    Outbox.Sender telegram(String base, Path keyFile, String chat) {
        return text -> {
            try {
                String body = "chat_id=" + URLEncoder.encode(chat, StandardCharsets.UTF_8) + "&text=" + URLEncoder.encode(text, StandardCharsets.UTF_8);
                HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/bot" + Files.readString(keyFile).trim() + "/sendMessage"))
                        .header("Content-Type", "application/x-www-form-urlencoded").timeout(Duration.ofSeconds(15)).POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200 && r.body().contains("\"ok\":true")) return Outbox.Answer.SENT;
                return r.statusCode() == 400 && !r.body().contains("chat not found") ? Outbox.Answer.REFUSED : Outbox.Answer.TRY_AGAIN;   // 400: this text will never go
            } catch (IOException | IllegalArgumentException e) {
                return Outbox.Answer.TRY_AGAIN;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Outbox.Answer.TRY_AGAIN;
            }
        };
    }

    static final String CHECK = "https://hc-ping\\.com/[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";

    /** An empty "I'm here" to the watcher's own check at Healthchecks.io. If it doesn't arrive, that is exactly what the check is for. */
    Runnable here(Path addressFile) throws IOException {
        String address = Files.readString(addressFile).strip();
        if (!address.matches(CHECK)) throw new IllegalStateException("the file with the check's address must hold the address and nothing else");
        return () -> {
            try {
                http.send(HttpRequest.newBuilder(URI.create(address)).timeout(Duration.ofSeconds(15)).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
            } catch (IOException e) {
                // Healthchecks.io will notice
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
    }
}
