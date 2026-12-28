package nz.co.ksktech.tigertrader;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * Pure: a short fingerprint of a strategy's rules, written on every trade so the scorecard only counts trades made
 * under the rules in force now. A test is only a test if the rules don't change half way through: change a setting
 * (delta, width, credit, exits...) and the count starts again.
 * <p>
 * The fingerprint covers the settings ({@code describeRules()}, which leaves out the travel pause) and
 * {@link #REVISION}. Bump REVISION by hand whenever the trading logic itself changes in a way the settings don't show.
 */
public final class RulesVersion {

    /** Bump when entry/exit logic changes (not settings). 2026-12-22: fills and exits on real bid/ask prices. */
    public static final String REVISION = "2026-12-24b option quotes checked (3 clean strikes that agree, prices moving), exact mid credit";

    private RulesVersion() {
    }

    /** "v" + 8 hex characters, e.g. {@code v3f9a0c12}. Order of the descriptions matters. */
    public static String of(List<String> ruleDescriptions) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(REVISION.getBytes(StandardCharsets.UTF_8));
            for (String d : ruleDescriptions) {
                md.update((byte) '\n');
                md.update(d.getBytes(StandardCharsets.UTF_8));
            }
            return "v" + HexFormat.of().formatHex(md.digest()).substring(0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The monthly strategy: every symbol's rules together. */
    public static String monthly(List<Rules> symbols) {
        return of(symbols.stream().map(Rules::describeRules).toList());
    }

    public static String sameDay(SameDayRules rules) {
        return of(List.of(rules.describeRules()));
    }
}
