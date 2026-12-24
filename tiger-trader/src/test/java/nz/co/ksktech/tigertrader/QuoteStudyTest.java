package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The quote study only measures. These tests also write down what the entry checks can't see. */
class QuoteStudyTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate EXP = LocalDate.of(2027, 1, 29);
    private static final Instant T0 = LocalDate.of(2026, 12, 28).atTime(10, 0).atZone(NY).toInstant();

    @TempDir
    Path dir;

    /** Every option at a price of {@code price}, quoted {@code ageSeconds} ago, last traded an hour ago. */
    private static QuoteLook.Look look(Instant at, double price, double ageSeconds) {
        List<QuoteLook.Timed> out = new ArrayList<>();
        for (int k = 670; k <= 720; k++) {
            double put = LiveDelta.putPrice(price, k, 0.055);
            out.add(timed(k, "PUT", put, at, ageSeconds));
            out.add(timed(k, "CALL", put + price - k, at, ageSeconds));
        }
        return new QuoteLook.Look("SPY", EXP, at, out);
    }

    private static QuoteLook.Timed timed(double k, String right, double mid, Instant at, double age) {
        double bid = Math.round((mid - 0.01) * 100) / 100.0, ask = Math.round((mid + 0.01) * 100) / 100.0;
        long t = at.toEpochMilli() - Math.round(age * 1000);
        return new QuoteLook.Timed(new OptionQuote(EXP, BigDecimal.valueOf(k), right, bid, ask, null), t, t,
                at.toEpochMilli() - 3_600_000, (bid + ask) / 2);
    }

    private static Map<String, String> parsed(String row) {
        String[] h = QuoteLook.HEADER.split(","), f = row.split(",", -1);
        assertThat(f).hasSameSizeAs(h);
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < h.length; i++) m.put(h[i], f[i]);
        return m;
    }

    @Test
    void oneRowPerLook() {
        Map<String, String> r = parsed(QuoteLook.row(look(T0.plusSeconds(30), 700.10, 2), look(T0, 700, 2), NY));
        assertThat(r).containsEntry("underlying", "SPY").containsEntry("two_sided", "102").containsEntry("mid_age_max_s", "2.00")
                .containsEntry("mark_age_max_s", "2.00").containsEntry("parity_mid_skew_s", "0.00").containsEntry("trade_age_median_s", "3600.00").containsEntry("problem", "")
                .containsEntry("seconds_since_last_look", "30.00").containsEntry("compared", "102").containsEntry("tiger_mid_matches", "102");
        assertThat(r).containsEntry("parity_quotes", "6").containsEntry("leg_quotes", "2");   // three calls and puts; two legs
        assertThat(r.get("parity_mid_ages_s").split("\\|")).hasSize(6);
        assertThat(r.get("leg_mark_ages_s").split("\\|")).hasSize(2);
        assertThat(Integer.parseInt(r.get("changed"))).isPositive();
        assertThat(r).containsEntry("changed_mid_forward", r.get("changed")).containsEntry("changed_mark_forward", r.get("changed"))
                .containsEntry("changed_mid_missing", "0");
        assertThat(Double.parseDouble(r.get("delta"))).isBetween(-0.32, -0.28);
    }

    /**
     * KNOWN GAP: prices that move but arrive 15 minutes late pass both entry checks. Only Tiger's times show it, and
     * only if they mean what they seem to. Until that is known, this blocks going live.
     */
    @Test
    void lateButMovingPricesPassTheChecksAndOnlyTheStudyShowsThem() {
        QuoteLook.Look before = look(T0, 700, 900), after = look(T0.plusSeconds(30), 700.10, 900);
        List<OptionQuote> a = before.options().stream().map(QuoteLook.Timed::quote).toList();
        List<OptionQuote> b = after.options().stream().map(QuoteLook.Timed::quote).toList();
        assertThat(ChainMoves.moved(a, b)).isTrue();
        assertThat(LiveDelta.assess(b, EXP, 0.30).ok()).isTrue();
        assertThat(parsed(QuoteLook.row(after, before, NY))).containsEntry("mid_age_median_s", "900.00");
    }

    /** One old quote in a chain that moves: caught when it sets the forward, only recorded when it is a leg. */
    @Test
    void oneOldQuoteInAMovingChain() {
        QuoteLook.Look before = look(T0, 700, 1), after = look(T0.plusSeconds(30), 703, 1);
        LiveDelta.Check clean = LiveDelta.assess(after.options().stream().map(QuoteLook.Timed::quote).toList(), EXP, 0.30);
        assertThat(clean.ok()).isTrue();

        LiveDelta.Check anchor = LiveDelta.assess(withOld(after, before, 703, "CALL"), EXP, 0.30);
        assertThat(anchor.ok()).isFalse();
        assertThat(anchor.problem()).contains("disagree across strikes");

        LiveDelta.Check leg = LiveDelta.assess(withOld(after, before, 690, "PUT"), EXP, 0.30);
        assertThat(leg.ok()).isTrue();   // KNOWN GAP: a leg's own old price is not refused...
        double real = delta(clean, 690), wrong = delta(leg, 690);
        assertThat(real - wrong).isBetween(0.005, 0.02);   // ...and shifts its delta by about a point after a USD 3 move

        List<QuoteLook.Timed> mixed = new ArrayList<>(after.options());
        int shortStrike = Integer.parseInt(parsed(QuoteLook.row(after, before, NY)).get("short_strike"));
        String longLeg = "PUT " + (shortStrike - 3);
        mixed.replaceAll(t -> t.key().equals(longLeg) ? old(before, longLeg) : t);
        Map<String, String> r = parsed(QuoteLook.row(new QuoteLook.Look("SPY", EXP, after.received(), mixed), before, NY));
        assertThat(r).containsEntry("key_unchanged", "1").containsEntry("problem", "");
        assertThat(Double.parseDouble(r.get("leg_mid_skew_s"))).isGreaterThan(25);
    }

    private static QuoteLook.Timed old(QuoteLook.Look l, String key) {
        return l.options().stream().filter(t -> t.key().equals(key)).findFirst().orElseThrow();
    }

    private static List<OptionQuote> withOld(QuoteLook.Look now, QuoteLook.Look before, int strike, String right) {
        String key = right + " " + strike;
        return now.options().stream().map(t -> t.key().equals(key) ? old(before, key).quote() : t.quote()).toList();
    }

    private static double delta(LiveDelta.Check c, int strike) {
        return c.chain().stream().filter(q -> "PUT".equals(q.right()) && q.strike().intValue() == strike).findFirst().orElseThrow().delta();
    }

    @Test
    void writesOneFileADayAndReportsPlainly() throws IOException {
        QuoteStudy study = new QuoteStudy(dir, NY);
        study.accept(look(T0, 700, 2));
        study.accept(look(T0.plusSeconds(30), 700.10, 4));
        study.accept(look(T0.plusSeconds(330), 700.10, 304));   // nothing moved: the same quotes, five minutes older
        assertThat(Files.readAllLines(dir.resolve("quotes/2026-12-28.csv"))).hasSize(4);
        String r = study.report(List.of(StateStore.ENTRIES_HEADER, "2026-12-28,SPY,refused,,,,frozen prices,v1"));
        assertThat(r).contains("3 looks on 1 dates (2026-12-28 to 2026-12-28); 1 sessions with usable comparisons",
                "10 needed: don't conclude anything yet", "NOT verified", "2 pairs of looks, 204 comparable mid times, 204 comparable mark times",
                "parity quotes, mid time: median 4.0, p95 304.0, max 304.0; coverage 100.0%, missing 0 of 18",
                "the two legs, mark time: median 4.0", "frozen chains: 1 of 2 pairs", "given for 306 of 306 two-sided quotes (coverage 100.0%), missing 0; equal to the middle of bid and ask for 306 of those 306 (100.0%)",
                "age over 30 s 1 looks", "entry refusals: frozen prices 1");
        assertThat(new QuoteStudy(dir.resolve("none"), NY).report(List.of())).contains("0 looks on 0 dates; 0 sessions", "refusals: none");
    }

    private static List<String> day(int i, boolean secondLook) {
        Instant at = T0.plusSeconds(86_400L * i);
        List<String> rows = new ArrayList<>(List.of(QuoteLook.row(look(at, 700, 2), null, NY)));
        if (secondLook) rows.add(QuoteLook.row(look(at.plusSeconds(60), 700.1, 2), look(at, 700, 2), NY));
        return rows;
    }

    /** Ten dates are not ten sessions: a day with a single look compares nothing. */
    @Test
    void onlySessionsWithComparisonsCount() {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 10; i++) rows.addAll(day(i, i > 0));
        assertThat(QuoteStudy.report(rows, List.of())).contains("on 10 dates", "9 sessions with usable comparisons", "don't conclude anything yet");
        rows.addAll(day(10, true));
        assertThat(QuoteStudy.report(rows, List.of())).contains("on 11 dates", "10 sessions with usable comparisons").doesNotContain("don't conclude");
    }

    @Test
    void overnightAndOutOfHoursAreNotCompared() {
        QuoteLook.Look evening = look(T0.plusSeconds(5 * 3600 + 3000), 700, 2);            // 15:50
        QuoteLook.Look morning = look(T0.plusSeconds(86_400 - 600), 705, 2);               // 09:50 the next day
        assertThat(parsed(QuoteLook.row(morning, evening, NY))).containsEntry("compared", "0").containsEntry("seconds_since_last_look", "")
                .containsEntry("changed_mid_forward", "0");
        QuoteLook.Look early = look(T0.minusSeconds(3600), 700, 2);                         // 09:00
        assertThat(parsed(QuoteLook.row(look(T0, 701, 2), early, NY))).containsEntry("compared", "0");
        Instant half = LocalDate.of(2026, 12, 24).atTime(12, 59).atZone(NY).toInstant();
        assertThat(QuoteLook.sameSession(look(half, 700, 2), look(half.plusSeconds(60), 700, 2), NY)).isTrue();
        assertThat(QuoteLook.sameSession(look(half, 700, 2), look(half.plusSeconds(120), 700, 2), NY)).isFalse();   // half day: 13:00
    }

    /** {@code n} puts whose bid and ask are {@code bid} and a cent more, with the given times. */
    private static QuoteLook.Look puts(Instant at, double bid, Long[] mid, Long[] mark) {
        List<QuoteLook.Timed> out = new ArrayList<>();
        for (int i = 0; i < mid.length; i++) {
            out.add(new QuoteLook.Timed(new OptionQuote(EXP, BigDecimal.valueOf(600 + i), "PUT", bid, bid + 0.01, null), mid[i], mark[i], null, null));
        }
        return new QuoteLook.Look("SPY", EXP, at, out);
    }

    /** The review's example: 54 quotes changed, 36 with times in both looks. Was reported as 67% agreement. */
    @Test
    void missingTimesAreCoverageNotDisagreement() {
        Long[] before = new Long[54], after = new Long[54], none = new Long[54];
        for (int i = 0; i < 36; i++) {
            before[i] = 1_000L;
            after[i] = 2_000L;
        }
        String r = QuoteStudy.report(List.of(QuoteLook.row(puts(T0.plusSeconds(60), 2, after, none), puts(T0, 1, before, none), NY)), List.of());
        assertThat(r).contains("mid time: bid/ask changed on 54 quotes: time in both looks for 36 (coverage 66.7%), missing 18; "
                + "of those 36, later 36 (100.0%), unchanged 0, earlier 0");
        assertThat(r).contains("mark time: bid/ask changed on 54 quotes: time in both looks for 0 (coverage 0.0%), missing 54; "
                + "of those 0, later 0 (n/a)");
        assertThat(r).contains("36 comparable mid times, 0 comparable mark times");
    }

    @Test
    void laterSameEarlierAndMissingAreKeptApartForBothTimes() {
        Long[] before = {5L, 5L, 5L, 5L, null, null}, after = {9L, 9L, 5L, 1L, 9L, null};
        Map<String, String> changed = parsed(QuoteLook.row(puts(T0.plusSeconds(60), 2, after, before), puts(T0, 1, before, after), NY));
        assertThat(changed).containsEntry("changed", "6").containsEntry("changed_mid_missing", "2").containsEntry("changed_mid_forward", "2")
                .containsEntry("changed_mid_same", "1").containsEntry("changed_mid_back", "1").containsEntry("unchanged_mid_forward", "0");
        assertThat(changed).containsEntry("changed_mark_missing", "2").containsEntry("changed_mark_forward", "1")
                .containsEntry("changed_mark_same", "1").containsEntry("changed_mark_back", "2");
        assertThat(parsed(QuoteLook.row(puts(T0.plusSeconds(60), 1, after, before), puts(T0, 1, before, after), NY)))
                .containsEntry("changed", "0").containsEntry("unchanged_mid_forward", "2").containsEntry("unchanged_mid_missing", "2");
    }

    @Test
    void coverageOfTheQuotesBehindADecision() {
        QuoteLook.Look l = look(T0, 700, 2);
        List<QuoteLook.Timed> partly = l.options().stream().map(t -> t.quote().right().equals("CALL")
                ? new QuoteLook.Timed(t.quote(), null, t.markTime(), t.tradeTime(), t.tigerMid()) : t).toList();
        String r = QuoteStudy.report(List.of(QuoteLook.row(new QuoteLook.Look("SPY", EXP, T0, partly), null, NY)), List.of());
        assertThat(r).contains("parity quotes, mid time: median 2.0, p95 2.0, max 2.0; coverage 50.0%, missing 3 of 6",
                "parity quotes, mark time: median 2.0, p95 2.0, max 2.0; coverage 100.0%, missing 0 of 6",
                "the two legs, mid time: median 2.0, p95 2.0, max 2.0; coverage 100.0%, missing 0 of 2");
    }

    @Test
    void missingTimesAndBrokenChainsAreRecordedNotThrown() {
        QuoteLook.Look l = new QuoteLook.Look("SPY", EXP, T0, List.of(new QuoteLook.Timed(
                new OptionQuote(EXP, new BigDecimal("700"), "PUT", 5.0, 5.1, null), null, null, null, null)));
        Map<String, String> r = parsed(QuoteLook.row(l, null, NY));
        assertThat(r.get("problem")).contains("only 0 strikes");
        assertThat(r).containsEntry("mid_times", "0").containsEntry("mark_times", "0").containsEntry("parity_mid_ages_s", "").containsEntry("delta", "");
        assertThat(QuoteStudy.report(List.of(QuoteLook.row(l, null, NY)), List.of())).contains("parity quotes, mid time: none; coverage n/a");
        new QuoteStudy(Path.of("/proc/nowhere"), NY).accept(l);   // can't write there: said in the log, nothing thrown
    }

    @Test
    void percentilesAreNearestRank() {
        List<Double> v = List.of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 10.0);
        assertThat(QuoteLook.percentile(v, 0.5)).isEqualTo(5);
        assertThat(QuoteLook.percentile(v, 0.95)).isEqualTo(10);
        assertThat(QuoteLook.percentile(v, 1)).isEqualTo(10);
    }

    /** A third of Tiger's mids missing and the rest right is 100% agreement at 66.7% coverage (review of f1f5326). */
    @Test
    void missingTigerMidsAreCoverageNotDisagreement() {
        List<QuoteLook.Timed> out = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            Double mid = i % 3 == 0 ? (i == 0 ? null : i == 3 ? Double.NaN : 0.0) : (Double) 1.05;
            out.add(new QuoteLook.Timed(new OptionQuote(EXP, BigDecimal.valueOf(600 + i), "PUT", 1.0, 1.1, null), 1L, 1L, null, mid));
        }
        assertThat(QuoteStudy.report(List.of(QuoteLook.row(new QuoteLook.Look("SPY", EXP, T0, out), null, NY)), List.of()))
                .contains("given for 6 of 9 two-sided quotes (coverage 66.7%), missing 3; equal to the middle of bid and ask for 6 of those 6 (100.0%)");
    }

    /** Parity quotes within a second, legs within a second, but 20 seconds between the two groups. */
    @Test
    void skewIsMeasuredAcrossAllDecisionQuotes() {
        QuoteLook.Look l = look(T0, 700, 0);
        Map<String, String> r = parsed(QuoteLook.row(l, null, NY));
        int s = Integer.parseInt(r.get("short_strike"));
        long base = T0.toEpochMilli() - 60_000;
        List<QuoteLook.Timed> shifted = l.options().stream().map(t -> {
            int k = t.quote().strike().intValue();
            boolean leg = t.quote().right().equals("PUT") && (k == s || k == s - 3);
            long at = base + (leg ? 20_000 : 0) + (k % 2 == 0 ? 0 : 1_000);
            return new QuoteLook.Timed(t.quote(), at, at, t.tradeTime(), t.tigerMid());
        }).toList();
        String row = QuoteLook.row(new QuoteLook.Look("SPY", EXP, T0, shifted), null, NY);
        assertThat(parsed(row)).containsEntry("parity_mid_skew_s", "1.00").containsEntry("leg_mid_skew_s", "1.00")
                .containsEntry("decision_mid_skew_s", "21.00").containsEntry("decision_mark_skew_s", "21.00");
        assertThat(QuoteStudy.report(List.of(row), List.of())).contains("all of them together: mid median 21.0", "skew over 10 s 1,");
    }

    @Test
    void rowsFromAnotherVersionAreLeftOutAndSaidSo() throws IOException {
        Path f = dir.resolve("quotes/2026-12-28.csv");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "received_ms,day,older\n1,2026-12-28,x\n2,2026-12-28,y\n");
        QuoteStudy study = new QuoteStudy(dir, NY);
        study.accept(look(T0, 700, 2));
        study.accept(look(T0.plusSeconds(60), 700.1, 2));
        assertThat(Files.readAllLines(f)).hasSize(6);
        assertThat(study.report(List.of())).contains("2 looks on 1 dates", "2 rows from another version of the study are left out");
        new QuoteStudy(dir, NY).accept(look(T0.plusSeconds(120), 700.2, 2));   // a restart adds no second header
        assertThat(Files.readAllLines(f)).hasSize(7);
    }
}
