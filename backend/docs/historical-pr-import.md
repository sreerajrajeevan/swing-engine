# Historical PR ZIP ingestion — Phase 2A

Run with Java 21:

```sh
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=HISTORICAL_IMPORT --path=/absolute/path/PR020115.zip --paper.trading.schedule-enabled=false --spring.jpa.show-sql=false'
```

A directory may contain CM bhavcopy CSVs and PRDDMMYY.zip files. PR imports use the original ZIP filename and SHA-256; identical ZIPs are skipped. Supported entries are BcDDMMYY.csv, etfDDMMYY.csv, and smeDDMMYY.csv. Announcements and other entries are ignored. No entries are extracted to disk.

CorporateActionObservation retains each source observation and the exact decoded PURPOSE. `actionKey` groups repetitions using symbol, series, all available event dates, and purpose normalized only for case/whitespace. Unique actions are distinct action keys; duplicate observations are retained as provenance. No ratios or price adjustments are calculated. Multiple recognized action types and unrecognized text remain UNKNOWN.

InstrumentClassificationObservation is evidence for `observedOn` only. ETF evidence does not establish a continuous historical interval. SME is separate evidence and never enters the EQ candidate importer. Existing SecurityIdentity classification remains UNKNOWN.

ETF matching uses HistoricalDailyPrice EQ rows for the same session and reports ISIN. Missing means an ETF-file symbol lacks that day's EQ price. Unexpected means an explicitly observed ETF symbol already recorded for that session has a price but is absent from the current ETF entry; all other EQ symbols remain unknown candidates, not unexpected ETFs.

PR reports include imported/skipped archives, BC observations, newly seen action keys, duplicate observations, ETF/SME observations, matched/missing/unexpected symbols, and row validation errors. Invalid rows are retained in HistoricalImportQuarantine; malformed ZIP/header/date failures roll back the archive transaction. Original ZIPs must be retained externally for byte-for-byte source reproduction.
