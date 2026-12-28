# March 2027 roadmap (conditional go-live)

Decided by the owner on 2026-12-23: a small live amount per broker; **Tiger options are part of the go-live**. The owner expects early losses and
starts small on purpose: the aim is to learn how far the system can go, not to earn from day one. Every strategy
must still be sized for a small account.

**Changed on 2026-12-26:** options are no longer part of the March decision, and most likely no real money goes in then: [stop rules](STOP-RULES.md).

Go-live is **conditional**: a strategy goes live only if it passes its pre-registered pass mark. "Nothing passed"
is a valid March outcome; then live stays off and paper continues.

## Effort split (from the external review, adopted)

Strategy profitability research 35% · execution safety and capital protection 25% · strategy extensibility 15% ·
Mac mini resilience 15% · monitoring and reporting 10%.

## What a small account means (read before March)

- **Costs vs profit.** Market data costs about USD 174/yr (IBKR real-time ~USD 14.50/month) plus Tiger's option
  quote subscription. On a small account, a strategy needs a good yearly profit just to cover data. Treat it as a
  live test of the plumbing with a small expected cost, and scale only after live results match paper.
- **IBKR cash account:** about one intraday round trip a day on settled cash, no shorting, no leverage. Hence one
  active IBKR paper strategy.
- **Tiger (corrected 2026-12-23):** Tiger fees are about **USD 12 a round trip** (USD 6.05 to open two legs on paper),
  not the USD 3-4 first estimated. Measured on the 22 Dec SPY chain: 1-wide spreads collect ~USD 20 (fees 60%+: they
  lose money even on winners), 2-wide ~USD 46 (26%), 3-wide ~USD 64 (19%), 5-wide ~USD 105 (11%). Owner's choice:
  **3-wide monthly spreads for a small account** (worst case ~USD 240 each, 1 open, weekly limit USD 250),
  switched on paper on 2026-12-23 so March judges the version that would trade. **Same-day spreads stay paper-only,
  outside the live plan**: at the right strike they collect only ~USD 26-30 even at 5 wide, against ~USD 12 of fees (corrected 2026-12-24).

## Timeline

| When | What | Gate |
|---|---|---|
| Dec 2026 (this week) | Docs; research A (sector momentum) and B (ETF mean reversion) built; change C on a branch | A/B pre-registered (`e0aa23d`) before any code |
| Late Dec | Owner runs A/B (one command); verdicts recorded, rejected or not | Pass marks in docs/STRATEGY-RESEARCH.md |
| Late Dec / early Jan | C merged after a clean session; Tiger live-size decision (T); Mac reboot drill (E) | Owner OK for C and T |
| Jan | D: fills persisted, restart reconciliation, durable journal; outside heartbeat | Restart scenarios pass |
| Early Feb | Small-cap check after 4-6 weeks of real-time data: is something broken? Real money needs 100 paper trades and two more tests | [STOP-RULES.md](STOP-RULES.md) |
| Feb | If A or B passed: nightly shadow record. Live-readiness checklist worked through | docs/LIVE-READINESS-CHECKLIST.md |
| Mid/late Mar | Tiger scorecards (same-day: 60 days; monthly: 30 spreads + 12 weeks, at live size if T done). **Found 2026-12-25: with one spread open at a time, 30 spreads take well over a year. Decided 2026-12-26: options are not part of the March decision ([STOP-RULES.md](STOP-RULES.md))** | Scorecard gates |
| Late Mar | **Readiness assessment.** Live only for strategies that passed, at minimum size, IBKR cash account + separate bot user | All checklist items green, owner decision |

## Not before March

Strategy registry (unless an intraday strategy passes), automated Reddit ingestion, local LLM, more strategy
families than A and B, stocks-in-play ORB (data not available; collect relative volume forward instead).
