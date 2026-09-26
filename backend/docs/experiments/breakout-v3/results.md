# TRAIN-only Breakout V3 result

## Isolation and frozen design

The design used only the earlier DEVELOPMENT mechanics evidence. The specification was written before the first V3 replay and is in `frozen-spec.md`. The experiment queried DEVELOPMENT (2025-07-01 through 2025-11-11) and then consumed one separately claimed FORWARD-2 run (2026-01-19 through 2026-03-23). It did not query FORWARD-1, external VALIDATION, or HOLDOUT. It did not refresh market data or evaluate Pullback.

V3 kept the actionable Baseline V1 BREAKOUT safety/context gate, required a five-session-or-longer base no wider than 3 ATR and two separated resistance-touch episodes, required the next completed daily close to remain above resistance, and entered at the following session's actual open if that open also remained above resistance. The stop, targets, 20-session timeout, costs, and adverse-first convention retained the Baseline V1 philosophy as specified.

## DEVELOPMENT

| Metric | Baseline V1 BREAKOUT | Frozen V3 |
|---|---:|---:|
| Initial signals | 195 | 55 structural signals |
| Confirmations | n/a | 43 |
| Fills | 129 | 37 |
| Completed | 114 | 29 |
| Distinct fill / completed symbols | 105 / 73 | 32 / 24 |
| Wins / losses | 41 / 73 | 14 / 15 |
| Win rate | 35.96% | 48.28% |
| Average win / loss | +1.792R / -1.040R | +1.575R / -1.032R |
| Expectancy | -0.021R | +0.226R |
| Median | -1.068R | -0.456R |
| Profit factor | 0.968 | 1.424 |
| Stop / target / timeout | 60.53% / 31.58% / 7.89% | 48.28% / 37.93% / 13.79% |
| Average holding | 6.42 sessions | 10.34 sessions |
| Failed resistance hold in first 3 holding sessions | 64.04% | 31.03% |
| Definitely never reached +0.5R | 21.05% | 34.48% |
| Entry-day stops / stop-and-half-R ambiguity | 13 / 7 | 3 / 0 |

Of the 55 V3 structural signals, 11 failed T+1 close confirmation, five failed the T+2 entry/plan conditions, and two reached the fold boundary before confirmation or entry. Eight of 37 fills remained censored at the DEVELOPMENT cutoff. V3 reduced fills by 71.32% and completed trades by 74.56% from Baseline. The improved resistance-hold behavior and economics were offset by worse definite +0.5R follow-through and negative expectancy after removing the top two net-R symbols (-0.045R across 25 trades). This was enough to freeze and forward-test the coherent mechanism, not evidence for production use.

## One-shot FORWARD-2

| Metric | Baseline V1 BREAKOUT | Frozen V3 |
|---|---:|---:|
| Initial signals | 73 | 20 structural signals |
| Confirmations | n/a | 17 |
| Fills | 57 | 15 |
| Completed | 56 | 13 |
| Distinct fill / completed symbols | 43 / 39 | 11 / 10 |
| Wins / losses | 10 / 46 | 3 / 10 |
| Win rate | 17.86% | 23.08% |
| Average win / loss | +1.808R / -1.063R | +1.031R / -1.244R |
| Expectancy | -0.551R | -0.719R |
| Median | -1.064R | -1.079R |
| Profit factor | 0.370 | 0.249 |
| Stop / target / timeout | 80.36% / 16.07% / 3.57% | 76.92% / 0.00% / 23.08% |
| Average holding | 4.14 sessions | 9.23 sessions |
| Failed resistance hold in first 3 holding sessions | 78.57% | 30.77% |
| Definitely never reached +0.5R | 26.79% | 46.15% |
| Entry-day stops / stop-and-half-R ambiguity | 14 / 5 | 0 / 0 |

Three of 20 structural signals failed T+1 confirmation and two failed T+2 entry/plan conditions; none expired at the fold edge. Two of 15 fills were censored at the cutoff. V3 reduced fills by 73.68% and completed trades by 76.79%. It improved the rate of closes holding above resistance, but worsened expectancy, profit factor, average loss, and definite +0.5R follow-through. No trade hit Target 1. The largest winning symbol supplied 54.00% of positive R, and removing the top two net-R symbols left -1.081R expectancy across nine trades.

## Classification

**REJECTED.** It failed the predeclared minimums of 20 completed trades and 15 completed symbols, as well as the expectancy, profit-factor, average-loss, +0.5R follow-through, winner-concentration, and top-two-exclusion gates. The exact frozen V3 must not be promoted or adjusted after this result. Production Baseline V1 remains unchanged and reproducible.
