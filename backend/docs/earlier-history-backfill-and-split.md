# Earlier-history backfill and sealed research split

Status: **data integration complete; split predeclared; no strategy outcomes inspected**.

## Source and ingestion boundary

The bounded append-only import uses the configured Angel One `ONE_DAY` historical-candle endpoint for
2024-01-01 through 2024-07-09. All 501 configured tokens were requested at one request per second:
501 succeeded, none failed, none lacked a token, and 46 returned no data because their stored histories
begin after this interval. The provider returned 58,453 rows across 455 symbols; 130 PFOCUS rows already
existed, so 58,323 provider rows were inserted. A replay matched all 58,453 returned rows and inserted zero.

Angel does not expose adjustment status or source vintage in this response. Values are persisted verbatim.
Comparison with official NSE reports shows that most rows match exactly, while some histories use a
consistent later adjustment scale. Historical token/name continuity is therefore not guaranteed. The code
does not infer ratios, rescale rows, interpolate bars, or overwrite existing rows.

The provider omitted 17 internal bars. Thirteen were appended from exact official NSE daily reports only
after their official previous close matched the stored prior close. The remaining gaps are GVT&D, MSUMI,
TARIL and TATAINVEST on 2024-03-28: two lack an exact current-symbol match in the historical report and two
use an incompatible official/stored scale. They remain gaps. The official fallback manifest and its causal
indicator rebuild are idempotent.

## Canonical 2024 calendar

The canonical calendar now covers 2024-01-01 through 2026-12-31. Calendar year 2024 has 249 capital-market
sessions, including the official special sessions on January 20, March 2, May 18 and November 1. January 22,
May 20 and November 20 are amendment holidays. The backfill interval contains exactly 130 sessions.

Sources: NSE/CMTR/59722; amendments NSE/CMTR/60338, NSE/CMTR/61518 and NSE/CMTR/64960; special-session
circulars NSE/MSD/59999, NSE/MSD/60677, NSE/MSD/61893 and NSE/CMTR/64628.

## Corporate actions and data quality

The prefix introduced 58 threshold discontinuities: 54 official-report-confirmed market moves, three exact
official corporate-action boundaries (COCHINSHIP split, CGCL bonus and ASTERDM special dividend), and one
unverified historical-name event (HBLENGINE). The newly connected July 9/10 boundary exposed incompatible
vendor scales for HEG and VEDL; both are recorded as `DATA_ANOMALY` and remain quarantined. No price row was
altered for any classification.

The versioned classification catalog now contains 295 rows: 282 `GENUINE_MARKET_MOVE`, seven `UNVERIFIED`,
four `VERIFIED_CORPORATE_ACTION`, two `DATA_ANOMALY`, and no inferred action. The unchanged Risk guard still
quarantines every unexplained >=10% opening gap or >=20% close change across the full causal prefix.

Final storage contains 326,307 prices and 326,307 indicators for 501 symbols, with zero duplicates, zero
orphans, zero noncanonical 2024 dates and four documented internal gaps. NUVAMA 2025-10-16 remains the one
known invalid OHLC row and is outside this new research stream. JBCHEPHARM is the one symbol stale relative
to the database-wide latest date; its stored history ends 2026-07-16, also outside this split.

The earliest stored price is 2021-09-20. The earliest globally valid EMA200/ATR14 indicator is 2022-07-07
for the one long-history symbol. Before 2025-07-01, 454 symbols now have at least 250 sessions, including
453 of the previous 455-symbol July-2024 core. The other two prior-core symbols are ABDL (248 sessions) and
EMCURE (242 sessions). At 2025-01-02, 446 symbols have completed the 250-session warmup.

The causal audit compared every one of the 22 persisted indicator fields on all 326,307 rows with full
recomputation: zero mismatches. It also performed 33,066 fixed prefix/full endpoint comparisons: zero errors.

## New predeclared stream

These boundaries were selected from calendar and coverage counts only. No signal, trade, win rate,
expectancy, profit factor, feature distribution, contributor, setup or outcome query was run.

| Fold | Canonical sessions | Dates | Warmup-eligible stock-session rows | Distinct eligible symbols | Status |
| --- | ---: | --- | ---: | ---: | --- |
| NEW DEVELOPMENT | 60 | 2025-01-02 through 2025-03-27 | 26,840 | 448 | Available for V4 research only |
| NEW FORWARD | 31 | 2025-03-28 through 2025-05-16 | 13,931 | 453 | Locked until one V4 specification is frozen |
| NEW HISTORICAL HOLDOUT | 31 | 2025-05-19 through 2025-06-30 | 14,069 | 454 | Sealed |

Risk quarantine is retained in the denominators. Without evaluating strategy results, the unchanged
full-prefix discontinuity rule marks 4,044 / 4,718 / 5,251 eligible stock-session rows unavailable in the
three folds respectively. Missing, short, invalid or quarantined symbols must not be silently removed based
on later information.

The stream ends before the existing 2025-07-01 TRAIN period, so it does not reuse existing FORWARD-1,
FORWARD-2, external VALIDATION or HOLDOUT. The next experiment may inspect only NEW DEVELOPMENT. It may run
one unchanged frozen candidate on NEW FORWARD. NEW HISTORICAL HOLDOUT remains inaccessible until a later,
explicitly authorized final test.

The prospective paper journal is independent: `BASELINE_V1`, start/last processed session 2026-09-29,
zero signals and zero trades. This task neither read paper outcomes for research nor changed any paper row.
