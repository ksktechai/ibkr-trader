package nz.co.ksktech.trader.engine;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * US Eastern schedule, weekdays. Flattening runs every afternoon minute and fires 10 minutes before the
 * day's real close (15:50, or 12:50 on half days), using IBKR's trading hours. Market holidays need no special handling: there are no bars, so no signal,
 * and flattening an empty account does nothing. Keep these times in step with trader.schedule.*.
 */
@ApplicationScoped
public class TradingScheduler {

    private final TradingEngine engine;
    private final nz.co.ksktech.trader.notify.Notifier notifier;
    private final java.time.Clock clock;
    private final JobWatch watch;

    public TradingScheduler(TradingEngine engine, nz.co.ksktech.trader.config.TraderConfig cfg,
                            nz.co.ksktech.trader.notify.Notifier notifier, java.time.Clock clock) {
        this.engine = engine;
        this.notifier = notifier;
        this.clock = clock;
        this.watch = new JobWatch(java.time.ZoneId.of("America/New_York"), clock.instant(), jobs(cfg.strategy().kind()));
    }

    /** What the bot must get done each weekday ("expected work missing" alerts, docs/SCHEDULE.md). */
    static java.util.List<JobWatch.Job> jobs(String kind) {
        java.util.List<JobWatch.Job> jobs = new java.util.ArrayList<>();
        if ("smallcap".equals(kind)) {
            jobs.add(new JobWatch.Job("IBKR small-cap scan", java.time.LocalTime.of(9, 32), java.time.LocalTime.of(10, 59),
                    java.time.Duration.ofMinutes(5)));
        } else {
            jobs.add(new JobWatch.Job("IBKR opening-range check", java.time.LocalTime.of(9, 36),
                    java.time.LocalTime.of(11, 59), java.time.Duration.ofMinutes(12)));
        }
        jobs.add(new JobWatch.Job("IBKR link check", java.time.LocalTime.of(8, 6), java.time.LocalTime.of(16, 59),
                java.time.Duration.ofMinutes(12)));
        jobs.add(new JobWatch.Job("IBKR history capture", java.time.LocalTime.of(16, 30), java.time.LocalTime.of(23, 59),
                java.time.Duration.ofMinutes(45), true));
        jobs.add(new JobWatch.Job("IBKR SPY forward record", java.time.LocalTime.of(16, 25), java.time.LocalTime.of(23, 59),
                java.time.Duration.ofMinutes(50), true));
        return jobs;
    }

    /** Every weekday minute: report jobs that have stopped getting done, and their recovery. */
    @Scheduled(cron = "0 * * ? * MON-FRI", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void watch() {
        watch.check(clock.instant()).forEach(notifier::send);
    }

    private void done(String job) {
        watch.ok(job, clock.instant());
    }

    @Scheduled(cron = "${schedule.cron.prepare}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void prepare() {
        engine.prepareDay();
    }

    @Scheduled(cron = "${schedule.cron.tick}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void tick() {
        engine.tick();
        done("IBKR opening-range check");
    }

    /** Small-cap mode only (trader.strategy.kind=smallcap); does nothing in the ORB mode. */
    @Scheduled(cron = "${schedule.cron.smallcap-tick}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void smallCapTick() {
        engine.smallCapTick();
        done("IBKR small-cap scan");
    }

    @Scheduled(cron = "${schedule.cron.cancel-stale}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void cancelStale() {
        engine.cancelStaleEntries();
    }

    @Scheduled(cron = "${schedule.cron.heartbeat}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void heartbeat() {
        engine.heartbeat();
        done("IBKR link check");
    }

    /** While the bot holds shares: has the price passed the stop without IBKR selling? */
    @Scheduled(cron = "${schedule.cron.watch-stops}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void watchStops() {
        engine.watchStops();
    }

    @Scheduled(cron = "${schedule.cron.flatten}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void flatten() {
        engine.flattenIfDue();
    }

    /** Small-cap mode: the day's biggest gainers and whether the bot watched them (read-only). */
    @Scheduled(cron = "${schedule.cron.movers}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void movers() {
        engine.moversReview();
    }

    /** After the summary: paper vs backtest for the day (read-only). */
    @Scheduled(cron = "${schedule.cron.reconcile}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void reconcile() {
        engine.reconcileDayIfTrading();
    }

    /** After the close and next morning: the SPY forward record (bars only, no orders; docs/STRATEGY.md). */
    @Scheduled(cron = "${schedule.cron.forward}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void forward() {
        if (engine.recordForward()) done("IBKR SPY forward record");
    }

    @Scheduled(cron = "${schedule.cron.forward-catch-up}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void forwardCatchUp() {
        engine.recordForward();
    }

    /** After the close and next morning: save minute bars for every stock the scanner showed (read-only). */
    @Scheduled(cron = "${schedule.cron.history}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void history() {
        engine.captureHistory();
        done("IBKR history capture");
    }

    @Scheduled(cron = "${schedule.cron.history-catch-up}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void historyCatchUp() {
        engine.captureHistory();
    }

    /** Friday after the close: the week in one message (reads files only). */
    @Scheduled(cron = "${schedule.cron.weekly}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void weekly() {
        engine.weeklySummary();
    }

    @Scheduled(cron = "${schedule.cron.summary}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void summary() {
        engine.dailySummary();
    }
}
