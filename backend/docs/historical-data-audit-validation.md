# Historical data audit and unchanged-parameter validation

Follow-up: the 2026-09-24 [corporate-action and NSE calendar integrity phase](corporate-action-calendar-data-integrity.md)
adds the canonical calendar, evidence classifications, exact HEG repair, verified VEDL handling,
and the unchanged-parameter rerun. The remainder of this document records the pre-fix baseline.

Audit and validation date: 2026-09-23. The database was read in a read-only,
repeatable-read transaction. No market refresh, historical rewrite, strategy change,
parameter search, scanner work, or UI work was performed.

## Stored data and provenance

The database contains 264,471 `DailyPrice` rows and the same number of
`DailyIndicator` rows for 501 currently active stocks, spanning 2021-09-20 through
2026-09-18. Broad universe coverage begins in July 2024; earlier history is almost
entirely one symbol. Fifteen symbols have fewer than the 250 sessions required for
backtest warmup. JBCHEPHARM stops on 2026-07-16; all other symbols reach the latest
stored date.

`AngelOneClient` requests NSE `ONE_DAY` candles and `CandleMapper` copies the
provider OHLCV values verbatim. The entities store no adjusted-close field,
adjustment factor, action identifier, source vintage, or adjustment status.
Consequently the code cannot certify the series as adjusted or unadjusted. Database
evidence is mixed: HDFCBANK remains near 980 around its August 2025 bonus period,
which is consistent with an adjusted series, while VEDL and HEG retain roughly 63%
to 64% discontinuities. No adjustment factor was inferred and no history was changed.

The price audit found no duplicate stock/date rows, null OHLCV, nonpositive prices,
negative or zero volumes, or indicator rows without a matching price. It found one
invalid candle: NUVAMA on 2025-10-16 has low 1445.40 above close 1445.10. The
backtester excludes causal prefixes containing it. There are also 71 flat
high-equals-low candles across 20 symbols. These satisfy the storage-level OHLC
relationship but can make a strategy prefix ineligible where a nonzero daily range
is required. The union-calendar audit found no internal missing stock/session rows
and no adjacent calendar gap over seven days;
this establishes consistency with the stored union, not completeness against NSE.

All 22 persisted indicator fields on all 264,471 rows exactly matched recomputation
from the stored price prefix at database precision. In addition, 33,066 fixed
full-series-versus-prefix endpoint comparisons had zero differences. This supports
causal calculator behavior and makes the stored indicators reproducible from the
current stored prices. It does not prove the vendor data or indicators had the same
values at the original historical time, because the database has no source-vintage
or calculation-timestamp evidence.

## Risk quarantine findings

The unchanged policy marks Risk UNAVAILABLE when any adjacent bars in the complete
causal prefix have an absolute opening gap of at least 10% or an absolute
close-to-close change of at least 20%. The comparisons are inclusive, causal, and
applied in both directions. The scan found 235 qualifying events across 179 symbols:
218 gap-only, 9 meeting both tests, and 8 close-change-only. Of these events, 232
were already more than 20 symbol sessions old at the database cutoff.

The largest cluster is 124 symbols on 2025-04-07. That cross-sectional pattern is
consistent with a common market shock rather than 124 simultaneous independent data
errors, but the stored database cannot identify its cause. Other isolated extreme
events, including VEDL and HEG, are corporate-action or scaling candidates. They
remain classified as unverified because the repository has no reliable action feed.
NUVAMA is separately classified as demonstrated invalid OHLC. There were no
duplicate, missing-union-session, or zero-volume causes.

In the main validation, Risk UNAVAILABLE accounts for 48,165 evaluations. Of these,
47,655 refer to an event more than 20 symbol sessions old and 510 to an event within
20 sessions. The previous 20-stock control reproduced all 632 Risk exclusions; every
one came from an event more than 20 sessions old. This is the direct result of the
existing full-prefix quarantine policy. Wilder ATR retains a decaying contribution
from older true ranges, and the policy deliberately requires verified repair before
releasing a contaminated prefix. The large exclusion count is therefore expected
under current policy, not a newly demonstrated backtest defect. The safeguard was
not weakened.

## Calendar and freshness

The validation calendar is the sorted union of dates actually stored in
`DailyPrice`. It contains six weekend dates: four isolated one-symbol dates, plus
2025-02-01 for 474 symbols and 2026-02-01 for 501 symbols. The repository has no
canonical NSE session calendar, so these dates were neither removed nor asserted to
be official exchange sessions. No weekday or holiday date is synthesized.

Historical evaluation requires an exact price and indicator row on each supplied
session. The analysis receives the same date as its authoritative latest session, so
weekends, holidays, and long calendar-day gaps do not make a valid stored session
stale. Regression coverage verifies a ten-calendar-day gap between supplied sessions
remains valid and that a missing exact session is excluded. JBCHEPHARM's 45 dates
after its final stored bar are reported as missing/stale rather than filled forward.
The database has no historical suspension, listing-membership, delisting, or inactive
status timeline; all 501 current stock rows are active.

## Predeclared validation

The frozen declaration is in `historical-validation-predeclared.md`. Before results
were inspected, the run was fixed to all 501 stored stocks and 2025-07-01 through
2026-09-18 inclusive: 303 stored sessions and 151,803 stock-date evaluations. Broad
coverage plus the 250-session warmup did not support an honest 18-to-24-month window
without refreshing history, so the largest practical common period was just over 14
months. Short and quarantined histories stayed in the exclusion denominator.

Unchanged assumptions were: 250-session warmup, next-session execution, three-session
entry expiry, 20-session maximum holding, stop-first intraday ambiguity, T1-only full
exit, and planned entry-minus-stop risk for R. Synthetic enabled costs remained 5 bps
entry slippage, 5 bps exit slippage, and 10 bps fees per side. Strategy thresholds,
setup scoring, risk thresholds, entry/stop/target construction, minimum 1.50 reward to
risk, and all trade rules were unchanged.

## Results

| Metric | Combined | BREAKOUT | PULLBACK |
| --- | ---: | ---: | ---: |
| Signals | 643 | 580 | 63 |
| Filled / completed | 452 / 449 | 405 / 402 | 47 / 47 |
| Expired | 187 | 171 | 16 |
| Censored or invalid | 7 | 7 | 0 |
| Wins / losses / breakeven | 133 / 316 / 0 | 119 / 283 / 0 | 14 / 33 / 0 |
| Win rate | 29.62% | 29.60% | 29.79% |
| Average winning R | 1.669 | 1.747 | 1.000 |
| Average losing R | -1.033 | -1.044 | -0.943 |
| Expectancy / average R | -0.233 | -0.218 | -0.364 |
| Median R | -1.056 | -1.063 | -1.038 |
| Profit factor | 0.680 | 0.704 | 0.450 |
| Target / stop / timeout rate | 24.28% / 66.15% / 9.58% | 25.62% / 67.41% / 6.97% | 12.77% / 55.32% / 31.91% |
| Average holding sessions | 7.30 | 6.68 | 12.64 |

The seven censored records are `DATA_END` outcomes. No portfolio equity curve or
portfolio drawdown was calculated.

| Signal quarter | Signals | Completed | Expectancy R | Profit factor |
| --- | ---: | ---: | ---: | ---: |
| 2025 Q3 | 111 | 80 | -0.091 | 0.867 |
| 2025 Q4 | 174 | 117 | -0.126 | 0.815 |
| 2026 Q1 | 117 | 93 | -0.555 | 0.354 |
| 2026 Q2 | 113 | 74 | +0.124 | 1.203 |
| 2026 Q3 through September 18 | 128 | 85 | -0.472 | 0.406 |

Four of five slices are negative and the single positive slice does not offset the
others. BREAKOUT is negative overall and in four slices; PULLBACK is negative overall,
has only 47 completed trades, and has a 31.91% timeout rate. The neutral engineering
classification is **strategy performance currently negative and unstable across
periods**, with enough breadth for a later robustness/design phase but no evidence of
profitability.

Signals span 207 symbols; fills and completed trades span 183. The most completed
trades for one symbol is 10 (LTF), followed by 9 (RBLBANK), so the sample is not
dominated by one name. Descriptive total-R contributors are SCHNEIDER +10.246R,
CANBK +7.776R, LTF +7.174R, USHAMART +5.815R, and FORTIS +5.716R. The bottom five are
BAJAJ-AUTO -6.859R, HINDALCO -4.981R, ABDL -4.928R, KARURVYSYA -4.726R, and EMCURE
-4.283R. These are audit observations, not tuning inputs.

## Exclusions and limitations

The 151,803 evaluations comprise 643 signals and these exclusions:

- 48,165 Risk UNAVAILABLE due to unverified discontinuities;
- 12,506 history unavailable: 12,232 warmup, 229 invalid/duplicate full history,
  and 45 missing/stale aligned sessions;
- 90,489 no actionable plan: 89,566 strategy NONE, 94 strategy NOT_ELIGIBLE,
  and 829 trade-plan rejections (755 inadequate T1 reward/risk, 66 excessive stop
  distance, and 8 invalid/duplicate recent OHLCV histories).

Present-day universe membership creates survivorship and listing bias. Inactive and
delisted stocks, historical index membership, and historical stock eligibility are
unavailable. Corporate actions and vendor revisions are not fully identified; prices
may be mixed-adjustment. The calendar is a stored-data approximation. Daily OHLC
cannot establish intraday ordering, queue position, spread, liquidity, price-band, or
market-impact behavior. Costs are synthetic. Signals may overlap and are not a
portfolio simulation. The common outcome cutoff creates seven censored records.
Historical results are not live-trading validation and do not establish future
performance.

The next bounded phase should resolve price/action provenance with an authoritative
corporate-action source and canonical exchange calendar, then define a separate
robustness and strategy-revision protocol. Any later parameter work should use a
newly declared training/validation split or walk-forward design and should preserve
an untouched holdout. No optimization belongs in this phase.
