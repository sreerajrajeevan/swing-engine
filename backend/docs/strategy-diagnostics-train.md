# Baseline V1 TRAIN diagnostics

Run date: 2026-09-24. Rules and session boundaries were frozen in
[`baseline-v1-and-diagnostic-split.md`](baseline-v1-and-diagnostic-split.md) before
this diagnostic run. No Strategy, TradePlanner, simulation, cost, or Risk threshold
was changed.

## Locked chronological sample

| Split | Sessions and dates | Evaluations | Signals / fills / completed | BREAKOUT signals / completed | PULLBACK signals / completed |
| --- | --- | ---: | ---: | ---: | ---: |
| TRAIN | 182; 2025-07-01–2026-03-23 | 91,182 | 401 / 289 / 288 | 358 / 256 | 43 / 32 |
| VALIDATION | 61; 2026-03-24–2026-06-24 | 30,561 | 100 / 66 / 56 | 94 / 52 | 6 / 4 |
| HOLDOUT | 60; 2026-06-25–2026-09-18 | 30,060 | 142 / 97 / 94 | 128 / 84 | 14 / 10 |

Validation and holdout rows were reduced to these counts. Their feature buckets,
winner/loser distributions, performance metrics, contributors, and outcomes were
not emitted or inspected. Each partition stops outcome simulation at its own final
session, so TRAIN outcomes do not cross into VALIDATION.

## TRAIN baseline

| Metric | Combined | BREAKOUT | PULLBACK |
| --- | ---: | ---: | ---: |
| Completed trades | 288 | 256 | 32 |
| Wins / losses | 84 / 204 | 77 / 179 | 7 / 25 |
| Win rate | 29.17% | 30.08% | 21.88% |
| Expectancy | -0.253R | -0.214R | -0.565R |
| Profit factor | 0.658 | 0.710 | 0.254 |
| Stop / target / timeout | 67.01% / 23.96% / 9.03% | 67.19% / 25.78% / 7.03% | 65.63% / 9.38% / 25.00% |

The dataset contains 288 completed TRAIN trades. Identity/outcome, signal-time
features, and post-entry excursion fields are separate records in code. Every signal
field is extracted from prices/indicators dated no later than the evaluation date.
MFE/MAE uses only entry/exit fills on boundary bars and complete OHLC for interior
holding sessions, avoiding claims about unknowable intrabar ordering.

## Winner versus loser findings

BREAKOUT winner and loser distributions overlap heavily. Winner versus loser medians
were: Overall score 86.50 versus 84.25, Momentum 80 versus 72, RVOL 1.69 versus 1.83,
ADX 29.28 versus 27.74, ATR% 2.40 versus 2.46, stop distance 1.10 versus 1.00 ATR,
breakout distance 0.386 versus 0.398 ATR, body/range 0.689 versus 0.666, and close
location 0.844 versus 0.828. Trend, Risk, RSI, resistance touches, and planned R:R
showed little useful separation. All completed plans had uncapped 2R T1 and rising
OBV, so those fields cannot explain outcome variation in this sample.

PULLBACK has only seven winners, so differences are weak evidence. Winner versus
loser medians were: ATR% 2.12 versus 2.39, stop distance 2.88 versus 2.59 ATR,
pullback depth 1.63 versus 1.54 ATR, pullback length one versus two bars, RVOL 1.15
versus 1.22, and maximum gap 0.89% versus 1.14%. Recovery range and close location
were almost identical. The small sample does not justify a production rule.

## Quantified failure modes

- **Tight-stop BREAKOUT plans:** below 1.25 ATR produced 181 trades, 24.86% wins,
  -0.344R expectancy, and 0.576 profit factor. At least 1.25 ATR produced 75 trades,
  42.67% wins, +0.101R expectancy, and 1.183 profit factor. The retained group was
  positive in 2025 Q3/Q4 but fell to -0.600R in 2026 Q1, so it is not temporally robust.
- **Low-volatility BREAKOUTS:** ATR% below 2 produced 48 trades, 22.92% wins,
  -0.494R, and 0.442 profit factor. ATR% at least 2 produced 208 trades, 31.73% wins,
  -0.149R, and 0.788 profit factor. The latter still lost overall and deteriorated
  sharply in 2026 Q1.
- **Upper-bound extension:** BREAKOUT distance of 1.25–1.50 ATR produced nine trades,
  all losses, with -1.096R expectancy. Below 1.25 ATR produced 247 trades, 31.17%
  wins, and -0.181R. Nine observations are too few for confidence.
- **False-breakout/reversal profile:** 172 of 256 BREAKOUT trades stopped. Of 179
  losing trades, 110 never achieved +0.5R, while 41 reached +1R and later lost.
  This separates immediate failures from reversals but does not establish an exit rule.
- **PULLBACK recovery failure:** 21 of 32 stopped, eight timed out, and only three
  reached target. Eighteen of 25 losses never achieved +0.5R and 22 never achieved
  +1R. Stop distance at least 2.75 ATR retained only 11 trades (six wins, -0.018R,
  0.955 profit factor); the sample is too small and remained negative in later TRAIN slices.

## Market regime

The repository stores Nifty 500 membership but no causal broad-index price history.
No market regime was invented. TRAIN time slices and candidate stability were checked
only as robustness diagnostics; they do not substitute for an index regime.

## Candidate revisions for the next phase

These are independent candidates derived only from TRAIN. They must first be tested
separately, then at most a small frozen subset compared on VALIDATION. They were not
implemented here.

1. **Reject BREAKOUT plans with planned stop distance below 1.25 ATR.** Affects
   181/256 completed TRAIN trades and retains 75. Strong aggregate separation, but
   large trade-count reduction and 2026-Q1 failure create high regime/overfit risk.
2. **Require BREAKOUT ATR% at least 2.0.** Affects 48/256 and retains 208. This is a
   movement floor, not a volatility-risk reward. The retained sample improved but
   remained negative, so expected benefit is modest and regime-dependent.
3. **Reduce maximum BREAKOUT close extension from 1.50 to below 1.25 ATR.** Affects
   9/256, all losses. The rationale is momentum exhaustion near the current upper
   boundary; sample risk is very high.
4. **Reject PULLBACK plans with stop distance below 2.75 ATR as an exploratory
   structural-quality rule.** Affects 21/32 and retains 11. The retained group was
   near breakeven, but seven total winners make this the highest-overfit-risk candidate.

No combination was selected, no threshold was changed, and none of these ideas has
validation evidence. Historical diagnostics do not establish profitability.
