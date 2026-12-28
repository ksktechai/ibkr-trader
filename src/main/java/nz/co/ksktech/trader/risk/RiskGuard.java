package nz.co.ksktech.trader.risk;

import nz.co.ksktech.trader.config.TraderConfig;
import nz.co.ksktech.trader.core.AccountState;
import nz.co.ksktech.trader.core.BracketOrder;
import nz.co.ksktech.trader.core.Instrument;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The last check before any order leaves the bot. Every rule must pass; a failure lists every reason.
 * Deliberately independent of the strategy and the sizer, so a bug there cannot slip an order through.
 */
public final class RiskGuard {

    private final TraderConfig.Risk risk;
    private final TraderConfig.Schedule schedule;
    private final Set<String> allowed;
    private final ZoneId zone;
    private final LocalTime entryStart, entryEnd;
    private final boolean scannerMode;
    private final int maxTradesPerDay;
    /** Small-cap mode only: symbols the morning scanner found, each valid for one New York day. */
    private final java.util.Map<String, java.time.LocalDate> scannerApproved =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Same pinning as configured symbols (ModeGuard): OTC / pink sheets, AMEX and foreign listings are refused. */
    public static final Set<String> SCANNER_EXCHANGES = Set.of("NASDAQ", "NYSE", "ARCA");
    private final CommissionModel commissions;

    /** The live bot's guard: only instruments marked live: true are allowed. */
    public RiskGuard(TraderConfig cfg, CommissionModel commissions) {
        this(cfg, commissions, false);
    }

    /** The backtest's guard: backtest-only instruments are allowed too. Never used by the live bot. */
    public static RiskGuard forBacktest(TraderConfig cfg, CommissionModel commissions) {
        return new RiskGuard(cfg, commissions, true);
    }

    private RiskGuard(TraderConfig cfg, CommissionModel commissions, boolean includeBacktestOnly) {
        this.risk = cfg.risk();
        this.schedule = cfg.schedule();
        this.allowed = cfg.instruments().stream().filter(i -> includeBacktestOnly || i.live())
                .map(Instrument::from).map(Instrument::key).collect(Collectors.toSet());
        this.zone = ZoneId.of(cfg.schedule().timeZone());
        this.scannerMode = "smallcap".equals(cfg.strategy().kind());
        // Small caps: filled trades, owner-approved 2026-12-21. The opening range keeps its own (backtested) limit.
        this.maxTradesPerDay = scannerMode ? cfg.smallcap().maxTradesPerDay() : cfg.risk().maxTradesPerDay();
        this.entryStart = scannerMode ? cfg.smallcap().entryStart() : cfg.schedule().entryStart();
        this.entryEnd = scannerMode ? cfg.smallcap().entryEnd() : cfg.schedule().entryEnd();
        this.commissions = commissions;
    }

    /**
     * @param tradesToday   entries already sent today
     * @param weekRealised  realised P&amp;L for the current week, negative for a loss
     * @param openPositions positions currently held
     */
    /**
     * Allows a scanner pick for today only, if the bot is in small-cap mode and the stock is a US listing in USD
     * with an ordinary ticker. Returns false (and allows nothing) otherwise.
     */
    public boolean approveScannerPick(Instrument i, Instant now) {
        if (!scannerMode || !"USD".equals(i.currency()) || !SCANNER_EXCHANGES.contains(i.primaryExchange())
                || !i.symbol().matches("[A-Z]{1,5}")) {
            return false;
        }
        scannerApproved.put(i.key(), now.atZone(zone).toLocalDate());
        return true;
    }

    public RiskDecision check(BracketOrder o, AccountState account, int tradesToday, BigDecimal weekRealised,
                              int openPositions, boolean paused, Instant now) {
        List<String> no = new ArrayList<>();

        if (paused) no.add("bot is paused");
        boolean approvedToday = now.atZone(zone).toLocalDate().equals(scannerApproved.get(o.instrument().key()));
        if (!allowed.contains(o.instrument().key()) && !approvedToday) {
            no.add("instrument not allowed: " + o.instrument().key());
        }

        LocalTime t = now.atZone(zone).toLocalTime();
        if (t.isBefore(entryStart) || t.isAfter(entryEnd)) no.add("outside entry window: " + t);

        if (tradesToday >= maxTradesPerDay) no.add("daily trade limit reached: " + tradesToday);
        if (openPositions > 0) no.add("already holding a position");
        if (weekRealised.negate().compareTo(risk.weeklyLossLimitUsd()) >= 0) no.add("weekly loss limit reached: " + weekRealised);

        BigDecimal notional = o.notional();
        if (notional.compareTo(risk.maxPositionUsd()) > 0) no.add("position too large: " + notional);
        if (notional.compareTo(account.settledCash()) > 0) no.add("not enough settled cash: " + notional + " > " + account.settledCash());

        BigDecimal worst = o.entryLimit().subtract(o.stop()).multiply(BigDecimal.valueOf(o.quantity()))
                .add(commissions.roundTrip(o.quantity(), o.entryLimit(), o.stop()));
        if (worst.compareTo(risk.maxLossPerTradeUsd()) > 0) no.add("worst-case loss too high: " + worst);

        return no.isEmpty() ? RiskDecision.approve() : RiskDecision.reject(no);
    }
}
