package nz.co.ksktech.trader.broker;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The broker's executions, each trade once. IBKR sends a correction as one more execution: the same id with a higher
 * number after its last dot. Whoever adds up executions must start here, or two parts of the bot count the same trades
 * differently. Pure.
 */
public final class Executions {

    private Executions() {
    }

    /** The records don't fit together. They prove nothing until they do. */
    public static final class Contradiction extends IllegalStateException {
        public Contradiction(String what) {
            super("IBKR's records contradict themselves: " + what);
        }
    }

    /** The latest version of every trade, in the order of their first appearance. */
    public static List<Fill> current(List<Fill> fills) {
        Map<String, Fill> latest = new LinkedHashMap<>();
        for (Fill f : fills) {
            Fill known = latest.get(root(f.id()));
            if (known == null) {
                latest.put(root(f.id()), f);
                continue;
            }
            if (!known.orderId().equals(f.orderId()) || !known.symbol().equals(f.symbol()) || known.buy() != f.buy() || known.permId() != f.permId()) {
                throw new Contradiction("trade " + f.id() + " belongs to two orders");
            }
            int newer = version(f.id()).compareTo(version(known.id()));
            if (newer > 0) latest.put(root(f.id()), f);
            else if (newer == 0 && (known.quantity() != f.quantity() || known.price().compareTo(f.price()) != 0
                    || !Objects.equals(known.time(), f.time()))) {
                throw new Contradiction("trade " + f.id() + " came in two versions");
            }
        }
        return new ArrayList<>(latest.values());
    }

    private static String root(String id) {
        int dot = id.lastIndexOf('.');
        return dot < 0 ? id : id.substring(0, dot);
    }

    private static BigInteger version(String id) {
        int dot = id.lastIndexOf('.');
        String v = dot < 0 ? "0" : id.substring(dot + 1);
        if (!v.matches("\\d+")) throw new Contradiction("trade " + id + " has no readable version");
        return new BigInteger(v);
    }
}
