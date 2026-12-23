# March 2027 roadmap (conditional go-live)

Decided by the owner on 2026-12-23: a small live amount per broker; **Tiger options are part of the go-live**. The owner expects early losses and
starts small on purpose: the aim is to learn how far the system can go, not to earn from day one. Every strategy
must still be sized so it works at USD 1,000 (or say plainly that it needs USD 2,000).

Go-live is **conditional**: a strategy goes live only if it passes its pre-registered pass mark. "Nothing passed"
is a valid March outcome; then live stays off and paper continues.

## Effort split (from the external review, adopted)

Strategy profitability research 35% · execution safety and capital protection 25% · strategy extensibility 15% ·
Mac mini resilience 15% · monitoring and reporting 10%.

## What USD 1,000 means (read before March)

- **Costs vs profit.** Market data costs about USD 174/yr (IBKR real-time ~USD 14.50/month) plus Tiger's option
  quote subscription. At USD 1,000, a strategy needs roughly 17%+ a year just to cover data. Treat USD 1,000 as a
  live test of the plumbing with a small expected cost, and scale only after live results match paper.
- **IBKR cash account:** about one intraday round trip a day on settled cash, no shorting, no leverage. Hence one
  active IBKR paper strategy.
- **Tiger:** the paper spreads are 5 wide (USD 500 max loss, up to 3 open). At USD 1,000 they must be about 1 wide
  (~USD 100 at risk), 1-2 open, weekly loss limit ~USD 100. Fees (~USD 3-4 a round trip) are a far bigger share of a
  ~USD 20 credit, so this is effectively a new strategy: switch paper to the live sizing early (owner OK needed,
  rules version bump, scorecard restarts) so March judges what will actually trade.

## Timeline

| When | What | Gate |
|---|---|---|
| Dec 2026 (this week) | Docs; research A (sector momentum) and B (ETF mean reversion) built; change C on a branch | A/B pre-registered (`e0aa23d`) before any code |
| Late Dec | Owner runs A/B (one command); verdicts recorded, rejected or not | Pass marks in docs/STRATEGY-RESEARCH.md |
| Late Dec / early Jan | C merged after a clean session; Tiger live-size decision (T); Mac reboot drill (E) | Owner OK for C and T |
| Jan | D: fills persisted, restart reconciliation, durable journal; outside heartbeat | Restart scenarios pass |
| Early Feb | Small-cap paper verdict (4-6 weeks of real-time data) | docs/SMALLCAP.md |
| Feb | If A or B passed: nightly shadow record. Live-readiness checklist worked through | docs/LIVE-READINESS-CHECKLIST.md |
| Mid/late Mar | Tiger scorecards (same-day: 60 days; monthly: 30 spreads + 12 weeks, at live size if T done) | Scorecard gates |
| Late Mar | **Readiness assessment.** Live only for strategies that passed, at minimum size, IBKR cash account + separate bot user | All checklist items green, owner decision |

## Not before March

Strategy registry (unless an intraday strategy passes), automated Reddit ingestion, local LLM, more strategy
families than A and B, stocks-in-play ORB (data not available; collect relative volume forward instead).
