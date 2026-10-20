# Phase 3B analytical split validation

Raw HistoricalDailyPrice is never persisted or updated by this module. The immutable analytical projection supports RAW and ANALYTICAL_ADJUSTED modes. Only confirmed, resolved SPLIT/REVERSE_SPLIT actions with positive deterministic operands participate after both firstObservedSession and exDate. Only price observations strictly before exDate are scaled. Factors use decimal128 arithmetic; operands are retained.

Validation reads the official NSE bhavcopy files directly, verifies symbol/ISIN against identity evidence available by firstObservedSession, and does not import these prices. Open and close discontinuities are `(exPrice / preClose - 1) * 100`, using the adjusted preClose for the adjusted calculation. PREVCLOSE is retained as supplied by NSE and is not used as a substitute for the actual prior close.

Sources: https://nsearchives.nseindia.com/content/historical/EQUITIES/2015/JAN/cmDDJAN2015bhav.csv.zip for DD=05,06,21,22.

```text
SOURCE cm05JAN2015bhav.csv sha256=4ecf9c921b2a715a01eae946e78c59fa7ab5ed43f485d98eb928930577ed927e
SOURCE cm06JAN2015bhav.csv sha256=63c02e0cd778a5ed6f89e17a8ad4e28a8881123c8d7c12020130c220d33d54f1
SOURCE cm21JAN2015bhav.csv sha256=f1511ea2e8fc242957b156d5107dd1cc165918f6501c6eeffce3aec6e2fa6d4a
SOURCE cm22JAN2015bhav.csv sha256=85d3abd2d6f30199b7b9317a627e598d39bf4c57df12f06472a7ea043f451b73
HATHWAY preDate=2015-01-05 preRawClose=347.55 preAdjustedClose=69.510 exOHLC=69.5/69.5/65.1/66.5 exPREVCLOSE=347.55 factor=0.2 shareMultiplier=5 rawOpenDiscontinuityPct=-80.0028772838440512156524241116386100 adjustedOpenDiscontinuityPct=-0.0143864192202560782621205581930700 rawCloseDiscontinuityPct=-80.8660624370594159113796576032225600 adjustedCloseDiscontinuityPct=-4.3303121852970795568982880161127900
BANKBARODA preDate=2015-01-21 preRawClose=1127.9 preAdjustedClose=225.58 exOHLC=228.4/228.4/221.1/223.85 exPREVCLOSE=1127.9 factor=0.2 shareMultiplier=5 rawOpenDiscontinuityPct=-79.7499778349144427697490912314921500 adjustedOpenDiscontinuityPct=1.250110825427786151254543842539200 rawCloseDiscontinuityPct=-80.1533823920560333362886780742973700 adjustedCloseDiscontinuityPct=-0.7669119602801666814433903714868300
```
