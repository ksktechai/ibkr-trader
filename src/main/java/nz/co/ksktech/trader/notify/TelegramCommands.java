package nz.co.ksktech.trader.notify;

import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.engine.TradingEngine;
import org.jboss.logging.Logger;

import java.util.Optional;

/**
 * Reads commands from Telegram. Only the configured chat is obeyed, and only /status, /cash, /pause, /resume and
 * /compare (paper vs backtest for today, read-only) and /week (the week so far, read-only) exist:
 * there is deliberately no way to place an order from Telegram.
 */
@ApplicationScoped
public class TelegramCommands {

    private static final Logger LOG = Logger.getLogger(TelegramCommands.class);

    private final Optional<TelegramClient> client;
    private final Optional<Long> chatId;
    private final TradingEngine engine;
    private final Notifier notifier;
    private long offset;

    public TelegramCommands(Optional<TelegramClient> client, TraderConfig cfg, TradingEngine engine, Notifier notifier) {
        this.client = client;
        this.chatId = cfg.telegram().chatId();
        this.engine = engine;
        this.notifier = notifier;
    }

    @Scheduled(every = "${schedule.telegram-poll:15s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void poll() {
        if (client.isEmpty() || chatId.isEmpty()) return;
        try {
            JsonNode res = client.get().getUpdates(offset);
            for (JsonNode u : res.path("result")) {
                offset = Math.max(offset, u.path("update_id").asLong() + 1);
                try {
                    handle(u.path("message"));
                } catch (RuntimeException e) {
                    // A failing command must still get an answer, never silence.
                    LOG.warnf(e, "telegram command failed");
                    notifier.send("Command failed: " + e.getMessage());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LOG.warnf("telegram poll failed: %s", e.getMessage());
        }
    }

    void handle(JsonNode message) {
        long from = message.path("chat").path("id").asLong();
        if (from != chatId.orElseThrow()) {
            LOG.warnf("ignored telegram message from unknown chat %d", from);
            return;
        }
        String text = message.path("text").asText("").trim().toLowerCase();
        String command = text.split("[ @]")[0];
        LOG.infof(">>> telegram command %s", command.isEmpty() ? "(empty)" : command);
        switch (command) {
            case "/status" -> notifier.send(engine.status());
            case "/cash" -> notifier.send(engine.cash());
            case "/pause" -> engine.pause("paused from Telegram");
            case "/resume" -> engine.resume();
            case "/compare" -> engine.reconcileDay();   // read-only: market data and the journal, never orders
            case "/week" -> engine.weeklySummary();      // read-only: files only
            default -> notifier.send("Commands: /status /cash /pause /resume /compare /week");
        }
        LOG.infof("<<< telegram command %s done", command.isEmpty() ? "(empty)" : command);
    }
}
