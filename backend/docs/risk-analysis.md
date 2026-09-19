# V1 risk analysis

Risk scores observed volatility suitability from 0–100 (higher means lower observed risk); it is not direction, trade permission, or probability of profit. No entries, stops, targets, position sizing, or reward/risk calculations are included.

| Component | Metric | Inclusive upper limits → points |
|---|---|---|
| ATR percent (50) | 100 × persisted ATR14 / current close | 2 → 50; 4 → 35; 6 → 15; above 6 → 0 |
| Range expansion (25) | Mean normalized true range over latest 5 sessions / preceding 15 sessions | 1.25 → 25; 1.75 → 15; 2.5 → 5; above 2.5 → 0 |
| Overnight gaps (25) | Maximum absolute open-to-previous-close percentage over 20 sessions | 1 → 25; 2 → 15; 4 → 5; above 4 → 0 |

True range = max(high − low, abs(high − previous close), abs(low − previous close)); normalize by previous close before averaging. These measures intentionally assess level, change, and discontinuity of volatility. They overlap; their weights and thresholds are explicit, uncalibrated V1 heuristics, to be assessed with historical walk-forward validation. Small positive ATR earns full risk points; opportunity and liquidity are separate concerns.

The analyzer needs current dated OHLC, same-date positive ATR14, and 20 distinct prior dated OHLC bars. It sorts a copy, excludes future and same-day history, and uses only the latest 20 prior bars. The current bar is authoritative. Bad OHLC or duplicate dates in the selected window, null/undated history, or a zero historical range baseline return UNAVAILABLE with a null score and a reason. No partial score is normalized upward. Weekend/holiday gaps in dates are allowed; missing exchange sessions cannot be detected without an exchange calendar. Source prices must be consistently adjusted for corporate actions; raw splits may otherwise appear as risk spikes.

Risk strength uses the existing suitability bands: 85/70/50/25 for VERY_STRONG/STRONG/NEUTRAL/WEAK, otherwise VERY_WEAK. UNAVAILABLE is distinct from a valid zero.

The existing overall calculator remains authoritative: Trend 35%, Momentum 25%, Volume 25%, Risk 15%. Final score exists only when every component score is available. The pre-risk score and its normalized comparison remain available. AnalysisService retains its existing trend-based shortlist and ordering, exposes risk in StockAnalysisResult, and prints final-score availability plus component and weighted breakdowns. This is not a strategy filter.

MFI stays exclusively in Momentum; Volume remains RVOL 45, OBV 30, price-volume confirmation 25. No entity or database changes are needed.
