package nz.co.ksktech.prices;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

/**
 * The steps of docs/SMALLCAP-HISTORY-TEST.md, oldest first: one table a day, splits, lists of stocks, then the exact number, then (only with the
 * owner's go) the minutes. What is already there is never asked again.
 */
final class Download {

    static final YearMonth LAST = YearMonth.of(2026, 12);
    static final int TRIES = 5;
    static final int TOO_MANY_REQUESTS = 40_000;
    /** After so many failed questions in a row something is wrong with Massive or with us, not with one stock. */
    static final int GIVE_UP = 3;

    /** The oldest month can't be completed any more. */
    private static final class OutOfReach extends RuntimeException {
        final LocalDate day;

        OutOfReach(LocalDate day) {
            this.day = day;
        }
    }

    private final Store store;
    private Massive massive;
    private Gate gate;
    private final Clock clock;
    private final List<String> failed = new ArrayList<>();
    private int failedInARow;
    int limit = TOO_MANY_REQUESTS;   // smaller in a test

    Download(Store store, Massive massive, Gate gate, Clock clock) {
        this.store = store;
        this.massive = massive;
        this.gate = gate;
        this.clock = clock;
    }

    private LocalDate today() {
        return clock.instant().atZone(Market.NY).toLocalDate();
    }

    private YearMonth first() throws IOException {
        Path f = store.root.resolve("first-month.txt");
        String saved = Store.text(f);
        if (!saved.isEmpty()) return YearMonth.parse(saved);
        YearMonth m = Market.firstMonth(today());
        Store.write(f, m.toString());
        return m;
    }

    /** True: everything that can be asked today is there. */
    boolean run(boolean go) throws IOException, InterruptedException {
        while (true) {
            try {
                failed.clear();
                return once(go);
            } catch (OutOfReach e) {
                YearMonth now = first(), of = YearMonth.from(e.day);
                YearMonth next = (of.isBefore(now) ? now : of).plusMonths(1);
                Store.write(store.root.resolve("first-month.txt"), next.toString());
                Log.say("The free plan no longer reaches " + e.day + ", so " + next.minusMonths(1) + " can't be completed. The test now starts with " + next + ".");
            }
        }
    }

    /** Months that are over: only those can be asked as a whole. */
    private List<YearMonth> finished(YearMonth first) {
        List<YearMonth> out = new ArrayList<>();
        for (YearMonth m = first; !m.isAfter(LAST) && m.atEndOfMonth().isBefore(today()); m = m.plusMonths(1)) out.add(m);
        return out;
    }

    List<Job> firstSteps(YearMonth first) {
        List<Job> jobs = new ArrayList<>();
        LocalDate yesterday = today().minusDays(1), end = LAST.atEndOfMonth().isBefore(yesterday) ? LAST.atEndOfMonth() : yesterday;
        for (LocalDate d : Market.days(Market.dayBefore(first.atDay(1)), end)) jobs.add(Job.grouped(store, d));
        for (YearMonth m : finished(first)) jobs.add(Job.splits(store, m));
        for (YearMonth m : finished(first)) jobs.add(Job.tickers(store, m));
        return jobs;
    }

    private boolean once(boolean go) throws IOException, InterruptedException {
        YearMonth first = first();
        Log.say("First month: " + first + ". Prices go to " + store.root);
        List<Job> steps = firstSteps(first);
        if (!all("steps 1 to 3", steps)) return report(steps);

        List<YearMonth> months = finished(first);
        Candidates.Found found = Candidates.find(store, months);
        List<Job> minutes = Candidates.jobs(store, found);
        found.risers().forEach((m, s) -> Log.say("  " + m + ": " + s.size() + " stocks"));
        Log.say("  " + Candidates.CHECK_MONTH + " without the 10% shortcut: " + found.busy().size() + " more");
        long left = Candidates.missing(minutes);
        // A list of stocks takes about 12 pages.
        long whole = steps.size() + 11L * months.size() + minutes.size();
        Log.say("COUNT: " + minutes.size() + " requests for minutes, " + left + " still to do, about " + time(left) + ". With the first steps about " + whole + ".");
        if (months.isEmpty() || !months.getLast().equals(LAST)) Log.say(LAST + " isn't over yet. Run this again after it, for its minutes.");
        if (whole > limit) {
            Log.say("STOP: more than " + limit + ". The plan says: stop and talk about it first.");
            return false;
        }
        if (left == 0) {
            Log.say("Nothing is missing.");
            return report(minutes);
        }
        // A go counts only for a number the owner has seen; more work than that needs a new one.
        Path shown = store.root.resolve("count-shown.txt");
        String seen = Store.text(shown);
        if (!go || !seen.matches("[0-9]{1,6}") || minutes.size() > Integer.parseInt(seen)) {
            Store.write(shown, "" + minutes.size());
            Log.say("Waiting for your go: scripts/prices.sh go");
            return true;
        }
        all("minutes", minutes);
        return report(minutes);
    }

    static String time(long requests) {
        long minutes = requests * Gate.GAP.toSeconds() / 60;
        return minutes < 120 ? minutes + " minutes" : minutes < 2880 ? minutes / 60 + " hours" : "%.1f days".formatted(minutes / 1440.0);
    }

    private boolean report(List<Job> jobs) throws IOException {
        long missing = Candidates.missing(jobs);
        Store.write(store.root.resolve("failed.txt"), String.join("\n", failed));
        failed.forEach(f -> Log.say("FAILED " + f));
        Log.say(missing == 0 ? "DONE: nothing is missing." : "NOT COMPLETE: " + missing + " still missing. The same command goes on with them.");
        return missing == 0;
    }

    Massive massive() {
        return massive;
    }

    Gate gate() {
        return gate;
    }

    /** Jobs for {@link Details}: the same tries, waits and stops. */
    boolean extra(String what, List<Job> jobs, Massive from, Gate pace) throws IOException, InterruptedException {
        massive = from;
        gate = pace;
        failed.clear();
        return all(what, jobs) & report(jobs);
    }

    /** January 2025 to September 2026, for the dips test only. Nothing else is asked, counted or changed. */
    boolean dividends() throws IOException, InterruptedException {
        List<Job> jobs = new ArrayList<>();
        for (YearMonth m = YearMonth.of(2025, 1); !m.isAfter(YearMonth.of(2026, 9)); m = m.plusMonths(1)) jobs.add(Job.dividends(store, m));
        for (Job j : jobs) {
            if (!Files.exists(j.file()) && j.oldest().isBefore(Market.reach(today()))) {
                Log.say("STOP: the free plan no longer reaches the " + j.name() + ". Nothing was asked. Talk about it first.");
                return false;
            }
        }
        return extra("dividends", jobs, massive, gate);
    }

    private boolean all(String what, List<Job> jobs) throws IOException, InterruptedException {
        List<Job> todo = jobs.stream().filter(j -> !Files.exists(j.file())).toList();
        Log.say(what + ": " + (jobs.size() - todo.size()) + " there, " + todo.size() + " to do, about " + (gate.paced() ? time(todo.size()) : "a few minutes"));
        int n = 0;
        for (Job j : todo) {
            if (j.oldest().isBefore(Market.reach(today()))) throw new OutOfReach(j.oldest());
            boolean ok = one(j);
            Log.say(++n + " of " + todo.size() + ": " + j.name() + (ok ? "" : " FAILED"));
            failedInARow = ok ? 0 : failedInARow + 1;
            if (failedInARow >= GIVE_UP) {
                Log.say("STOP: " + GIVE_UP + " questions in a row failed. Try the same command later.");
                return false;
            }
        }
        return failed.isEmpty();
    }

    private boolean one(Job job) throws IOException, InterruptedException {
        String why = "";
        int offline = 0, tooMany = 0;
        for (int tries = 0; tries < TRIES; ) {
            try {
                List<JsonNode> pages = pages(job);
                String problem = job.check().problem(pages);
                if (problem != null) {
                    forget(job);
                    throw new Massive.Failed(problem);
                }
                Store.save(job.file(), pages);
                forget(job);
                return true;
            } catch (Massive.Offline e) {
                // Nothing reached Massive, so it isn't a try: wait for the network, however long it takes.
                if (offline++ % 60 == 0) Log.say("No connection. Trying again every minute.");
                gate.waitFor(Duration.ofSeconds(60));
            } catch (Massive.TooMany e) {
                if (++tooMany > 10) throw new Massive.Refused("Massive keeps saying \"too many requests\". Is the key used somewhere else?");
                Log.say(e.getMessage());
                gate.waitFor(e.wait);
            } catch (Massive.NotThere e) {
                if (job.mayBeMissing()) {
                    Store.save(job.file(), List.of(Massive.JSON.createObjectNode().put("status", "NOT_FOUND")));
                    return true;
                }
                why = e.getMessage();
                Log.say("try " + ++tries + " of " + TRIES + ", " + job.name() + ": " + why);
            } catch (Massive.Failed e) {
                why = e.getMessage();
                Log.say("try " + ++tries + " of " + TRIES + ", " + job.name() + ": " + why);
                if (e.trouble && tries < TRIES) gate.waitFor(Duration.ofMinutes(1L << (tries - 1)));   // 1, 2, 4, 8
            }
        }
        forget(job);   // the next run starts this one afresh
        failed.add(job.name() + ": " + why);
        return false;
    }

    /** All pages; each finished one is kept beside the file until the last has come. */
    private List<JsonNode> pages(Job job) throws IOException, InterruptedException, Massive.Failed {
        Path part = Store.partial(job.file());
        List<JsonNode> pages = new ArrayList<>();
        while (Files.exists(part.resolve(page(pages.size())))) pages.addAll(Store.load(part.resolve(page(pages.size()))));
        while (true) {
            String next = pages.isEmpty() ? job.address() : pages.getLast().path("next_url").asText("");
            if (next.isEmpty()) return pages;
            if (pages.size() >= 200) throw new Massive.Failed("the pages don't end");
            JsonNode p = massive.get(next);
            if (job.keepsQuestion()) ((com.fasterxml.jackson.databind.node.ObjectNode) p).put(Job.ASKED, next);   // never holds the key: that is only in the header
            pages.add(p);
            if (!p.path("next_url").asText("").isEmpty()) Store.save(part.resolve(page(pages.size() - 1)), List.of(p));
        }
    }

    private static String page(int n) {
        return "%04d.json.gz".formatted(n);
    }

    private static void forget(Job job) throws IOException {
        Path part = Store.partial(job.file());
        if (!Files.isDirectory(part)) return;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(part)) {
            for (Path f : files) Files.delete(f);
        }
        Files.delete(part);
    }
}
