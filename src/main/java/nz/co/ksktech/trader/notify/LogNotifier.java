package nz.co.ksktech.trader.notify;


/** Used when no Telegram token is configured. */
public final class LogNotifier implements Notifier {


    @Override
    public void send(String text) {
        Notifier.logMessage(text);
    }
}
