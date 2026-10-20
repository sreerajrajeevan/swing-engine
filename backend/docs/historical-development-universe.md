# Phase 4B — historical development universe V1

Dataset: **NSE-FREE-DEV-2015-2026-V1**, tagged **DEVELOPMENT_ONLY**.
Range: 2015-01-01 through 2026-09-23 inclusive.
Source: NSEDATA4ME commit `a13d8112c71528183fff44ac8b27a1458bea3da4`, plus existing official NSE anchors. This is not an official complete historical listing universe and is not eligible for final validation.

## Causal eligibility

The isolated pipeline reads only historical price/source metadata, immutable official instrument observations, immutable raw PR observations and historical import quarantines. It does not read Stock, current active/Nifty500 membership, sector, industry, paper records, research outcomes or protected manifests.

It selects one price per internal security/date, preferring OFFICIAL_NSE over THIRD_PARTY_NSEDATA4ME_SEED. Within equal priority it prefers EQ, then uses a deterministic source ordering. Original rows are never changed. The selected row must have SERIES=EQ, an existing resolved security/ISIN, positive OHLC with valid bounds, and nonnegative quantity, turnover and trades.

Conflicting symbol/ISIN identity evidence excludes a security only from the date the conflict becomes observable. Explicit quarantined identity evidence is also excluded causally. Unparseable conflict evidence fails closed rather than being ignored.

Official ETF/SME observations become exclusions on their observed session, binding to a security only with matching contemporaneous price evidence. Unbound symbol observations remain conservative exclusions from that date. They are never projected backwards. Non-excluded valid EQ rows are **ORDINARY_EQUITY_CANDIDATE**, not authoritative ordinary equities. No current security-master classification is used.

History is at least **253 valid available EQ observations inclusive of t**. The turnover measure is the arithmetic mean of the most recent **126 valid available EQ observations through t**, in raw rupees. Missing sessions are not manufactured, and the requirement is observation-based rather than a claim of complete canonical-calendar coverage. Invalid rows do not provide warmup or turnover observations.

Liquidity ranks are computed each observed session among otherwise eligible candidates. The percentile is `(ascending rank - 1 + tie-group size / 2) / universe size`. A percentile <=0.10 is excluded. Ties are kept/excluded together; all equal values rank 0.5. Consequently the removed fraction need not be exactly 10% in small/tied universes. There is no fixed rupee threshold.

## Corporate-action quality

V1 uses immutable PR observations with archiveSessionDate <= t. An observed event quarantines the momentum/history window when its exDate falls in the trailing 253-observation window through t. A known event with no exDate quarantines from observation onward. A symbol alias affects a security only after the alias has actually been observed for it. Future evidence, including later disclosure of an old event, cannot change earlier t.

This version conservatively quarantines **all known raw corporate events**, including confirmed mechanical actions and administrative/dividend observations. It does not yet consume analytical adjusted histories. This deliberately avoids using later canonical identity/status revisions to reinterpret an earlier session. Mechanical factors are never fabricated or imported from NSEDATA4ME. Any future analytical consumer must use the existing official canonical adjustment engine with its as-of restrictions.

`corporateActionClean=true` means no known raw event affects the window under this rule; it does **not** certify absence of unobserved corporate actions. Existing official evidence is sparse. Known quarantines and missing evidence coverage must not be conflated. This dataset alone is insufficient to claim unbiased, fully adjusted cross-sectional momentum validation.

## Materialization and freeze

`historical_universe_eligibility` contains one versioned row per security/session: eligibility, candidate/exclusion classification, cumulative valid observation count, turnover126, percentile, source quality, corporateActionClean, exclusion reason, independent exclusion flags, and the selected original source-row reference.

`historical_universe_dataset` contains the immutable manifest and coverage report. Its manifest pins the source commit/snapshot/manifest hashes, official anchor hashes, rule versions, implementation hash, raw input-field hashes, classification/action/quarantine hashes, row counts and eligibility-row SHA-256. Timestamps are outside the deterministic fingerprint. UPDATE/DELETE on frozen metadata and INSERT/UPDATE/DELETE on frozen eligibility are rejected by database triggers. Administrative schema changes still require normal access control; the rerun verifier detects missing/changed rows.

A rerun recomputes input and output hashes, checks the saved manifest fingerprint, and adds zero rows when identical. Changed inputs/rules/rows fail rather than replacing V1. This dataset is absent from the explicitly allowed frozen research registry, so neither a normal research selection nor a protected claim can select it. No protected datasets or claims are altered.

## Run and verify

Java/application startup is unnecessary; use the isolated adapter with the same private local database properties:

```sh
PYTHONPATH=/path/to/isolated/dependencies python3 tools/DevelopmentUniverse.py \
  --db-properties=src/main/resources/application.properties \
  --report=/path/to/development-universe-coverage.json
```

The dependencies are already listed in `tools/nsedata-seed-requirements.txt`. No downloads, market refresh, corporate-action canonicalization, indicator rebuilding or strategy execution occurs.

Focused leakage tests use a disposable schema containing synthetic fixtures; no real source tables are copied or mutated:

```sh
UNIVERSE_TEST_DB_PROPERTIES=src/main/resources/application.properties \
PYTHONPATH=/path/to/isolated/dependencies \
python3 -m unittest discover -s tools/tests -p test_development_universe.py
```

Normal Gradle `check` runs dependency-free tests and skips the optional database fixture unless explicitly enabled. The development dataset is an eligibility/provenance baseline, not a trading strategy or performance result.

## Frozen coverage

Fingerprint / manifest file SHA-256: `ea6a3cbf3bd404a92c06e812d91c744437ab1c3cd378ce904868c7bd50b75a1f`.

There are 5,437,907 materialized rows across 2,901 observed sessions: 4,286 candidate identities, 3,096 ever eligible identities and 3,549,563 eligible rows. The first eligible session is 2016-01-07; 2015 is warmup only. These identity counts are not a claim of verified issuer continuity.

Exclusions: 49,620 ETF rows; no SME rows remain in imported prices (392,667 SME rows were already excluded upstream); 926,820 insufficient-history rows; 394,530 bottom-decile rows; zero identity conflicts. There are 1,021 corporate-event-flagged windows, with 33 reaching the corporate-quality exclusion after other eligibility checks. Reason flags overlap and must not be added. Upstream official date-specific ETF/SME exclusions total 42.

Source rows: 2,864 official NSE and 5,435,043 third-party. The corresponding eligible counts are 1,124 and 3,548,439.

| Year | Sessions | Minimum eligible | Median eligible | Maximum eligible |
|---|---:|---:|---:|---:|
| 2015 | 248 | 0 | 0 | 0 |
| 2016 | 247 | 0 | 1177 | 1208 |
| 2017 | 248 | 1117 | 1178 | 1203 |
| 2018 | 246 | 1087 | 1210 | 1254 |
| 2019 | 244 | 1192 | 1239 | 1273 |
| 2020 | 250 | 1134 | 1240.5 | 1331 |
| 2021 | 248 | 1156 | 1248.5 | 1329 |
| 2022 | 247 | 1242 | 1373 | 1451 |
| 2023 | 246 | 1340 | 1416.5 | 1524 |
| 2024 | 249 | 1350 | 1413 | 1500 |
| 2025 | 249 | 1498 | 1605 | 1783 |
| 2026 | 179 | 1735 | 1801 | 1866 |

The second run verified the same manifest/input/output hashes and added zero rows. Preservation fingerprints matched for official imports/prices, production prices/indicators, canonical actions and paper records. No strategy outcomes or protected datasets were read.

Artifacts: `nse-free-dev-2015-2026-v1-manifest.json` (exact stored bytes), `nse-free-dev-2015-2026-v1-coverage.json`, and `nse-free-dev-2015-2026-v1-verification.json`. Focused PostgreSQL fixtures passed 17 tests, including leakage, source priority, tied ranks, warmup, event boundaries, official-only observation provenance and immutable-table guards.
