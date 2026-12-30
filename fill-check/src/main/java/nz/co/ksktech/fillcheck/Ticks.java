package nz.co.ksktech.fillcheck;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Every quote or trade of a few seconds, page by page. IBKR gives whole seconds, at most about 1,000 rows at once, and always finishes the last second. As in ehgo-look, where it met the real gateway. */
final class Ticks {

    record Quote(Instant at, double bid, double ask) implements Tick {
        /** Buyer below seller, both there. A locked or crossed quote is no price anybody can count on. */
        boolean normal() { return bid > 0 && ask > 0 && bid < ask; }
    }

    record Trade(Instant at, double price, double shares) implements Tick { }

    interface Tick { Instant at(); }

    interface Source<T extends Tick> { List<T> page(Instant from) throws Exception; }

    /** @param complete false: the pages ended before the end of the stretch without IBKR saying so */
    record All<T extends Tick>(List<T> ticks, boolean complete) { }

    static final int PAGE = 1000, MOST_PAGES = 20;

    private Ticks() { }

    static <T extends Tick> All<T> fetch(Source<T> source, Instant from, Instant until) throws Exception {
        List<T> out = new ArrayList<>();
        Instant next = from;
        for (int pages = 1; pages <= MOST_PAGES; pages++) {
            List<T> page = source.page(next);
            Instant last = null;
            for (T t : page) {
                if (last != null && t.at().isBefore(last)) throw new IllegalStateException("ticks out of order");
                last = t.at();
                if (!t.at().isBefore(next) && t.at().isBefore(until)) out.add(t);              // IBKR begins a second early
            }
            if (page.isEmpty() || !last.isBefore(until)) return new All<>(List.copyOf(out), true);
            if (last.isBefore(next)) return new All<>(List.copyOf(out), false);
            next = last.plusSeconds(1);
            if (!next.isBefore(until)) return new All<>(List.copyOf(out), true);
        }
        return new All<>(List.copyOf(out), false);
    }
}
