package nz.co.ksktech.tigertrader;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure: the bot only trades a Tiger <b>paper</b> account. Two independent checks, both must pass:
 * the configured account ID has 17 digits (Tiger paper IDs do; Prime IDs have 5-10 digits, Global ones start with
 * U), and Tiger's own account list returns that account with {@code "accountType":"PAPER"}. Fails closed.
 */
public final class PaperCheck {

    private PaperCheck() {
    }

    /** Empty when it is a paper account; otherwise why not. The account itself is never put in the message. */
    public static Optional<String> problem(String account, String accountsJson) {
        if (account == null || account.isBlank()) return Optional.of("no account in the Tiger config file");
        if (!account.matches("\\d{17}")) {
            return Optional.of("the configured account is not a Tiger paper account (paper IDs have 17 digits). "
                    + "Download the Demo Account config from Tiger's developer page");
        }
        if (accountsJson == null) return Optional.of("Tiger returned no account list");
        Matcher m = Pattern.compile("\\{[^{}]*\"account\"\\s*:\\s*\"?" + account + "\"?[^{}]*}").matcher(accountsJson);
        if (!m.find()) return Optional.of("the configured account is not in Tiger's account list");
        String entry = m.group();
        if (!entry.matches("(?s).*\"accountType\"\\s*:\\s*\"PAPER\".*")) {
            return Optional.of("Tiger does not list the configured account as PAPER");
        }
        return Optional.empty();
    }

    /** ***1234 style, for logs. */
    public static String mask(String account) {
        return account == null || account.length() < 4 ? "***" : "***" + account.substring(account.length() - 4);
    }
}
