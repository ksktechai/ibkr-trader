package nz.co.ksktech.trader.engine;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure: "is the bot still doing its job?" A container can look healthy while its work has silently stopped (a hung
 * call, a loop that keeps failing). Each job reports when it last finished cleanly; during its window on weekdays,
 * a job that hasn't finished for longer than its limit is reported once, and once more when it recovers.
 */
public final class JobWatch {

    /**
     * One job: active between {@code from} and {@code until} New York time on weekdays. A {@code daily} job only has
     * to finish once in its window (late = no clean finish within {@code overdueAfter} of the window opening).
     */
    public record Job(String name, LocalTime from, LocalTime until, Duration overdueAfter, boolean daily) {

        public Job(String name, LocalTime from, LocalTime until, Duration overdueAfter) {
            this(name, from, until, overdueAfter, false);
        }
    }

    private final ZoneId zone;
    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private final Map<String, Instant> lastOk = new LinkedHashMap<>();
    private final Map<String, Boolean> alerted = new LinkedHashMap<>();

    public JobWatch(ZoneId zone, Instant startedAt, List<Job> watch) {
        this.zone = zone;
        for (Job j : watch) {
            jobs.put(j.name(), j);
            lastOk.put(j.name(), startedAt);   // a fresh start counts as on time
            alerted.put(j.name(), false);
        }
    }

    /** The job finished without an error. */
    public synchronized void ok(String job, Instant at) {
        if (jobs.containsKey(job)) lastOk.put(job, at);
    }

    /** Messages to send now: new overdue jobs and recovered ones. */
    public synchronized List<String> check(Instant now) {
        List<String> out = new ArrayList<>();
        ZonedDateTime t = now.atZone(zone);
        boolean weekday = t.getDayOfWeek() != DayOfWeek.SATURDAY && t.getDayOfWeek() != DayOfWeek.SUNDAY;
        for (Job j : jobs.values()) {
            Instant last = lastOk.get(j.name());
            // the window starts the clock: a job is never "late" for the time before its window opened today
            Instant windowStart = t.toLocalDate().atTime(j.from()).atZone(zone).toInstant();
            Instant since = last.isAfter(windowStart) ? last : windowStart;
            boolean inWindow = weekday && !t.toLocalTime().isBefore(j.from()) && t.toLocalTime().isBefore(j.until());
            boolean late = inWindow && (j.daily()
                    ? !last.isAfter(windowStart) && Duration.between(windowStart, now).compareTo(j.overdueAfter()) > 0
                    : Duration.between(since, now).compareTo(j.overdueAfter()) > 0);
            if (late && !alerted.get(j.name())) {
                alerted.put(j.name(), true);
                out.add(String.format("WARNING: %s has not finished since %s NY (expected within %d min)."
                                + " The container may look healthy while the work has stopped: check the log.", j.name(),
                        since.atZone(zone).toLocalTime().withNano(0), j.overdueAfter().toMinutes()));
            } else if (!late && alerted.get(j.name()) && last.isAfter(since.minusSeconds(1)) && inWindow) {
                alerted.put(j.name(), false);
                out.add("OK again: " + j.name() + " finished at " + last.atZone(zone).toLocalTime().withNano(0) + " NY.");
            } else if (!inWindow && alerted.get(j.name())) {
                alerted.put(j.name(), false);   // reset at the end of the window; tomorrow starts fresh
            }
        }
        return out;
    }
}
