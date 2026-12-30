package nz.co.ksktech.trader.history;

import nz.co.ksktech.trader.backtest.LaterFills;
import nz.co.ksktech.trader.backtest.SimTrade;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.HalfDays;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.journal.JournalEvent;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * The same small-cap orders, filled only with prices from after the order. The replay (SmallCapReplay) sends an order at 09:32:15 and lets it fill in the minute that
 * began at 09:32:00, also at that minute's opening price, which was gone by then (independent review, 29 December 2026). Its series stays as it is; this is a second one
 * beside it, with a name of its own. Report only.
 *
 * <p>Minute prices don't say when within a minute a price was there. So only whole minutes count: from the first one that begins after the order to the last one that ends
 * before the order expires. The two pieces left out are counted where they touched the limit: there the order may have been filled, and nobody can tell from these prices.
 * The rules are in {@link LaterFills}.
 */
public final class AfterOrder {

    /** @param before the old series' result; null if it had no fill */
    record Sent(LocalDate day, BracketOrder order, Instant at, BigDecimal before) { }

    record Result(Sent sent, LaterFills.Outcome outcome, SimTrade trade, boolean leftOutTouched, boolean pause) { }

    private AfterOrder() {
    }

    static Result check(Sent s, List<Candle> bars, LaterFills fills, Duration waits) {
        LaterFills.Result r = fills.play(s.order(), s.day(), bars, s.at(), s.at().plus(waits), HalfDays.close(s.day()));
        return new Result(s, r.outcome(), r.trade(), r.edgeTouched(), r.pause());
    }

    /** The orders of the virtual trades. A stock first seen after second 15 of its minute was checked then, not earlier. */
    static List<Sent> virtual(List<VirtualLog.Row> rows, ZoneId zone) {
        List<Sent> out = new ArrayList<>();
        for (VirtualLog.Row r : rows) {
            if (r.signalAt() == null) continue;
            LocalTime at = r.signalAt().withSecond(15);
            if (r.firstSeen().isAfter(at) && r.firstSeen().truncatedTo(ChronoUnit.MINUTES).equals(r.signalAt().truncatedTo(ChronoUnit.MINUTES))) at = r.firstSeen();
            out.add(new Sent(r.day(), order(r.symbol(), r.quantity(), r.limit(), r.stop(), r.target()), r.day().atTime(at).atZone(zone).toInstant(), r.pnl()));
        }
        return out;
    }

    /** The orders the paper bot really sent, at the second they were sent. {@code before}: what the paper account made of them. */
    static List<Sent> paper(List<JournalEvent> journal, ZoneId zone) {
        List<Sent> out = new ArrayList<>();
        for (List<JournalEvent> o : WorseFills.orders(journal)) {
            JournalEvent s = o.getFirst();
            long bought = o.stream().filter(e -> e.type() == JournalEvent.Type.ENTRY_FILLED && e.quantity() != null).mapToLong(JournalEvent::quantity).sum();
            boolean open = bought == 0 ? o.stream().noneMatch(e -> e.type() == JournalEvent.Type.ENTRY_EXPIRED) : WorseFills.closed(o, s.symbol(), bought) == null;
            if (open) continue;                                             // refused, not over, or its result isn't known
            // Compared share for share: with as many shares as the paper account got.
            out.add(new Sent(s.time().atZone(zone).toLocalDate(), order(s.symbol(), bought == 0 ? s.quantity() : bought, s.price(), s.stop(), s.target()), s.time(),
                    bought == 0 ? null : WorseFills.closed(o, s.symbol(), bought).result(0)));
        }
        return out;
    }

    private static BracketOrder order(String symbol, long q, BigDecimal limit, BigDecimal stop, BigDecimal target) {
        return new BracketOrder(new Instrument(symbol, "SMART", "NASDAQ", "USD"), q, limit, stop, target);
    }

    public static String report(List<VirtualLog.Row> virtual, List<JournalEvent> journal, BarHistory bars, LaterFills fills, Duration waits, ZoneId zone) {
        return "Small caps with prices after the order only (report only, a second series; the old one stays as it is, USD):\n"
                + line("Virtual trades", "the old replay", virtual(virtual, zone), bars, fills, waits)
                + line("Orders really sent", "the paper account", paper(journal, zone), bars, fills, waits)
                + "  The old replay could use a price from up to 45 seconds before the order. Neither series proves what a real order would have got.";
    }

    private static String line(String name, String old, List<Sent> sent, BarHistory bars, LaterFills fills, Duration waits) {
        List<Result> all = sent.stream().map(s -> check(s, bars.load(s.day(), s.order().instrument().symbol()), fills, waits)).toList();
        long none = all.stream().filter(x -> x.outcome() == LaterFills.Outcome.NO_PRICES).count(), part = all.stream().filter(x -> x.outcome() == LaterFills.Outcome.INCOMPLETE).count();
        List<Result> r = all.stream().filter(x -> x.outcome() == LaterFills.Outcome.FILLED || x.outcome() == LaterFills.Outcome.NOT_FILLED).toList();     // both sides from the same orders
        BigDecimal before = r.stream().filter(x -> x.sent().before() != null).map(x -> x.sent().before()).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal after = r.stream().filter(x -> x.trade() != null).map(x -> x.trade().pnl()).reduce(BigDecimal.ZERO, BigDecimal::add);
        return "%s: %d orders with saved prices%s%s%n  %s: %d filled, %s%n  after the order only: %d filled, %s%n  left-out part of a minute touched the limit: %d of %d (there a fill can't be told)%n  5 minutes or more without a trade while waiting or holding: %d (perhaps a halt)%n"
                .formatted(name, r.size(), none == 0 ? "" : ", " + none + " without", part == 0 ? "" : ", " + part + " with incomplete prices, in neither line", old, r.stream().filter(x -> x.sent().before() != null).count(),
                        VirtualLog.money(before), r.stream().filter(x -> x.trade() != null).count(), VirtualLog.money(after), r.stream().filter(Result::leftOutTouched).count(), r.size(), r.stream().filter(Result::pause).count());
    }
}
