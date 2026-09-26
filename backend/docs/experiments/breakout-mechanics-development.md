# DEVELOPMENT-only Breakout setup and entry-mechanics review

Run 2026-09-26. Scope is fixed to 91 canonical sessions, 2025-07-01 through
2025-11-11. Database price and indicator reads end on 2025-11-11. No market data
was refreshed. FORWARD-1 was not rerun; FORWARD-2, external VALIDATION and HOLDOUT
were not queried, simulated or inspected. Production StrategyAnalyzer,
TradePlanner, TradeSimulator and Baseline V1 rules are unchanged.

## Exact Baseline V1 Breakout mechanics

1. On signal session T, require Risk available, current canonical data, active
   stock and positive volume. Trend score must be >=70 and Momentum >=50.
2. Freeze resistance as the maximum high of the 20 price sessions before T.
   There is no base-duration, compression, swing-prominence, touch-episode or
   resistance-recency requirement.
3. Require T close to exceed resistance by 0.10–1.50 signal ATR, T close above
   both its open and T-1 close, close location in the upper 35% of T range, and
   relative volume >=1.20.
4. Score 60 for qualified structure, 10 for the recovery candle plus 10 if close
   location >=0.80, and 10 for participation plus 10 if RVOL >=1.50. No further
   score gate applies after the setup conditions. If Pullback also qualifies,
   the higher score wins and an exact tie selects Breakout.
5. Freeze a buy-limit order at resistance +0.10 ATR. It is described as a
   “retest limit,” but no hold/reclaim confirmation is required. During each of
   the next three sessions, any low <= limit fills it. If open <= limit, raw fill
   is the open; otherwise raw fill is the limit. A limit fill is capped at the
   limit after the configured slippage approximation.
6. Breakout structure for the stop is min(resistance, T low). The buffered
   structural stop is that anchor minus 0.25 ATR; the actual stop is the lower of
   that price and entry minus 1 ATR. Plans wider than 3 ATR are rejected.
7. T1/T2 start at entry +2R/+3R. The nearest observed high above entry in up to
   60 prior sessions caps both targets. T1 must retain at least 1.50 planned R:R.
8. Orders expire after three canonical sessions. Filled trades time out after 20
   sessions. Simulation exits the full position at T1, applies stop first when
   daily OHLC cannot order stop/target, and uses the frozen planned risk for R.
   Costs remain 5 bps entry slippage, 5 bps exit slippage and 10 bps fees per side.

Flow: `T close confirms recent-high break → freeze resistance/plan → rest buy
limit at resistance+0.10ATR for T+1..T+3 → fill at open or limit when daily low
touches → fixed stop/T1 → stop, target or 20-session timeout`.

The crucial assumption is that touching the limit represents a valid retest.
The implementation can fill after the breakout has already failed: an open at or
below resistance still buys, and a bar that opens above resistance then closes
below it also fills before any hold is established. Conversely, a clean advance
whose low never returns to the limit expires unfilled.

## Population and representative sequences

The audit reproduced DEVELOPMENT Baseline: 195 Breakout signals, 129 fills, 114
completed trades and 58 expired orders. Event rows retain T-5..T, T+1..T+3 and
the exit bar. Signal features are computed from T or earlier; outcome bars are
kept in a separate record.

- PAYTM (2025-07-22) is a representative winner: resistance 1021.50, planned
  limit 1024.29. T+1 opened 1081.40, traded down through the limit, recovered to
  close 1071.15, and reached T1 on T+2 for +1.905R after costs.
- BOSCHLTD (2025-08-04) is an immediate gap-and-fade loss: resistance 40730,
  limit 40825.12. T+1 opened 41145, touched the limit and stop, and closed 40595,
  below resistance; realized result was -1.098R.
- JINDALSTEL (2025-10-03) similarly opened T+1 above resistance, filled on the
  fade, closed 0.614 ATR below resistance, and stopped on T+2 at -1.090R.
- DEVYANI (2025-09-09) moved to a conservative +1.389R MFE after entry but later
  stopped at -1.081R. This is a reversal/exit problem, not an immediate setup failure.
- AADHARHFC (2025-07-16) never returned to its 490.20 limit during the three-day
  order window and expired while continuing above the breakout level. This is
  representative of the unfilled continuation group; it is not counted as a
  hypothetical winning trade because no alternative fill rule was defined.

## Deterministic failure classifications

Primary categories are mutually exclusive and exhaust all 73 completed losses.
The hierarchy is: structure failed at fill, gap-and-fade, failed retest, confirmed
favorable movement then reversal, followed by bounded no-follow-through classes.
In this sample the first four categories consumed every loss. PF is zero within a
loss-only primary category; the overlapping-condition table below provides useful
winner comparisons.

| Primary failure | Trades | W/L | Expectancy | Loss share | Median MFE | Median MAE | Typical mechanics |
|---|---:|---:|---:|---:|---:|---:|---|
| STRUCTURE_FAILED_AT_FILL | 3 | 0/3 | -0.713R | 4.11% | 0.000R | 0.547R | Opening fill at/below resistance; median open -0.353 ATR below it |
| GAP_AND_FADE | 39 | 0/39 | -1.111R | 53.42% | 0.000R | 1.000R | Fill-day open above resistance, close below; median open +0.390 ATR |
| FAILED_RETEST | 17 | 0/17 | -1.031R | 23.29% | 0.449R | 1.000R | Close below resistance within first three holding sessions |
| FAVORABLE_THEN_REVERSAL | 14 | 0/14 | -0.925R | 19.18% | 1.257R | 1.000R | Conservatively reached >=+0.5R, then lost |

The categories describe mechanisms; they are not candidate entry filters. Useful
overlapping comparisons are:

| Condition | Completed | W/L | Expectancy | PF | Share of all losses |
|---|---:|---:|---:|---:|---:|
| Gap-and-fade on fill day | 50 | 11/39 | -0.500R | 0.423 | 53.42% |
| Closed below resistance within first 3 holding sessions | 73 | 14/59 | -0.534R | 0.381 | 80.82% |
| No close >=+0.5R in first 3 holding sessions | 73 | 12/61 | -0.634R | 0.286 | 83.56% |
| Stopped within first 3 holding sessions | 38 | 0/38 | -1.085R | 0.000 | 52.05% |
| Conservative >=+0.5R then reversal to loss | 14 | 0/14 | -0.925R | 0.000 | 19.18% |
| Weak-base proxy (base <5 or <2 touch episodes) | 80 | 26/54 | -0.155R | 0.788 | 73.97% |
| Stop inside median prior-20 daily range | 5 | 2/3 | +0.113R | 1.173 | 4.11% |
| Older overhead within 2 planned R | 0 | 0/0 | — | — | 0% |

The complement is informative but uses post-entry outcomes: the 41 trades that did
not close below resistance in their first three holding sessions produced 27 wins,
14 losses, +0.891R expectancy and 3.821 PF. The 41 that printed a close >=+0.5R
within three sessions produced 29 wins, 12 losses, +1.069R and 4.938 PF. These are
diagnostic observations, not causal signal features and not an executable rule.

## Immediate failure, follow-through and entry timing

Immediate failure dominates: 38 of 73 losses stopped within three holding sessions;
their median conservative MFE was 0R. Across all losses, 46 did not *confirm* +0.5R
under conservative boundary-bar accounting, while only 24 definitely never reached
it. Daily bars leave the remaining 22 ambiguous. No report treats “not confirmed”
as proof that +0.5R was never touched.

Fill timing was 97 on T+1, 17 on T+2 and 15 on T+3. Among completed trades, T+1
fills were 30/56 with -0.070R expectancy and 0.897 PF; T+2 fills were 8/7 with
+0.564R and 2.243 PF; T+3 fills were 3/10 with -0.374R and 0.538 PF. This non-monotonic
pattern gives no basis for a tuned delay rule.

The current limit never chases above its planned price: 0 fills paid more than the
limit. Its mechanical selection issue is different. Of 129 fills, 118 occurred
intraday after the session opened above the limit and later traded down to it; only
11 filled at the open. Fifty fill bars opened above resistance and closed below it.
Five completed positions filled at/below resistance (2 wins, 3 losses), showing
that the engine may buy after the structural level has already failed.

The unfilled side is equally important. All 58 expired signals kept every first-three-
session low above the limit, so none actually retested it. Fifty-seven printed at
least one close >=+0.5 planned R above that unfilled price within the same window.
This does not establish alternative-strategy P&L, but it proves that the current
execution rule systematically excludes uninterrupted continuation while admitting
many fade/retest sequences.

## Setup structure findings

The simple prior-20 maximum is usually a very recent high: median resistance age
was zero sessions for winners and losses. Both also had median two touch bars but
only one distinct touch episode. Thus “20-session breakout” often means crossing
the immediately preceding high, not escaping a repeatedly tested base.

| Structural description | Completed | W/L | Expectancy | PF |
|---|---:|---:|---:|---:|
| Base proxy <5 sessions | 23 | 6/17 | -0.342R | 0.593 |
| Base proxy >=5 sessions | 91 | 35/56 | +0.060R | 1.096 |
| One resistance-touch episode | 77 | 25/52 | -0.158R | 0.784 |
| Multiple separated touch episodes | 37 | 16/21 | +0.262R | 1.493 |
| Last-five range compressed vs preceding 15 | 51 | 16/35 | -0.136R | 0.812 |
| No such compression | 63 | 25/38 | +0.072R | 1.116 |
| Last-five volume contracted vs preceding 15 | 52 | 20/32 | +0.076R | 1.118 |
| No volume contraction | 62 | 21/41 | -0.103R | 0.850 |

Base duration and separated resistance episodes support studying an explicit
BASE → RESISTANCE → BREAKOUT model. Range compression did not show the expected
direction and should not be promoted into a rule from this sample. Volume contraction
showed only modest separation. Winner/loss medians were similar for base width
(4.39/4.08 ATR), resistance prominence (1.52/1.74 ATR), breakout extension
(0.362/0.374 ATR) and breakout volume expansion (1.75/1.92 times base volume).
Higher breakout volume did not distinguish winners. No completed trade had older
overhead within 2 planned R, so nearby overhead did not explain these outcomes.

## Daily-OHLC limitation audit

| Mechanic | Frequency in DEVELOPMENT | Honest classification | Reason |
|---|---:|---|---|
| T candle crossed resistance and also traded below it | 192/195 signals (98.46%) | REQUIRES_INTRADAY_DATA for order; SAFE for T close only | OHLC cannot say whether breakout preceded a retest; close is known last |
| Buy-limit existence/price from open and low | 129 fills | SAFE_WITH_DAILY_OHLC, subject to liquidity | Open is first; a continuous move to a lower low crosses the limit |
| Intraday limit fill after open above limit | 118/129 fills (91.47%) | CONSERVATIVE_APPROXIMATION_POSSIBLE | Fill is known, but that day’s earlier high may precede entry |
| Entry and stop touched on fill bar | 13/129 (10.08%) | CONSERVATIVE_APPROXIMATION_POSSIBLE | Limit lies above stop, but attached-stop activation/gap slippage is not represented exactly |
| Entry and target touched on fill bar | 4/129 (3.10%) | REQUIRES_INTRADAY_DATA unless later close proves recovery | All four were intraday limit fills; high may precede the low that filled entry |
| Entry, +0.5R and stop all touched on fill bar | 5/129 (3.88%) | REQUIRES_INTRADAY_DATA | Favorable/adverse ordering is unknown |
| Retest and continuation touched on same fill bar | 48/129 (37.21%) | REQUIRES_INTRADAY_DATA | Daily high/low do not order retest versus continuation |
| Entry-bar +0.5R ordering unknown | 66/129 (51.16%) | REQUIRES_INTRADAY_DATA | High may occur before the intraday limit fill |
| Both stop and target touched | 1/129 (0.78%) | CONSERVATIVE_APPROXIMATION_POSSIBLE | Existing stop-first rule is adverse and deterministic, not observed chronology |
| Any material intraday ordering ambiguity above | 69/129 fills (53.49%) | REQUIRES_INTRADAY_DATA for exact sequence | At least one entry/progress/exit order is unresolved |

Opening gaps themselves are observable and safe for deciding whether a resting
limit fills at the open. Actual auction liquidity, stop activation and slippage
remain approximations. A daily rule that waits for a bar to touch resistance and
*close* back above it, then enters no earlier than the next open, is causally safe.
Entering during that same bar after an intraday retest/hold is not.

Fifteen-minute bars are the minimum useful next granularity for retest/hold research;
five-minute bars would materially improve gap-open, same-bar stop/target and rapid
rejection sequencing. Hourly bars remain too coarse for many fill-day reversals.
No intraday data was added in this phase.

## Small predeclared entry-style review

| Style | Exact causal interpretation | Daily reliability | Expected effect and risk |
|---|---|---|---|
| A. Current Baseline | After T close, rest limit at resistance+0.10ATR for 3 sessions; low touch fills | Fill is safe; post-fill same-bar path often ambiguous | Captures pullbacks but buys fades without hold proof; misses continuations; highest frequency among retest styles |
| B. Breakout follow-through | After T, require a later daily close above T high (or a predeclared continuation level); enter next open | SAFE_WITH_DAILY_OHLC | Avoids immediate fades, sharply lowers frequency; adds one-session latency and gap/chasing risk |
| C. Retest-and-hold | After T, require price to enter a predeclared resistance zone, then close an intraday bar back above it; enter only on later confirmation | REQUIRES_INTRADAY_DATA for same-day entry; daily close then next-open version is safe but slower | Directly addresses false retests; misses no-retest runners and may enter late |
| D. Close-confirmed hold | Require T+1 or later daily close to remain/reclaim above resistance, then enter next open | SAFE_WITH_DAILY_OHLC | Removes fill-before-hold error; lower frequency and material overnight-gap/latency risk |

These are semantic comparisons, not backtests. No buffer, waiting-period or zone
threshold was selected by performance.

## Two future design hypotheses — no winner selected

### Design A: explicit structural base plus daily close-follow-through

- Setup: define a multi-session base, a prominent resistance pivot, and separate
  test episodes; require a causal breakout close above that structural level.
  Base duration, pivot separation and compression definitions must be predeclared
  in a new DEVELOPMENT protocol rather than mined here.
- Entry: require a subsequent daily close to hold above resistance or confirm
  follow-through, then enter at the next session open. Do not leave a blind
  pullback limit beneath an unconfirmed fade.
- Invalidation: below structural base/retest support, retaining explicit risk and
  maximum-stop constraints.
- Data: daily OHLCV is sufficient for close-to-next-open semantics.
- Why/risk: addresses the weak recent-high proxy and fill-before-hold error. It
  will discard most no-retest runners until confirmation, reduce frequency, and
  may chase gaps after the confirming close.

### Design B: explicit structural breakout plus intraday retest-and-hold

- Setup: use the same explicit base/resistance model, frozen from daily history.
- Entry: after T, wait for a 15-minute bar to trade into a predefined breakout
  zone and close back above resistance; enter on a later bar’s confirmation, never
  before the hold is observed.
- Invalidation: beneath the retest swing low or structural base, with risk fixed
  only after the causal retest event.
- Data: requires at least 15-minute OHLCV; 5-minute data is preferable for opening
  gaps and fast stop/target ordering.
- Why/risk: directly models resistance becoming support and resolves the ambiguity
  present in 53.49% of fills. It reduces false-breakout entries but misses clean
  continuation, increases data/implementation complexity and can overfit the
  definition of a “hold.”

Neither design was implemented, parameterized or tested. Pullback remains deferred
and production Pullback remains unchanged.

## Reproducibility and verification

The opt-in `auditDevelopmentBreakoutMechanics` task uses a repeatable-read,
read-only transaction. Both SQL queries are capped at 2025-11-11. The runner has
no phase, date or unlock argument and rejects history beyond DEVELOPMENT before
replay. It writes 195 causal event rows to
`build/reports/breakout-mechanics-development/audits.csv`; the fixed report script
writes `summary.json`.

Focused tests cover causal signal extraction, future-bar isolation, deterministic
failure classification, resistance/touch/base calculations, opening-gap semantics,
T-5..T+3 event construction, same-bar ambiguity flags and DEVELOPMENT boundary
enforcement. Existing real-pipeline tests preserve Baseline reproducibility and
no-lookahead behavior.

Focused audit tests passed: 7 tests, 0 failures. One final
`./gradlew test check --console=plain` passed: **243 tests, 0 failures, 0 errors,
0 skipped; BUILD SUCCESSFUL**. `git diff --check` passed. The audit task also
completed successfully for 501 stocks and reproduced 195 DEVELOPMENT Breakout
signals. No external API was called.

## Recommended next bounded phase

Do not forward-test either design yet. First choose one data path:

1. For a daily-only project, write a fresh predeclared DEVELOPMENT protocol for
   Design A, including structural pivot/base semantics and close-to-next-open
   execution, then test only on DEVELOPMENT with a new future sample reserved.
2. For honest retest execution, acquire a bounded 15-minute DEVELOPMENT dataset,
   audit corporate-action/session alignment, and validate the event simulator
   before testing Design B.

Do not tune the rejected EMA/ADX/wick candidate, reuse FORWARD-1, unlock FORWARD-2,
or inspect external VALIDATION/HOLDOUT for either hypothesis.
