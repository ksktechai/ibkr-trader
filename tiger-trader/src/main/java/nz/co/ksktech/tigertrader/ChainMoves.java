package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure: did any option price change between two looks at the same chain? In an open market the options of SPY, QQQ and
 * IWM move all the time, so a chain where nothing at all changed is frozen (as Tiger's greeks turned out to be). Prices
 * that agree with each other prove nothing: a frozen chain agrees with itself perfectly.
 *
 * <p>This can't see a chain that moves but runs late. That needs Tiger's quote times, see docs/TIGER-TRADER.md.
 */
public final class ChainMoves {

    /** Wait between the two looks before a new spread. */
    public static final long WAIT_MILLIS = 30_000;

    private ChainMoves() {
    }

    private record Key(LocalDate expiry, String right, BigDecimal strike) {
        static Key of(OptionQuote q) {
            return new Key(q.expiry(), q.right(), q.strike().stripTrailingZeros());
        }
    }

    public static boolean moved(List<OptionQuote> before, List<OptionQuote> after) {
        Map<Key, OptionQuote> old = new HashMap<>();
        for (OptionQuote q : before) if (q.strike() != null && q.hasMarket()) old.put(Key.of(q), q);
        for (OptionQuote q : after) {
            if (q.strike() == null || !q.hasMarket()) continue;
            OptionQuote o = old.get(Key.of(q));
            if (o != null && !(o.bid().equals(q.bid()) && o.ask().equals(q.ask()))) return true;
        }
        return false;
    }
}
