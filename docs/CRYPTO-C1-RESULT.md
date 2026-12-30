# Result: following the trend in bitcoin and ether (C1)

**Run once on 29 December 2026, with the rules registered on 28 December ([the test](CRYPTO-C1-TEST.md)). C1 failed: its worst fall was 25%, the limit was 15%.** C1 is closed. C2 and C3 are separate ideas;
they were run later the same day: [their results](CRYPTO-C2-C3-RESULT.md).

**Synthetic execution:** Kraken's prices with Tiger's published fee and an assumed price gap. Nobody could have traded this mix. Past prices only; no order was sent anywhere.

## What it says

| Pass mark, 15% share | Result | |
|---|---|---|
| 1. Ends above USD 1,000, main and doubled costs | USD 2,214 and 2,150 | met |
| 2. Ends ahead of the matched holding | USD 1,534 and 1,533 | met |
| 3. Worst fall at most 15% | **25.0%** | **not met** |
| 4. Ahead in 2018-2022 and in 2023-Sep 2026 | +76.8% against +26.4%; +25.3% against +21.3% | met |
| 5. Ahead in at least 5 of 9 years | 6 of 9 | met |
| Shown: cautious yearly advantage above zero | measured +4.3%, **cautious end -3.4%** | **no** |

**For it:** it was ahead of the matched holding at every cost level tried, also a day late, on Binance's prices, and at all four shares. At 100% it ended at USD 16,990 against 4,584, with a smaller fall.

**Against it**

- **The fall is not a near miss.** The purchases started at 15%, but nothing is trimmed, and by April 2021 the real share was 54%. Then the prices fell. The account was still below its high of May 2021 when the test ended, more than five
  years later.
- **It rests on a few trades.** 27 of 122 round trips made money. The best two, both bought in October 2020, brought USD 743 of the 1,214 profit. Without the best five, 107 is left.
- **The lead got smaller.** Since 2023 it was only 4 points in almost four years, and it was behind in 2023 and 2024.
- **Luck isn't ruled out.** The cautious end is below zero, also at the easier 2.5% level (-2.1%).
- A minimum fee of USD 2 an order would have left almost nothing of the lead at this size (+14). Tiger states no minimum, but we don't know.

**Weekends:** decisions after Monday to Friday closes only did as well (USD 2,218 against 2,214) with 18 fewer trades. The claim that round-the-clock decisions help is dropped.

**The outage check says little:** no trade fell into those three days, so nothing changed.

## What we must not do now

It is tempting to trim the position, so that the share never passes some limit, and test again. That idea came **from this result**, on these prices. A good answer would prove nothing: the fall we know about is the very one it would repair. If
anyone wants it, it is a new fourth idea with a stricter mark, and only new prices could judge it. That would take years.

C2 uses the same sizing and can also hold for months, so it may fail at the same mark (*it didn't; see its result*). C3 holds for 20 days at most. Their settings stay as registered.

## How it was checked

- 3,295 days per coin, one missing day (ether, 12 January 2018). Kraken's published checksum matched. Binance's closes differ by 0.06% on a typical day.
- The rule was written a second time, in another language, apart from the first program. Both give the same results to the cent in all 17 comparisons.
- **One change after the prices arrived, before any result:** 43 hourly candles per coin in Binance's files of February 2018 don't start on the hour. The program had refused them. They are now kept at their true time. Kraken's files, which
  decide the result, weren't affected.

## All four shares, main costs

The share is an initial size. Nothing is trimmed, so the real share moves. Only 15% is judged.

| Planned share | Ends at | A year | Worst fall | Matched holding ends at | Its worst fall | Real share, average / largest | Time with a coin | Round trips | Fees + gap |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 15% | USD 2214 | +9.5% | 25.0% | USD 1534 | 18.4% | 11% / 54% | 60% | 122 | USD 32 + 16 |
| 25% | USD 3296 | +14.6% | 32.3% | USD 1905 | 27.5% | 18% / 69% | 60% | 122 | USD 71 + 36 |
| 50% | USD 6948 | +24.8% | 43.4% | USD 2870 | 44.6% | 31% / 87% | 60% | 122 | USD 242 + 121 |
| 100% | USD 16990 | +38.2% | 56.7% | USD 4584 | 64.7% | 53% / 100% | 60% | 122 | USD 856 + 428 |

## Periods and years at 15% in coins

| Period | C1 | Matched holding | Ahead? | Worst fall C1 | Round trips sold |
|---|---:|---:|---|---:|---:|
| whole run | +121.4% | +53.4% | yes | 25.0% | 122 |
| 2018-2022 development | +76.8% | +26.4% | yes | 25.0% | 61 |
| 2023-Sep 2026 later | +25.3% | +21.3% | yes | 10.1% | 61 |
| 2023-2024 validation | +17.2% | +19.9% | no | 10.1% | 33 |
| 2025-Sep 2026 check | +6.9% | +1.2% | yes | 7.0% | 28 |
| 2018 | -4.9% | -11.6% | yes | 11.1% | 11 |
| 2019 | +15.8% | +6.7% | yes | 10.2% | 9 |
| 2020 | +22.8% | +24.6% | no | 9.6% | 12 |
| 2021 | +39.0% | +17.9% | yes | 23.3% | 17 |
| 2022 | -6.0% | -8.7% | yes | 7.6% | 12 |
| 2023 | +8.6% | +10.4% | no | 5.2% | 15 |
| 2024 | +7.9% | +8.6% | no | 10.1% | 18 |
| 2025 | +4.3% | +0.9% | yes | 4.9% | 18 |
| 2026 (to Sep) | +2.4% | +0.3% | yes | 2.2% | 10 |

## Compared with buying and holding, main costs

| Share in coins | C1 | Bitcoin | Ether | Half and half | Cash |
|---:|---:|---:|---:|---:|---:|
| 15% | USD 2214, fall 25% | USD 1756, fall 36% | USD 1394, fall 42% | USD 1575, fall 39% | USD 1000 |
| 25% | USD 3296, fall 32% | USD 2260, fall 48% | USD 1656, fall 54% | USD 1958, fall 50% | USD 1000 |
| 50% | USD 6948, fall 43% | USD 3521, fall 64% | USD 2313, fall 69% | USD 2917, fall 65% | USD 1000 |
| 100% | USD 16990, fall 57% | USD 6041, fall 81% | USD 3626, fall 94% | USD 4833, fall 88% | USD 1000 |

## Falls

The last two columns draw blocks of 60 days again 10,000 times: the past in another order.

| Share | Worst fall | From | Lowest on | Back at the old high | Typical worst fall redrawn | Chance of more than 15% |
|---:|---:|---|---|---|---:|---:|
| 15% | 25.0% | 2021-05-11 | 2022-11-09 | not yet | 24.1% | 86% |
| 25% | 32.3% | 2021-05-11 | 2022-11-09 | 2025-08-12 | 31.9% | 100% |
| 50% | 43.4% | 2021-05-11 | 2022-11-09 | 2024-03-06 | 45.6% | 100% |
| 100% | 56.7% | 2021-05-11 | 2022-11-09 | 2024-02-28 | 63.8% | 100% |

## Other costs

What the account ends at. In brackets: ahead of or behind the matched holding.

| Costs per side | 15% | 25% | 50% | 100% |
|---|---:|---:|---:|---:|
| main: Tiger 0.10% + gap 0.05% | USD 2214 (+680) | USD 3296 (+1391) | USD 6948 (+4079) | USD 16990 (+12407) |
| doubled: 0.20% + 0.10% | USD 2150 (+617) | USD 3142 (+1238) | USD 6325 (+3457) | USD 14259 (+9675) |
| Tiger 0.10% + gap 0.02% | USD 2227 (+693) | USD 3328 (+1423) | USD 7080 (+4210) | USD 17597 (+13014) |
| Tiger 0.10% + gap 0.10% | USD 2193 (+659) | USD 3244 (+1339) | USD 6734 (+3865) | USD 16025 (+11442) |
| Tiger 0.10% + gap 0.25% | USD 2130 (+597) | USD 3093 (+1189) | USD 6131 (+3262) | USD 13451 (+8866) |
| Tiger 0.10% + gap 0.50% | USD 2029 (+497) | USD 2856 (+954) | USD 5244 (+2378) | USD 10054 (+5469) |
| Tiger 0.10%, at least USD 1 + gap 0.05% | USD 1898 (+368) | USD 2959 (+1056) | USD 6628 (+3759) | USD 16482 (+11898) |
| Tiger 0.10%, at least USD 2 + gap 0.05% | USD 1538 (+14) | USD 2514 (+615) | USD 5955 (+3088) | USD 15418 (+10834) |
| Kraken waiting 0.40% + gap 0.05% | USD 2089 (+556) | USD 2996 (+1092) | USD 5759 (+2891) | USD 11971 (+7386) |
| Kraken immediate 0.80% + gap 0.05% | USD 1934 (+403) | USD 2638 (+738) | USD 4488 (+1623) | USD 7523 (+2937) |

## How sure is it?

Yearly advantage over the matched holding. Only the 15% row counts, at the 0.83% level.

| Share | Measured | Lowest 0.83% | Lowest 2.5% | Highest 2.5% | Return per unit of swing: C1 / matched |
|---:|---:|---:|---:|---:|---:|
| 15% | +4.3% | -3.4% | -2.1% | +11.8% | 0.77 / 0.65 |
| 25% | +6.5% | -4.4% | -2.7% | +17.5% | 0.82 / 0.65 |
| 50% | +10.6% | -6.6% | -4.1% | +28.2% | 0.88 / 0.65 |
| 100% | +16.2% | -10.7% | -6.3% | +44.4% | 0.91 / 0.65 |

## Do weekend decisions add anything?

| 15% in coins | Ends at | Worst fall | Round trips |
|---|---:|---:|---:|
| Decisions every day | USD 2214.09 | 25.0% | 122 |
| Decisions after Monday to Friday only | USD 2218.24 | 23.5% | 104 |

Weekend decisions changed the result by -0.02% a year; cautious end (2.5%) -1.48%. **The claim that they help is dropped.**

## Checks (can't turn a fail into a pass)

| 15% in coins | Ends at | Matched holding |
|---|---:|---:|
| As registered | USD 2214.09 | USD 1534.02 |
| Orders one day late | USD 2182.06 | USD 1522.31 |
| Without the best week (from 2021-05-03, +11.6%) | USD 1984.65 | |
| Without the best year (2021, +39.0%) | USD 1593.08 | |
| No decisions for three days from 2021-05-17 (start of the worst week, -16.3%) | USD 2214.09 | USD 1534.02 |
| On Binance's USDT prices | USD 2200.73 | USD 1534.05 |

In the 15% run 41 of 105 months made money. The average month was worth USD 11.56 on a USD 1,000 account.

*Added later on 29 December, with the repaired program. Description only; the verdict is unchanged.*

## More about the four runs

Description only: no pass marks. Trades are complete round trips after costs.

| | 15% | 25% | 50% | 100% |
|---|---:|---:|---:|---:|
| Median month | USD +0.00 | USD +0.00 | USD +0.00 | USD +0.00 |
| Average month | USD +11.56 | USD +21.87 | USD +56.65 | USD +152.29 |
| Worst / best month | USD -181 / +225 | USD -334 / +399 | USD -826 / +1227 | USD -2370 / +3856 |
| Months with a profit | 41 of 105 | 41 of 105 | 41 of 105 | 42 of 105 |
| 12 months in a row, worst / middle / best | -9.1% / +5.9% / +89.6% | -14.7% / +9.7% / +154.0% | -27.0% / +18.2% / +331.6% | -46.0% / +32.6% / +739.4% |
| 12-month stretches with a loss | 23 of 94 | 23 of 94 | 23 of 94 | 23 of 94 |
| Worst fall, from the high of | 25.0%, 2021-05-11 | 32.3%, 2021-05-11 | 43.4%, 2021-05-11 | 56.7%, 2021-05-11 |
| Back at that high | not by the end | 2025-08-12 (1554 days) | 2024-03-06 (1030 days) | 2024-02-28 (1023 days) |
| Longest time below an old high | 1968 days, still going on | 1554 days | 1030 days | 1023 days |
| Trades with a profit | 22% of 122 | 22% of 122 | 22% of 122 | 22% of 122 |
| Money won for each USD lost | 3.31 | 3.02 | 2.58 | 2.21 |
| Best five trades / all profit | USD 1107 / 1214 | USD 2103 / 2296 | USD 5645 / 5948 | USD 16352 / 15990 |
| Longest row of losing trades | 16 | 16 | 16 | 16 |
| Real share in coins, average / largest | 11% / 54% | 18% / 69% | 31% / 87% | 53% / 100% |

## Year by year

The coins are bought once at the start with all the money and held.

| Year | C1, 15% | C1, 25% | C1, 50% | C1, 100% | Bitcoin | Ether |
|---|---:|---:|---:|---:|---:|---:|
| 2018 | -4.9% | -8.1% | -15.7% | -29.1% | -73.3% | -82.3% |
| 2019 | +15.8% | +26.2% | +51.5% | +97.8% | +94.2% | -1.7% |
| 2020 | +22.8% | +38.2% | +76.4% | +148.4% | +304.0% | +473.5% |
| 2021 | +39.0% | +58.6% | +93.7% | +132.2% | +59.4% | +398.6% |
| 2022 | -6.0% | -9.8% | -18.8% | -34.5% | -64.2% | -67.5% |
| 2023 | +8.6% | +14.5% | +29.7% | +61.1% | +155.6% | +91.0% |
| 2024 | +7.9% | +12.8% | +23.7% | +38.6% | +121.0% | +46.1% |
| 2025 | +4.3% | +7.1% | +13.6% | +27.0% | -6.3% | -11.0% |
| 2026 (to Sep) | +2.4% | +4.0% | +7.6% | +13.1% | -4.6% | -9.7% |

## Later orders

The same decisions, filled later the same day. For information, 15% in coins.

| First hour for the order (UTC) | Ends at | Matched holding | Worst fall |
|---|---:|---:|---:|
| 01:00 (registered) | USD 2214.09 | USD 1534.02 | 25.0% |
| 02:00 | USD 2185.47 | USD 1533.71 | 24.6% |
| 06:00 | USD 2187.00 | USD 1531.81 | 25.3% |
| 12:00 | USD 2240.15 | USD 1528.14 | 22.4% |

## Down for three days, exactly when it matters

One run for every day with a real order: no decisions on that day and the next two. For information, 15% in coins. Without an outage it ends at USD 2214.09.

| Outage begins on the day of | Runs | Worst end | Middle | Best end |
|---|---:|---:|---:|---:|
| a purchase | 116 | USD 2154 | USD 2215 | USD 2232 |
| a sale | 117 | USD 2177 | USD 2216 | USD 2271 |
