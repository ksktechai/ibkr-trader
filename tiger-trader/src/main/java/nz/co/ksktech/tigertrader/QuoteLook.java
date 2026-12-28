package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.Function;

/**
 * Pure: one look at an option chain, measured for the quote study (docs/TIGER-TRADER.md, "Quote study"). It only
 * describes; nothing is traded or refused because of it.
 *
 * <p>Tiger documents its times as "time of the mid price", "time of the mark price" and "time of the latest trade", in
 * milliseconds. It doesn't say how mid is made, or whether chain quotes run late. So this also records whether the mid
 * and mark times move when the bid or ask moves: if one does, it can stand for the age of the quote. The last-trade time
 * can't, because an option can be quoted every second and not trade for hours.
 *
 * <p>Two looks are compared only within one trading session; what changed overnight says nothing about how quickly
 * Tiger updates its times.
 */
public final class QuoteLook {

    /** One option with Tiger's own times (epoch milliseconds) and mid price; any may be null. */
    public record Timed(OptionQuote quote, Long midTime, Long markTime, Long tradeTime, Double tigerMid) {
        String key() {
            return quote.right() + " " + quote.strike().stripTrailingZeros().toPlainString();
        }
    }

    /** @param received when the answer arrived here (this computer's clock) */
    public record Look(String underlying, LocalDate expiry, Instant received, List<Timed> options) {
    }

    static final String HEADER = "received_ms,day,underlying,expiry,two_sided,"
            + "mid_times,mid_age_median_s,mid_age_p95_s,mid_age_max_s,mark_times,mark_age_median_s,mark_age_p95_s,mark_age_max_s,"
            + "parity_quotes,parity_mid_ages_s,parity_mark_ages_s,parity_mid_skew_s,parity_mark_skew_s,"
            + "leg_quotes,leg_mid_ages_s,leg_mark_ages_s,leg_mid_skew_s,leg_mark_skew_s,decision_mid_skew_s,decision_mark_skew_s,"
            + "trade_age_median_s,problem,gap,forward,short_strike,delta,delta_mild,delta_steep,strikes_possible,"
            + "seconds_since_last_look,compared,changed,"
            + "changed_mid_missing,changed_mid_forward,changed_mid_same,changed_mid_back,"
            + "unchanged_mid_missing,unchanged_mid_forward,unchanged_mid_same,unchanged_mid_back,"
            + "changed_mark_missing,changed_mark_forward,changed_mark_same,changed_mark_back,"
            + "unchanged_mark_missing,unchanged_mark_forward,unchanged_mark_same,unchanged_mark_back,"
            + "key_unchanged,tiger_mid_available,tiger_mid_matches";

    /** What a time did between two looks, in the order of the columns above. */
    private static final int MISSING = 0, FORWARD = 1, SAME = 2, BACK = 3;

    private QuoteLook() {
    }

    /** Both looks were made while the same day's market was open (09:30 to 16:00 New York, 13:00 on half days). */
    static boolean sameSession(Look a, Look b, ZoneId zone) {
        return a != null && inSession(a, zone) && inSession(b, zone)
                && a.received().atZone(zone).toLocalDate().equals(b.received().atZone(zone).toLocalDate());
    }

    private static boolean inSession(Look l, ZoneId zone) {
        ZonedDateTime t = l.received().atZone(zone);
        LocalTime close = EarlyClose.on(t.toLocalDate()) ? EarlyClose.CLOSE : LocalTime.of(16, 0);
        return !t.toLocalTime().isBefore(LocalTime.of(9, 30)) && !t.toLocalTime().isAfter(close);
    }

    private static int step(Long before, Long after) {
        return before == null || after == null ? MISSING : after > before ? FORWARD : after.equals(before) ? SAME : BACK;
    }

    /** @param before the look before this one at the same chain, or null; not compared across sessions */
    public static String row(Look now, Look before, ZoneId zone) {
        Look previous = sameSession(before, now, zone) ? before : null;
        LocalDate day = now.received().atZone(zone).toLocalDate();
        boolean sameDay = ChronoUnit.DAYS.between(day, now.expiry()) <= SameDayTrader.OWNS_DAYS;
        double target = sameDay ? SameDayRules.defaults().targetDelta() : Rules.defaults().targetDelta();
        double maxWidth = sameDay ? SameDayRules.defaults().maxLegSpread() : Rules.defaults().maxLegSpread();
        double width = sameDay ? SameDayRules.DEFAULT_WIDTHS.getOrDefault(now.underlying(), 5.0) : 3.0;

        List<Timed> live = now.options().stream().filter(t -> t.quote().strike() != null && t.quote().hasMarket()).toList();
        Map<String, Timed> byKey = new HashMap<>();
        for (Timed t : live) byKey.put(t.key(), t);

        LiveDelta.Check check = LiveDelta.assess(live.stream().map(Timed::quote).toList(), now.expiry(), maxWidth);
        Optional<OptionQuote> shortPut = check.chain().stream().filter(q -> q.delta() != null)
                .min(Comparator.comparingDouble((OptionQuote q) -> Math.abs(-q.delta() - target)).thenComparing(OptionQuote::strike));

        // the quotes a decision would rest on: calls and puts that set the forward, and the two legs
        List<Timed> parity = new ArrayList<>(), legs = new ArrayList<>();
        for (BigDecimal k : check.anchors()) {
            add(parity, byKey.get("CALL " + k.stripTrailingZeros().toPlainString()));
            add(parity, byKey.get("PUT " + k.stripTrailingZeros().toPlainString()));
        }
        shortPut.ifPresent(s -> {
            add(legs, byKey.get("PUT " + s.strike().stripTrailingZeros().toPlainString()));
            add(legs, byKey.get("PUT " + s.strike().subtract(BigDecimal.valueOf(width)).stripTrailingZeros().toPlainString()));
        });
        Set<Timed> key = new HashSet<>(parity);
        key.addAll(legs);

        long received = now.received().toEpochMilli();
        List<Double> mids = ages(live, Timed::midTime, received), marks = ages(live, Timed::markTime, received);

        int compared = 0, changed = 0, keyUnchanged = 0;
        int[][] mid = new int[2][4], mark = new int[2][4];   // [0] bid or ask changed, [1] neither did
        if (previous != null) {
            Map<String, Timed> old = new HashMap<>();
            for (Timed t : previous.options()) if (t.quote().strike() != null && t.quote().hasMarket()) old.put(t.key(), t);
            for (Timed t : live) {
                Timed o = old.get(t.key());
                if (o == null) continue;
                compared++;
                boolean same = o.quote().bid().equals(t.quote().bid()) && o.quote().ask().equals(t.quote().ask());
                if (!same) changed++;
                mid[same ? 1 : 0][step(o.midTime(), t.midTime())]++;
                mark[same ? 1 : 0][step(o.markTime(), t.markTime())]++;
                if (same && key.contains(t)) keyUnchanged++;
            }
        }
        long matches = live.stream().filter(t -> usableMid(t.tigerMid())
                && Math.abs(t.tigerMid() - (t.quote().bid() + t.quote().ask()) / 2) < 0.0051).count();

        List<String> f = new ArrayList<>(List.of(Long.toString(received), day.toString(), now.underlying(), now.expiry().toString(),
                Integer.toString(live.size())));
        for (List<Double> a : List.of(mids, marks)) f.addAll(List.of(Integer.toString(a.size()), at(a, 0.5), at(a, 0.95), at(a, 1)));
        for (List<Timed> q : List.of(parity, legs)) {
            // a leg that isn't quoted at all is still a leg without a time
            f.addAll(List.of(Integer.toString(q == legs && shortPut.isPresent() ? 2 : q.size()), joined(ages(q, Timed::midTime, received)),
                    joined(ages(q, Timed::markTime, received)), skew(q, Timed::midTime), skew(q, Timed::markTime)));
        }
        // all of them together: two groups can each agree within a second and still be 20 seconds apart
        List<Timed> decision = List.copyOf(key);
        f.addAll(List.of(skew(decision, Timed::midTime), skew(decision, Timed::markTime)));
        f.addAll(List.of(at(ages(live, Timed::tradeTime, received), 0.5), check.ok() ? "" : check.problem().replace(',', ';'),
                Double.isNaN(check.gap()) ? "" : num(check.gap()), check.ok() ? num(check.forward()) : "",
                shortPut.map(s -> Position.plain(s.strike())).orElse(""), shortPut.map(s -> delta(OptionalDouble.of(s.delta()))).orElse(""),
                shortPut.map(s -> delta(check.mildest(s))).orElse(""), shortPut.map(s -> delta(check.steepest(s))).orElse(""),
                shortPut.map(s -> String.join("|", check.picks(target))).orElse("")));
        f.add(previous == null ? "" : num((received - previous.received().toEpochMilli()) / 1000.0));
        f.add(Integer.toString(compared));
        f.add(Integer.toString(changed));
        for (int[][] kind : List.of(mid, mark)) for (int[] group : kind) for (int n : group) f.add(Integer.toString(n));
        f.add(Integer.toString(keyUnchanged));
        f.add(Long.toString(live.stream().filter(t -> usableMid(t.tigerMid())).count()));
        f.add(Long.toString(matches));
        return String.join(",", f);
    }

    private static boolean usableMid(Double mid) {
        return mid != null && Double.isFinite(mid) && mid > 0;
    }

    private static List<Double> ages(List<Timed> of, Function<Timed, Long> time, long received) {
        return of.stream().map(time).filter(Objects::nonNull).map(t -> (received - t) / 1000.0).sorted().toList();
    }

    private static String joined(List<Double> v) {
        return String.join("|", v.stream().map(QuoteLook::num).toList());
    }

    private static void add(List<Timed> list, Timed t) {
        if (t != null) list.add(t);
    }

    private static String skew(List<Timed> of, Function<Timed, Long> time) {
        List<Long> t = of.stream().map(time).filter(Objects::nonNull).sorted().toList();
        return t.size() < 2 ? "" : num((t.getLast() - t.getFirst()) / 1000.0);
    }

    static String at(List<Double> sorted, double share) {
        return sorted.isEmpty() ? "" : num(percentile(sorted, share));
    }

    /** Nearest rank: the smallest value that at least this share of the values do not exceed. */
    static double percentile(List<Double> sorted, double share) {
        int i = (int) Math.ceil(share * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, i)));
    }

    private static String num(double v) {
        return String.format("%.2f", v);
    }

    private static String delta(OptionalDouble d) {
        return d.isPresent() ? String.format("%.4f", d.getAsDouble()) : "";
    }
}
