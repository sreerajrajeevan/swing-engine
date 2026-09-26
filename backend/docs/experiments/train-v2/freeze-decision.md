# DEVELOPMENT decision — frozen before FORWARD-1

Select **Concept B: Trend-supported breakout acceptance**, experimental only.
Exact machine-readable rules are in `frozen-spec.txt` and `FrozenBreakoutV2.SPEC`.
The source runner refuses a mismatched specification and reserves forward execution
with a create-new marker before any forward SQL queries. No automatic production switch.

Baseline V1 actionable BREAKOUT plus exactly three signal-time conditions:

1. EMA20 > EMA50 > EMA200 (strict inequalities).
2. ADX >=25 (inclusive).
3. (signal high - max(signal open, signal close)) / (signal high - signal low)
   <=0.25 (inclusive).

Every entry/stop/target, cost, expiry and holding rule remains Baseline V1.
Features use only the signal-date history prefix. No outcome/MFE/MAE is consulted.

DEVELOPMENT comparison (91 sessions, outcome cutoff 2025-11-11):

| BREAKOUT | Signals | Fills | Completed | Symbols completed | Win % | Expectancy R | PF | Not-confirmed half-R % | Definitely-never half-R % |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline | 195 | 129 | 114 | 73 | 35.96 | -0.021 | 0.968 | 40.35 | 21.05 |
| Concept A | 84 | 57 | 54 | 40 | 42.59 | +0.258 | 1.484 | 37.04 | 25.93 |
| Concept B | 92 | 60 | 54 | 38 | 46.30 | +0.323 | 1.614 | 29.63 | 16.67 |

Both concepts retain 47.37% of completed trades. Removing each concept's top two
net-R symbol contributors leaves A +0.066R across 47 trades; B +0.109R across 46.
B has stronger expectancy/PF and improves both excursion bounds, whereas A does
not improve the definitely-never fraction. The choice is still exploratory and
requires the already predeclared forward gates. No further combination or threshold
was tried. Concept A will not be evaluated on forward data.

Pullback: **DEFER for a separate redesign phase**; excluded from this BREAKOUT V2
experiment, unchanged in production V1. DEVELOPMENT: 25 signals, 17 fills, 12
completions, 3 wins/9 losses, -0.507R expectancy, 0.356 PF. Nine of its 12 completed
trades definitely never reached +0.5R. This does not justify more Pullback filters.

FORWARD-1 and FORWARD-2 have not yet been queried at the time of this freeze.
If FORWARD-1 fails any predeclared gate, stop with final classification REJECTED.
Do not revise this candidate or unlock FORWARD-2.
