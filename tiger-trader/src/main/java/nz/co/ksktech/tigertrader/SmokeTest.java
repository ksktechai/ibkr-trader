package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Proves orders work on the Tiger paper account without trading: <b>only outside US market hours</b> (Tiger doesn't
 * match US options then), it places a 1-lot buy of the long put at 0.05 and a vertical spread asking an impossible
 * credit, reads their status, cancels both and checks nothing is held. Paper account only.
 */
public final class SmokeTest {

    private final TigerApi api;
    private final Rules rules;
    private final Consumer<String> out;
    private final ZoneId zone;
    private final List<String> lines = new ArrayList<>();

    public SmokeTest(TigerApi api, Rules rules, Consumer<String> out, ZoneId zone) {
        this.api = api;
        this.rules = rules;
        this.out = out;
        this.zone = zone;
    }

    /** Outside 09:25-16:05 New York on weekdays, or any time at the weekend. */
    static boolean outsideMarketHours(ZonedDateTime now, ZoneId zone) {
        ZonedDateTime ny = now.withZoneSameInstant(zone);
        if (ny.getDayOfWeek() == DayOfWeek.SATURDAY || ny.getDayOfWeek() == DayOfWeek.SUNDAY) return true;
        LocalTime t = ny.toLocalTime();
        return t.isBefore(LocalTime.of(9, 25)) || t.isAfter(LocalTime.of(16, 5));
    }

    /** Returns true when the single-leg order round trip worked (the multi-leg part is informative only). */
    public boolean run(ZonedDateTime now) {
        if (!outsideMarketHours(now, zone)) {
            say("REFUSED: the smoke test only runs outside US market hours (before 09:25 or after 16:05 New York).");
            return false;
        }
        Optional<String> paper = PaperCheck.problem(api.account(), api.accountsJson());
        if (paper.isPresent()) {
            say("REFUSED: " + paper.get());
            return false;
        }
        say("paper account " + PaperCheck.mask(api.account()) + ": OK");
        LocalDate today = now.withZoneSameInstant(zone).toLocalDate();
        Broker.Spot spot = api.spot(rules.underlying());
        Optional<LocalDate> expiry = new SpreadPicker(rules).expiry(api.expirations(rules.underlying()), today);
        if (expiry.isEmpty()) {
            say("FAILED: no expiry " + rules.minDays() + "-" + rules.maxDays() + " days out");
            return false;
        }
        List<OptionQuote> puts = api.chain(rules.underlying(), expiry.get()).stream()
                .filter(q -> "PUT".equals(q.right()) && q.strike() != null).toList();
        BigDecimal target = BigDecimal.valueOf(spot.price() * 0.95);
        Optional<OptionQuote> shortQ = puts.stream()
                .min(Comparator.comparing(q -> q.strike().subtract(target).abs()));
        if (shortQ.isEmpty()) {
            say("FAILED: no puts for " + expiry.get());
            return false;
        }
        BigDecimal longStrike = shortQ.get().strike().subtract(BigDecimal.valueOf(rules.width()));
        if (puts.stream().noneMatch(q -> q.strike().compareTo(longStrike) == 0)) {
            say("FAILED: no " + longStrike.toPlainString() + " put");
            return false;
        }
        Broker.Put shortPut = new Broker.Put(rules.underlying(), expiry.get(), shortQ.get().strike());
        Broker.Put longPut = new Broker.Put(rules.underlying(), expiry.get(), longStrike);
        say("test spread: " + shortPut.describe() + " / " + longPut.describe() + " (" + rules.underlying() + " "
                + spot.price() + ")");

        boolean single = roundTrip(api, SmokeTest::sleep, this::say, "single-leg BUY 1 " + longPut.describe() + " LMT 0.05",
                () -> api.placeLimit(longPut, true, 1, 0.05));
        boolean combo = roundTrip(api, SmokeTest::sleep, this::say, "multi-leg VERTICAL credit " + (rules.width() - 0.05),
                () -> api.placeVerticalForSmokeTest(shortPut, longPut, Prices.round(rules.width() - 0.05)));
        if (!combo) say("(an Invalid or rejected multi-leg order is fine: Tiger refuses unrealistic spread prices, and the bot trades one leg at a time anyway)");

        List<Broker.OptionPosition> held = api.optionPositions(rules.underlying()).stream().filter(p -> p.qty() != 0).toList();
        say(held.isEmpty() ? "positions: no " + rules.underlying() + " options held: OK" : "positions: HOLDING " + held
                + ": check the Tiger app");
        boolean ok = single && held.isEmpty();
        say(ok ? "SMOKE TEST OK" : "SMOKE TEST FAILED");
        return ok;
    }

    public String report() {
        return String.join("\n", lines);
    }

    interface Place {
        long place();
    }

    static boolean roundTrip(Broker api, Executor.Sleeper sleeper, Consumer<String> say, String what, Place place) {
        long id;
        try {
            id = place.place();
        } catch (RuntimeException e) {
            say.accept(what + ": REJECTED (" + e.getMessage() + ")");
            return false;
        }
        Look look = new Look(api, id);
        look.ask();
        say.accept(what + ": placed, order " + id + ", " + look.describe());
        if (look.over()) {
            if (look.last.filled() != 0 || "Filled".equalsIgnoreCase(look.last.status())) {
                say.accept(what + ": FILLED unexpectedly: close it in the Tiger app");
                return false;
            }
            say.accept(what + ": already " + look.last.status() + (look.last.reason() == null ? "" : " (" + look.last.reason() + ")"));
            return look.last.cancelled() && look.nothingDone();
        }
        // working, or not known: cancelled in any case, whatever the answers have shown so far
        try {
            api.cancel(id);
        } catch (RuntimeException e) {
            say.accept(what + ": cancel FAILED (" + e.getMessage() + "): cancel it in the Tiger app");
            return false;
        }
        for (int i = 0; i < 15; i++) {
            look.ask();
            if (look.over()) break;
            sleeper.sleep(2000);
        }
        say.accept(what + ": after cancel " + look.describe() + (look.nothingDone() ? ": OK"
                : look.signOfAFill != null ? ": sign of a fill (" + look.signOfAFill + "), the bot would stop here: check the Tiger app"
                : ": check the Tiger app"));
        return look.nothingDone();
    }

    /**
     * What Tiger's answers say about one test order. As in {@link Executor}, any sign of a fill is remembered: a filled quantity, a
     * price or a commission. Nothing should fill here, so one sign in any answer fails the test, however clean the next one is.
     */
    private static final class Look {
        private final Broker api;
        private final long id;
        private Broker.OrderState last;
        private String signOfAFill;

        Look(Broker api, long id) {
            this.api = api;
            this.id = id;
        }

        /** A failed question says nothing, so the order may still be working. */
        void ask() {
            try {
                last = api.order(id);
            } catch (RuntimeException e) {
                last = null;
            }
            if (signOfAFill == null && last != null && last.mayHaveExecuted(id)) signOfAFill = describe();
        }

        boolean over() {
            return last != null && last.id() == id && last.done();
        }

        boolean nothingDone() {
            return signOfAFill == null && last != null && last.proof(id, 1) == Broker.OrderState.Proof.NOTHING_DONE;
        }

        String describe() {
            return last == null ? "no answer about it" : "status " + last.status() + ", filled " + last.filled() + ", price " + last.avgPrice()
                    + ", commission " + last.commission();
        }
    }

    private void say(String s) {
        lines.add(s);
        out.accept("[smoke] " + s);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
