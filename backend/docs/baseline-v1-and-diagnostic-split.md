# Frozen Baseline V1 and chronological diagnostic split

Declared on 2026-09-24 before Strategy Diagnostics were run. Production Strategy,
TradePlanner, simulation, and cost rules are frozen for this phase.

## Baseline V1 rules

All setups require a current canonical NSE session, valid causal history, Risk
available, Trend score at least 70, and Momentum score at least 50.

BREAKOUT requires the close to exceed the prior 20-session high by 0.10–1.50 ATR,
a bullish recovery candle closing above the prior close and in the upper 35% of its
range, and relative volume at least 1.20. PULLBACK requires rising EMA20 and EMA50,
EMA20 above EMA50, recent closes holding no more than 0.50 ATR below EMA50, a prior
peak followed by a 1–3 ATR retracement to within 0.50 ATR of EMA20 or EMA50, and a
bullish recovery above the prior high. Recovery must close at or above EMA20, no more
than 1.50 ATR above it, with relative volume at least 0.80.

Both setups award 60 structure points, 10 recovery-candle points plus 10 when close
location is at least 0.80, and 10 participation points plus 10 when relative volume
is at least 1.50 for BREAKOUT or 1.00 for PULLBACK. There is no additional setup-score
gate after the qualifying structure and confirmation rules. If both qualify, higher
score wins and an exact tie selects BREAKOUT.

BREAKOUT places a next-session retest limit at resistance + 0.10 ATR. PULLBACK places
a next-session buy-stop at recovery high + 0.10 ATR. The structural stop anchor is
the lower of resistance/current low for BREAKOUT and the minimum low over the recovery
window for PULLBACK, buffered by 0.25 ATR and widened to at least 1 ATR. Stops wider
than 3 ATR are rejected. T1 and T2 begin at 2R and 3R, capped by the nearest observed
prior high above entry in up to 60 sessions. T1 must retain at least 1.50 planned R:R.

Orders expire after three NSE sessions. Filled trades time out after 20 sessions.
The backtest exits the full position at T1, applies stop-first ambiguity, gives stop
gaps the open and target gaps T1, and does not let an intraday retest limit claim an
earlier high. R uses frozen planned entry-minus-stop risk. Synthetic enabled costs
are 5 bps entry slippage, 5 bps exit slippage, and 10 bps fees per side.

## Predeclared 303-session split

The canonical 2025-07-01 through 2026-09-18 range is split by ordered NSE sessions,
using the closest integer 60/20/20 allocation: 182 / 61 / 60 sessions.

| Partition | Session ordinals | Dates | Permitted use |
| --- | ---: | --- | --- |
| TRAIN | 1–182 | 2025-07-01 through 2026-03-23 | Diagnosis and candidate discovery |
| VALIDATION | 183–243 | 2026-03-24 through 2026-06-24 | Later comparison of a small frozen candidate set |
| HOLDOUT | 244–303 | 2026-06-25 through 2026-09-18 | Locked until one final candidate is frozen |

The partitions are chronological, exhaustive, and non-overlapping. Each partition's
outcome simulation stops at its own final session, so a TRAIN signal cannot consume
VALIDATION or HOLDOUT outcomes. This phase may expose validation/holdout sample counts
but must not extract their features or report their win rate, expectancy, profit
factor, contributor, bucket, or outcome distributions. Holdout analysis requires an
explicit unlock in a later authorized phase.
