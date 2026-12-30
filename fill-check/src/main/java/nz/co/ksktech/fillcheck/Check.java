package nz.co.ksktech.fillcheck;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * What the market's own records say about one paper fill. Two things are kept apart: what was <b>seen</b> (quotes and trades near that second), and what that means for the
 * <b>execution</b>. Nothing here proves that a real order would have been filled: a fitting trade can come after the paper fill, and nobody can tell that a buyer was waiting at that instant. The same rules for purchases and sales, stops and targets, winners and losers.
 */
final class Check {

    enum Label {
        SUPPORTED("consistent with nearby market activity"), UNVERIFIED("EXECUTION UNVERIFIED"), HALT("HALT OVERLAP / EXECUTION UNVERIFIED"), NOT_CHECKED("NOT CHECKED");
        final String text;
        Label(String text) { this.text = text; }
    }

    record Finding(Label label, String seen, String why) { }

    /** The broker's time is a whole second, and reports can be a second apart. */
    static final int AROUND = 1;

    private Check() { }

    /** One fill alone. In a report {@link Shares} looks at all fills together first. */
    static Finding of(Fills.Part p, List<Halts.Halt> halts, Ticks.All<Ticks.Quote> quotes, Ticks.All<Ticks.Trade> trades) {
        return of(p, halts, quotes, trades, trades == null ? null : Shares.of(Map.of(p, trades)).get(p));
    }

    /** @param halts null: the list isn't there. @param quotes, trades null: the records aren't there. @param shares whether enough really traded for this fill and those it shares trades with */
    static Finding of(Fills.Part p, List<Halts.Halt> halts, Ticks.All<Ticks.Quote> quotes, Ticks.All<Ticks.Trade> trades, Shares.Answer shares) {
        Instant t = p.first().at();
        double price = p.first().price().doubleValue();
        boolean buy = p.first().buy(), records = quotes != null && trades != null && quotes.complete() && trades.complete() && !quotes.ticks().isEmpty() && shares != null;
        String seen = "no records of quotes and trades";
        boolean quoted = false, normal = false;
        if (records) {
            Predicate<Ticks.Quote> fits = q -> Shares.near(q.at(), t) && (buy ? q.ask() > 0 && q.ask() <= price + 1e-9 : q.bid() >= price - 1e-9);
            long all = quotes.ticks().stream().filter(fits).count(), good = quotes.ticks().stream().filter(fits).filter(Ticks.Quote::normal).count();
            quoted = all > 0;
            normal = good > 0;
            seen = (buy ? "sellers at this price or lower: " : "buyers at this price or higher: ") + (good > 0 ? good + " quotes" : quoted ? "only in " + all + " locked or crossed quotes" : "none")
                    + "; really traded there: " + shares.traded() + " shares" + (shares.with() > 1 ? ", shared with " + (shares.with() - 1) + " other fill" + (shares.with() > 2 ? "s" : "") : "");
        }
        if (halts != null) for (Halts.Halt h : halts) if (h.symbol().equals(p.first().symbol()) && h.covers(t)) {
            return new Finding(Label.HALT, seen, "trading was halted (" + h.reason() + ") from " + Report.time(h.from(), true) + (h.until() == null ? ", no end told" : " to " + Report.time(h.until(), false))
                    + (h.onlyTheSameSecond(t) ? "; the fill is in the same second, and what came first isn't known" : ""));
        }
        if (halts == null) return new Finding(Label.NOT_CHECKED, seen, "the list of trading halts isn't there");
        if (!records) return new Finding(Label.NOT_CHECKED, seen, "the records of that moment aren't there or aren't whole");
        if (!normal) return new Finding(Label.UNVERIFIED, seen, quoted ? "only locked or crossed quotes fit, nobody can count on those" : "no quote fits the price");
        if (!shares.enough()) return new Finding(Label.UNVERIFIED, seen, "fewer shares really traded at this price than the paper account got (" + shares.wanted() + (shares.with() > 1 ? " in " + shares.with() + " fills that point at the same trades" : "") + ")");
        return new Finding(Label.SUPPORTED, seen, "");
    }
}
