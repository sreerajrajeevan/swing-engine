# Phase 4C — development quality shield V2

`NSE-FREE-DEV-2015-2026-V2` is a separate **DEVELOPMENT_ONLY** dataset. V1 remains immutable. It contains no strategy rules, signals, returns or portfolio performance.

## Evidence and action reconciliation

The adapter reads the pinned ZIP's `data/actions/actions.parquet` directly, verifies the whole snapshot hash and commit, and preserves every retained action's storage key, symbol, event/record/original-ex dates, type, exact PURPOSE, upstream source, file hash and row ordinal. No ISIN column is present in this source; ISIN remains NULL rather than being inferred into raw evidence. `source=pr` within the third-party file remains THIRD_PARTY_ACTION_HINT; it is never relabelled official PR.

Neither `factor` nor price `adj_factor` is read. Vendor price-inferred records are retained as PRICE_INFERRED_DIAGNOSTIC_ONLY and cannot quarantine windows solely from movement. Exact mechanical PURPOSE operands are parsed solely to compare against the existing official canonical action. A match requires confirmed, resolved official identity, same ex-date and exact independently parsed component operands. No adjustment is created. Different exact operands create SOURCE_CONFLICT. Unparsed wording, unresolved identity or uncertain dates remain unresolved hints. An official match only clears the corresponding hint for the same internal identity once the official firstObservedSession is available. V1 exclusions are never relaxed.

The third-party records have no reliable first-public-observation timestamp. They are **retrospective data-quality masks**, not causal signal inputs or proof that an event was known at its ex-date. Dated hints contaminate an overlapping trailing 253-observation window; unknown dates contaminate the associated available history. Original and corrected dates are both respected conservatively. A storage key can broaden a quarantine scope, but never merges or resolves identities.

Action quality is OFFICIAL_PR_CONFIRMED, THIRD_PARTY_ACTION_HINT, or NO_ACTION_EVIDENCE. NO_ACTION_EVIDENCE means unverified, not confirmed clean. Official raw/canonical tables and raw prices are never updated.

## Instrument shield

Every actual historical symbol/ISIN/series combination is audited. Dated raw SM/ST evidence is read from the pinned price files, rather than using mutable symbol_master.is_sme/status. It is only applicable through t and within the history window. ETF/mutual-fund exclusions require corroborating fund-style symbol and ISIN-family evidence. Explicit series/symbol evidence also covers SME, REIT, InvIT, partly-paid, rights entitlement, preference and debt instruments. Current Stock membership, sector and industry are never read.

For example APOLLOTYRE and EQUIPPP are not classified as rights or partly-paid merely because of their suffix letters. An INF-family ISIN without corroborating instrument evidence remains a candidate and is reported as unresolved. Structural evidence is not an authoritative historical instrument master. Series categories missing from this vendor's snapshot are reported as missing coverage, not evidence that such instruments never existed.

## Research isolation

The date policy blocks previously reserved confirmation/forward/holdout ranges, including consumed confirmation partitions. It blocks a row when the row's required 253-observation lookback overlaps a reserved range, even if t itself lies outside that range.

Protected ranges:

| Partition | Start | End |
|---|---|---|
| 2023 confirmation | 2023-01-03 | 2023-12-29 |
| DEV-B/internal confirmation | 2024-10-30 | 2025-03-27 |
| NEW FORWARD | 2025-03-28 | 2025-05-16 |
| NEW HISTORICAL HOLDOUT | 2025-05-19 | 2025-06-30 |
| Old FORWARD-1 | 2025-11-12 | 2026-01-16 |
| Old FORWARD-2 | 2026-01-19 | 2026-03-23 |
| Old external validation | 2026-03-24 | 2026-06-24 |
| Old holdout | 2026-06-25 | 2026-09-18 |

`DevelopmentDataReader` requires the NOLOGIN/NOBYPASSRLS `nse_free_dev_reader` role and read-only transactions. The role receives SELECT only on security-barrier views. It cannot select raw prices, V1, V2 underlying rows, or the diagnostic staging tables. The prices view omits protected dates; the universe view also omits protected lookbacks. The Python API rejects a request crossing any reserved interval before issuing its data query. Admin credentials remain necessary for integrity audits; they must not be used by strategy/model-development code.

The protected policy substantially reduces usable recent-year coverage. Reports deliberately distinguish V1 base eligibility, V2 quality eligibility before range isolation, and V2 developmentResearchEligible after isolation. Protected data remains physically present for integrity auditing, not for research consumers. No old manifests, claims, frozen results or protected dataset files are changed. V2 remains absent from the frozen research registry and cannot be selected for protected/final validation.

## Diagnostics and limitations

Extreme raw open/close changes are compared with prior raw close, including 0.5, 2/3, 1/3, 0.25, 0.2 and 0.1 near-ratios. The fixed diagnostic tolerance is 5% relative to these ratios. Declines of at least 40% or increases of at least 80% are also reported. Dates and identity continuity are retained so gaps and identity changes are not mistaken for verified splits. Diagnostics cross-reference known official actions, third-party hints and unexplained movement. A price move alone never changes eligibility.

The shield does not prove a complete historical listing universe, clean adjusted momentum, or absence of unobserved actions. Unknown EQ candidates are retained unless contradictory evidence exists. First-observed histories are not verified listing dates; growth reports must not relabel them as IPOs. Newly eligible identities, maturation and disappearing histories are counted separately, with unresolved listing/source-coverage attribution explicitly flagged.

## Operations and verification

Isolated build/verification, with the same pinned ZIP:

```sh
PYTHONPATH=/path/to/isolated/dependencies python3 tools/DevelopmentShield.py \
  --snapshot=/path/to/pinned-data.zip \
  --db-properties=src/main/resources/application.properties \
  --report=/path/to/shield-coverage.json
```

A matching rerun verifies V1 input/row hashes and V2 manifest/input/output hashes, then adds zero rows. Changed inputs or rules fail closed; V2 is never replaced. All new materialized/staging/policy tables reject inserts, updates, deletes and truncation after freezing. Raw and V1 tables retain their original guards.

Supported future development access:

```python
from DevelopmentDataReader import DevelopmentDataReader
reader = DevelopmentDataReader("src/main/resources/application.properties")
try:
    rows = reader.read("2016-01-07", "2016-01-29", "universe")
    eligible = [row for row in rows if row["development_research_eligible"]]
finally:
    reader.close()
```

This returns quality metadata, not strategy results. Protected requests raise PermissionError. Larger consumers should read bounded chunks. Before any later research run, verify the frozen dataset with the build command above.

## Frozen real-data results

V2 fingerprint: `864e79d273787780108376e9fa7324e4add9300f919a1f6cc31830a306b1ecf2`. V1 remains unchanged.

5,437,907 materialized rows: 3,549,563 base eligible; 1,173,346 quality eligible before protected-range isolation; 740,545 development research eligible afterwards. Counts overlap: 2,603,992 action-quarantined rows, 258,853 instrument-excluded rows, and 2,001,287 protected-date/lookback rows.

| Year | V1 median base universe | V2 median quality universe | V2 accessible min / median / max |
|---|---:|---:|---|
| 2015 | 0 | 0 | 0 / 0 / 0 |
| 2016 | 1177 | 412 | 0 / 412 / 452 |
| 2017 | 1178 | 437 | 331 / 437 / 529 |
| 2018 | 1210 | 390 | 303 / 390 / 444 |
| 2019 | 1239 | 388 | 337 / 388 / 418 |
| 2020 | 1240.5 | 379.5 | 299 / 379.5 / 545 |
| 2021 | 1248.5 | 505 | 397 / 505 / 680 |
| 2022 | 1373 | 464 | 424 / 464 / 521 |
| 2023 | 1416.5 | 450 | 0 / 0 / 477 |
| 2024 | 1413 | 400 | 0 / 0 / 0 |
| 2025 | 1605 | 480 | 0 / 0 / 0 |
| 2026 | 1801 | 577 | 0 / 0 / 0 |

Protected periods and their 253-observation lookbacks explain zero accessible rows in 2024–2026. The consumed 2023 confirmation remains reserved; only its preceding January 2 session is accessible in 2023.

27,251 action observations: 4 MATCHED_OFFICIAL, 27,028 UNRESOLVED_HINT, 219 PRICE_INFERRED_DIAGNOSTIC_ONLY, zero SOURCE_CONFLICT. Action records lack reliable historical first-public-observation timestamps and ISIN; masks are retrospective data-quality exclusions, not evidence of causal public availability.

Instrument audit found 41 identities with official ETF evidence and 338 identities with corroborating fund-style structural evidence; identities can overlap across categories/dates. 236 unresolved INF-family identities remain candidates without sufficient corroboration. No confident imported REIT/InvIT/partly-paid/preference/debt evidence was found; this does not certify absence. The source contains 393,401 dated SM/ST observations across 799 symbol/ISIN pairs, retained as exclusion evidence.

2,646 extreme raw discontinuities: 4 official-action cross-references, 860 independent third-party-hint cross-references, 1,782 unexplained. Cross-references are not proof that movement is mechanically explained. Price-inferred hints never independently quarantine a window.

Universe expansion coincides with history maturation: 199 / 212 / 299 / 231 newly eligible identities in 2023 / 2024 / 2025 / 2026. First-observed histories and disappearing segments cannot distinguish verified listings/delistings from vendor coverage changes; attribution remains flagged as unverified in the growth audit. No median-universe increase exceeded the predeclared 15% structural-jump flag.

Matching rerun added zero rows and retained the fingerprint. Before/after hashes match for official artifacts/prices, canonical actions, production prices/indicators and all paper tables. V1 input/row fingerprints were verified unchanged. Java 21 `./gradlew test check` passed, including all 17 shield tests and real reader privilege checks.

Artifacts: [manifest](nse-free-dev-2015-2026-v2-manifest.json), [coverage](nse-free-dev-2015-2026-v2-coverage.json), [growth/source audit](nse-free-dev-2015-2026-v2-growth-audit.json), [verification](nse-free-dev-2015-2026-v2-verification.json).
