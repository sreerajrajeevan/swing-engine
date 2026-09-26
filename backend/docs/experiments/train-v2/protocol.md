# TRAIN-only V2 protocol — locked before DEVELOPMENT diagnosis

Declared 2026-09-26. Only canonical TRAIN sessions (2025-07-01–2026-03-23)
are eligible. 182 sessions split 91 / 46 / 45: first half exactly 91;
round the next quarter's 45.5 to 46; assign the remainder to the final fold.

| Fold | Sessions | Start | End | Initial access |
|---|---:|---|---|---|
| DEVELOPMENT | 91 | 2025-07-01 | 2025-11-11 | Open |
| FORWARD-1 | 46 | 2025-11-12 | 2026-01-16 | Locked until one candidate is frozen |
| FORWARD-2 | 45 | 2026-01-19 | 2026-03-23 | Locked until unchanged V2 passes FORWARD-1 |

SQL price/indicator queries end at the currently authorized fold's last session.
Warmup may precede its start. Signal evaluation and outcome simulation end inside
the same fold. Censored trades must not use the next fold's outcomes. External
VALIDATION and HOLDOUT data and performance are inaccessible to this runner.
Do not reuse their previous findings to choose V2 rules. Prior work diagnosed all
TRAIN in aggregate: these are retrospective internal forward checks, not a claim
that the later TRAIN observations were never involved in earlier research.

## Diagnostic definitions and fixed, non-optimized screens

All structural fields use signal-date ATR and only bars at/before the signal.
Prior windows exclude the signal bar. Report continuous feature comparisons as
well as these single, predeclared mechanical screens; do not scan neighboring cuts:

- Base: trailing run, capped at 20 bars, whose high-low envelope is <=3 signal ATR;
  short base <5 bars; wide prior-20 envelope >6 ATR. These are proxies, not an
  assertion that every rolling envelope is a discretionary chart base.
- Resistance: prior-20 maximum high; touches within 0.25 ATR; isolated <2 touches.
  Also count separate touch episodes. Overhead: nearest prior-60 high above entry,
  expressed in planned R; nearby <2R. An observed high is not a confirmed pivot.
- Breakout extension >=1 ATR; range >=2 ATR; body/range <0.5;
  upper wick/range >0.25; gap (open - previous close) >0.5 ATR.
- EMA20 extension >2 ATR; EMA50 extension >4 ATR; failed EMA20>EMA50>EMA200 alignment.
- ADX <25; +DI-minus-DI <10; Supertrend not BUY; RSI >=70;
  MACD histogram acceleration <=0; StochK >=80; MFI >=80.
- RVOL <1.5; signal volume / prior-20 mean volume <1.5; OBV not rising.
- Entry extension from resistance >0.25 ATR (may be invariant under V1).
- Noise: planned risk / median prior-20 high-low range <1; resistance-to-stop
  clearance <0.5 ATR; report signal-low-to-stop buffer too.

Screen tables compare condition vs complement using completed BREAKOUT trades,
with counts, win rate, expectancy, PF, and half-R diagnostics. Association across
many correlated screens is exploratory, not a significance claim. Propose at most
two coherent concepts (2–4 conditions each); choose at most one without parameter
search. If DEVELOPMENT lacks usable evidence, select NONE.

## Excursion honesty

Reuse existing conservative MFE/MAE for comparable diagnostics. Daily OHLC cannot
resolve boundary-bar chronology. Report 'not confirmed +0.5R' separately from
'definitely never +0.5R': the latter requires even an optimistic upper bound from
all entry-through-exit highs to stay below +0.5R. Ambiguous observations must not
be asserted to have never reached +0.5R. Outcome fields never enter candidate gates.

## Forward decision criteria — frozen before diagnosis

A candidate can advance only if ALL hold on FORWARD-1 BREAKOUT completed trades:
>=20 completions; >=15 distinct symbols; >=40% of baseline completions retained;
expectancy >0 and >=0.10R above baseline; PF >=1.15 and above baseline;
average losing R magnitude no more than 10% worse than baseline;
no single symbol contributes >35% of positive realized R; expectancy remains
positive after removing the two largest net-R symbol contributors.
These are conservative predeclared engineering gates, not an optimized score.
Use the same conditions for final FORWARD-2 classification. Failure or insufficient
sample stops the experiment; no threshold revisions and no FORWARD-2 unlock.
All baseline entry, stop, target, expiry, costs and risk rules remain fixed.
Pullback disposition is decided from DEVELOPMENT only, separate from BREAKOUT gates.
