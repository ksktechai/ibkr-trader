package nz.co.ksktech.trader.notify;

import org.jboss.logging.Logger;

/** Sends to one Telegram chat; falls back to the log if Telegram fails. */
public final class TelegramNotifier implements Notifier {

    private static final Logger LOG = Logger.getLogger(TelegramNotifier.class);

    private final TelegramClient client;
    private final long chatId;

    public TelegramNotifier(TelegramClient client, long chatId) {
        this.client = client;
        this.chatId = chatId;
    }

    @Override
    public void send(String text) {
        Notifier.logMessage(text);
        try {
            client.sendMessage(chatId, text);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warnf("telegram interrupted, message: %s", text);
        } catch (Exception e) {
            LOG.warnf("telegram failed (%s), message: %s", e.getMessage(), text);
        }
    }
}
