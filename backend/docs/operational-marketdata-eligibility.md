# Operational market-data eligibility

Reviewed 2026-11-07 after cloud bootstrap validation against the Angel One instrument sync and current source-data checks.

The existing operational schema has an active flag. Price refresh, indicator refresh, analysis, paper signal generation, and stale-data checks now use active stocks only. Angel token sync applies the explicitly declared bootstrap exclusions below before refresh. Any other active stock without an exact NSE -EQ token makes token sync fail before saving, so a partial instrument master cannot silently shrink the active universe.

| Symbol | Decision | Evidence / reactivation condition |
|---|---|---|
| BAGMANE | Inactive: REIT unit, not an ordinary EQ share | NSE lists it as series RR and identifies Bagmane Prime Office REIT: [NSE quote](https://www.nseindia.com/get-quote/equity/BAGMANE/Bagmane-Prime-Office-REIT). |
| BIRET | Inactive: REIT unit, not an ordinary EQ share | NSE REIT/InvIT market data lists it as series RR: [NSE market data](https://www.nseindia.com/market-data/reits-invits). |
| EMBASSY | Inactive: REIT unit, not an ordinary EQ share | NSE REIT/InvIT market data lists it as series RR: [NSE market data](https://www.nseindia.com/market-data/reits-invits). Neon currently has a different stored ISIN (INE041025011) than the NSE filing's INE041O25011; preserve and reconcile that identity discrepancy before reactivation. |
| DUMMYHEG | Inactive: index/de-merger placeholder, not an ordinary operating issuer | Preserve the row for audit; do not request or synthesize candles. NSE's HEG arrangement notice: [CML76106](https://nsearchives.nseindia.com/content/circulars/CML76106.pdf). |
| HFCL | Inactive: NSE currently reports trading suspended | [NSE quote/status](https://www.nseindia.com/get-quote/equity/HFCL/HFCL-Limited?series=T0). Recheck NSE trading status before reactivation. |
| NUVAMA | Temporarily inactive: Angel One's historical response includes an internally inconsistent OHLC candle on 2025-10-16 (the low is above the close), so the complete response is rejected before NUVAMA rows are written. | This is a provider-data quality quarantine, not a claim that the security is suspended. Keep it inactive until the 2025-10-16 bar is reconciled to an official NSE bhavcopy or Angel One supplies a corrected valid response, then verify a full warmup load before reactivation. Do not invent or skip the bar. |
| STLTECH | Temporarily inactive: real equity, but the current Angel instrument master produced no exact NSE EQ mapping | [NSE quote/status](https://www.nseindia.com/get-quote/equity/STLTECH/Sterlite-Technologies-Limited) shows it as an active equity. This is an unresolved provider-token issue, not a permanent security exclusion. Verify a current Angel NSE EQ token and a successful candle response, remove STLTECH from the explicit exclusion list, then rerun token sync and refresh. |

The exclusion list lives in application-paper-bootstrap.properties. It does not delete stock rows, prices, or paper records. These inactive symbols are omitted from the operational strategy universe so their missing bars cannot block the remaining eligible universe or be analyzed as stale stocks.

Before enabling STLTECH again, and before restoring any other inactive row, verify the symbol/ISIN against NSE and confirm Angel One exposes the exact NSE equity instrument. Never infer a token or create a bar. For HFCL, require NSE to show trading active. For NUVAMA, verify the exact invalid date against official NSE data or an Angel One correction; never bypass OHLC validation. If the classification or provider evidence changes, update the list and this document through a reviewed change before the next bootstrap sync.
