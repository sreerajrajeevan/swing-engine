# Phase 4A — pinned third-party development seed

Repository: https://github.com/ancap97/NSEDATA4ME
Data commit: a13d8112c71528183fff44ac8b27a1458bea3da4
Published ZIP SHA-256: 3e026ee58083e0681972ebb6279e59ae880c17d86a0b18f5ea38f6a648bcb502
Source type: THIRD_PARTY_NSEDATA4ME_SEED
Mandatory dataset tag: DEVELOPMENT_SEED_ONLY
Permitted raw range: 2015-01-01 through 2026-09-23 inclusive.

The adapter reads published Parquet bytes directly with our own PyArrow code. It does not execute upstream loader/scraper/sync code or read its adjustment-factor column. The pinned ZIP hash, embedded Git commit and file count must match. Every Parquet path/hash is retained in historical_seed_artifact, linked to a SourceArtifact and immutable snapshot manifest. historical_seed_snapshot records repository, commit, import timestamp, ZIP hash, manifest hash, tag and import report. The snapshot report identifies inactive source histories using the upstream 20-calendar-day recency convention; it does not certify delistings.

Raw row date/symbol/ISIN/series/values and original storage key are preserved as JSON text. Source row number identifies the physical Parquet row, including rows before the import range. Parquet lacks LAST: historical_daily_price.last is nullable for seed rows; no close-to-LAST substitution occurs. Official raw large objects remain untouched. Seed raw JSON uses a separate seed_source_values text column; getRawSourceValues returns whichever provenance-specific representation exists. The artifact trade_date is the snapshot end, not a assertion that a multi-session file is a single-day NSE report.

Identity is an independently generated internal UUID for each observed symbol/ISIN pair. A unique existing pair reuses our identity; multiple existing identities quarantine the pair. New ISINs/new symbols never merge through the upstream key or ISIN alone. This is conservative evidence segmentation, not inferred corporate identity continuity. Source key remains metadata only. Missing ISINs, invalid prices/numerics and conflicts are quarantined.

EQ/BE/BZ are UNKNOWN candidates; SM/ST are excluded. Official PR ETF/SME observations exclude their symbol on the observed date only. No historical classification period is inferred. The official canonical-action resolver explicitly rejects seed price/identity evidence. No third-party corporate actions or factors are imported.

Anchor files are explicit required inputs: CM CSV and PR ZIP/Pd files. Source hashes are recorded and rechecked. Exact required numeric/identity equality is checked before *any* database write. PR Pd lacks ISIN; CM contains it. Repeated same-session anchors are reconciled conservatively. Non-supported series/rights entitlements are outside the seed's retained coverage; dates after the snapshot end are reported outside range. Mismatches, missing retained rows, unknown schemas, missing anchors or snapshot drift abort import.

Existing prices are never updated/deleted: date/symbol/series or date/ISIN/series overlaps skip the seed row, preserving OFFICIAL_NSE > third-party precedence. A single PostgreSQL transaction and advisory import lock make the whole seed atomic. The ZIP hash is unique; rerunning validates anchors and adds no snapshot/artifacts/identities/prices. This phase does not change the official import path or promise automatic future replacement of seed rows by later official imports.

The seed is intentionally absent from ResearchCatalogService's explicit frozen-dataset allowlist. RESEARCH_RUN cannot select it for development, final or protected validation. No research claim/unlock grants seed eligibility. A later development-only consumer must be implemented explicitly; no strategy consumer is enabled here.

## Runtime

Java 21 remains the application runtime. The bulk adapter requires Python 3.9+, pyarrow==21.0.0 and psycopg2-binary==2.9.12 (see tools/nsedata-seed-requirements.txt). It never installs dependencies automatically. PostgreSQL is required for COPY staging. No paid API is used.

Preferred isolated command (avoids application/scheduler startup):

```sh
python3 tools/NsedataSeedImport.py \
  --snapshot=/path/to/pinned-data.zip \
  --anchors=/path/to/official-cm-samples \
  --anchors=/path/to/official-pr-samples \
  --db-properties=src/main/resources/application.properties \
  --report=/path/to/seed-import-report.json
```

Add --audit-only to validate/prepare without connecting to the database.

Existing application integration:

```sh
./gradlew bootRun --args='--application.mode=HISTORICAL_SEED_IMPORT --paper.trading.schedule-enabled=false --spring.main.web-application-type=none --snapshot=/path/to/pinned-data.zip --anchors=/path/to/official-samples --db-properties=src/main/resources/application.properties --report=/path/to/report.json'
```

NSEDATA_SEED_PYTHON selects the Python executable; PYTHONPATH may select an isolated dependency directory. Do not enable the paper scheduler for an import process.

The adapter applies additive historical-only DDL; it never writes production, paper, canonical-action, research-claim or frozen-dataset tables. Focused tests run under Gradle check without Python third-party dependencies. An opt-in PostgreSQL fixture uses a disposable schema to verify real COPY, official precedence, nullable LAST, independent identities and rerun behavior.

Code licence and NSE market-data rights remain separate. This seed must retain third-party attribution/provenance; no claim of official-source ownership or redistribution permission is made.

## Verified import

Snapshot `798b33de-3793-4020-bd1a-48692eabd656` imported 5,435,043 prices into 4,354 internal identities (2,521 newly created). The requested range contains 2,901 observed sessions and 4,035 storage-key histories; 532 end before the snapshot inactivity cutoff. All imported classifications remain UNKNOWN. No missing ISINs, identity conflicts or duplicate seed rows were found.

The official-anchor gate produced 13,568 exact matches, zero mismatches and zero missing in-range rows before exclusions. Official price precedence preserved all 2,864 existing prices. SM/ST exclusions numbered 392,667; official date-specific ETF/SME exclusions numbered 42. There were 392,708 quarantine rows; exclusion categories overlap.

A second import created zero prices, identities or artifacts and retained the snapshot ID. It revalidated 9,315 exact matches against all still-available anchors. Three previously validated PR archives disappeared from their Downloads paths after the first import; their original hashes/results remain recorded. Keep future anchor files in a durable directory.

Before/after fingerprints matched for official imports/prices, production prices/indicators, canonical actions and paper records. Full import evidence is in `nsedata4me-seed-import-report.json`; the compact rerun proof is in `nsedata4me-seed-verification.json`.

New seed-price IDs use PostgreSQL UUIDv7 where supported, with UUIDv4 fallback; this changes no source values or security identity rules. Existing imported rows are not rewritten.
