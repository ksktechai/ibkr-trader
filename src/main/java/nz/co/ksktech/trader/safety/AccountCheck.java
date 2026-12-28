package nz.co.ksktech.trader.safety;

import nz.co.ksktech.trader.config.TraderConfig;

import java.util.List;
import java.util.Optional;

/**
 * Decides which IBKR account the bot may trade, from the accounts the gateway reports, before any order is sent.
 * The port number alone doesn't prove which account is behind a gateway, so the account ID must agree too:
 * IBKR paper account IDs start with "D" (e.g. DU1234567), live ones don't. Fails closed: no account, several
 * accounts without an allow-list, or a mismatch means no orders. Pure: no I/O.
 */
public final class AccountCheck {

    public record Result(String account, String problem) {

        public boolean ok() {
            return problem == null;
        }
    }

    private AccountCheck() {
    }

    public static Result check(TraderConfig.Mode mode, List<String> reported, Optional<List<String>> allowed) {
        List<String> accounts = reported.stream().map(String::trim).filter(a -> !a.isEmpty()).distinct().toList();
        if (accounts.isEmpty()) return fail("IBKR reported no account yet");
        List<String> candidates = allowed.filter(l -> !l.isEmpty())
                .map(l -> accounts.stream().filter(l::contains).toList())
                .orElse(accounts);
        if (candidates.isEmpty()) {
            return fail("none of IBKR's accounts is in trader.gateway.allowed-accounts (IBKR reports " + masked(accounts) + ")");
        }
        if (candidates.size() > 1) {
            return fail("IBKR reports several accounts " + masked(candidates)
                    + "; name the one to trade in trader.gateway.allowed-accounts");
        }
        String account = candidates.getFirst();
        boolean paperId = account.startsWith("D");
        return switch (mode) {
            case PAPER -> paperId ? new Result(account, null)
                    : fail("mode PAPER but account " + mask(account) + " is a live account ID");
            case LIVE -> {
                if (paperId) yield fail("mode LIVE but account " + mask(account) + " is a paper account ID");
                if (allowed.filter(l -> !l.isEmpty()).isEmpty()) {
                    yield fail("mode LIVE needs the live account ID in trader.gateway.allowed-accounts");
                }
                yield new Result(account, null);
            }
        };
    }

    private static Result fail(String why) {
        return new Result(null, why);
    }

    /** Keeps the first two and last two characters: enough to recognise, not enough to leak. */
    static String mask(String account) {
        return account.length() <= 4 ? "****" : account.substring(0, 2) + "***" + account.substring(account.length() - 2);
    }

    private static String masked(List<String> accounts) {
        return accounts.stream().map(AccountCheck::mask).toList().toString();
    }
}
