# V1 risk analysis: historical validation and hardening

Risk scores observed daily-price volatility suitability from 0–100: higher means lower observed volatility risk. This is neither a probability of profit nor a measure of complete investment risk, trade permission, direction, or liquidity. No strategy, entry, stop, target, position sizing, or backtesting engine is included.

The later [corporate-action and NSE calendar integrity phase](corporate-action-calendar-data-integrity.md)
supersedes this document's original no-calendar/no-action-catalog assumptions. Scoring thresholds
remain unchanged.

## Formulas and unchanged scoring thresholds

| Component | Metric | Inclusive upper limits → points |
|---|---|---|
| ATR percent (50) | 100 × same-date persisted Wilder ATR14 / current close | 2 → 50; 4 → 35; 6 → 15; above 6 → 0 |
| Range expansion (25) | Mean normalized true range over latest 5 sessions / preceding 15 sessions | 1.25 → 25; 1.75 → 15; 2.5 → 5; above 2.5 → 0 |
| Overnight gaps (25) | Maximum absolute open-to-previous-close percentage over latest 20 sessions | 1 → 25; 2 → 15; 4 → 5; above 4 → 0 |

For session t, TR = max(high − low, abs(high − previous close), abs(low − previous close)). Normalized TR = 100 × TR / previous close. Gap = 100 × abs(open − previous close) / previous close. Twenty ranges require 21 OHLC bars: 20 strictly prior bars plus T. The first 15 ranges form the baseline; the final five include T. A zero baseline is unavailable; zero recent ranges or zero gaps are valid.

The existing ATR producer seeds with the mean of its first 14 true ranges (the first bar uses high − low because no previous close is available), then applies Wilder's recurrence ATR(t) = (13 × ATR(t−1) + TR(t)) / 14. Implementation smooths a sum and divides by 14, rounding divisions to 10 decimal places. ATR therefore retains influence from earlier history, not just the last 14 sessions. Risk consumes the persisted ATR; it does not silently substitute a new ATR.

Risk arithmetic uses BigDecimal with DECIMAL128 division before exposing double metrics, avoiding observed binary floating-point threshold errors. Positive values that underflow to zero or overflow double representation are rejected. Null/zero/negative ATR is unavailable, rather than a claim of perfect safety. A valid assessed score of zero remains VERY_WEAK. Strength thresholds remain 85/70/50/25; UNAVAILABLE has null score, empty component breakdown and an explanatory reason. There is no partial-score normalization.

## Interpretation for 3–20 trading-day swings

Daily ATR14, a five-session recent window and a twenty-session gap window are understandable descriptive horizons for this use case. They have **not** been validated as optimal predictors of risk over 3, 5, 10 or 20 future sessions. ATR% measures volatility level; expansion measures relative change; maximum gap measures the largest observed overnight discontinuity. These components are intentionally overlapping, not independent: gaps also enter TR and ATR. One event can reduce all three scores. Expansion can penalize a rise from an unusually quiet baseline even when absolute volatility remains modest. Maximum gap is sensitive to one observation and changes abruptly when that observation leaves the window.

The 50/25/25 allocation and scoring thresholds remain **heuristics**, unchanged by this audit. Distribution coverage alone does not validate predictive power. No optimization to one symbol, forward-return tuning, extra indicators, or simulated trading was performed. Low ATR receives more points but does not establish enough price movement for a profitable trade. ATR's conventional volatility interpretation is described by [Fidelity](https://www.fidelity.com/learning-center/trading-investing/technical-analysis/technical-indicator-guide/atr).

## Data requirements and causality

- Dated, valid current OHLC and a positive same-date ATR14; at least 20 distinct strictly prior sessions.
- OHLC must be positive, finite in double representation, and low ≤ open/close ≤ high. All supplied prior OHLC and dates must be valid and unique because they are treated as ATR source history.
- Callers must supply the complete available price prefix used to produce ATR. `AnalysisContextFactory` currently loads full history. Truncating the prefix can hide an older contaminated ATR source; there is no persisted ATR provenance to detect this.
- Risk sorts a copy and ignores dated future and same-date history copies. The current bar is authoritative. Undated/null history cannot be assigned to a safe window and is rejected. Session freshness now uses the versioned NSE calendar.
- Risk for T uses only bars dated ≤ T and ATR dated T. `IndicatorService`, `TrueRangeCalculator`, `WilderSmoothingCalculator` and `AtrCalculator` were inspected; their ATR path is causal. Prefix tests compare full-series ATR at T with recomputation through T, and confirm future history cannot change risk.
- T's close/high/low are only known after the session closes. This is an end-of-day score, not a same-session entry signal. The current loader can request today's candle; ingestion has no completed-session marker, so callers must wait for the completed daily candle.
- The historical audit joins ATR on the exact stock/date, feeds strict prefixes, and caps dates at an explicit as-of date. It uses today's database snapshot, not archived data vintages. Later vendor revisions and retroactive corporate-action adjustments mean this is not proof of point-in-time data availability.

## Earlier corporate-action policy (superseded 2026-09-24)

The following records the conservative policy used for the earlier audit. The current verified-action
segmentation, exact HEG repair, and remaining limitations are documented in
[corporate-action-calendar-data-integrity.md](corporate-action-calendar-data-integrity.md).

`AngelOneClient` requests NSE ONE_DAY candles. `CandleMapper` copies their OHLCV directly; `DailyPriceService` performs no adjustment. `DailyPrice` and `DailyIndicator` contain no adjustment factors, action calendar, verification flag or source vintage. No reliable machine-readable action information exists in the project.

Actual database evidence is mixed:

- HDFCBANK prices remain around 980 across its August 2025 1:1 bonus: stored close 982.05 on August 25, open 979.50 on August 26, and close 957.80 on August 28. This is consistent with bonus-adjusted history, an inference rather than a vendor-wide guarantee. The bank's [official allotment disclosure](https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/about-us/stakeholders-information/disclosures/other-stock-exchange-disclosure/18/28aug2025-se-disclosure-allotment.pdf) confirms the bonus and August 27 record date.
- VEDL close 773.60 on April 29, 2026 is followed by open 289.50 on April 30: −62.5776%. The company's [demerger disclosure](https://www.vedantalimited.com/public/uploads/19057/VEDLSEIntimationRecordDate20April2026signed.pdf) identifies May 1 as the effective/record date. The retained discontinuity near that event is not safely interpretable as an ordinary overnight trading loss. No inferred adjustment factor was applied.

Accordingly, any adjacent pair in the **entire supplied prefix through T** with absolute overnight gap **≥10%** or absolute close-to-close change **≥20%** makes risk UNAVAILABLE. Comparisons include the exact boundary and both directions. These are conservative, heuristic data-quality quarantine limits, not corporate-action classifiers or new risk score tiers. The close check also catches severe discontinuities that occur after a normal opening print.

An old flagged event does not become safe merely by leaving the 20-session scoring window: Wilder ATR still contains it. Invalid older OHLC or duplicate dates also quarantine the result. There is no expiry, inferred split ratio, volume-based guess, event whitelist or automatic bypass. Remediation requires verified, consistently adjusted OHLC history and a matching rebuilt ATR history. The current append-only indicator producer does not repair previously persisted indicators automatically; merely rerunning it is insufficient. No database records were changed in this phase.

**Limitations:** genuine market shocks also trigger quarantine; small bonuses/dividends or multiple sub-threshold adjustments can escape it. An unflagged series is not certified corporate-action clean. In particular, dividend-related gaps below 10% may still enter risk metrics. Comprehensive correction requires trustworthy action metadata and data provenance; this guard does not replace them. The persistent guard sacrifices substantial availability rather than guessing events are safe or unsafe. Strategy implementation may consume the explicit unavailable state, but production readiness remains conditional on resolving this data-quality gap.

## Historical audit performed 2026-09-19

A read-only local PostgreSQL query covered **247,262 rows, 500 stocks, 2024-07-10 through 2026-08-04**. No external market service was called and no data was written. The audit uses all loaded stocks, not a cherry-picked symbol. It recomputed Wilder ATR incrementally: **240,762 stored ATR values matched exactly to their stored 10-decimal precision**; 6,500 rows lacked ATR (initial warmup). One further current row failed validity checks. Agreement validates the computation on stored candles, not economic correctness of those candles.

| Observation | Before hardening | After hardening |
|---|---:|---:|
| Available stock-date scores | 237,241 | 181,214 |
| Unavailable stock-date scores | 10,021 | 66,048 |
| Score p10 / p25 / median / p75 / p90 | 40 / 55 / 65 / 75 / 85 | 40 / 55 / 65 / 75 / 85 |
| Median ATR% | 3.2195 | 3.0868 |
| Median expansion ratio | 0.9632 | 0.9668 |
| Median maximum gap% | 2.0656 | 2.0152 |
| Score 85–100 | 28,859 | 24,241 |
| Score 70–84 | 60,996 | 47,924 |
| Score 50–69 | 97,779 | 76,376 |
| Score 25–49 | 46,849 | 31,149 |
| Score 0–24 | 2,758 | 1,524 |

After hardening, unavailable reasons comprise 55,851 discontinuity rows, 196 invalid prior-history rows, 6,501 invalid/missing current OHLC or ATR rows, and 3,500 additional insufficient-history rows. Latest stored rows are available for **325/500 stocks**; 174 are quarantined for discontinuities and one (NUVAMA) for invalid prior OHLC. Baseline gap windows ≥10% occurred in 4,125 scored rows across 169 stocks. The larger final quarantine includes close-change flags, warmup events, and persistent ATR contamination. The lower median ATR after filtering is not evidence of better performance: the sample changed.

Representative symbols were selected by the distribution of full-period median ATR%, among stocks with at least 200 baseline scored rows (minimum, roughly 10th/50th/90th percentile, maximum):

| Symbol | Baseline observations | Baseline median ATR% | Baseline median score | Hardened observations / median score |
|---|---:|---:|---:|---:|
| HDFCBANK | 493 | 1.7355 | 90 | 493 / 90 |
| LICI | 493 | 2.3459 | 75 | 493 / 75 |
| EMAMILTD | 493 | 3.2273 | 65 | 493 / 65 |
| CEMPRO | 493 | 4.1778 | 45 | 30 / 40 |
| OLAELEC | 472 | 5.5373 | 40 | 0 / unavailable |

On the 181,214 available hardened observations, pooled Pearson correlations are ATR%/expansion 0.0987, ATR%/maximum gap 0.3999, and expansion/maximum gap −0.0209. This supports measuring different aspects but does not establish independence: observations overlap in time, share stocks, and exclude quarantined data.

Selection of examples uses the full sample only for descriptive reporting, never as an input to a historical score. OLAELEC illustrates the false-positive/coverage cost: an early large move quarantines later scores, without claiming that move was a corporate action. The database's current-stock universe can have survivorship bias and lacks multiple independent market cycles. No future-horizon risk outcome validation was performed.

Among dates still available after hardening, only **two scores changed**: MSUMI on September 5–6, 2024, from 65 to 75. The historical open 48.96 versus prior close 48.00 is exactly 2%; the old binary calculation produced 2.0000000000000018 and incorrectly awarded five rather than fifteen gap points. The regression test uses these decimal prices.

Examples: ATR 2%, expansion 1 and no gaps scores 100. ATR 4% earns 35 ATR points; exactly 2% gap earns 15 gap points. A valid 9% gap with ATR 10% and expansion above 2.5 can score zero. A 50% split-like discontinuity or exactly 10% unexplained opening gap returns UNAVAILABLE, never zero or 100.

## Reproducing the optional audit

`tools/RiskHistoryValidation.java` is a Java 21 source launcher that calls the real RiskAnalyzer, with a separate incremental ATR cross-check. It never starts Spring. It uses a read-only transaction, a single ordered query, fetch size 1,000 and a bounded query timeout. Required arguments are properties file, output CSV and as-of date. Credentials are read locally and never printed. The CSV reports stock/date, metrics, availability reason, prices and stored/recomputed ATR.

After `./gradlew classes`, run with Java 21 and a classpath containing `build/classes/java/main`, the cached PostgreSQL JDBC jar, and optionally the Jakarta Persistence API jar (to suppress source compilation annotation warnings):

```sh
java -Xmx512m -cp "build/classes/java/main:$PG_JAR:$JPA_JAR" \
  tools/RiskHistoryValidation.java src/main/resources/application.properties \
  /path/to/risk-audit.csv 2026-09-19
```

Set PG_JAR and JPA_JAR to the resolved local dependency paths. This is an opt-in diagnostic, not part of automated tests. It assumes the standard schema and readable OHLC; malformed database fields can cause it to stop rather than fabricate results. The baseline audit was run against the original compiled analyzer before edits; use that revision to reproduce the before column. Raw database exports are not committed.

## Integration and checks

Overall weights remain Trend 35%, Momentum 25%, Volume 25%, Risk 15%. The final score requires all four scores; quarantined risk leaves final score unavailable while component/provisional breakdowns remain visible. MFI remains exclusively in Momentum. The trend shortlist and sort order are unchanged.

Unit coverage includes every score threshold, inclusive decimal boundaries, both discontinuity boundaries/directions, split/bonus-like gaps, consistently scaled history, older contamination, invalid/insufficient history, numerical extremes, exact 15/5 indexing, strict historical prefixes, and valid zero versus unavailable. The service test exercises quarantine propagation to overall scoring. Tests use the isolated H2 profile and require neither PostgreSQL nor external market services.


Final verification: `./gradlew --offline --no-watch-fs clean test check --console=plain` completed successfully, including production/test compilation. JUnit XML totals: **74 tests, 0 failures, 0 errors, 0 skipped**, across six suites. `git diff --check` passed. The optional database audit was separate from tests. Existing untracked `java_pid2158.hprof` was preserved; there were no pre-existing tracked modifications.

Readiness: sufficiently hardened to begin a separately authorized Strategy Engine development phase that respects UNAVAILABLE. This is not a production-readiness or trading-performance sign-off. Reliable action metadata, consistent data repair/recomputation, completed-session guarantees, and prospective horizon-specific risk validation remain outstanding. No Strategy Engine work was performed.
