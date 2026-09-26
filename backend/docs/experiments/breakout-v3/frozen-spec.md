# Frozen Breakout V3 specification

Status: frozen before the first Breakout V3 DEVELOPMENT measurement.

Authorized data sequence:

1. DEVELOPMENT: 2025-07-01 through 2025-11-11.
2. FORWARD-2: 2026-01-19 through 2026-03-23, exactly once after this specification and the DEVELOPMENT report exist.

FORWARD-1, external VALIDATION, and HOLDOUT are inaccessible to this experiment. Production Baseline V1 remains unchanged.

## Signal and structure

V3 starts only from a causal, actionable Baseline V1 BREAKOUT signal. This preserves the existing active-stock, data-freshness, Risk AVAILABLE, trend, momentum, candle, extension, relative-volume, and reward/risk eligibility checks without adding another indicator stack.

The frozen resistance is the highest high in the 20 completed sessions before signal session T. It qualifies as structural only when both conditions hold:

- the trailing base ending at T-1 contains at least five sessions before its high-low envelope first exceeds 3.00 ATR(14) measured at T; and
- the 20-session resistance has at least two touch episodes. A touch is a prior high within 0.25 ATR of resistance. Consecutive touching sessions form one episode; separate episodes require at least one intervening non-touch session.

No alternative base window, threshold, or resistance definition will be evaluated in this phase.

## Daily confirmation and entry

The breakout signal at T never enters a trade. The immediately following canonical session T+1 must have a valid, positive-volume daily bar and close strictly above the frozen resistance. This is the only confirmation rule. Failure to close above resistance rejects the signal.

An accepted signal enters at the actual open of T+2 only if that bar is valid, has positive volume, and opens strictly above the frozen resistance. An open at or below resistance rejects the trade. A higher gap pays the actual open with the existing adverse 5 bps entry-slippage assumption; there is no favorable price cap and no pullback-limit fill.

## Stop, targets, costs, and exits

The structural invalidation anchor is the minimum of the frozen resistance, T low, and T+1 low. The stop is the lower of anchor minus 0.25 ATR(T) and the raw T+2 open minus 1.00 ATR(T). Plans with a non-positive stop or risk above 3.00 ATR(T) are rejected.

Target 1 and target 2 begin at 2R and 3R from the raw T+2 open. As in Baseline V1, each is capped at the nearest observed high above entry in the 60 sessions preceding T. Target 1 must retain at least 1.50R or the plan is rejected.

Entry slippage is 5 bps, exit slippage is 5 bps, and fees are 10 bps per side. Exits use the existing 20-session maximum holding period, opening-gap handling, and adverse-first daily-OHLC convention. T+2 is holding session one.

## Forward-2 verdict, frozen before access

`PROMISING_FOR_NEXT_STAGE` requires all of the following on FORWARD-2:

- at least 20 completed V3 trades across at least 15 distinct completed symbols;
- at least 20% of Baseline V1 BREAKOUT completed-trade count retained;
- positive expectancy, expectancy above Baseline V1, profit factor at least 1.10, and profit factor above Baseline V1;
- average losing R no more than 10% worse than Baseline V1;
- lower rates than Baseline V1 for both a close below frozen resistance in the first three holding sessions and trades that definitely never reached +0.5R;
- no symbol contributes more than 35% of positive R, and expectancy remains positive after removing the two symbols with the highest net R.

`INCONCLUSIVE` applies only when expectancy is positive and profit factor is above 1.00 but one or more sample, breadth, quality, or concentration gates fail. All other outcomes are `REJECTED`.
