package nz.co.ksktech.backup;

import jakarta.enterprise.context.ApplicationScoped;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/** Sends a line through the bots' Telegram chat. A failed message never stops a backup. */
@ApplicationScoped
public class Telegram {

    private static final Logger LOG = Logger.getLogger(Telegram.class);
    private final Settings cfg;

    public Telegram(Settings cfg) {
        this.cfg = cfg;
    }

    void send(String text) {
        LOG.info(text);
        String file = cfg.telegram().tokenFile().orElse("");
        String chat = cfg.telegram().chatId().orElse("");
        if (file.isBlank() || chat.isBlank()) return;
        try {
            String token = Files.readString(Path.of(file)).trim();
            Http.send("Telegram", HttpRequest.newBuilder(URI.create(cfg.telegram().url() + "/bot" + token + "/sendMessage"))
                    .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(Http.form(Map.of("chat_id", chat, "text", text)))));
        } catch (IOException | IllegalArgumentException e) {
            LOG.warn("the Telegram message could not be sent" + (e instanceof Http.Refused r ? ": HTTP " + r.status : ""));
        }
    }
}
