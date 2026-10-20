# Frozen research dataset: NSE-RESEARCH-2023PREFIX-V1

Manifest: `research-data/NSE-RESEARCH-2023PREFIX-V1/manifest.json`.
Pinned SHA-256: `d47f50a9844f3c65b117a7fd03d58007b6744fb6459813fb77408303ca9ec6c3`.

## Boundaries and universe

DEVELOPMENT is 2024-01-04 through 2025-03-27 inclusive: 307 canonical NSE sessions. NEW FORWARD remains 2025-03-28 through 2025-05-16; NEW HISTORICAL HOLDOUT remains 2025-05-19 through 2025-06-30. Neither protected partition was used for strategy/outcome analysis.

The snapshot preserves all 501 current stock records, with 219,182 price and matching indicator rows through DEVELOPMENT end, including earlier warmup history. There are 448 symbols with warm evaluations (103,847 symbol-sessions), 394 with Risk-available evaluations (86,280), and 390 with eligible evaluations (86,040). Eligibility is per session, not a hindsight-selected fixed subset: at least 250 causal prices, complete aligned indicators, active stock, positive volume, Risk available, and no internal canonical gap since 2023-01-02. Exact eligibility is frozen in development-eligibility.csv.gz.

## Provenance reconciliation

DEVELOPMENT has zero stored-versus-canonical indicator mismatches. No operational indicator rows required rewriting.

Across protected stored indicators, 120,104 rows across 323 symbols differ from the extended-prefix calculation: 10,013 in NEW FORWARD, 10,013 in NEW HISTORICAL HOLDOUT, and 100,078 later. Every differing row matches the old-seed calculation that excludes the imported 2023 bars. Changed fields are ADX, ATR14, EMA200, EMA50, OBV, and Supertrend. Numerically identical rows are compatible with the canonical result; this does not establish their original execution provenance. Exact differing row identifiers, dates, fields, and old-seed comparison flags are in protected-indicator-provenance.csv.gz.

The protected operational rows remain unchanged. Separate sealed research copies use the final canonical prefix consistently. Seven short partition-prefix histories cannot safely run the existing calculator; they have no recomputed research indicator rows and remain unavailable, without padding or future bars. DEVELOPMENT indicators remain exact stored matches. A total of 15,438,192 field checks against calculations truncated at each partition end found no future-prefix dependence.

## Source and Risk limitations

The manifest hashes and archives the canonical 2023–2026 NSE calendar, corporate-action verification/classification resources, indicator calculator, Risk/analysis/context sources, and source coverage records. Imported 2023 prices are verbatim official NSE raw OHLCV for 323 approved symbols. Other stored histories retain their documented source limitations; original provider-version metadata is unavailable. Frozen consumed bytes make this reproducible, but do not reconstruct historical universe membership or historical information publication times.

Risk rules are unchanged: opening gap at least 10% or close change at least 20% is unavailable unless an exact-date corporate action is verified; existing post-action history/ATR requirements remain. Diagnostic labels do not override Risk. The earlier audit found 43 discontinuities in 2023: one verified HAL split and 42 unverified. Internal gaps remain for GVT&D, MSUMI, TARIL, and TATAINVEST on 2024-03-28. No inferred adjustments, synthetic bars, or quarantine overrides were introduced.

## Freeze and replay contract

All payloads and archived/current calculation sources are SHA-256 pinned by the manifest. Use FrozenResearchDataset.loadDevelopment with the explicit hash above and the repository path. The reader rejects payload/source drift, duplicate dates/symbols, unaligned rows, or rows beyond DEVELOPMENT end. No forward/holdout analysis loader is provided. Protected integrity checks do not authorize outcome inspection.

Future experiments must use this snapshot and its frozen eligibility/calendar with the pinned hash, rather than the live database or legacy live-data runners. New data/source corrections require a new dataset version and explicit review; never silently regenerate this version or accept a discovered latest hash. This freeze does not retrofit every legacy research tool.

The read-only repeatable-read export fingerprints all price, indicator, stock, and paper tables before/after. Both exports completed without changes. The second export produced the identical manifest/payload hash and refused any overwrite path for a changed version. The development-only loader separately verified 501 symbols and 219,182 prices/indicators. No paper service, market refresh, strategy evaluation, or backtest ran.

Reproduction with Java 21:

```sh
./gradlew verifyResearchDataset -PdatasetSha=d47f50a9844f3c65b117a7fd03d58007b6744fb6459813fb77408303ca9ec6c3
```

The freeze exporter is an audit/reproduction tool, not a required step before research; it fails if live data can no longer reproduce this version. Preserve the existing snapshot.

## Validation and next step

Four focused tests cover explicit pin requirements, manifest/payload drift, future/unmatched DEVELOPMENT rows, and repeat verification without mutation. Full test/check result is recorded after completion below.

Next: DEVELOPMENT-only breakout structure and entry-mechanics research against this fixed version. Keep NEW FORWARD and NEW HISTORICAL HOLDOUT sealed until the later authorized frozen-candidate protocol; prospective paper trading remains independent.

Final validation: Java 21 `./gradlew test check` passed (301 tests, 0 failures, 0 errors, 0 skipped), including compile checks for both freeze tools. `git diff --check` passed. Sealed forward integrity counts: 14,734 prices / 14,725 research indicators; sealed holdout: 14,836 / 14,756. The difference consists of short histories excluded from calculation, not synthesized data. No protected outcomes were calculated.
