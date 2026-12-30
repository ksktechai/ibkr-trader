package nz.co.ksktech.crypto;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

/** Runs everything docs/CRYPTO-C1-TEST.md asks for and writes the files. Judges only by the registered marks. */
public final class Experiment {

    static final LocalDate START = Registered.START, END = Registered.END;

    private final Strategy strategy;
    private final String name;
    private final List<Prices> coins;
    private final Path out;
    private final List<String> md = new ArrayList<>();

    public Experiment(Strategy strategy, List<Prices> coins, Path out) { this.strategy = strategy; this.name = strategy.name(); this.coins = coins; this.out = out; }

    public record Verdict(List<Boolean> screen, boolean passed, boolean shown, double cautious) {}

    static int at(LocalDate d) { return (int) (d.toEpochDay() - START.toEpochDay()); }

    static double[] equity(Simulator.Result r) { return r.days().stream().mapToDouble(Simulator.Day::equity).toArray(); }

    static double part(double[] changes, LocalDate from, LocalDate to) { return Stats.growth(changes, at(from), at(to) + 1); }

    Simulator.Result run(double share, Costs costs, Simulator.Variant v) { return Simulator.run(coins, strategy.rule, share, costs, START, END, v); }

    static boolean ahead(double[] rule, double[] matched, LocalDate from, LocalDate to) { return part(rule, from, to) > part(matched, from, to); }

    static List<Registered.Period> years() {
        List<Registered.Period> y = new ArrayList<>();
        for (int i = START.getYear(); i <= END.getYear(); i++) {
            LocalDate to = LocalDate.of(i, 12, 31);
            y.add(new Registered.Period(i == END.getYear() ? i + " (to Sep)" : "" + i, LocalDate.of(i, 1, 1), to.isAfter(END) ? END : to));
        }
        return y;
    }

    public static Verdict judge(Simulator.Result main, Simulator.Result doubled, List<Prices> coins) {
        double[] c = Stats.changes(equity(main)), m = Stats.changes(Holding.matched(main, coins));
        double[] c2 = Stats.changes(equity(doubled)), m2 = Stats.changes(Holding.matched(doubled, coins));
        List<Boolean> s = List.of(
                part(c, START, END) > 0 && part(c2, START, END) > 0,
                ahead(c, m, START, END) && ahead(c2, m2, START, END),
                Stats.worstFall(c, START, 0, c.length).depth() <= Registered.MAX_FALL,
                ahead(c, m, Registered.DEVELOPMENT.from(), Registered.DEVELOPMENT.to()) && ahead(c, m, Registered.LATER.from(), Registered.LATER.to()),
                years().stream().filter(y -> ahead(c, m, y.from(), y.to())).count() >= Registered.MIN_YEARS_AHEAD);
        double cautious = Stats.at(Stats.resample(Stats.logDifference(c, m), Registered.BLOCK_DAYS, Registered.DRAWS, Registered.SEED), Registered.LEVEL);
        boolean passed = s.stream().allMatch(b -> b);
        return new Verdict(s, passed, passed && cautious > 0, cautious);
    }

    public Verdict run(List<Prices> other) throws IOException {
        Files.createDirectories(out);
        List<Simulator.Result> main = new ArrayList<>();
        for (double s : Registered.SHARES) main.add(run(s, Registered.MAIN, Simulator.Variant.NORMAL));
        Simulator.Result judged = main.get(Registered.SHARES.indexOf(Registered.JUDGED_SHARE));
        Simulator.Result doubled = run(Registered.JUDGED_SHARE, Registered.DOUBLED, Simulator.Variant.NORMAL);
        Verdict v = judge(judged, doubled, coins);
        double[] c = Stats.changes(equity(judged)), m = Stats.changes(Holding.matched(judged, coins));

        line("# " + name + " result: " + strategy.title + " in bitcoin and ether");
        line("");
        line("**Synthetic execution:** Kraken's prices with Tiger's published fee and an assumed price gap. Nobody could have traded this mix. Simulated USD 1,000, "
                + START + " to " + END + ". Rules: CRYPTO-C1-TEST.md.");
        line("");
        line("## Verdict at 15% in coins");
        line("");
        line(v.shown() ? "**Passed the screen and shown.**" : v.passed() ? "**Passed the screen, not shown: interesting, not proven.**" : "**Failed the screen. " + name + " is closed.** The other two ideas are judged on their own.");
        line("");
        line("| Pass mark | Result |");
        line("|---|---|");
        String[] marks = {"1. Ends above USD 1,000, main and doubled costs", "2. Ends ahead of the matched holding, main and doubled costs", "3. Worst fall at most 15%",
                "4. Ahead in 2018-2022 and in 2023-Sep 2026", "5. Ahead in at least 5 of 9 years"};
        for (int i = 0; i < marks.length; i++) line("| " + marks[i] + " | " + (v.screen().get(i) ? "met" : "**not met**") + " |");
        line(String.format("| Shown: cautious yearly advantage (lowest 0.83%%) above zero | %s, %+.1f%% |", v.cautious() > 0 ? "yes" : "**no**", 100 * Math.expm1(v.cautious())));

        shares(main);
        periods("Periods and years at 15% in coins", judged, c, m);
        benchmarks(main);
        falls(main);
        sensitivity();
        statistics(main);
        weekends(judged);
        performance(main);
        years(main);
        latency();
        outages(judged);
        checks(judged, c, other);
        months(main);
        for (int i = 0; i < main.size(); i++) save(main.get(i), "share-" + Math.round(100 * Registered.SHARES.get(i)));
        save(doubled, "share-15-doubled-costs");
        Files.write(out.resolve("RESULT.md"), md);
        return v;
    }

    void line(String s) { md.add(s); }

    static String pct(double v) { return String.format("%+.1f%%", 100 * v); }

    static String share(double s) { return Math.round(100 * s) + "%"; }

    void shares(List<Simulator.Result> main) {
        line(""); line("## All four shares, main costs"); line("");
        line("The share is an initial size. Nothing is trimmed, so the real share moves. Only 15% is judged.");
        line("");
        line("| Planned share | Ends at | A year | Worst fall | Matched holding ends at | Its worst fall | Real share, average / largest | Time with a coin | Round trips | Fees + gap |");
        line("|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|");
        for (var r : main) {
            double[] c = Stats.changes(equity(r)), h = Holding.matched(r, coins), m = Stats.changes(h);
            double held = r.days().stream().filter(d -> d.share() > 0).count() / (double) r.days().size();
            line(String.format("| %s | USD %.0f | %s | %.1f%% | USD %.0f | %.1f%% | %.0f%% / %.0f%% | %.0f%% | %d | USD %.0f + %.0f |", share(r.sharePlanned()),
                    r.days().getLast().equity(), pct(Stats.yearly(part(c, START, END), c.length)), 100 * Stats.worstFall(c, START, 0, c.length).depth(),
                    h[h.length - 1], 100 * Stats.worstFall(m, START, 0, m.length).depth(),
                    100 * r.days().stream().mapToDouble(Simulator.Day::share).average().orElse(0), 100 * r.days().stream().mapToDouble(Simulator.Day::share).max().orElse(0),
                    100 * held, r.roundTrips().size(), r.totalFees(), r.totalGap()));
        }
    }

    void periods(String title, Simulator.Result r, double[] c, double[] m) throws IOException {
        line(""); line("## " + title); line("");
        line("| Period | " + name + " | Matched holding | Ahead? | Worst fall " + name + " | Round trips sold |");
        line("|---|---:|---:|---|---:|---:|");
        List<String> csv = new ArrayList<>(List.of("period,from,to,rule_return,matched_return,rule_worst_fall,matched_worst_fall,round_trips"));
        List<Registered.Period> all = new ArrayList<>(Registered.PERIODS);
        all.addAll(years());
        for (var p : all) {
            double a = part(c, p.from(), p.to()), b = part(m, p.from(), p.to());
            double fa = Stats.worstFall(c, START, at(p.from()), at(p.to()) + 1).depth(), fb = Stats.worstFall(m, START, at(p.from()), at(p.to()) + 1).depth();
            long from = p.from().toEpochDay() * 86_400, to = (p.to().toEpochDay() + 1) * 86_400;
            long n = r.roundTrips().stream().filter(t -> t.sold().getEpochSecond() > from && t.sold().getEpochSecond() <= to).count();
            line(String.format("| %s | %s | %s | %s | %.1f%% | %d |", p.name(), pct(a), pct(b), a > b ? "yes" : "no", 100 * fa, n));
            csv.add(String.format("%s,%s,%s,%.6f,%.6f,%.6f,%.6f,%d", p.name(), p.from(), p.to(), a, b, fa, fb, n));
        }
        Files.write(out.resolve("periods-share-15.csv"), csv);
    }

    void benchmarks(List<Simulator.Result> main) throws IOException {
        line(""); line("## Compared with buying and holding, main costs"); line("");
        line("| Share in coins | " + name + " | Bitcoin | Ether | Half and half | Cash |");
        line("|---:|---:|---:|---:|---:|---:|");
        List<String> csv = new ArrayList<>(List.of("share,name,end_value,yearly_return,worst_fall,yearly_swing,sharpe"));
        List<double[]> curves = new ArrayList<>();
        for (var r : main) {
            StringBuilder l = new StringBuilder("| " + share(r.sharePlanned()) + " |");
            for (var x : List.of(r, Holding.buyAndHold(coins.subList(0, 1), "hold " + coins.get(0).coin, r.sharePlanned(), Registered.MAIN, START, END),
                    Holding.buyAndHold(coins.subList(1, 2), "hold " + coins.get(1).coin, r.sharePlanned(), Registered.MAIN, START, END),
                    Holding.buyAndHold(coins, "hold both", r.sharePlanned(), Registered.MAIN, START, END))) {
                double[] c = Stats.changes(equity(x));
                double fall = Stats.worstFall(c, START, 0, c.length).depth();
                l.append(String.format(" USD %.0f, fall %.0f%% |", x.days().getLast().equity(), 100 * fall));
                csv.add(String.format("%s,%s,%.2f,%.6f,%.6f,%.6f,%.4f", r.sharePlanned(), x.name(), x.days().getLast().equity(),
                        Stats.yearly(part(c, START, END), c.length), fall, Stats.swing(c, 0, c.length), Stats.sharpe(c, 0, c.length)));
                if (r.sharePlanned() == Registered.JUDGED_SHARE) curves.add(equity(x));
            }
            line(l + " USD 1000 |");
        }
        Files.write(out.resolve("benchmarks.csv"), csv);
        List<String> daily = new ArrayList<>(List.of("date,rule,hold_btc,hold_eth,hold_both"));
        for (int i = 0; i < curves.getFirst().length; i++) {
            StringBuilder l = new StringBuilder(START.plusDays(i).toString());
            for (double[] e : curves) l.append(String.format(",%.4f", e[i]));
            daily.add(l.toString());
        }
        Files.write(out.resolve("benchmarks-daily-share-15.csv"), daily);
    }

    void falls(List<Simulator.Result> main) throws IOException {
        line(""); line("## Falls"); line("");
        line("The last two columns draw blocks of 60 days again 10,000 times: the past in another order.");
        line("");
        line("| Share | Worst fall | From | Lowest on | Back at the old high | Typical worst fall redrawn | Chance of more than 15% |");
        line("|---:|---:|---|---|---|---:|---:|");
        List<String> csv = new ArrayList<>(List.of("share,worst_fall,top,bottom,back,redrawn_median,redrawn_95,chance_over_15pct"));
        for (var r : main) {
            double[] c = Stats.changes(equity(r));
            var f = Stats.worstFall(c, START, 0, c.length);
            double[] d = Stats.resampleFalls(c, Registered.BLOCK_DAYS, Registered.DRAWS, Registered.SEED);
            double over = java.util.Arrays.stream(d).filter(x -> x > Registered.MAX_FALL).count() / (double) d.length;
            line(String.format("| %s | %.1f%% | %s | %s | %s | %.1f%% | %.0f%% |", share(r.sharePlanned()), 100 * f.depth(), f.top(), f.bottom(),
                    f.back() == null ? "not yet" : f.back(), 100 * Stats.at(d, 0.5), 100 * over));
            csv.add(String.format("%s,%.6f,%s,%s,%s,%.6f,%.6f,%.4f", r.sharePlanned(), f.depth(), f.top(), f.bottom(), f.back() == null ? "" : f.back(),
                    Stats.at(d, 0.5), Stats.at(d, 0.95), over));
        }
        Files.write(out.resolve("falls.csv"), csv);
    }

    void sensitivity() throws IOException {
        line(""); line("## Other costs"); line("");
        line("What the account ends at. In brackets: ahead of or behind the matched holding.");
        line("");
        line("| Costs per side | " + String.join(" | ", Registered.SHARES.stream().map(Experiment::share).toList()) + " |");
        line("|---|" + "---:|".repeat(Registered.SHARES.size()));
        List<String> csv = new ArrayList<>(List.of("costs,share,end_value,matched_end_value,worst_fall,fees,gap_cost,round_trips"));
        for (Costs k : Registered.SENSITIVITY) {
            StringBuilder l = new StringBuilder("| " + k.name() + " |");
            for (double s : Registered.SHARES) {
                var r = run(s, k, Simulator.Variant.NORMAL);
                double end = r.days().getLast().equity();
                double[] h = Holding.matched(r, coins), c = Stats.changes(equity(r));
                l.append(String.format(" USD %.0f (%+.0f) |", end, end - h[h.length - 1]));
                csv.add(String.format("\"%s\",%s,%.2f,%.2f,%.6f,%.2f,%.2f,%d", k.name(), s, end, h[h.length - 1], Stats.worstFall(c, START, 0, c.length).depth(),
                        r.totalFees(), r.totalGap(), r.roundTrips().size()));
            }
            line(l.toString());
        }
        Files.write(out.resolve("sensitivity.csv"), csv);
    }

    void statistics(List<Simulator.Result> main) throws IOException {
        line(""); line("## How sure is it?"); line("");
        line("Yearly advantage over the matched holding. Only the 15% row counts, at the 0.83% level.");
        line("");
        line("| Share | Measured | Lowest 0.83% | Lowest 2.5% | Highest 2.5% | Return per unit of swing: " + name + " / matched |");
        line("|---:|---:|---:|---:|---:|---:|");
        List<String> csv = new ArrayList<>(List.of("share,yearly_log_advantage,low_0.83pct,low_2.5pct,median,high_2.5pct,sharpe_rule,sharpe_matched"));
        for (var r : main) {
            double[] c = Stats.changes(equity(r)), m = Stats.changes(Holding.matched(r, coins)), d = Stats.logDifference(c, m);
            double[] s = Stats.resample(d, Registered.BLOCK_DAYS, Registered.DRAWS, Registered.SEED);
            double mean = java.util.Arrays.stream(d).average().orElse(0) * Stats.YEAR;
            line(String.format("| %s | %s | %s | %s | %s | %.2f / %.2f |", share(r.sharePlanned()), pct(Math.expm1(mean)), pct(Math.expm1(Stats.at(s, Registered.LEVEL))),
                    pct(Math.expm1(Stats.at(s, Registered.LEVEL_SINGLE))), pct(Math.expm1(Stats.at(s, 1 - Registered.LEVEL_SINGLE))), Stats.sharpe(c, 0, c.length), Stats.sharpe(m, 0, m.length)));
            csv.add(String.format("%s,%.6f,%.6f,%.6f,%.6f,%.6f,%.4f,%.4f", r.sharePlanned(), mean, Stats.at(s, Registered.LEVEL), Stats.at(s, Registered.LEVEL_SINGLE),
                    Stats.at(s, 0.5), Stats.at(s, 1 - Registered.LEVEL_SINGLE), Stats.sharpe(c, 0, c.length), Stats.sharpe(m, 0, m.length)));
        }
        Files.write(out.resolve("statistics.csv"), csv);
    }

    static final Simulator.Variant WEEKDAYS = new Simulator.Variant("weekday decisions only", d -> d.minusDays(1).getDayOfWeek().getValue() <= 5, 0);

    void weekends(Simulator.Result judged) throws IOException {
        var w = run(Registered.JUDGED_SHARE, Registered.MAIN, WEEKDAYS);
        double[] c = Stats.changes(equity(judged)), x = Stats.changes(equity(w));
        double[] s = Stats.resample(Stats.logDifference(c, x), Registered.BLOCK_DAYS, Registered.DRAWS, Registered.SEED);
        double low = Stats.at(s, Registered.LEVEL_SINGLE);
        line(""); line("## Do weekend decisions add anything?"); line("");
        line("| 15% in coins | Ends at | Worst fall | Round trips |"); line("|---|---:|---:|---:|");
        for (var r : List.of(judged, w)) {
            double[] y = Stats.changes(equity(r));
            line(String.format("| %s | USD %.2f | %.1f%% | %d |", r == judged ? "Decisions every day" : "Decisions after Monday to Friday only", r.days().getLast().equity(),
                    100 * Stats.worstFall(y, START, 0, y.length).depth(), r.roundTrips().size()));
        }
        line("");
        line(String.format("Weekend decisions changed the result by %+.2f%% a year; cautious end (2.5%%) %+.2f%%. **%s**",
                100 * Math.expm1(java.util.Arrays.stream(Stats.logDifference(c, x)).average().orElse(0) * Stats.YEAR), 100 * Math.expm1(low),
                low > 0 ? "They add something." : "The claim that they help is dropped."));
        save(w, "weekday-decisions-only");
    }

    void checks(Simulator.Result judged, double[] c, List<Prices> other) throws IOException {
        line(""); line("## Checks (can't turn a fail into a pass)"); line("");
        line("| 15% in coins | Ends at | Matched holding |"); line("|---|---:|---:|");
        line(String.format("| As registered | USD %.2f | USD %.2f |", judged.days().getLast().equity(), last(Holding.matched(judged, coins))));
        var late = run(Registered.JUDGED_SHARE, Registered.MAIN, new Simulator.Variant("one day late", d -> true, 1));
        line(String.format("| Orders one day late | USD %.2f | USD %.2f |", late.days().getLast().equity(), last(Holding.matched(late, coins))));
        LocalDate bestWeek = null, worstWeek = null;
        double best = Double.NEGATIVE_INFINITY, worst = Double.POSITIVE_INFINITY;
        for (LocalDate w = START.with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)); !w.isAfter(END); w = w.plusDays(7)) {
            LocalDate a = w.isBefore(START) ? START : w, b = w.plusDays(6).isAfter(END) ? END : w.plusDays(6);
            double g = part(c, a, b);
            if (g > best) { best = g; bestWeek = a; }
            if (g < worst) { worst = g; worstWeek = a; }
        }
        double end = judged.days().getLast().equity();
        line(String.format("| Without the best week (from %s, %s) | USD %.2f | |", bestWeek, pct(best), end / (1 + best)));
        Registered.Period by = null;
        for (var y : years()) if (by == null || part(c, y.from(), y.to()) > part(c, by.from(), by.to())) by = y;
        double g = part(c, by.from(), by.to());
        line(String.format("| Without the best year (%s, %s) | USD %.2f | |", by.name(), pct(g), end / (1 + g)));
        LocalDate o = worstWeek;
        var outage = run(Registered.JUDGED_SHARE, Registered.MAIN, new Simulator.Variant("outage", d -> d.isBefore(o) || d.isAfter(o.plusDays(2)), 0));
        line(String.format("| No decisions for three days from %s (start of the worst week, %s) | USD %.2f | USD %.2f |", o, pct(worst), outage.days().getLast().equity(), last(Holding.matched(outage, coins))));
        save(late, "one-day-late");
        save(outage, "three-day-outage");
        if (other != null) {
            var b = Simulator.run(other, strategy.rule, Registered.JUDGED_SHARE, Registered.MAIN, START, END, new Simulator.Variant("binance", d -> true, 0));
            line(String.format("| On Binance's USDT prices | USD %.2f | USD %.2f |", b.days().getLast().equity(), last(Holding.matched(b, other))));
            save(b, "binance-prices");
        } else line("| On Binance's USDT prices | not run, no files | |");
    }

    static double last(double[] a) { return a[a.length - 1]; }

    void months(List<Simulator.Result> main) throws IOException {
        List<String> csv = new ArrayList<>(List.of("month," + String.join(",", main.stream().map(r -> "rule_" + share(r.sharePlanned())).toList()) + ",matched_15%"));
        List<double[]> c = new ArrayList<>(main.stream().map(r -> Stats.changes(equity(r))).toList());
        c.add(Stats.changes(Holding.matched(main.getFirst(), coins)));
        int up = 0, n = 0;
        for (LocalDate a = START; !a.isAfter(END); a = a.plusMonths(1)) {
            LocalDate b = a.with(TemporalAdjusters.lastDayOfMonth());
            StringBuilder l = new StringBuilder(a.toString().substring(0, 7));
            for (double[] x : c) l.append(String.format(",%.6f", part(x, a, b)));
            csv.add(l.toString());
            n++;
            if (part(c.getFirst(), a, b) > 0) up++;
        }
        Files.write(out.resolve("months.csv"), csv);
        line("");
        line(String.format("In the 15%% run %d of %d months made money. The average month was worth USD %.2f on a USD 1,000 account. All months: `months.csv`.", up, n,
                (main.getFirst().days().getLast().equity() - Registered.CAPITAL) / n));
    }

    void performance(List<Simulator.Result> main) throws IOException {
        List<Performance> p = main.stream().map(Performance::of).toList();
        line(""); line("## More about the four runs"); line("");
        line("Description only: no pass marks. Trades are complete round trips after costs.");
        line("");
        line("| | " + String.join(" | ", main.stream().map(r -> share(r.sharePlanned())).toList()) + " |");
        line("|---|" + "---:|".repeat(main.size()));
        row("Median month", p, x -> String.format("USD %+.2f", x.medianMonth()));
        row("Average month", p, x -> String.format("USD %+.2f", x.averageMonth()));
        row("Worst / best month", p, x -> String.format("USD %+.0f / %+.0f", x.worstMonth(), x.bestMonth()));
        row("Months with a profit", p, x -> x.monthsUp() + " of " + x.months());
        row("12 months in a row, worst / middle / best", p, x -> pct(x.rollingLowest()) + " / " + pct(x.rollingMedian()) + " / " + pct(x.rollingHighest()));
        row("12-month stretches with a loss", p, x -> x.rollingDown() + " of " + x.rollings());
        row("Worst fall, from the high of", p, x -> String.format("%.1f%%, %s", 100 * x.worstFall(), x.top()));
        row("Back at that high", p, x -> x.back() == null ? "not by the end" : x.back() + " (" + ChronoUnit.DAYS.between(x.top(), x.back()) + " days)");
        row("Longest time below an old high", p, x -> x.daysUnder() + " days" + (x.stillUnder() ? ", still going on" : ""));
        row("Trades with a profit", p, x -> String.format("%.0f%% of %d", 100 * x.winRate(), x.trades()));
        row("Money won for each USD lost", p, x -> String.format("%.2f", x.profitFactor()));
        row("Best five trades / all profit", p, x -> String.format("USD %.0f / %.0f", x.bestFive(), x.profit()));
        row("Longest row of losing trades", p, x -> "" + x.losingStreak());
        row("Real share in coins, average / largest", p, x -> String.format("%.0f%% / %.0f%%", 100 * x.averageShare(), 100 * x.largestShare()));
        List<String> csv = new ArrayList<>(List.of("share,median_month,average_month,worst_month,best_month,months_up,months,worst_fall,top,back,longest_days_under,still_under,rolling12_low,rolling12_median,rolling12_high,rolling12_down,rolling12_count,profit_factor,win_rate,trades,best_five,profit,losing_streak,average_share,largest_share"));
        for (int i = 0; i < p.size(); i++) {
            var x = p.get(i);
            csv.add(String.format("%s,%.4f,%.4f,%.4f,%.4f,%d,%d,%.6f,%s,%s,%d,%s,%.6f,%.6f,%.6f,%d,%d,%.4f,%.4f,%d,%.4f,%.4f,%d,%.6f,%.6f", main.get(i).sharePlanned(), x.medianMonth(), x.averageMonth(), x.worstMonth(), x.bestMonth(),
                    x.monthsUp(), x.months(), x.worstFall(), x.top(), x.back() == null ? "" : x.back(), x.daysUnder(), x.stillUnder(), x.rollingLowest(), x.rollingMedian(), x.rollingHighest(), x.rollingDown(), x.rollings(),
                    x.profitFactor(), x.winRate(), x.trades(), x.bestFive(), x.profit(), x.losingStreak(), x.averageShare(), x.largestShare()));
        }
        Files.write(out.resolve("performance.csv"), csv);
        List<String> rolling = new ArrayList<>(List.of("twelve_months_to," + String.join(",", main.stream().map(r -> "rule_" + share(r.sharePlanned())).toList())));
        for (LocalDate a = START; !a.plusMonths(12).minusDays(1).isAfter(END); a = a.plusMonths(1)) {
            StringBuilder l = new StringBuilder(a.plusMonths(12).minusDays(1).toString());
            for (var r : main) l.append(String.format(",%.6f", part(Stats.changes(equity(r)), a, a.plusMonths(12).minusDays(1))));
            rolling.add(l.toString());
        }
        Files.write(out.resolve("rolling-12-months.csv"), rolling);
    }

    void row(String what, List<Performance> p, java.util.function.Function<Performance, String> f) {
        line("| " + what + " | " + String.join(" | ", p.stream().map(f).toList()) + " |");
    }

    void years(List<Simulator.Result> main) throws IOException {
        line(""); line("## Year by year"); line("");
        line("The coins are bought once at the start with all the money and held.");
        line("");
        line("| Year | " + String.join(" | ", main.stream().map(r -> name + ", " + share(r.sharePlanned())).toList()) + " | Bitcoin | Ether |");
        line("|---|" + "---:|".repeat(main.size() + 2));
        List<double[]> c = new ArrayList<>(main.stream().map(r -> Stats.changes(equity(r))).toList());
        for (int i = 0; i < 2; i++) c.add(Stats.changes(equity(Holding.buyAndHold(coins.subList(i, i + 1), "hold", 1, Registered.MAIN, START, END))));
        List<String> csv = new ArrayList<>(List.of("year," + String.join(",", main.stream().map(r -> "rule_" + share(r.sharePlanned())).toList()) + ",hold_btc,hold_eth"));
        for (var y : years()) {
            line("| " + y.name() + " | " + String.join(" | ", c.stream().map(x -> pct(part(x, y.from(), y.to()))).toList()) + " |");
            csv.add(y.name() + "," + String.join(",", c.stream().map(x -> String.format("%.6f", part(x, y.from(), y.to()))).toList()));
        }
        Files.write(out.resolve("years.csv"), csv);
    }

    void latency() throws IOException {
        line(""); line("## Later orders"); line("");
        line("The same decisions, filled later the same day. For information, 15% in coins.");
        line("");
        line("| First hour for the order (UTC) | Ends at | Matched holding | Worst fall |"); line("|---|---:|---:|---:|");
        List<String> csv = new ArrayList<>(List.of("fill_hour_utc,end_value,matched_end_value,worst_fall"));
        for (int h : new int[]{1, 2, 6, 12}) {
            var r = run(Registered.JUDGED_SHARE, Registered.MAIN, new Simulator.Variant("hour " + h, d -> true, 0, h));
            double fall = Stats.worstFall(Stats.changes(equity(r)), START, 0, r.days().size()).depth(), m = last(Holding.matched(r, coins));
            line(String.format("| %02d:00%s | USD %.2f | USD %.2f | %.1f%% |", h, h == 1 ? " (registered)" : "", last(equity(r)), m, 100 * fall));
            csv.add(String.format("%d,%.2f,%.2f,%.6f", h, last(equity(r)), m, fall));
        }
        Files.write(out.resolve("latency.csv"), csv);
    }

    void outages(Simulator.Result judged) throws IOException {
        line(""); line("## Down for three days, exactly when it matters"); line("");
        line("One run for every day with a real order: no decisions on that day and the next two. For information, 15% in coins. Without an outage it ends at USD " + String.format("%.2f", last(equity(judged))) + ".");
        line("");
        line("| Outage begins on the day of | Runs | Worst end | Middle | Best end |"); line("|---|---:|---:|---:|---:|");
        List<String> csv = new ArrayList<>(List.of("side,run,end_value"));
        for (String side : List.of("BUY", "SELL")) {
            double[] e = Performance.outages(coins, strategy.rule, judged, side);
            if (e.length == 0) { line("| a " + (side.equals("BUY") ? "purchase" : "sale") + " | 0 | | | |"); continue; }
            line(String.format("| a %s | %d | USD %.0f | USD %.0f | USD %.0f |", side.equals("BUY") ? "purchase" : "sale", e.length, e[0], Performance.median(e), e[e.length - 1]));
            for (int i = 0; i < e.length; i++) csv.add(String.format("%s,%d,%.2f", side, i + 1, e[i]));
        }
        Files.write(out.resolve("outages.csv"), csv);
    }

    void save(Simulator.Result r, String name) throws IOException {
        List<String> t = new ArrayList<>(List.of("coin,side,time_utc,candle_price,paid_price,coins,value_usd,fee_usd,gap_cost_usd,why"));
        for (var o : r.orders()) t.add(String.format("%s,%s,%s,%s,%.6f,%.6f,%.4f,%.4f,%.4f,%s", o.coin(), o.side(), o.time(), o.candlePrice(), o.paidPrice(), o.coins(), o.value(), o.fee(), o.gapCost(), o.why()));
        Files.write(out.resolve("orders-" + name + ".csv"), t);
        List<String> trips = new ArrayList<>(List.of("coin,bought_utc,buy_price,sold_utc,sell_price,coins,costs_usd,profit_usd,end"));
        for (var o : r.roundTrips()) trips.add(String.format("%s,%s,%.6f,%s,%.6f,%.6f,%.4f,%.4f,%s", o.coin(), o.bought(), o.buyPrice(), o.sold(), o.sellPrice(), o.coins(), o.costs(), o.profit(), o.end()));
        Files.write(out.resolve("round-trips-" + name + ".csv"), trips);
        List<String> d = new ArrayList<>(List.of("date,account,cash,coin1_value,coin2_value,share_in_coins_at_close"));
        for (var x : r.days()) d.add(String.format("%s,%.4f,%.4f,%.4f,%.4f,%.6f", x.date(), x.equity(), x.cash(), x.coinValue()[0], x.coinValue()[1], x.share()));
        Files.write(out.resolve("daily-" + name + ".csv"), d);
    }
}
