# Corporate-action and NSE calendar data integrity

Validation date: 2026-09-24. This phase changed data integrity, calendar handling,
and Risk provenance only. Strategy, trade-planning, execution, holding, slippage,
fee, and backtest parameters were not changed.

**2026-09-30 addendum:** this document preserves the earlier validation snapshot.
The calendar and classification catalogs were subsequently extended by the
earlier-history backfill. Current coverage, counts, limitations and the sealed
pre-2025-07-01 split are recorded in `earlier-history-backfill-and-split.md`.

## Canonical NSE equity sessions

At this validation snapshot, the versioned local calendar covered 2025-01-01
through 2026-12-31. Normal sessions are derived from the official NSE
capital-market holiday publications (2025 circular `NSE/CMTR/65587` and the NSE
2026 holiday master), with official special sessions added explicitly: 2025-02-01
(`NSE/CMTR/65729`), 2025-10-21 (`NSE/CMTR/70319`), 2026-02-01
(`NSE/CMTR/72349`), and the NSE-noted 2026-11-08 Muhurat session. The artifact has
496 sourced sessions. Dates outside its coverage fail closed.

`NseTradingCalendar` supports membership, previous/next session, inclusive ranges,
session distance, and latest expected session. Historical runners, context
construction, strategy/trade freshness, and the daily-price request boundary now
use it. No missing OHLCV row is synthesized.

For the fixed 2025-07-01 through 2026-09-18 validation window, the calendar and
stored union both contain 303 sessions: zero missing union sessions, zero extra
sessions, and zero non-session/weekend rows. Per-symbol comparison found 1,429
missing rows across 21 symbols. Twenty symbols account for 1,384 leading rows and
represent shorter/listing histories. Active JBCHEPHARM alone has 45 trailing rows
(last row 2026-07-16), so it is stale/suspended/absent but the database cannot
distinguish the cause. There are no inactive stocks and no internal missing rows.
The six weekend dates previously found in the full database are exchange sessions,
not stray bars: 2023-11-12 Muhurat; the official 2024-01-20, 2024-03-02, and
2024-05-18 special sessions; and the two Budget sessions above. The first four are
outside the runtime artifact's current 2025-2026 coverage.

## Corporate-action evidence and classifications

Evidence comes from the official NSE corporate-action API and official NSE daily
security reports. The audit does not use price ratios as proof. The versioned
classification file contains the 235 currently observed threshold discontinuities:

| Classification | Count |
| --- | ---: |
| `VERIFIED_CORPORATE_ACTION` | 1 |
| `GENUINE_MARKET_MOVE` | 228 |
| `DATA_ANOMALY` | 0 |
| `UNVERIFIED` | 6 |

VEDL on 2026-04-30 is the sole verified mechanical event, an NSE-reported
demerger. Five renamed/historical symbols were absent from the official EQ report
on their stored event date and remain unverified. HEG is the sixth: after repair,
the official 2026-09-07 report itself shows previous close 728.25, open 260.00,
close 272.20 and an EQ-to-BE series change, but the NSE action API contains no HEG
action. It remains unverified; no ratio was inferred. PNBHOUSING has an official
Rs 5 dividend on 2025-08-01, which does not explain its threshold-sized move, so
the move is retained as a market move rather than granted a mechanical-action bypass.

## Price policy and repair

The project retains raw/unadjusted OHLCV. Angel One `ONE_DAY` values are stored
verbatim on ingestion; adjusted close, adjustment factors, source vintage, and
vendor adjustment status are unavailable. The code never manufactures adjusted
candles. A row changes only when exact official daily OHLCV proves the stored value
wrong.

HEG contained a mixed segment: stored 2026-08-05 through 2026-09-04 values differed
from every corresponding official NSE daily report, while rows from 2026-09-07
again matched NSE exactly. The repair manifest therefore replaces 23 rows with the
23 exact official reports. It rebuilds all 22 persisted indicator fields causally
from the earliest repair date, changing 32 unique indicator dates. The repair is
transactional, checks that every target matches either the audited-before or
official-after state, groups repairs by symbol, and is idempotent. A repeat run
reported 23 declared, 0 price changes, and 0 indicator changes. NUVAMA 2025-10-16
remains invalid and excluded because the evidence does not justify inventing its low.

After repair, all 264,471 indicator rows match full recomputation at persistence
precision, and 33,066 prefix/full-series endpoint comparisons have zero errors.
This verifies calculator causality against the current database, not historical
vendor-vintage availability.

## Risk behavior and unchanged validation

Unverified opening gaps of at least 10% or close-to-close changes of at least 20%
still quarantine the complete causal prefix indefinitely. A verified mechanical
action is recognized only on its effective date or later. Risk discards pre-action
volatility state, requires 20 completed post-action sessions, recomputes Wilder
ATR14 from the post-action segment, and then applies the unchanged 20-session Risk
score. An action after evaluation date T cannot affect T.

Risk UNAVAILABLE fell from 48,165 to 48,087. VEDL accounts for the exact net release:
20 post-action warmup dates remain unavailable and 78 later dates become usable.
The 10%/20% guards were unchanged. There are 177 symbols causing Risk UNAVAILABLE
inside the validation window; 178 symbols retain unresolved discontinuities across
the full audit history. The raw discontinuity scan remains 235 events across 179
symbols because HEG's corrected raw series exposes the official but unexplained
2026-09-07 jump, rather than hiding it through mixed scaling.

The exact same 501-stock, 303-session validation was rerun for 2025-07-01 through
2026-09-18 with 250-session warmup, three-session entry expiry, 20-session maximum
holding, stop-first OHLC ambiguity, 5 bps entry/exit slippage, and 10 bps fees per
side. It produced the same 643 signals and the same completed trades:

| Metric | Combined | BREAKOUT | PULLBACK |
| --- | ---: | ---: | ---: |
| Signals | 643 | 580 | 63 |
| Filled / completed | 452 / 449 | 405 / 402 | 47 / 47 |
| Wins / losses | 133 / 316 | 119 / 283 | 14 / 33 |
| Win rate | 29.62% | 29.60% | 29.79% |
| Expectancy | -0.233R | -0.218R | -0.364R |
| Profit factor | 0.680 | 0.704 | 0.450 |

Quarterly combined expectancy was -0.091R, -0.126R, -0.555R, +0.124R, and
-0.472R; four of five slices remained negative. Completed trades span 183 symbols.
Descriptive top contributors were SCHNEIDER, CANBK, LTF, USHAMART, and FORTIS;
bottom contributors were BAJAJ-AUTO, HINDALCO, ABDL, KARURVYSYA, and EMCURE. These
were reported after the fixed run and were not used to modify rules.

## Limits

The universe has survivorship bias and no delisted/inactive history. Corporate-action
evidence remains incomplete, historical vendor revisions are not archived, and the
calendar artifact currently covers only 2025-2026. OHLC does not resolve intraday
ordering, costs are synthetic, overlapping trades are not a portfolio simulation,
and no portfolio drawdown is reported. Historical performance is not live-trading
validation.
