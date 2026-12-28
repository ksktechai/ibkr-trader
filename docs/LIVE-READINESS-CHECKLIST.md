# Live readiness checklist (all live trading stays disabled until every line is green and the owner decides)

Status: ✅ exists and tested · 🟡 partly · ❌ missing. "Test" = the failure scenario has an explicit test or drill.

## Capital and scope (owner decisions)

| Item | Status | Notes |
|---|---|---|
| Live capital | ✅ decided | a small amount per broker (Tiger fees make 3-wide spreads the smallest workable size); early losses expected (2026-12-23) |
| Tiger in the go-live | ✅ decided | Monthly spreads only, 3-wide for a small account (paper switched 2026-12-23); same-day stays paper-only and is best left off since 2026-12-24 (credits too small at the right strike) |
| Strategy passed its pre-registered pass mark | ❌ | None yet |
| When to stop | ✅ decided | [Stop rules](STOP-RULES.md) agreed 2026-12-26. ❌ the bots don't enforce them yet: needed before real money |
| IBKR cash account, separate bot user, order-size precautions at IBKR | ❌ | From the earlier review |

## Execution safety

| Item | Status | Where / test |
|---|---|---|
| Kill switch | ✅ | `safety/KillSwitch`, Telegram /pause; tested |
| Bracket-only orders, flatten before close, instrument pinning | ✅ | `RiskGuard`, engine; tested |
| Weekly loss limit | 🟡 | `RiskGuard` per strategy; not persisted across restarts as its own record (computed from journal) |
| Persistent risk limits across restarts | 🟡 | Journal-derived; half-written lines survive; daily backup (P1-02: single writer open) |
| Delayed / stale market data rejected | ✅ | Small caps refuse delayed bars (docs/MARKETDATA.md); ORB: to verify the same check applies |
| Duplicate order prevention | 🟡 | One order per stock per day, bot tags; no idempotency key across restarts |
| Startup reconciliation | 🟡 | Open orders and executions read after every (re)connect, missed fills of the same day booked once, an earlier day it can't account for pauses buying, no new entry before that ([RECOVERY.md](RECOVERY.md)). Open: drill on the real paper gateway |
| Order lifecycle recovery | 🟡 | Entry expiry, cancel-stale backup; crashes mid-order tested on the simulated broker (`RestartRecoveryTest`), not yet on paper |
| Partial fill protection | 🟡 | Final partial entries and exits booked, a stop that sells before the buy ends counted, missing or wrong-sized stops reported (RECOVERY.md); real commissions not read yet (P1-01) |
| Tiger aggregate risk | 🟡 | 1 spread open at a time; weekly limit counts open spreads (2026-12-23). Open: scorecard drawdown gate (8%) is smaller than one spread's worst case (~USD 250): owner decision |
| Unexpected overnight positions | ✅ | 09:20 tidy-up, close-out of bot shares (7 days); Tiger HALTs on unexpected positions |
| `/resume` cannot clear a risk halt on live | ❌ | P1-04 |
| Shadow code structurally unable to order | ✅ | Change C, merged 2026-12-23: `MarketData` vs `OrderGateway`; research, backtests and the SPY forward record take `MarketData` only (guard test `GatewaySplitTest`) |
| No LLM in the order path | ✅ | Deterministic code only |
| Paper/live account guard | ✅ | `AccountCheck` (IBKR), `PaperCheck` (Tiger, hard gate) |

## Operations (Mac mini)

| Item | Status | Notes |
|---|---|---|
| Broker reconnection | 🟡 | Reconnect + heartbeat alerts, and since 25 Dec 2026 an alert and no buying when the gateway is up but has lost IBKR ([RECOVERY.md](RECOVERY.md#when-the-gateway-loses-ibkr)). Tested on a stand-in gateway only; ✅ once seen on the real one |
| IB Gateway authentication / weekly re-login | ❌ | Plan needed (IBKR resets daily, asks for 2FA periodically) |
| Mac mini restart recovery | 🟡 | Drill done 2026-12-25 with nothing held: Docker starts at sign-in, all five containers came back, the bot connected and kept its journal. Open: a restart while holding shares; after a power cut someone must sign in |
| Network / power interruption | 🟡 | Energy setting "start up after power failure" (owner); network drop = reconnect path |
| Independent heartbeat (outside the Mac) | 🟡 | Built on 27 Dec 2026 ([IM-HERE.md](IM-HERE.md)). ✅ after the practice alarm in that guide has reached the phone |
| The Mac never sleeps | ✅ | It did until 26 Dec 2026, up to 25 minutes at a time. Off since that evening (`sudo pmset -a sleep 0`); the night after had no pauses |
| Emergency alerts | ✅ | Telegram + JobWatch / Watchdog "expected work missing" |
| Daily broker reconciliation | 🟡 | IBKR paper vs backtest daily (16:20 NY); broker-statement reconciliation not yet |
| Backup and recovery of data volumes | 🟡 | Backup app: daily to Google Drive, checksums compared ([BACKUP.md](BACKUP.md)). First real runs 2026-12-24. Copy downloaded, unpacked and checked 2026-12-25. Open: put one back into a running installation |
| Disk-full protection | ✅ | Log caps, `scripts/free-disk.sh` |

## Evidence

| Item | Status |
|---|---|
| Scorecard gates passed at live size (Tiger) | ❌ (collecting) |
| Small-cap paper verdict | ❌ (blocked by delayed data until real-time is active) |
| Tiger option quote age | ❌ BLOCKER: not verified. Needs the quote study (10+ sessions) to show the quotes are live, docs/TIGER-TRADER.md |
| Paper fills and fees match the backtest | ❌ (no fills yet) |
