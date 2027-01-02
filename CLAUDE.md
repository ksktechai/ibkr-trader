# CLAUDE.md: taihoro-trader

Rules-based IBKR day-trading bot: opening range on fixed large stocks, or small-cap gappers from IBKR's scanner
(paper). Read README.md first.
In the private repo, a new session also reads private/HANDOVER.md; the folder private/ is never published.
Setting up a new copy: follow docs/GETTING_STARTED.md step by step. In a copy, the person running it is the owner;
"Current status" below is the original author's history.

## Non-negotiables
- **Never weaken a safety check without the owner's explicit OK in chat**: RiskGuard, ModeGuard, KillSwitch,
  bracket-only orders, flatten before close, instrument pinning (US listing ARCA/NASDAQ/NYSE + USD), the
  weekly loss limit.
- **Only the owner switches a symbol to `live: true`.** New symbols are backtest-only (`live: false`) until the owner
  agrees in chat. Scale-out exits are backtest-only (live orders stay brackets).
- **No LLM or AI call in the order path.** Strategy and risk are deterministic code.
- **Never place, modify or cancel orders on the live account** from a dev session. Paper only, and only through the
  app itself. The connection check (`CHECK_ONLY=true`) is read-only: keep it that way.
- Never print, log or commit credentials. Secrets live in `secrets/` (gitignored) and are read from files.
- Every change to strategy/risk/engine comes with tests. `mvn test` must pass before committing.

## Conventions
- Java 21, Quarkus 3.x, Maven, group `nz.co.ksktech`, `@ConfigMapping` for config.
- Pure logic (strategy, sizing, risk) stays free of I/O and clocks so the backtest can reuse it.
- Logging: `>>> [corrId]` on the way in, `<<< [corrId]` on the way out. Plain console logs by default (LOG_JSON=true for JSON); every Telegram message is also logged under `taihoro.bot`.
- External HTTP tested with WireMock, offline.

## Current status and next tasks
Built: live engine (paper), IBKR adapter (compiles against TWS API 10.50.02; verified connect, account, history),
order alerts, entry expiry, half-day/holiday handling, reconnect + heartbeat, wire logging, backtest runner.
1. ORB setup (docs/STRATEGY.md, "Opening-range paper setup"; paper ran small caps instead from 2026-12-21):
   5-minute range, no target, USD 60 risk. Compare paper fills and fees with the backtest.
   3-year backtest (Dec 2023 - Dec 2026): +714 USD, but settings were tuned on 2026; 2024-25 alone lost ~390 USD.
   No reliable edge. SOXS backtest-only since 2026-12-21. SQQQ added backtest-only (inverse: true) 2026-12-22;
   every backtest report now compares up/down-market variants ("down-day mode", docs/STRATEGY.md).
   Result (run 2026-12-21, 3 years): down-day mode +60 vs +219 trading normal stocks every day: rejected. Sitting out
   down days: +172, max DD 372 vs 554, same per-trade result: not adopted (less risk, less profit, no clear win).
   Inverse ETFs on down days: 16 trades, -36. Including SOXS/SQQQ in the universe costs money (+38 vs +219).
   Research track: daily bars with a locked test (docs/RESEARCH.md, RESEARCH=true). Train 2022-24, test 2025-26 once.
   Small-cap track (docs/SMALLCAP.md, TRADER_STRATEGY_KIND=smallcap): IBKR scanner for gappers, long-only break of
   the premarket high. 4-6 week forward paper test judged on data/smallcap/*.csv. Scanner picks are approved by
   RiskGuard for one day only (ARCA/NASDAQ/NYSE, USD); ModeGuard refuses smallcap in LIVE. Owner approved this RiskGuard change in chat on 2026-12-21. Untested against real IBKR scanner output so far.
   2026-12-21: first live scan worked, but the account had DELAYED data (bars ~15 min behind). The bot now refuses
   to trade on delayed bars (docs/MARKETDATA.md). Owner to subscribe to real-time US data and share it with paper.
   Small caps: up to 10 filled trades/day, 20 orders/day, USD 120 daily loss stop, one order per stock per day
   (owner approved 10/day in chat 2026-12-21). ORB keeps risk.max-trades-per-day = 1.
   Daily paper-vs-backtest comparison (docs/RECONCILE.md): 16:20 NY and /compare, read-only, data/reconcile/.
   2026-12-21 external review (ChatGPT, branch safety/review-p0, merged): fixed P0-01 (close-out marked done
   too early), P0-03 (global cancel / sell-everything; now bot-owned only, sell after cancel confirmed, never more
   than the bot bought), P0-04 (account check: paper IDs start with "D", allow-list required for live). Unknown
   trading hours now assume a 13:00 close.
   BEFORE LIVE, still open from that review: P0-02 durable order/execution reconciliation on restart (bot orders
   are tagged `taihoro` and re-adopted via reqOpenOrders, but executions/fills are not persisted), P1-01 partial
   fills and P&L from executions + real commissions, P1-02 journal durability (SQLite, backups, single writer),
   P1-03 halts/gaps and live-specific hard limits, P1-04 /resume must not clear a risk halt on live, P1-05 IBKR
   adapter build in private CI.
   Overnight protection (2026-12-22): bracket stop + target are GTC; 09:20 tidy-up reports bot shares carried
   overnight and cancels bot orders for symbols no longer held; close-out sells bot shares from the last 7 days.
   Candidate log labels (not rules) since 2026-12-21: ISIN country, QQQ vs 20-day average, premarket-high time.
   Also (2026-12-22, from Dave Mabe): vol_vs_avg_day, likely_halts (5+ min gaps after the open), and a 16:15 NY
   movers review (data/review/DATE.csv: top 25 gainers vs what the bot watched).
   Owner chose to log, not filter, Chinese/Cayman/BVI/HK gappers; decide on a filter from the data.
   2026-12-22 (from Part Time Larry / Hacking the Markets): scanner log of every raw row (data/scans/), 1-min bar
   history of every scanned US stock at 16:30 NY with an 08:00 catch-up (data/history/), weekly summary Fri 16:40
   NY and /week (data/weekly/). Read-only. Goal: our own small-cap history to backtest on (docs/HISTORY.md).
   Virtual trades (2026-12-22): after the history capture, every scan candidate replayed on its own with the
   small-cap rules and none of the daily limits (data/virtual/), in the weekly summary too. Works on delayed data:
   paper can't trade until a real-time US data subscription (US Securities Snapshot + US Equity and Options
   Add-On Streaming, non-professional) is active and shared with the paper account.
   Tiger Brokers (2026-12-22): for options research on a Tiger account (no IBKR options permission needed). tiger-collector/ is a
   separate Java 21 project and container (profile "tiger"; Tiger's SDK clashes with Quarkus), read-only: daily
   15:30 NY option chains of a 13-symbol watchlist (SPY,QQQ,IWM,NVDA,TSLA,AAPL,MU,AMD,AMZN,MSFT,
   INTC,SOXL,NBIS since 2026-12-22, owner OK) to data/options/ (docs/TIGER.md). A test forbids order code in it. Next, only
   with the owner: a defined-risk options strategy, a backtest on the saved chains, then Tiger paper trading.
   Build/test: cd tiger-collector && mvn test. Needs Tiger's API "Option L1" data (usOptionQuote);
   without Nasdaq Basic the SPY/QQQ price is Tiger's free delayed quote. Settings come from the
   downloaded secrets/tiger_openapi_config.properties (Demo account); a licence name the SDK (2.7.7)
   doesn't list falls back to its default, which works.
   Tiger PAPER trader (2026-12-22, owner asked in chat): tiger-trader/ (separate project, profile "tiger-trader",
   docs/TIGER-TRADER.md). Put credit spreads on SPY, QQQ, IWM (owner OK 2026-12-22; was SPY only): one per
   symbol, at most 3 open (MultiTrader, state-SYMBOL.properties, shared trades.csv and weekly limit). Index ETFs only
   (Rules.ALLOWED) until an earnings filter exists for single stocks. Per spread: ~30 delta, 30-45 days, 5 wide (IWM 3), credit >= 20% of width, max
   loss USD 500, only above the 20-day average; exits at 50% profit, 2x credit loss, 21 days left; weekly loss
   USD 500. Legs one at a time (long first in, short first out), limit orders only, HALT on unexpected positions or
   unconfirmed cancels. PaperCheck (17-digit ID + accountType PAPER) is a hard gate: never add a live switch
   without the owner. Smoke test (SMOKE_TEST=true) only outside US hours. 2026-12-22 02:23 NY: CHECK OK (daily bars work,
   20-day avg 720.17) and SMOKE TEST OK (single-leg place/cancel works). Multi-leg VERTICAL is accepted on paper but
   was Invalid: Tiger wants SELL + positive price for a credit spread, and rejects unrealistic prices. First live
   paper session 22 Dec 2026, 8 pm IST. Build/test: cd tiger-trader && mvn test.
   Same-day (0DTE) strategy (owner OK 2026-12-22): SameDayTrader + SameDayRules, OFF unless TIGER_SAMEDAY_ENABLED=true (owner switched it on 2026-12-22).
   SPY/QQQ/IWM, 10:30-11:00 NY on an up morning (price > today's open), put spread expiring today, short ~17.5 delta
   (12-25), 5 wide (IWM 2), credit >= 0.55, TP 50%, stop at 2x credit, hard close 15:45, one per symbol/day, USD 150
   daily loss. Own records (data/tiger-trader/sameday/), checks every minute; owns positions expiring within 3 days,
   weekly owns the rest (reconcile split). Legs, not combo, until combo pricing is smoke-tested. Option quotes are
   taken lazily (grab on a permission error, retry once) in trader and collector, as they overlap at 15:30-15:45.
   2026-12-22 (from a ChatGPT strategy review, owner OK): both Tiger bots judge on real prices (fill floor = full
   min credit; take profit/stop on short ask - long bid, mid only when quotes are too wide: CloseCost). Collector adds
   same-day chains of SPY/QQQ/IWM at 10:30, 11:00, 13:00, 15:00 NY (data/options/DATE/intraday/). Friday 16:10 NY
   scorecard (Scorecard: stressed USD 12/spread, vs TIGER_SCORECARD_CAPITAL_USD 10000): monthly 30 spreads/12 weeks,
   PF 1.35, DD 8%; same-day 60 days, PF 1.30, DD 6%. The 30-45 day strategy is called "monthly spreads" in docs.
   Rules fingerprint (RulesVersion, owner OK 2026-12-22): every Tiger trade row ends with a `rules` version (settings
   without the travel pause + RulesVersion.REVISION); the scorecard counts only the current version. BUMP
   RulesVersion.REVISION whenever entry/exit logic changes in a way the settings don't show.
   First paper session 2026-12-22: SPY 715/710 (credit 1.35) and QQQ 657/652 (1.47) for 29 Jan opened at 10:04 NY;
   same-day skipped (down morning). Fixes after it: Tiger delayed quotes limited to 10/min across the account, so
   the collector spaces them 12 s and both retry after 61 s on "rate limit" (RateLimit); real-time stock quotes are
   asked once, then delayed only. scripts/report.sh reads the Tiger trader's /app/data/tiger-trader. Open: IBKR
   error 322 (account summary limit) at 16:20 NY made the reconcile skip its balance line.
   2026-12-23 (owner OK, from Reddit posts): range-breakout study (BACKTEST_STUDY=range, RangeBreakoutStudy +
   RangeStudyReport; IWM/SPY/QQQ 15-min range both ways, 4 pre-registered variants, train <2025, test 2025+, PASS needs
   train+test avg R > 0, 50+ test trades, Monte Carlo 5% > 0; docs/STRATEGY.md). Honesty checks: MonteCarlo (weeks
   resampled, fixed seed) + Benchmark (hold SPY) in the backtest report and the Tiger scorecard (MC 5% gate once the
   sample is complete). Alerts: Tiger Watchdog thread, IBKR JobWatch in TradingScheduler, collector shortfall WARNINGs.
   Range study result (run 2026-12-23): 1 of 12 PASS (QQQ up-only, test +0.108R, train only +0.015R); his IWM rules no
   edge (-0.011R/-0.006R). Up-only best everywhere only in 2025-26 (SPY +24%): likely market drift. By year QQQ up-only lost in 2022 (-0.036R), most profit 2025: dropped. Post-hoc only: SPY chart exit positive all 5 years (~+0.05R), failed the cautious check, needs future data.
   SPY forward record (owner OK 2026-12-23): ForwardRecord, 16:25 NY + 08:05 catch-up, data/forward/spy-chart-exit.csv,
   no orders; judged once at 125 trades: avg R and MC 5% > 0 at 0.03/share stressed cost, else drop. Weekly summary line.
   2026-12-23 enhancement programme (external review): Phase 1 docs (ARCHITECTURE-GAP-ANALYSIS, STRATEGY-RESEARCH,
   MARCH-2027-ROADMAP, LIVE-READINESS-CHECKLIST, STRATEGY-COMPARISON, STRATEGY-EXTENSIBILITY). Owner decisions on live capital
   and Tiger in the go-live: see the roadmap. Research A (sector momentum) and B (ETF mean reversion) pre-registered in
   e0aa23d on unexamined 2001-2021 BEFORE any code; judge only on those pass marks. Change C (split BrokerGateway into
   market data vs orders) on branch safety/split-gateway, merge only with owner OK after a clean session.
   A/B RESULT (run 2026-12-23): A FAIL (A1 +6.4%/yr vs SPY +7.8%, 3/7 blocks, MC -3.8%; A2 trend filter info only),
   B FAIL (SPY avg +0.16%/trade but MC cautious -0.11%, return/DD half of buy-hold). No shadow slot; registry not needed.
   C MERGED to main 2026-12-23 (owner OK): broker/MarketData (12 read-only methods) + broker/OrderGateway (12), BrokerGateway extends
   both (adapters unchanged; IBKR adapter compiled against TwsApi.jar 10.50). ResearchRunner, BacktestRunner and the
   forward record take MarketData only (GatewaySplitTest); exact ORB/small-cap brackets pinned by characterisation tests.
   Tiger LIVE-SIZE paper (owner OK 2026-12-23): fees ~USD 12 a round trip (not 3-4) rule out 1-wide spreads; monthly
   now 3-wide SPY/QQQ/IWM, max open 2, max loss + weekly limit USD 250, scorecard capital = planned live amount; same-day unchanged,
   paper-only, own scorecard capital (TIGER_SAMEDAY_SCORECARD_CAPITAL_USD 10000). StateStore records the rules
   version at ENTRY (opened_rules); the two 5-wide spreads of 22 Dec close as opened-before-2026-12-23.
   2026-12-23 quant review (ChatGPT, reproduced here: ORB best-5 removal -318.78/-606.49, QQQ up-only at USD 1,000
   whole shares ~USD 646, sector cost variants 4,358/2,967 all CONFIRMED). Tiger: TIGER_TRADER_MAX_OPEN 1; weekly
   limit counts open spreads (OpenMarks, open spreads checked first, new spread marked with its fees, unpriced open
   spread blocks entries); RulesVersion.REVISION "2026-12-23 weekly limit counts open spreads". Open owner decision:
   scorecard DD gate 8% < one spread's worst case (~USD 250). Break-even win rate ~87.5% with fees.
   2026-12-24 (owner OK): Tiger's greeks/IV are FROZEN all day (never use them intraday): LiveDelta (put-call parity +
   Black-76 from bid/ask, applied in TigerApi.chain) feeds both strategies; EarlyClose = NYSE half days: no same-day trade,
   monthly checks stop 13:00. REVISION "2026-12-24 delta from live prices, no same-day trade on half days". Same-day: owner
   advised to set TIGER_SAMEDAY_ENABLED=false; right-strike credits ~0.26-0.30 at 5 wide (22 Dec) < 0.55 minimum.
   Re-judge after a few weeks of saved chains. Both 22 Dec spreads were picked with the frozen delta; they run on.
   2026-12-24 (owner OK): check.sh data also asks for live quotes of SPY/AAPL/IBM (MarketData.quoteAccess, QuoteProbe,
   check run only); not yet seen against the real gateway. Bars still decide.
   2026-12-24 review of delta + scorecard (merged to main 2026-12-24, owner OK):
   LiveDelta.assess fails closed (3 clean agreeing strikes, no duplicates/mixed expiries), ChainMoves (frozen chain, 30 s),
   exact mid credit, vendor delta dropped in TigerApi.quotes, quote times logged only. 8% gate unchanged. REVISION "2026-12-24b ...".
   Follow-up review 2026-12-24 (tiger/review-followup, merged to main 2026-12-24, owner OK): Scorecard accounting 2 (abandoned entries are not
   spreads, their money counts; stress per executed order; V1 kept), entries.csv, QuoteStudy/QuoteLook (quotes/DATE.csv,
   check.sh quotes; report needs 10 sessions), Settings ([settings] log lines). No entry/exit rule changed: REVISION stays.
   Quote age UNVERIFIED = live-readiness blocker. Second round (same branch): Position.SETTLING (booked only when every
   commission is known, Settlement, order ids in the state file) and PENDING_EXPIRY (same-day long put left to expire: booked after
   account + shares + close agree); quote study compares within a session only, coverage apart from agreement, mark times too.
   Third round, review of f1f5326 (tiger/settlement-identity, merged to main 2026-12-24, owner OK): settlement_id (StateStore, last column of
   trades.csv; booked once, provisional P&L excluded once booked, atomic journal write), zero commission needs two explicit zeros
   on different NY days, answers checked for order id and fill, confirmed vs incomplete account answers (same-day only; monthly
   reconcile still treats an incomplete list as none, but logs it), FILLED_ORDERS evidence for expiry. Same-day stays off.
   Fourth round, review of ad1d878 (tiger/execution-validation, merged to main 2026-12-24, owner OK): Broker.OrderState.proof (this order, exact
   quantity; else STUCK, never resent), OrderRefused vs unclear send failures, exact quantity at settlement (Discrepancy = HALT),
   old rows matched only when neither side has an id, complete OCC/explicit contract parsing. After a HALT the account is
   compared again. If Tiger ever leaves the id out of a single-order answer, the first order HALTs: smoke test shows it.
   Fifth round, review of 01ef4ec (tiger/contradictory-evidence, merged to main 2026-12-24, owner OK): Executor.Watch keeps the most ever filled (too much,
   or a quantity going down, is never settled by a later answer), price with 0 filled = sign of a fill, TigerApi.refused is a list of
   documented reasons (else STUCK). Own finding: OkHttp inside Tiger's SDK resent a request 3 times on a dropped connection:
   SendOnce (network interceptor) lets a place_order out once. No strategy rule changed: REVISION stays.
   Sixth round (tiger/commission-evidence, merged to main 2026-12-24, owner OK): a commission with 0 filled is a sign of a fill too (Broker.tracesOfAFill). Commission
   now in the order log lines and the smoke test: must be 0 on unfilled orders, else every unfilled order HALTs.
   Seen 2026-12-24 (market closed): price and commission 0.0 on pending and cancelled orders. Seventh round (tiger/smoke-evidence, merged
   to main 2026-12-24, owner OK): SmokeTest.roundTrip remembers any sign of a fill and always cancels a working order; smoke test only.
   Exit study (tiger/exit-study, merged to main 2026-12-24, owner OK): ExitStudy, log only, price-only Feed (no order methods), docs/EXIT-STUDY.md
   registered before any result: current vs no stop vs hold to expiry day; weekly practice spreads per symbol are judged, the bot's own only
   shown. Judged once at 60 spreads/30 entry weeks/10 stops in 3 weeks (~9 months). Never add variants or move pass marks. REVISION stays.
   Restart recovery, P0-02 (safety/restart-recovery, merged to main 2026-12-24, owner OK; docs/RECOVERY.md): OrderGateway.executions() (reqExecutions, TODAY only from IB Gateway, tag + account),
   FillRecovery (pure), TradingEngine.recover() after every (re)connect, before the close-out and with the heartbeat; each order booked once by its
   number in the journal detail ("order 41": keep that prefix); no new entry until recovered. Torn last journal line set aside. Adapter tried only against
   a fake gateway: paper drill still open. Small-cap exit test registered 2026-12-24 (docs/SMALLCAP-EXIT-TEST.md; 2R/3R/none, never add variants).
   Random-entry test registered 2026-12-24 (docs/RANDOM-ENTRY-TEST.md; same day, any scanned stock, any minute; run with the exit test, never
   before the sample is complete, never add variants).
   Backup app (backup/, profile "backup", docs/BACKUP.md; backup/app, merged to main 2026-12-24, owner OK): separate Quarkus project, volumes read-only, no broker code or
   keys; daily after 18:00 NY to Google Drive with scope drive.file (never widen it), MD5 compared, old copies to the Drive bin (never a permanent delete).
   Build/test: cd backup && mvn test. First real backups 2026-12-24 (OAuth app External, in production). scripts/backup.sh = the same by hand to a folder.
   Also copies reports/DATE.txt (the daily reports with the logs, nothing else from that folder): backup/reports, merged to main 2026-12-24, owner OK.
   One Drive folder per trading day (backup/day-folders, merged to main 2026-12-26, owner OK): loose older copies are moved in, empty day folders go to the bin; keep = newest 14 per bot across folders.
   No database for now: files are the source.
   First real-time session 2026-12-24 (fix/session-24dec, merged to main 2026-12-25, owner OK): RGP -59.94. Found: IBKR refuses the 3rd reqAccountSummary per
   connection even when cancelled, so only ONE buy a day was possible: first fix (reqAccountUpdates) failed on the
   real gateway 2026-12-25: it answers without cash balances. fix/account-standing-request (merged to main 2026-12-25, owner OK): one summary per connection, kept open,
   IBKR pushes changes (~3 min); asked again only after a reconnect. Never go back to one request per lookup.
   reqPnL is in the account's BASE currency: converted with USD:ExchangeRate, else the bot's own figure. DailyLossStop: day ends when
   less than half a full loss is left (engine + SmallCapReplay). Collector: 12:30 snapshot on half days. Tried against a fake gateway only.
   test/ibkr-adapter (merged to main 2026-12-25, owner OK): src/ibkr-test/java = FakeGateway + IbkrBrokerGatewayTest, run with `mvn -Pibkr test` before merging any
   adapter change (every Docker build runs them; GitHub CI can't, no IBKR jar). Put every surprise of the real gateway in FakeGateway first.
   Found by it: after a quick reconnect the old reader threads broke the new connection (stopReader). Part fills (PartFillTest, docs/RECOVERY.md):
   sale before the buy ends gets its result later (0-share EXITED line, "..., result"); checkStops with the heartbeat only alerts, by design.
   chore/rename-ibkr-trader (merged to main 2026-12-25, owner OK): the compose service `trader` is now `ibkr-trader`; volume trader-data, backup file names (trader-DATE)
   and the Java package keep their names on purpose. Never bring back a service called `trader`: two bots on one account.
   Drills 2026-12-25 (docs/restart-and-restore, merged to main 2026-12-25, owner OK): Mac restart OK once Docker Desktop's "start when you sign in" was ticked (five containers back,
   journal kept; needs a sign-in, owner keeps the password); backup of 24 Dec downloaded and unpacked, all 13875 files. Open: restart while holding shares,
   a copy put back into a running installation.
   Website of docs/ (docs/website, merged to main 2026-12-25, owner OK; docs/WEBSITE.md): zensical.toml + .github/workflows/website.yml, publishes only from the public repo.
   Lists in docs/ need a blank line before them and 4 spaces for nested ones, or the site shows them as text. New guides go in the menu too.
   Gateway watchdog (feature/gateway-watchdog, merged to main 2026-12-25, owner OK; docs/WATCHDOG.md): health check inside the ib-gateway container (scripts/gateway/watchdog.sh),
   5 failures -> stops PID 1, Docker restarts it. Limits (weekday 07-17 NY, 3 a day, paper only, answered before) protect the IBKR login: don't loosen them.
   Never give a container the Docker socket for this. Tests: scripts/gateway/watchdog-test.sh; drill on the real gateway: scripts/test-watchdog.sh (passed 2026-12-25, needed the hard-kill fallback).
   Ideas list (docs/ideas, merged to main 2026-12-25, owner OK): docs/IDEAS.md, sixteen ideas parked, ranked (10, 9, 16, 2, 13, 14 first), 2, 9, 10, 13 and 16 done. When the owner says "open the ideas list",
   go through it with them; build an item only after their yes to that item. The wheel was looked at and not adopted.
   Idea 10 (feature/ibkr-link-lost, merged to main 2026-12-25, owner OK; docs/RECOVERY.md): MarketData.linkLostSince/linkBreaks from codes 1100/2110 (lost) and 1101/1102 (back);
   linkUp() guards buying only, NEVER the sale before the close; 1101 = subscriptions gone, so account() starts a new connection; PriceBars drops bars
   with a price <= 0 (a bad yesterday = error). Not yet seen on the real gateway.
   Idea 9 (feature/options-fees, merged to main 2026-12-25, owner OK; docs/OPTIONS-FEES.md): a comparison only. Tiger ~12 a spread = its minimum per ORDER (2.99) x 4; elsewhere ~2-4,
   but only ~5 left per spread on an unchecked estimate. Stay on the paper test; owner may ask Tiger for a plan without the minimum.
   Today-only records (safety/today-only-executions, merged to main 2026-12-26, owner OK; docs/RECOVERY.md): the real gateway forgot the 24 Dec trade on the 25th. UnreadDays (pure) finds
   earlier days with orders and no DAY_SUMMARY; an open question = CHECK message + pause until /resume (once per case), else the day's own result is written.
   Idea 10 seen on the real gateway 2026-12-25 (1100/1102 twice); a held-back buy not yet.
   Idea 16, stop rules for real money (docs/stop-rules, merged to main 2026-12-26, numbers agreed by the owner; docs/STOP-RULES.md): never loosen them during a loss. The numbers are
   shares of the account. Options out of the March 2027 decision; small caps need 100 paper trades + random-entry test + worse fills (idea 13). NOT enforced in code yet.
   Idea 2, premium study (tiger/premium-study, merged to main 2026-12-26, owner OK; docs/PREMIUM-STUDY.md, registered before any result): PremiumStudy, log only, price-only Feed;
   expected swing at entry (at the price, from live option prices) vs real swing to expiry, for the exit study's spreads (ExitStudy.Listener), premium/spreads.csv, Friday message,
   check.sh premium. Judged once at 60 spreads/30 entry weeks. Never move the pass marks. REVISION stays. Tiger's dated closes (closesFrom) not yet tried on the real API.
   CI runs the tiger-trader and tiger-collector tests too since 2026-12-26.
   Before pushing a change to .github/workflows/, parse it as YAML (an unreadable file fails in 0 s and runs no test: 2026-12-27, a step name that began with a quotation mark).
   Holiday bug in the SPY forward record (fix/forward-holiday, merged to main 2026-12-26, owner OK): asked for a holiday, IBKR's intradayBars answers with the day before, so 24 Dec was
   counted again as 25 Dec. ForwardRecord.ownBars: every bar must be from the day asked for; today also needs IBKR's hours. Any new reader of intradayBars must check the dates too.
   scripts/remove-holiday-row.sh (backup first) takes the 25 Dec row out, only after the fixed bot runs. Minute history, virtual trades and the backtest cache were not affected.
   Idea 13, worse fills (report/worse-fills, merged to main 2026-12-26, owner OK; docs/WORSE-FILLS.md, method committed before the code): WorseFills, report only, a second message after the weekly
   summary and with /week (data/weekly/MONDAY-worse-fills.txt): small-cap results since the start with stops 2 and 5 cents lower, paper and virtual apart, plus what missed orders did next.
   No verdict before 100 closed trades (30 missed). Never add other cents or move the counts. HalfDays is for reports about past days only; trading asks IBKR.
   Idea 14, small-cap history test (docs/smallcap-history-test, merged to main 2026-12-26, owner OK; docs/SMALLCAP-HISTORY-TEST.md): PLAN ONLY, pass marks for both stages fixed before any price.
   Code check Oct-Dec 2026 (prints no profit), stage 1 = free 2 years up to 2026-09-30, stage 2 = 36 months before, paid only after a pass and the owner's yes. Massive by REST (free), key in
   secrets/massive_api_key.txt, prices outside every repo (~/google-ai/taihoro-prices), never shown to an AI tool. Never move the marks or try other settings.
   Price download (feature/price-download, merged to main 2026-12-26, owner OK; docs/PRICE-DOWNLOAD.md): price-download/ = separate plain Java project, scripts/prices.sh count|go|status|stop|delete, not in
   docker-compose.yml. 13 s apart (Gate, time saved before sending; Java's own GET repeats switched off: keep that), adjusted=false checked in every answer, no silent holes (Job checks), waits for the
   owner's go on a number they have seen, stops above 40,000. Tried with made-up answers only. Build/test: cd price-download && mvn test, scripts/prices-test.sh. Never ask to see downloaded prices.
   First real count 2026-12-26: 36,144 requests for minutes (Jan 2025 - Nov 2026), about 5.4 days; the owner gave the go the same day. December 2026 needs count + go again from 2 January.
   Code check (feature/history-code-check, merged to main 2026-12-26, owner OK; docs/PRICE-DOWNLOAD.md): package past/ (PastScan, PastDay, CodeCheck; settings only from RegisteredRules), scripts/past.sh check,
   scripts/prices.sh details (exact-day types, delisted list, SEC share counts; secrets/sec_contact.txt). Its output never shows a price, a profit or a loss: keep that. How it counts was registered before any minute price;
   never move the limits. Made-up prices only so far. Next: December, details, the check (January); then stage 1 on its own branch.
   Premarket from 04:00 (fix/premarket-0400, merged to main 2026-12-26, owner OK): US shares trade 21:00-04:00 too since 2026-12-06 and IBKR sends those minutes. SmallCapMomentum.withoutNight:
   only 04:00-09:30 counts for the premarket high and volume, in live, virtual trades, comparison and replays. Night minutes stay saved in data/history/: never filter them in the adapter. Any new
   reader of extended bars must call withoutNight. Not yet seen on the real gateway. Virtual rows saved before the fix keep their old results.
   Ideas 17 to 20 (docs/ideas-pnl-enforcer, merged to main 2026-12-27, owner OK; docs/IDEAS.md): from DBCodez/pnl-enforcer-beta, no code copied. 17 = "I'm here", built. 18 /resume can't undo a loss stop at once (P1-04), 19 deposits are not
   profit, 20 message when a held stock seems halted. The Mac mini slept up to 25 min at a time until 2026-12-26 evening (pmset sleep 0 since): gaps in older logs may come from that.
   Idea 17, "I'm here" (feature/im-here, merged to main 2026-12-27, owner OK; docs/IM-HERE.md): im-here/ = a bash script in its own container (profile "im-here"), bots unchanged. Every 5 minutes it reads
   ibkr-trader:8080/q/health; only a 200 sends an empty POST to Healthchecks.io; not well = silent. Address only from secrets/healthchecks_url.txt, never printed or in process arguments: keep that. Never give it broker keys, bot
   data or the Docker socket. Tests: scripts/im-here-test.sh. Running on the Mac since 2026-12-27 08:34 IST (first real pings, every 5 minutes); practice alarm still open. Healthchecks schedule: */5 8-16 * * 1-5 New York, 15 minutes grace.
   External review of c426e27 (merged to main 2026-12-27, owner OK; all three findings reproduced first). 1 (safety/unfinished-close, docs/RECOVERY.md "Was it sold?"): FLATTENED is written before the sale is sent and counts as
   sold; while its end is unknown (FillRecovery.closesWithoutEnd) the close-out is never "done", never sells again and never cancels its own working sale. releaseUnsentCloses gives the shares back only on proof (2 minutes, today's
   records with the purchase and no sale, read twice, nothing working, link up, shares there): never loosen that. Next morning: CHECK + pause. 2 (fix/price-in-parts): FillRecovery.priceOfTheRest, one minimum fee per order.
   3 (tiger/premium-sessions): TradingDays (NYSE holiday rules, for checking prices only), exactly one close per trading day. Pass marks and REVISION unchanged. Tried with the simulated broker only.
   Follow-up review of f2de181 (fix/unclear-price, merged to main 2026-12-27, owner OK): FillRecovery.priceOfTheRest is empty when the broker's prices can't be true; then the shares are booked, the line ends in ", price not certain"
   (FillRecovery.UNCERTAIN), CHECK + pause once; left out of WorseFills and PaperDay estimates, still counted by the daily loss stop. Never guess a price silently. Owner agrees: from now on collect paper trades, no further bot
   changes unless a session shows a real problem.
   Idea 21 (docs/idea-open-loss, merged to main 2026-12-27, owner OK; docs/IDEAS.md): parked, not built. Worst open loss as an extra line in the Friday options scorecard, message only, gates unchanged. Grids/martingale not adopted.
   Ideas 22 to 25 (docs/idea-real-size, merged to main 2026-12-28, owner OK; docs/IDEAS.md): parked, not built. 22 small-cap results at the real size (report; fix the method before there are many trades), 23 written rules for
   adding money, 24 two questions for the finished trades (stop cut to 6%; more shares traded than the company has), only after 100 closed trades AND the two registered tests, never more questions, 25 protect the shares when their
   stop is gone (today ALERT NO STOP only; must never sell twice; own yes and tests, before real money).
   Before the article (docs/before-article, merged to main 2026-12-28, owner OK): the owner publishes as "Taihoro", no names. Amounts planned for real money, and percentages that give them away, stay out of the public copy;
   invented account numbers only in tests, built from pieces (no 15+ digits in a row). The public scorecard capital is an example (10,000).
   Crypto research (branch research/crypto-c1, owner OK to build 2026-12-28, merged to main 2026-12-29, owner OK; docs/CRYPTO-C1-TEST.md): past prices only. crypto-research/ = separate plain Java project, no network, no broker code: check, step0, run (once). C1 registered in 1cdbf8e before any price;
   Never change Registered.java or the marks after a result. Prices: scripts/crypto-download.sh on the Mac, never in Git.
   C1 RESULT (run once 2026-12-29, docs/CRYPTO-C1-RESULT.md): FAIL, worst fall 25.0% > 15% (untrimmed positions grew to 54%); USD 2,214 vs matched 1,534, but cautious end -3.4%/yr and 5 trades = 91% of the profit.
   Weekend decisions add nothing. Never test a trimmed C1 on these prices: that idea came from the result.
   C2/C3 RESULTS (run once 2026-12-29, owner OK; docs/CRYPTO-C2-C3-RESULT.md): C3 FAIL (USD 877). C2 breakout passed all 5 screen marks (USD 1,703 vs matched 1,294, worst fall 7.7%) but NOT shown: cautious end -0.1% at the
   0.83% level. Say "not proven", never "nearly passed"; no reruns with other seeds, settings or trimming. A forward record without orders needs the owner's yes and would need ~10+ years to prove it.
   Final-day bookkeeping repaired (external review): equity = cash + coins every day (AccountingTest).
   C2 forward simulator (branch crypto/c2-forward on top of research/crypto-c1, merged to main 2026-12-29, owner OK; start approved by the owner the same day: 20-day rule kept, all 32 accounts, no real orders, no automatic promotion; docs/CRYPTO-C2-FORWARD.md, crypto-forward/README.md): separate plain Java project, own compose
   project and storage, public Kraken/Binance prices only (PublicHttp: six GET addresses, never widen it), no key, no order code, Telegram texts only as files. 32 accounts of 1,000 (2 markets x 4 cost models x 4 shares); C2-15 on Kraken
   is primary, never promote a larger share. Rules for quotes were fixed in e3c0b57 before the code; a change = new Settings.VERSION and a new journal. Uses Rule.C2 and Costs from crypto-research, no copy. Kraken sends candles
   with 0 trades: they count as missing. Kraken's API no longer reports fees (0.80% is a dated setting). Starts only with CRYPTO_FORWARD_APPROVED=yes, the owner's yes. Look: crypto-forward/status.sh. After the Mac was off: `start`, never `up`. While it runs, never change Settings or the engine: a new version needs a new journal. First real answers read 2026-12-29 (look only, all four quotes usable); Docker image checked on the Mac 2026-12-29 at 4ed16c0, 1ee458f and e30d3d7, all 8 checks OK (crypto-forward/check-image.sh; again after a change).
   External review of d81e332 (2026-12-29, same branch): each quote is used at once (one failed request never costs another), a purchase never uses money of a sale after its quote (Ledger.mustWait, also in both audits), outage count per
   request in the journal (FAILING/FAILING_OVER), figures stop at the last finished day. Second review of 4ed16c0: a failed daily or hourly candle request is held to 00:55 UTC too (15 minutes after a late start), then missing/missed; the other coin goes on. Third review of 1ee458f: unusable answers count like none, and the 15 minutes are journalled once (LATE_START), so restarts never renew them. Settings.VERSION c2-forward-4. Small offers: rule kept, SmallOffers only measures. Rules, shares, costs unchanged; replay figures identical.
   Tiger (support, 2026-12-29): no crypto orders by API, no crypto bid/ask in Java: out for crypto programs. Backlog, untouched: C4, C5, C6.
   Tiger's SDK takes the quote permission by itself at start (isAutoGrabPermission): switch it off in anything that isn't one of the two Tiger bots.
   Reviews of 29 December 2026, three branches merged to main the same day, owner OK (four independent reviews; no strategy rule, limit or pass mark changed):
   fix/collector-schedule (docs/TIGER.md): the Tiger collector looks at the clock every 30 s (a long wait stood still while the Mac slept: two snapshots lost on the 28th), says every missed snapshot, records what is done in snapshots/DATE.csv, plan in
   plan.csv. fix/append-only-corrections (docs/RECONCILE.md): data/corrections.csv beside the journal, never a change in it; weekly loss limit takes the worse figure of a day.
   EHGO 28 Dec: HALT OVERLAP / EXECUTION UNVERIFIED (Nasdaq halt 09:35:47.380 to 09:40:47, sold in that second): +42.99 stays in the ledger, never a hypothetical loss in its place.
   report/real-size = idea 22 (docs/REAL-SIZE.md, method fixed before the third trade): weekly report, off while TRADER_REAL_SIZE_START_USD/RISK_USD are empty.
   Second stage the same day, owner OK, merged to main: tiger/heartbeat (heartbeat.txt every minute, "open" = spreads that need a price, "ending" = the others; RulesVersion.REVISION unchanged). feature/watcher (watcher/, docs/WATCHER.md): own project, reads
   everything read-only, no key; it starts with a SILENT week, messages only with the owner's yes after it. report/fill-check (fill-check/, docs/FILL-CHECK.md): 18:20 NY, client id 20, orders matched one
   by one with the broker, each traded share counts once, Nasdaq halt list; says which question the broker answered and what is only kept. "Consistent" is never proof. Old executions can't be relied on: what counts is the same evening.
   fix/replay-timing + study/amend-fills: LaterFills (fills version 2) and docs/STUDY-AMENDMENT-1.md, merged as f3fb208 before any result: the three registered tests use only this; Backtester and SmallCapReplay keep their old series with its known faults.
   The runners of the exit, random-entry and stage 1/2 tests aren't built. Not merged: research/ehgo-look (one question, answered).
   report/weekly-page (merged to main 2026-12-29, owner OK; docs/WEEKLY-PAGE.md): scripts/weekly-page.sh gathers the bots' own weekly texts into reports/weekly/MONDAY.md, read-only, no pass marks of its own; what is
   missing says "not available", never 0. The owner runs it on Saturdays. Tiger's yearly price for option data isn't in it yet.
   docs/diagrams-29dec (merged to main 2026-12-29, owner OK): eighteen diagrams, 18 = programs of their own. A new program or time also goes into docs/ARCHITECTURE.md, SCHEDULE.md, index.md and LOGS.md. The row "Fill check" in
   docs/img/trading-day-ist.png was added to the picture itself, not to its design file.
   FREEZE (owner, 2026-12-29): no non-essential engineering any more. Collect paper trades, report results after all costs, step in only when a session shows a real problem. No live trading without the owner's separate explicit yes.
   Direction of 2026-12-30 (docs/direction-30dec, merged to main 2026-12-30, owner OK): research goes on beside the freeze: signal count, stage 1 runner on made-up prices, several ideas simulated without orders. The bots, their limits and every registered test stay. No run of the history test and no live trading without the owner's separate yes.
   Signal count (research/signal-count, merged to main 2026-12-30, owner OK; docs/SIGNAL-COUNT.md): past/SignalCount, signals only, never a profit. Five saved days: baseline 4, gap 15% 6, volume 250,000 5, until 11:30 4, opening range 8, pullback 4;
   12 different stock-days. Nothing adopted; any idea needs a registered test on new days. SGLY 29 Dec: not fillable after the order went out (IBKR's quotes).
   Merged to main 2026-12-30, owner OK, after three independent reviews (the last closed the engineering review at d446f0b):
   Stage 1 runner (research/stage1-runner; docs/STUDY-AMENDMENT-2.md): past/StageOne, StageVerdict, Mornings (shared with the code check). NEVER run on real prices; HISTORY_STAGE1_APPROVED only by the owner, for one run. The code check
   (scripts/past.sh check) is approved once December's prices are there: only the printed "CODE CHECK: PASS" counts, NOT YET also ends with exit code 0. Don't change past/ before stage 1 without a new review. The information account decides nothing. One known label for later: olderOnly counts rows, it doesn't say why one is missing.
   Registrations (docs/registrations-30dec): docs/OPENING-RANGE-TEST.md (once, after stage 1's verdict, not built). Binding: never change a rule, number or mark after a price was seen.
   Weekly report at the real size (docs/REAL-SIZE.md): risk as a percentage (TRADER_REAL_SIZE_RISK_PCT), first day 2026-12-31. Report only.
   Two more tests on past prices (funds, large stocks) were run once each and are closed: nothing adopted. Their code and pages aren't in this copy.
   DFLI, 31 Dec 2026 (safety/stop-not-working, merged to main 2027-01-02, owner OK after eight independent reviews; docs/RECOVERY.md): IBKR's stop never sold although the price was below it; the cause is unknown. Now watchStops()
   every minute: price at/below the stop at a minute's end and fresh later trades = ALERT, cancel, sell ONCE (shared sellStep with the close-out, decision journalled first). What the code holds to, never loosen it: no second sale and no second buy without
   proof of the first one's end (status, IBKR's lasting number permId, executions, reqCompletedOrders); being listed nowhere, time, a day summary or a restart are no proof; "Inactive" isn't an end; an order number can belong to two orders (ORDER NUMBER CONFLICT);
   records that contradict themselves stop buying, cancelling and selling until they fit. An open buy order of an earlier day (OpenEntries) = CHECK + pause; /resume after it is the owner's word, refused (NOT RESUMED) while IBKR lists the order.
   Entry numbers are journalled before sending ("| entry order N": keep that ending). Tried with made-up gateways only: after the next normal paper trade look at finished orders, never place an order for it.
   Review cycle CLOSED (owner, 2 January 2027): back to paper trades, results after costs and March 2027; engineering only when a session shows a real problem.
   Amendment 3 (study/amendment-3, merged to main 2027-01-02, owner OK after an independent review; docs/STUDY-AMENDMENT-3.md): the download of all 24 months ended with six files missing that aren't company shares (IQEE, IQEI in November 2026; ATEST, MTEST, NTEST,
   PTEST in December 2026). Mornings.NO_MINUTES_NEEDED forgives exactly these; any other missing file still gives NOT YET. Written before the code check ran on the finished download. Never add to the list without a new amendment. Stage 1's months have no gap.
   Later, not started: insider/congress cluster buying on daily bars (disclosure date, vs SPY).
   Review's other points (virtual capital ledger, atomic combo orders, IBKR scorecard) not done yet.
2. First paper trades during US hours: confirm fills, alerts, 11:30 expiry and 15:50 flatten in the wire log.
3. Before live: Cash account, separate IBKR bot user, IBKR order-size precautions, and the scorecard gates passed
   (3-4 weeks of paper prove the plumbing only, not an edge).
