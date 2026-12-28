# Architecture gap analysis (Phase 1, 2026-12-23)

Assessed against commit `e0aa23d` (code unchanged since `9c1f49c`). Purpose: decide the **smallest** changes needed
for a conditional March 2027 go-live, without rebuilding anything or disturbing paper trading.

## What exists today

| Area | Where | State |
|---|---|---|
| IBKR engine | `engine/TradingEngine` (1,437 lines), `engine/TradingScheduler` | One strategy at a time: ORB or small caps (`trader.strategy.kind`, branch at `TradingEngine` line 129). |
| Strategies | `strategy/OpeningRangeBreakout`, `strategy/SmallCapMomentum` | Pure, tested, but with **different signatures** (ORB: `evaluate(Instrument, DailyContext, bars)`; small caps: `evaluate(Instrument, prevClose, bars, now)` returning an `Evaluation` with a logged decision). |
| Risk | `risk/RiskGuard`, `risk/PositionSizer`, `risk/CommissionModel` | Per order: instrument pinning, max loss, max position, trades/day, weekly loss limit; small caps add their own daily limits (`trader.smallcap.*`). |
| Safety | `safety/KillSwitch` (file flag), `safety/ModeGuard` (refuses small caps in LIVE), `safety/AccountCheck` (paper IDs, live allow-list) | In place. |
| Broker | `broker/BrokerGateway` (one interface: market data AND orders), `src/ibkr/.../IbkrBrokerGateway`, `broker/sim/SimulatedBroker` | Bot orders tagged `taihoro`, re-adopted on restart via open orders; fills not persisted (review item P0-02). |
| Shadow-like records | `history/VirtualLog` (every small-cap candidate replayed nightly), `backtest/ForwardRecord` (SPY chart exit), `reconcile/Reconciler` (paper vs backtest daily) | Each built separately; all replay finished bars after the close. None can place orders (they never call order methods) but nothing *prevents* it: they get the full `BrokerGateway`. |
| Journal | `journal/TradeJournal` (`journal.jsonl`), `reconcile/ReconcileLog`, `history/*` CSVs | Append-only files; no strategy field on journal events (only one strategy runs). Durability review item P1-02 open. |
| Backtests | `backtest/Backtester` (ORB-specific), `backtest/RangeBreakoutStudy`, `research/DailyResearch` + `DailyStrategies` | Three separate simulators, each for its own kind of strategy. Monte Carlo + hold-SPY honesty checks shared (`research/MonteCarlo`, `research/Benchmark`). |
| Monitoring | `engine/JobWatch` (expected-work alerts), heartbeat, `health/BrokerHealthCheck`, Telegram | In place; no watcher outside the Mac mini. |
| Tiger | `tiger-trader/` (separate app): `MultiTrader` (monthly spreads), `SameDayTrader`, `Watchdog`, `Scorecard`, `RulesVersion`, `PaperCheck` | Paper only (hard gate). Own state files and limits. |

## The ten questions

| # | Question | Answer | Evidence / gap |
|---|---|---|---|
| 1 | Add a strategy without modifying TradingEngine? | **No** | `smallCapMode` branches through the engine (scan, tick, expiry wording, reconcile, logs). A third intraday strategy means editing the engine. |
| 2 | Enable/disable strategies independently? | **Partly** | IBKR: exactly one kind. Tiger: same-day has `TIGER_SAMEDAY_ENABLED`; monthly is always on. |
| 3 | Several strategies in shadow mode? | **Partly** | Three hand-built after-close replays (VirtualLog, ForwardRecord, Reconciler). No common mechanism, no live (intraday) shadow. |
| 4 | Performance attributed per strategy? | **Partly** | Reconcile rows and Tiger trade rows name the strategy (Tiger also the rules version). IBKR journal events don't. |
| 5 | Market data shared safely? | **No** | Each job requests bars itself; IBKR pacing limits make duplicate requests costly. Acceptable while one strategy runs. |
| 6 | Disabling a strategy keeps open positions managed? | **IBKR yes; Tiger to verify** | IBKR close-out, 15:50 flatten and the 09:20 tidy-up work on bot-owned orders and shares whatever the strategy. Tiger: with `TIGER_SAMEDAY_ENABLED=false` the same-day trader is not created (`tiger-trader/Main.java` line 89), so a same-day spread left open by a restart would have no manager (defined risk, expires that day; but the monthly trader's reconcile may treat it as unexpected and HALT). |
| 7 | Can existing backtests evaluate new strategies? | **No general way** | ORB backtester is ORB-only; daily strategies go through `DailyStrategies`; anything else needs its own simulator. |
| 8 | Strategy versions coexist? | **Partly** | Tiger `RulesVersion` and `ForwardRecord.VERSION` stamp every row; IBKR ORB/small-cap results carry no version. |
| 9 | Account-wide risk independent of strategy? | **Partly** | `RiskGuard` limits apply to every IBKR order; small caps add stricter daily limits. IBKR and Tiger are separate accounts with separate limits; nothing caps the two together. |
| 10 | Suitable for unattended operation? | **Not yet** | Open: restart recovery (P0-02) built but not yet tried on the real gateway, journal backup (P1-02), real commissions (P1-01), `/resume` on live (P1-04), no outside heartbeat, Mac restart recovery untested, IB Gateway re-login after its weekly reset/2FA. |

## Strategy extensibility: the minimal path

A full strategy registry (common interface, CDI registry, DISABLED/SHADOW/PAPER per strategy) is the clean end
state, but it touches the engine's busiest paths and is **only needed if a second intraday strategy earns a slot**.
Daily strategies (ideas A and B) can be shadowed with a nightly record exactly like `ForwardRecord`, without any
engine change. So the order is:

1. **Done (change C, merged 2026-12-23):** split `BrokerGateway` into `MarketData` (bars, scans, contract details, session hours) and
   `OrderGateway` (place, cancel, close, positions, account). Shadow/research code is given `MarketData` only, so
   it **cannot** submit an order: the compiler enforces it. Characterisation tests first. No behaviour change.
2. **When a daily strategy passes research:** a nightly shadow record per strategy (pattern of `ForwardRecord`:
   version stamp, one CSV row per day, own virtual portfolio, judged once against a fixed pass mark).
3. **Only if a second intraday strategy passes:** a `Strategy` interface wrapping the two existing ones,
   a config list `trader.strategies` with a mode per id (unknown ids rejected at startup), exactly one PAPER at a
   time, a strategy id on journal events. Open positions stay with the engine's bot-owned close-out logic, so
   changing modes can't abandon them.

## Prioritised minimal changes

| | Change | Exists | Missing | Files | Regression risk | Tests | Effort | Before March |
|---|---|---|---|---|---|---|---|---|
| A | Sector momentum research (pre-registered) | `DailyResearch`, `DailyStrategies`, `MonteCarlo`, adjusted daily download | Monthly rotation simulator, 2001-2021 judgement | new `research/SectorMomentum`, `ResearchRunner`, `application.yaml` | Low (research only) | Pure unit tests | 1 session | Yes |
| B | ETF mean reversion research (pre-registered) | The dip rule and simulator | Per-ETF runs, block and Monte Carlo verdict | new `research/EtfStudy`, `ResearchRunner` | Low | Unit tests | 0.5-1 session | Yes |
| C | Split `BrokerGateway` (market data vs orders) | One interface | Compile-time guarantee that shadow code can't order | `broker/*`, IBKR adapter, `SimulatedBroker`, engine/backtest/research wiring | Medium | Characterisation tests of ORB + small-cap order flow first | 1 session | Yes |
| D | Persist executions, restart reconciliation, durable journal (P0-02, P1-01, P1-02) | Order tags, re-adoption of open orders | Fills on disk, partial fills, recovery | IBKR adapter, `TradeJournal`, `Reconciler` | Medium | Restart scenarios on the simulated broker | 2 sessions | Yes, before live |
| E | Mac mini resilience | Compose restart policies, heartbeat, JobWatch | Reboot test, outside heartbeat, Gateway re-login plan | `docker-compose.yml`, `scripts/`, docs | Low | Scripted reboot drill | 1 session | Yes |
| T | Tiger sized for a small account (if Tiger is part of the go-live) | Rules, limits, scorecard | **Done 2026-12-23:** 3-wide, 2 open, max loss / weekly limit USD 250, scorecard capital = the planned live amount (fees ~USD 12 a round trip rule out narrower spreads); rules version now recorded at entry | `docker-compose.yml`, `tiger-trader` StateStore + Main | Medium | `StateStoreTest`, `RulesTest` | done | Yes |
| F | Strategy interface and registry | (see above) | | engine, scheduler, config | High | Characterisation suite | 3+ sessions | Only if an intraday strategy earns it |
| G | Relative-volume labels on the scanner log, collected forward | Scan log, candidate labels, minute history | The label | `history/ScanLog`, `strategy/CandidateLabels` | Low | Unit test | 0.5 session | Nice to have |
| H | Local LLM (Ollama) | none | | | | | | Deferred: no measurable benefit before March; never in the order path |
