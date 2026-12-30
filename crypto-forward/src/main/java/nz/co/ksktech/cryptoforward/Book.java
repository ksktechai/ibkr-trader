package nz.co.ksktech.cryptoforward;

import nz.co.ksktech.crypto.Registered;

import java.time.LocalDate;

/** One simulated account: a market, a cost model and a share. It changes only through events of the journal. */
public final class Book {

    public final Settings.Venue venue;
    public final Settings.Model model;
    public final double share;
    public final String id;

    double cash = Registered.CAPITAL;
    final double[] held = new double[Settings.COINS.size()];
    final LocalDate[] boughtOn = new LocalDate[held.length];
    final Event[] bought = new Event[held.length];
    /** Orders that have neither a fill nor a miss. */
    final Event[] waiting = new Event[held.length];
    /** The last sale: when its money came, and how much there was without it. */
    Event sale;
    double cashBeforeSale;

    Book(Settings.Venue venue, Settings.Model model, double share) {
        this.venue = venue;
        this.model = model;
        this.share = share;
        this.id = venue + "." + model + "." + Settings.shareName(share);
    }

    void apply(Event e) {
        int c = e.coin();
        switch (e.type()) {
            case "DECISION" -> { if (e.yes("order")) waiting[c] = e; }
            case "MISS" -> waiting[c] = null;
            case "FILL" -> {
                waiting[c] = null;
                if (e.text("side").equals("SELL")) { sale = e; cashBeforeSale = cash; }
                cash = e.number("cash");
                if (e.text("side").equals("BUY")) { held[c] = e.number("coins"); boughtOn[c] = e.day(); bought[c] = e; }
                else { held[c] = 0; boughtOn[c] = null; bought[c] = null; }
            }
            default -> { }
        }
    }

    /** The order of that very day. After a stop in the middle of the night the next day's orders may already be there. */
    Event order(int coin, LocalDate day) { return waiting[coin] != null && waiting[coin].day().equals(day) ? waiting[coin] : null; }

    boolean saleWaiting() {
        for (Event w : waiting) if (w != null && w.text("action").equals("SELL")) return true;
        return false;
    }
}
