# Predeclared historical validation — 2026-09-23

Recorded before executing or inspecting larger-validation performance.

- Window: **2025-07-01 through 2026-09-18**, inclusive; end is also outcome cutoff.
- Universe: **all 501 currently stored stocks**, alphabetical processing, no performance or future-cleanliness filtering. All sufficient-history clean causal prefixes participate; short, quarantined, invalid and stale prefixes remain in exclusion denominators. No whole-symbol removal because of a later event.
- Broad coverage begins July 2024; 250-session warmup consumes roughly one year. An 18–24-month broadly warmed-up evaluation is unsupported without new history. This window gives over 14 months; early warmup exclusions are retained.
- Calendar: versioned official-source NSE equity sessions from `nse-equity-sessions-2024-2026.csv`; missing symbol rows are never synthesized.
- Warmup 250 price sessions; next-session orders; expiry 3 sessions; holding maximum 20 sessions; stop-first intraday ambiguity; breakout retest limit, pullback recovery buy-stop; T1-only exits. No portfolio simulation or overlap deduplication.
- Explicit enabled synthetic friction: entry 5 bps, exit 5 bps, fees 10 bps per side. Planned entry-minus-stop denominator for R.
- All strategy, risk and planning rules unchanged, including >=10% opening gap / >=20% close change full-prefix quarantine; minimum R:R 1.50, T1 2R, T2 3R, ATR entry buffer .10, stop buffer .25, stop range 1–3 ATR.
- Stored indicators are used after all 264,471 rows × 22 fields match current causal calculators at persistence precision, plus 33,066 fixed prefix endpoint comparisons with zero differences. This verifies reproducibility, not original ingestion timestamps or point-in-time vendor revisions.
- Outcomes: combined and setup metrics; calendar-quarter slices assigned by signal date, all using the same observation cutoff; distinct signal/fill/completed symbols and descriptive symbol R contributions. Empty slices remain explicit. No subsequent parameter or sample selection from performance.
- A separate replication control uses the original alphabetical 20, 2026-06-01–2026-08-31, with identical assumptions, to attribute the previous 632 Risk exclusions. It does not select the main sample.
- Read-only repeatable-read database transaction; no Spring startup, external API or market refresh. Process one symbol at a time to bound retained analysis memory; aggregate all trades before calculating metrics.

## Frozen source SHA-256

- `src/main/java/com/sree/swingengine/analysis/strategy/StrategyRules.java`: `ca299ec0d9bae7c1e328c3cc5139b577c1ce273221f0ae95105c794cb5123b2c`
- `src/main/java/com/sree/swingengine/analysis/planning/TradePlanningRules.java`: `eb2ef3f2173da0684e2db83b15285c6caceb83a0b6e418bcc572ba61e30545b7`
- `src/main/java/com/sree/swingengine/analysis/strategy/StrategyAnalyzer.java`: `ae32915ddc51b469ac75d6498c79c1855bcf12c3db9f0644a213286ad056a0ae`
- `src/main/java/com/sree/swingengine/analysis/planning/TradePlanner.java`: `b153afd1468e9ed45eeb3ce229de34c95c1d891d32678efd668a96f4f1a4c7ed`
- `src/main/java/com/sree/swingengine/backtest/TradeSimulator.java`: `f9732d2c24960a643f7b050dba0568c3428dc50bc1cc5442a325c9338ce3a73d`
- `src/main/java/com/sree/swingengine/analysis/risk/RiskAnalyzer.java`: `73a8ffeadf8baa19649d703247591deb94bfce98d4f6859541a6e8d17750d33b`
