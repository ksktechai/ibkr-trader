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

    public TradingScheduler(TradingEngine engine) {
        this.engine = engine;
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
    }

    /** Small-cap mode only (trader.strategy.kind=smallcap); does nothing in the ORB mode. */
    @Scheduled(cron = "${schedule.cron.smallcap-tick}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void smallCapTick() {
        engine.smallCapTick();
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

    /** After the close and next morning: save minute bars for every stock the scanner showed (read-only). */
    @Scheduled(cron = "${schedule.cron.history}", timeZone = "America/New_York",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void history() {
        engine.captureHistory();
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
