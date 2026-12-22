package nz.co.ksktech.tigertrader;

/**
 * Pure: what an open put credit spread costs to buy back right now.
 * <p>
 * The real cost is what the two closing orders would get at today's quotes: buy the short put at its ask, sell the
 * long put at its bid (zero if it has no bid). That is what take profit and stop loss are judged on, because a mid
 * price is a price nobody has to trade at. When a quote is too wide to trust (a few seconds of a thin market can
 * make the real cost jump), the mid price is used for that check and the note says so.
 *
 * @param value what the exit rules use
 * @param mid   the mid-price value, for comparison in the logs
 * @param real  true when {@code value} is the real (bid/ask) cost
 */
public record CloseCost(double value, double mid, boolean real) {


    /**
     * @param s short put quote; must have an ask
     * @param l long put quote; may have no bid late in its life
     */
    public static CloseCost of(OptionQuote s, OptionQuote l, double maxLegSpread) {
        double sMid = s.hasMarket() ? s.mid() : Prices.round(s.ask() / 2);
        double lMid = l.hasMarket() ? l.mid() : 0;
        double mid = Prices.round(sMid - lMid);
        double lBid = l.bid() != null && l.bid() > 0 ? l.bid() : 0;
        double real = Prices.round(s.ask() - lBid);
        boolean trusted = s.hasMarket() && s.width() <= maxLegSpread + 1e-9
                && (!l.hasMarket() || l.width() <= maxLegSpread + 1e-9);
        return trusted ? new CloseCost(real, mid, true) : new CloseCost(mid, mid, false);
    }

    /** Short text for logs: "1.31 (mid 1.25)" or "1.25 (mid; quotes too wide)". */
    public String describe() {
        return real ? String.format("%.2f (mid %.2f)", value, mid) : String.format("%.2f (mid; quotes too wide)", value);
    }

    /** What selling the spread would really get now: short bid minus long ask (for logging at entry). */
    public static double realCredit(OptionQuote s, OptionQuote l) {
        return Prices.round(s.bid() - l.ask());
    }
}
