# TRAIN-only Strategy Redesign V2 — REJECTED

## Locked chronology

| Fold | Sessions | Dates | Result |
|---|---:|---|---|
| DEVELOPMENT | 91 | 2025-07-01–2025-11-11 | Used for diagnosis and two concepts |
| FORWARD-1 | 46 | 2025-11-12–2026-01-16 | Frozen V2 failed; stopped |
| FORWARD-2 | 45 | 2026-01-19–2026-03-23 | Locked; not queried or simulated |

The 182 canonical TRAIN sessions are divided 91/46/45: half exactly, next quarter rounded up, final remainder. `protocol.md` was written before DEVELOPMENT diagnosis; concepts and `frozen-spec.txt` were written before their respective combination/forward evaluations. Earlier research used all TRAIN in aggregate, so these are retrospective internal forward checks, not a claim of wholly untouched out-of-sample data.

**External VALIDATION and HOLDOUT performance were not inspected in this task. No market data was refreshed. Production Baseline V1 remains unchanged.**

## DEVELOPMENT baseline and FORWARD-1 comparison

All reported performance is BREAKOUT except the explicitly labeled DEVELOPMENT Pullback/combined columns. Same production pipeline, entry/stop/targets, 250-session warmup, 3-session expiry, 20-session maximum hold, 5/5 bps slippage and 10 bps fee per side. Outcomes stop at each fold end; censored trades are excluded from realized statistics.

| Metric | DEV BREAKOUT | DEV PULLBACK | DEV combined | F1 BREAKOUT baseline | F1 frozen V2 |
|---|---:|---:|---:|---:|---:|
| Signals | 195 | 25 | 220 | 90 | 34 |
| Fills | 129 | 17 | 146 | 62 | 27 |
| Completed | 114 | 12 | 126 | 55 | 23 |
| Unfilled | 66 | 8 | 74 | 28 | 7 |
| Expired | 58 | 8 | 66 | 21 | 5 |
| Distinct signal symbols | 105 | 22 | 110 | 63 | 28 |
| Distinct completed symbols | 73 | 12 | 77 | 43 | 20 |
| Wins | 41 | 3 | 44 | 14 | 5 |
| Losses | 73 | 9 | 82 | 41 | 18 |
| Breakeven | 0 | 0 | 0 | 0 | 0 |
| Win rate % | 35.965 | 25.000 | 34.921 | 25.455 | 21.739 |
| Average win R | 1.792 | 1.124 | 1.747 | 1.813 | 1.677 |
| Average loss R | -1.040 | -1.051 | -1.041 | -1.088 | -1.075 |
| Expectancy R | -0.021 | -0.507 | -0.068 | -0.350 | -0.477 |
| Median R | -1.068 | -1.043 | -1.063 | -1.080 | -1.080 |
| Profit factor | 0.968 | 0.356 | 0.900 | 0.569 | 0.433 |
| Stop % | 60.526 | 75.000 | 61.905 | 74.545 | 78.261 |
| Target % | 31.579 | 16.667 | 30.159 | 23.636 | 17.391 |
| Timeout % | 7.895 | 8.333 | 7.937 | 1.818 | 4.348 |
| Mean holding sessions | 6.421 | 7.417 | 6.516 | 6.636 | 6.261 |
| Not confirmed +0.5R % | 40.351 | 75.000 | 43.651 | 47.273 | 47.826 |
| Definitely never +0.5R % | 21.053 | 75.000 | 26.190 | 27.273 | 17.391 |
| Completed-trade reduction vs same-fold BREAKOUT baseline | — | — | — | — | 58.182% |

## DEVELOPMENT mechanical failure contrasts

Each row reports condition and its complement, using the fixed screens declared before diagnosis. Rates use all completed trades in that group. Correlated exploratory comparisons do not establish causation; no neighboring cuts or filter search were run.

NHC = no confirmed +0.5R under conservative boundary-bar chronology. DN = definitely never +0.5R, even using every entry-to-exit bar high as an optimistic upper bound. NHC is not proof of failure to reach half-R.

| Pattern | Condition n / win% / expectancy R / PF / NHC% / DN% | Without condition: same metrics |
|---|---|---|
| base_duration < 5 | 23 / 26.087 / -0.342 / 0.593 / 52.174 / 21.739 | 91 / 38.462 / 0.060 / 1.096 / 37.363 / 20.879 |
| base_width_atr > 6 | 14 / 28.571 / -0.171 / 0.761 / 28.571 / 14.286 | 100 / 37.000 / -0.001 / 0.999 / 42.000 / 22.000 |
| resistance_touches < 2 | 43 / 30.233 / -0.289 / 0.632 / 39.535 / 9.302 | 71 / 39.437 / 0.140 / 1.236 / 40.845 / 28.169 |
| overhead_r < 2 | 0 / — / — / — / — / — | 114 / 35.965 / -0.021 / 0.968 / 40.351 / 21.053 |
| breakout_atr >= 1 | 6 / 33.333 / 0.014 / 1.022 / 33.333 / 16.667 | 108 / 36.111 / -0.023 / 0.965 / 40.741 / 21.296 |
| candle_range_atr >= 2 | 15 / 46.667 / 0.254 / 1.618 / 26.667 / 13.333 | 99 / 34.343 / -0.063 / 0.910 / 42.424 / 22.222 |
| body_fraction < 0.5 | 20 / 35.000 / 0.005 / 1.007 / 35.000 / 20.000 | 94 / 36.170 / -0.027 / 0.960 / 41.489 / 21.277 |
| upper_wick_fraction > 0.25 | 26 / 23.077 / -0.450 / 0.475 / 50.000 / 19.231 | 88 / 39.773 / 0.105 / 1.172 / 37.500 / 21.591 |
| gap_atr > 0.5 | 4 / 0.000 / -1.082 / 0.000 / 75.000 / 50.000 | 110 / 37.273 / 0.017 / 1.026 / 39.091 / 20.000 |
| ema20_distance_atr > 2 | 84 / 36.905 / 0.013 / 1.020 / 33.333 / 10.714 | 30 / 33.333 / -0.119 / 0.827 / 60.000 / 50.000 |
| ema50_distance_atr > 4 | 37 / 35.135 / 0.001 / 1.001 / 32.432 / 5.405 | 77 / 36.364 / -0.032 / 0.952 / 44.156 / 28.571 |
| ema_alignment < 1 | 10 / 20.000 / -0.565 / 0.347 / 50.000 / 30.000 | 104 / 37.500 / 0.031 / 1.048 / 39.423 / 20.192 |
| adx < 25 | 37 / 29.730 / -0.234 / 0.686 / 51.351 / 27.027 | 77 / 38.961 / 0.081 / 1.129 / 35.065 / 18.182 |
| di_spread < 10 | 4 / 75.000 / 0.852 / 4.151 / 25.000 / 25.000 | 110 / 34.545 / -0.053 / 0.922 / 40.909 / 20.909 |
| supertrend_buy < 1 | 0 / — / — / — / — / — | 114 / 35.965 / -0.021 / 0.968 / 40.351 / 21.053 |
| rsi >= 70 | 59 / 35.593 / -0.015 / 0.977 / 37.288 / 13.559 | 55 / 36.364 / -0.028 / 0.958 / 43.636 / 29.091 |
| macd_acceleration <= 0 | 0 / — / — / — / — / — | 114 / 35.965 / -0.021 / 0.968 / 40.351 / 21.053 |
| stoch_k >= 80 | 59 / 30.508 / -0.169 / 0.775 / 45.763 / 22.034 | 55 / 41.818 / 0.137 / 1.239 / 34.545 / 20.000 |
| mfi >= 80 | 32 / 34.375 / -0.103 / 0.854 / 53.125 / 18.750 | 82 / 36.585 / 0.010 / 1.016 / 35.366 / 21.951 |
| rvol < 1.5 | 37 / 37.838 / 0.030 / 1.043 / 35.135 / 24.324 | 77 / 35.065 / -0.046 / 0.930 / 42.857 / 19.481 |
| volume_vs_base < 1.5 | 33 / 42.424 / 0.173 / 1.273 / 36.364 / 24.242 | 81 / 33.333 / -0.101 / 0.852 / 41.975 / 19.753 |
| obv_rising < 1 | 0 / — / — / — / — / — | 114 / 35.965 / -0.021 / 0.968 / 40.351 / 21.053 |
| entry_extension_atr > 0.25 | 0 / — / — / — / — / — | 114 / 35.965 / -0.021 / 0.968 / 40.351 / 21.053 |
| risk_to_noise < 1 | 5 / 40.000 / 0.113 / 1.173 / 40.000 / 40.000 | 109 / 35.780 / -0.028 / 0.959 / 40.367 / 20.183 |
| resistance_stop_clearance_atr < 0.5 | 0 / — / — / — / — / — | 114 / 35.965 / -0.021 / 0.968 / 40.351 / 21.053 |

The most useful recurring associations were short bases, isolated resistance, large upper wicks, weak ADX and missing bullish EMA alignment. For example, upper-wick >25% had 26 completions, -0.450R and 0.475 PF, versus 88, +0.105R and 1.172 PF without it. ADX<25 had 37, -0.234R and 0.686 PF, versus 77, +0.081R and 1.129 PF.

Important counterevidence: wider candles were not worse; larger EMA distance did not consistently predict loss; raising the volume floor was unsupported. Gap-up >0.5 ATR had only four trades. Stop risk below the median prior-bar range had only five and did not show negative separation. Entry extension was fixed near 0.10 ATR by V1, so chasing was not variable at planned entry. No completed trade had overhead within 2 planned R, a failed Supertrend BUY state, non-rising OBV, or nonpositive MACD acceleration. These invariant features cannot explain within-sample outcomes.

## Losses that did not reach +0.5R

DEVELOPMENT BREAKOUT had 73 losses: **46 (63.01%) did not confirm +0.5R**, but only **24 (32.88%) definitely never reached it**. The other 22 are ambiguous on boundary bars; 27 losses demonstrably reached +0.5R before losing. The 46 unconfirmed losses averaged -1.079R, versus -0.974R for the 27 that reached it.

Median ADX was 26.595 for unconfirmed-half-R losses versus 30.182 for winners; median upper-wick fraction 0.187 versus 0.150; base duration 8 versus 11; StochK 84.382 versus 74.787. Distribution overlap remains substantial. The definite-never group had a 10.5-bar median base, so base duration alone does not explain early failure. MFE/MAE and realized R are stored separately from candidate signal inputs.

## Two concepts; one frozen selection

**A — Developed resistance breakout:** trailing base duration >=5 within <=3 signal ATR; >=2 prior-20 touches within 0.25 ATR of resistance; upper-wick fraction <=0.25. DEVELOPMENT: 84 signals/57 fills/54 completions on 40 completed-trade symbols; 42.59% wins; +0.258R expectancy; PF 1.484. Completed retention 47.37%; NHC 37.04%, DN 25.93%. Removing top two contributors leaves +0.066R over 47 trades.

**B — Trend-supported breakout acceptance, selected:** strict EMA20>EMA50>EMA200, ADX>=25, upper-wick fraction<=0.25. DEVELOPMENT: 92 signals/60 fills/54 completions on 38 symbols; 46.30% wins; +0.323R expectancy; PF 1.614. Same completed retention; NHC 29.63%, DN 16.67%. Removing top two contributors leaves +0.109R over 46 trades. B had stronger expectancy/PF and improved both excursion measures; A did not improve DN. No third concept, alternative threshold, or forward test of A occurred.

Exact frozen experimental rule: **Baseline V1 actionable BREAKOUT AND EMA20>EMA50>EMA200 AND ADX>=25 AND (high−max(open,close))/(high−low)<=0.25**, all at signal time. No entry, stop, target, cost, expiry or holding change. Upper-wick ratios use decimal arithmetic before comparison to preserve exact boundary behavior. The frozen specification is retained as an audit record, not a surviving candidate for production.

## Pullback decision

**Defer for separate redesign; exclude it from this BREAKOUT V2 experiment.** The decision was made before FORWARD-1, using DEVELOPMENT only: 12 completions, 3 wins/9 losses, -0.507R expectancy and 0.356 PF; nine definitely never reached +0.5R. Production Pullback remains unchanged. No Pullback parameter search was performed.

## FORWARD-1 verdict and stop

**REJECTED.** V2 had 34 signals/27 fills/23 completions, 20 completed-trade symbols and 5 wins/18 losses. Completed count fell 58.18%. Its -0.477R expectancy and 0.433 PF were worse than baseline -0.350R and 0.569. Win rate fell from 25.45% to 21.74%; NHC rose slightly from 47.27% to 47.83%. DN fell from 27.27% to 17.39%, which does not compensate for worse realized outcomes.

The immutable forward gate failed expectancy, profit factor, winner concentration, and removal-of-top-two-contributors checks. It passed the 20-trade/15-symbol sample floors and 40% retention floor, so rejection is not merely a small-sample label. **FORWARD-2 was not unlocked, queried or simulated.** The runner stopped automatically and its create-new run marker prevents accidental repeats.

## Implementation and reproducibility

Added only experimental tools, tests and documents: `backtest/redesign/TrainV2Protocol.java`, `StructuralFeatures.java`, `FrozenBreakoutV2.java`; `tools/TrainV2Research.java`, `tools/train_v2_development_report.py`; opt-in Gradle task `trainV2Research`; focused tests and this experiment directory. Existing infrastructure was reused; production Baseline V1 classes were not edited.

Commands used:

```text
./gradlew --offline trainV2Research
python3 tools/train_v2_development_report.py
./gradlew --offline trainV2Research -Pv2Phase=forward
```

Do not delete the forward claim to rerun or tune. An intentional new experiment needs a separately declared protocol. SQL queries are read-only and bounded to the authorized fold. The runner rejects future history before replay. Signal features use only signal-date prefixes; only the existing simulator and excursion diagnosis see post-signal bars, within the fold.

## Verification

Focused protocol, structural-feature, and real-pipeline reproducibility tests passed (10 tests). They cover split boundaries/no overlap, source-prefix causality, immutable features/specification, exact candidate boundaries, wrong-setup isolation, forward locks, one-use reservation, excursion ambiguity, deterministic replay, and unchanged baseline plans. Existing no-lookahead tests remain in the full suite. **One full `./gradlew test check --console=plain` passed: 236 tests, 0 failures, 0 errors, 0 skipped (BUILD SUCCESSFUL). `git diff --check` passed.**

## Next bounded phase

Stop this V2 experiment with classification **REJECTED**. No surviving V2 specification advances. Keep FORWARD-2, external VALIDATION and HOLDOUT closed. A separate DEVELOPMENT-only design review of the entry/setup mechanics and data limitations is appropriate before proposing another predeclared hypothesis; do not optimize these three thresholds against FORWARD-1. A genuinely new future sample would be needed for a stronger independent test after repeated research reuse.
