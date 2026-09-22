# Strategy Engine V1

Long-only, daily-bar setup detection for a proposed 3–20 trading-session horizon.
Breakouts capture resistance clearance; pullbacks capture continuation after a retracement.
These two complementary structures keep V1 small and explainable. Thresholds are heuristics,
not optimized parameters, probabilities, recommendations or evidence of profitability.
Strategy itself contains no entry/stop/target logic. The separate [Trade Planning V1](trade-planning.md)
consumes its result; sizing, execution, portfolio and backtesting remain deferred.

## Eligibility and causality

`AnalysisService` computes the existing components once, then calls `StrategyAnalyzer`.
Overall weights remain 35/25/25/15; MFI remains exclusively in Momentum.
Strategy does not consume Overall Score or add weighted component scores.

The default evaluation cutoff is yesterday in Asia/Kolkata, matching ingestion's conservative
completed-day cutoff. The explicit `analyze(stock, evaluationDate)` overload accepts a completed
same-day or historical session. Callers must ensure same-day bars are final.
The factory filters both histories at the cutoff **before all component analyzers run**.
Strategy independently excludes later rows and uses only prior bars for resistance and touches.
Confirmation results passed directly to StrategyAnalyzer must come from the same as-of context.

There is no exchange calendar in this project. The latest stored market-wide price date <= cutoff
is the session reference; a symbol must have a price on that date. Missing reference or stale
symbol yields NOT_ELIGIBLE. Weekends use the latest stored session. A shared seven-calendar-day maximum reference age additionally rejects globally old snapshots.
This conservative grace period is not an exchange calendar; missing sessions within it remain
undetectable and unusually long closures can be rejected. Upstream freshness remains necessary.
No symbol/date is hardcoded. No market refresh is triggered by analysis.

Inactive/unknown stock eligibility (when a stock is supplied) and absent/zero current volume
also block setups. These are suspension proxies, not a suspension feed.
Risk null score or UNAVAILABLE strength blocks setups (including the existing risk quarantine).
Need 21 distinct valid OHLCV bars, and aligned positive EMA20/50 for the last six bars, plus
positive current ATR14 and stored relative volume. Invalid/duplicate required rows, missing
confirmations or missing history produce NOT_ELIGIBLE, NONE setup, null score/strength and a reason.
Existing factory errors for entirely absent price/indicator history remain analysis failures;
direct strategy calls with missing history return NOT_ELIGIBLE. Zero-range candles are conservatively
invalid. Risk availability is a data gate, not a minimum Risk score requirement.

## Rules (centralized in StrategyRules)

Both families require Trend >=70 and Momentum >=50. These gates add no points.
ATR means current ATR14; RV means the existing relativeVolume indicator.
Close location = (close-low)/(high-low).
Both require a green candle, close above previous close, and close location >=0.65.

**BREAKOUT**: resistance = maximum high of the 20 bars strictly before evaluation bar.
Close must clear resistance by 0.10–1.50 ATR inclusive; RV >=1.20.
This rolling-high structure requires neither future pivot confirmation nor an EMA-only trigger.
An intraday wick or volume spike alone cannot qualify.

**PULLBACK**: EMA20 > EMA50 on all six latest bars; both current averages must exceed their
values five bars earlier. Each of the five prior closes must be >= its EMA50 minus 0.50 current ATR.
Within those five prior bars, a low must be within 0.50 ATR of its own EMA20 or EMA50 and
1.00–3.00 ATR below the maximum high of earlier bars within that five-bar window.
The high must precede the touch. Today must close above yesterday's high and at/above EMA20,
no more than 1.50 ATR above EMA20. RV >=0.80. The common recovery conditions also apply.

## Score and selection

A qualified structure earns 60 points, recovery candle 10, participation 10.
Close location >=0.80 adds 10. RV >=1.50 (breakout) or >=1.00 (pullback) adds 10.
Thus detected scores are 80, 90 or 100 on a 0–100 scale: STRONG below 90,
VERY_STRONG at 90+. Scores are setup-quality labels, not confidence probabilities.
Structure/recovery/participation each appear once in the breakdown. EMA checks define pullback
structure; the broader Trend gate adds no score. Selection uses greater score; ties favor BREAKOUT.
When both qualify, the selected result includes that decision in its reasons.
Eligible data without a qualifying setup returns status NONE with null score/strength.
Results expose evaluation date and actual trading date separately, reasons and component points.

## Limits

Daily stored bars and stored indicators are trusted as point-in-time inputs; subsequently revised
or corporate-action-adjusted history is not a historical data-vintage archive. Risk's existing
validation remains important. No explicit suspension feed, exchange calendar, intraday finality
flag, liquidity gate, cost model or statistical validation is added. A five-bar support touch
may age until it rolls out; V1 does not model multiple swing legs. Full histories are still
loaded using existing repository methods. Setup detection alone is not authorization to trade.
