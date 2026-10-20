# Development action-severity shield V3

`NSE-FREE-DEV-2015-2026-V3` is `DEVELOPMENT_ONLY`. It refines V2 action masks without replacing V1/V2, importing additional source data, promoting hints, or changing any trading rule. Date coverage remains 2015-01-01 through 2026-09-23. Instrument exclusions and every protected date/lookback mask are copied exactly from V2 and checked for equality.

## Action-severity policy

Policy `ACTION-SEVERITY-RETURN-CONTINUITY-V1` examines source type and purpose deterministically. Complex/mechanical wording takes precedence over incidental dividend/meeting wording.

| Severity | Window treatment |
|---|---|
| NON_PRICE_CONTAMINATING | Dividend, AGM, interest, routine closure/meeting evidence retained; no hint quarantine. Cash dividends are not adjusted for price momentum. |
| MECHANICAL_PRICE_EVENT | Unresolved split/reverse split/consolidation/bonus quarantines crossing history. An exact official match must also pass the existing official analytical-factor gate before its hint mask clears. |
| COMPLEX_PRICE_EVENT | Rights, merger, demerger, capital reduction, scheme/restructuring quarantine crossing histories. No invented factors. |
| IDENTITY_EVENT | Requires a last pre-event observation and a first post-event observation within ten calendar days, with the same internal identity and nonmissing same ISIN across event, with no conflicting storage-key identity evidence available through t. Rename evidence never merges identities. |
| UNKNOWN | Low-confidence evidence alone is retained. Price-affecting wording, a raw discontinuity within three calendar days of the event, or an observed identity/ISIN transition near the event can support quarantine. Supporting evidence must already exist through t. |

Price-inferred records remain diagnostic only and cannot supply an exclusion or factor independently. Corrected/original hint dates remain in the overlap checks. Missing dates on price-affecting hints cannot be assigned safely and are conservatively masked. Third-party records lack reliable historical public-observation timestamps, so these are retrospective quality masks, not historically available announcement signals.

No V1 normal causal/liquidity gate is relaxed. This includes V1's conservative official-event base exclusions. `quality_eligible` is measured before reserved-range isolation; `development_research_eligible` additionally requires V2's protected-window mask to be false. UNKNOWN instrument classification alone remains allowed unless contradictory evidence exists.

## Official analytical history

`OfficialShieldFactors.java` reads canonical official evidence without starting Spring and calls existing `AnalyticalSplitSeries.factor`. Its exact rational output is checked against confirmed official identity, dates, purpose operands and stored operands before staging. No third-party factors or `adj_factor` are read. An action becomes active only on/after both exDate and firstObservedSession. It affects only pre-exDate observations. Products use exact rational arithmetic and round once at Decimal128 presentation.

The V3 reader offers separate raw and analytical projections. `analytical_history(securityId, asOf)` requires a clean accessible V3 lookback; future factors never participate. The projection never persists or changes raw prices.

## Reproducibility and supported operation

Use Java 21 and the normal local DB properties:

```sh
./gradlew exportOfficialShieldFactors -PfactorOutput=/tmp/official-shield-factors.json
PYTHONPATH=/path/to/isolated/dependencies python3 tools/DevelopmentSeverity.py \
  --official-factors=/tmp/official-shield-factors.json \
  --report=/tmp/development-v3-coverage.json
```

The matching rerun verifies actual V1 input/row hashes, V2 manifest/output hash, pinned official evidence and V3 manifest/materialized output/evidence hashes. Changed inputs fail closed. It never replaces frozen V3. New tables reject INSERT/UPDATE/DELETE/TRUNCATE after freeze.

```python
from DevelopmentSeverityReader import DevelopmentSeverityReader
reader = DevelopmentSeverityReader("src/main/resources/application.properties")
try:
    rows = reader.read("2017-01-02", "2017-01-06", "universe")
    clean = [row for row in rows if row["development_research_eligible"]]
finally:
    reader.close()
```

The reader verifies its manifest, assumes a separate NOLOGIN/NOINHERIT/NOBYPASSRLS role, and uses read-only transactions and security-barrier views. It has no underlying raw/V1/V2/V3 table privileges. Protected requests are rejected, and the universe view independently removes contaminated protected lookbacks. V3 is not in the protected/final-validation strategy registry. Administrator credentials remain administrative; development consumers must use this reader. Before research, run the full matching verification above.

## Attribution conventions

The coverage report reports overlapping categories for V2 base-eligible, instrument-clear rows lost to action quarantine. A row with dividend and split evidence appears in both overlapping counts. A second mutually exclusive accounting table assigns the first sorted category; this convention is reproducible but does not assert causal dominance. Protected-range losses are reported separately. Yearly quarantine counts by severity also overlap when multiple severities affect a row. Recovery counts distinguish quality recovery from actual accessible recovery.

No strategy returns, outcomes, research claims or paper lifecycle are computed by this tool.

## Frozen real-data results

Fingerprint: `b225b7a77798e3204929131d794c3efa6e7ca791a7a92b55648912ef9c98c37f`. Tag: DEVELOPMENT_ONLY.

5,437,907 materialized rows; 3,226,153 quality eligible before isolation; 1,969,144 accessible development rows. 2,880 internal identities qualify at least once before isolation, 2,078 afterwards. These are candidate identity segments, not verified legal issuer counts.

| Year | V1 median | V2 quality median | V3 quality median | V3 accessible min / median / max | Recovered quality rows | Still quarantined base rows |
|---|---:|---:|---:|---|---:|---:|
| 2015 | 0 | 0 | 0 | 0 / 0 / 0 | 0 | 0 |
| 2016 | 1,177 | 412 | 1,124 | 0 / 1,124 / 1,145 | 170,660 | 12,789 |
| 2017 | 1,178 | 437 | 1,094 | 1,022 / 1,094 / 1,140 | 160,733 | 19,381 |
| 2018 | 1,210 | 390 | 1,113 | 992 / 1,113 / 1,153 | 176,599 | 23,024 |
| 2019 | 1,239 | 388 | 1,140 | 1,095 / 1,140 / 1,165 | 183,134 | 21,136 |
| 2020 | 1,240.5 | 379.5 | 1,144 | 1,054 / 1,144 / 1,250 | 186,072 | 16,554 |
| 2021 | 1,248.5 | 505 | 1,163 | 1,072 / 1,163 / 1,229 | 157,718 | 16,826 |
| 2022 | 1,373 | 464 | 1,258 | 1,151 / 1,258 / 1,321 | 192,838 | 18,542 |
| 2023 | 1,416.5 | 450 | 1,275 | 0 / 0 / 1,322 | 206,112 | 23,602 |
| 2024 | 1,413 | 400 | 1,260 | 0 / 0 / 0 | 215,719 | 25,799 |
| 2025 | 1,605 | 480 | 1,375 | 0 / 0 / 0 | 227,098 | 29,145 |
| 2026 | 1,801 | 577 | 1,559 | 0 / 0 / 0 | 176,124 | 20,536 |

V3 recovers 2,052,807 quality rows and 1,228,599 accessible rows. There are no newly quality-quarantined rows compared with V2. All 2,001,287 protected-date/lookback masks and all instrument masks match V2 exactly. Reserved/consumed 2023 confirmation leaves only January 2 accessible in that year; protected lookbacks leave zero accessible rows in 2024–2026.

### V2 action-loss attribution

These overlapping counts are base-eligible, instrument-clear V2 rows lost to action masks, before protected isolation.

| Category | Overlapping V2 lost rows | Exclusive accounting rows |
|---|---:|---:|
| DIVIDEND | 2,215,086 | 2,195,702 |
| AGM/INTEREST | 309 | 309 |
| MECHANICAL | 82,230 | 12,462 |
| RIGHTS | 48,042 | 29,780 |
| MERGER | 0 | 0 |
| DEMERGER | 19,091 | 19,091 |
| CAPITAL_REDUCTION/SCHEME | 8,655 | 8,655 |
| IDENTITY | 0 | 0 |
| UNKNOWN | 74,359 | 14,128 |
| SOURCE_CONFLICT | 0 | 0 |
| other | 0 | 0 |

Overlap counts must not be added. Exclusive counts use the first sorted category, as documented above.

### Remaining quarantine by severity

Counts below cover all materialized rows; the base-qualified union is 227,334 rows. Multiple severities can overlap.

| Year | Mechanical | Complex | UNKNOWN supported |
|---|---:|---:|---:|
| 2015 | 3,038 | 3,002 | 414 |
| 2016 | 6,422 | 4,515 | 2,861 |
| 2017 | 8,422 | 4,229 | 8,830 |
| 2018 | 10,023 | 6,171 | 8,157 |
| 2019 | 6,711 | 5,125 | 10,933 |
| 2020 | 3,747 | 7,762 | 6,283 |
| 2021 | 4,834 | 6,447 | 7,627 |
| 2022 | 9,293 | 6,563 | 6,403 |
| 2023 | 16,055 | 9,866 | 7,887 |
| 2024 | 22,634 | 9,766 | 8,809 |
| 2025 | 26,047 | 15,509 | 5,908 |
| 2026 | 18,379 | 11,808 | 3,583 |

Remaining all-row action quarantine union: 297,423. Severity overlaps: 135,605 mechanical, 90,763 complex, 77,695 supported UNKNOWN. No identity-event hints or source conflicts occur in this pinned source. Identity policies are nevertheless covered by fixtures. All 219 price-inferred records remain diagnostic only. Five official factors pass the existing engine gate; they do not promote additional third-party evidence.

V1 base gates remain conservative, including existing official-observation quarantine. This task does not rebuild or relax those gates. The 236 uncertain INF-family candidates and 1,782 unexplained raw discontinuities from V2 remain limitations; UNKNOWN alone and price movement alone never certify or exclude an instrument. Incomplete official PR/identity coverage still prevents treating V3 as a final validation source.

Artifacts: [manifest](nse-free-dev-2015-2026-v3-manifest.json), [coverage and attribution](nse-free-dev-2015-2026-v3-coverage.json), [verification](nse-free-dev-2015-2026-v3-verification.json).

Verification: matching rerun added zero rows and retained the fingerprint. Eight V3 immutability guards are installed. Before/after hashes match for official artifacts/prices, canonical actions, production prices/indicators and paper journal/signals/trades. Full Java 21 `./gradlew test check` passed (21 severity tests including real restricted-reader checks, plus existing checks). `git diff --check` passed. No strategy, paper lifecycle, historical outcomes, or protected claims were run.
