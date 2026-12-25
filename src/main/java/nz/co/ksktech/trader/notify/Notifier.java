package nz.co.ksktech.trader.notify;

/** Where the bot reports fills, errors and summaries. Must never throw: a failed message cannot stop trading logic. */
public interface Notifier {

    /**
     * Every message the bot sends, also written to the log on one line under the "taihoro.bot" category,
     * so it can be followed with: docker compose logs -f ibkr-trader | grep taihoro.bot
     */
    org.jboss.logging.Logger MESSAGES = org.jboss.logging.Logger.getLogger("taihoro.bot");

    static void logMessage(String text) {
        MESSAGES.info(text.replace("\n", " / "));
    }

    void send(String text);
}
