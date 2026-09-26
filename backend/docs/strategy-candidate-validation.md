# Frozen candidate VALIDATION results

Run: 2026-09-26. Window: **2026-03-24–2026-06-24**, 61 canonical NSE sessions, 501 stocks, 30,561 baseline evaluations. **Proposed frozen revision: NONE.**

## Method and lock

`./gradlew --offline validateFrozenCandidates` runs a read-only repeatable-read database transaction without starting Spring. Both SQL history queries are capped at 2026-06-24. The experiment rejects post-validation history before invoking the engine. There is no date override or holdout-unlock argument. Historical warmup preceding VALIDATION is permitted; no TRAIN re-optimization was performed.

The baseline pipeline and simulator are unchanged: 250-session warmup, 3-session entry expiry, maximum 20-session hold, T1 full exit, existing adverse-first execution, and enabled 5/5 bps entry/exit slippage plus 10 bps fees per side. Outcomes stop at June 24; unresolved trades are censored, not followed into HOLDOUT.

Each independent candidate gates the baseline signal set using only the frozen plan and signal-date price/indicator prefixes. Because this engine has no position/cash constraints or interactions between signals, filtering its independent simulations is equivalent to gating before simulation. The runner includes filled, expired, and censored signals; it does not select only completed trades. No production Strategy, TradePlanner, Risk, costs, or simulator rules were modified.

Frozen gates: C1 BREAKOUT planned risk / ATR >= 1.25; C2 BREAKOUT ATR / signal close >= 0.02; C3 BREAKOUT (signal close - prior 20-session maximum high) / ATR < 1.25; C4 PULLBACK planned risk / ATR >= 2.75. C3 is the exact TRAIN `breakoutDistanceAtr`, not entry or EMA extension. Comparisons use decimal cross-multiplication at exact boundaries.

## Full metrics

BO = BREAKOUT; PB = PULLBACK. Rates and realized statistics use completed trades; unfilled includes expired orders. Censored/invalid counts can overlap unfilled counts. Undefined values are shown as —.

| Metric | Baseline BO | Baseline PB | Baseline combined | C1 BO | C2 BO | C3 BO | C4 PB |
|---|---:|---:|---:|---:|---:|---:|---:|
| Signals | 94 | 6 | 100 | 23 | 93 | 87 | 3 |
| Filled | 61 | 5 | 66 | 16 | 61 | 61 | 2 |
| Completed | 52 | 4 | 56 | 13 | 52 | 52 | 2 |
| Unfilled (includes expired) | 33 | 1 | 34 | 7 | 32 | 26 | 1 |
| Expired | 31 | 1 | 32 | 7 | 30 | 24 | 1 |
| Censored/invalid | 11 | 1 | 12 | 3 | 11 | 11 | 0 |
| Wins | 16 | 1 | 17 | 4 | 16 | 16 | 1 |
| Losses | 36 | 3 | 39 | 9 | 36 | 36 | 1 |
| Breakeven | 0 | 0 | 0 | 0 | 0 | 0 | 0 |
| Win rate % | 30.77 | 25.00 | 30.36 | 30.77 | 30.77 | 30.77 | 50.00 |
| Average win R | 1.845 | 1.959 | 1.852 | 1.946 | 1.845 | 1.845 | 1.959 |
| Average loss R | -1.023 | -0.997 | -1.021 | -1.024 | -1.023 | -1.023 | -1.033 |
| Expectancy R/trade | -0.141 | -0.258 | -0.149 | -0.110 | -0.141 | -0.141 | 0.463 |
| Median R | -1.049 | -0.973 | -1.043 | -1.039 | -1.049 | -1.049 | 0.463 |
| Profit factor | 0.801 | 0.655 | 0.790 | 0.844 | 0.801 | 0.801 | 1.895 |
| Stop % | 67.31 | 50.00 | 66.07 | 69.23 | 67.31 | 67.31 | 50.00 |
| Target % | 28.85 | 25.00 | 28.57 | 30.77 | 28.85 | 28.85 | 50.00 |
| Timeout % | 3.85 | 25.00 | 5.36 | 0.00 | 3.85 | 3.85 | 0.00 |
| Mean holding sessions | 5.538 | 13.250 | 6.089 | 6.385 | 5.538 | 5.538 | 14.500 |
| Distinct signal symbols | 61 | 6 | 62 | 22 | 61 | 58 | 3 |
| Distinct completed symbols | 42 | 4 | 42 | 13 | 42 | 42 | 2 |
| Completed reduction % | 0.000 | 0.000 | 0.000 | 75.000 | 0.000 | 0.000 | 50.000 |

## Verdicts and concentration

- **C1 — REJECTED.** Expectancy improves only from -0.141R to -0.110R and PF from 0.801 to 0.844; win rate is unchanged, average loss slightly worsens, and 75% of completed trades disappear. The 13 retained trades are on 13 symbols; four win. Removing the top two contributors leaves 11 trades, -0.486R expectancy and 0.420 PF. The positive aggregate TRAIN result did not reproduce.
- **C2 — WEAK / INCONCLUSIVE.** Removes one expired/unfilled signal and zero completed trades. Realized performance is identical to baseline; no new evidence supports the movement-floor hypothesis.
- **C3 — WEAK / INCONCLUSIVE.** Removes seven expired/unfilled signals and zero completed trades. All realized metrics are identical to baseline; the small TRAIN exhaustion sample receives no validation support.
- **C4 — WEAK / INCONCLUSIVE.** Two completed trades across two symbols: SCHNEIDER +1.959R and DELHIVERY -1.033R. A single winner drives the positive aggregate. Completed trades fall 50%, average loss worsens from -0.997R to -1.033R, and the TRAIN retained group was itself slightly negative. This is not validation.

C2/C3 retain the same 52 completed trades across 42 symbols. No candidate is classified VALIDATED. No thresholds or combinations were explored.

## Combined descriptive context

| Candidate | Signals | Fills | Completed | Expectancy R | Profit factor |
|---|---:|---:|---:|---:|---:|
| BASELINE_V1 | 100 | 66 | 56 | -0.149 | 0.790 |
| C1_BREAKOUT_STOP_MIN_1_25_ATR | 29 | 21 | 17 | -0.145 | 0.798 |
| C2_BREAKOUT_ATR_PERCENT_MIN_2 | 99 | 66 | 56 | -0.149 | 0.790 |
| C3_BREAKOUT_EXTENSION_MAX_1_25_ATR | 93 | 66 | 56 | -0.149 | 0.790 |
| C4_PULLBACK_STOP_MIN_2_75_ATR | 97 | 63 | 54 | -0.118 | 0.831 |

## Decision and next bounded phase

**NONE. Production remains Baseline V1. HOLDOUT performance was not queried, simulated, emitted, or inspected in this task.** The existing HoldoutGuard remains locked and unchanged. No live market-data refresh was run.

Next: a bounded TRAIN-only design/diagnostic phase to reconsider the weak setup hypotheses or acquire additional independent data. Do not force a HOLDOUT run. This VALIDATION set has now informed rejection decisions; further revisions must explicitly account for that reuse rather than presenting repeated tuning as fresh validation.

## Session selection

See `completed-session-selection.md`. A Clock-based selector now requires source finality for same-day eligibility. Angel currently supplies no finality evidence, so its same-day path remains disabled conservatively. Special-session closing hours are unknown in the artifact and also fail closed.

## Verification

- Focused selector, ingestion, and candidate boundary tests passed.
- Real production-pipeline candidate replay/determinism test passed.
- One full `./gradlew test check --console=plain`: **226 tests, 0 failures, 0 errors, 0 skipped; BUILD SUCCESSFUL**.
- `git diff --check`: passed.
- Read-only `./gradlew --offline validateFrozenCandidates --console=plain`: passed; 501 symbols, 61 validation sessions.
- No production strategy/planner/simulation rules or thresholds changed; no external APIs used in tests.
