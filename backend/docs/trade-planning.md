# Trade Planning V1

Long-only, deterministic daily-bar **research candidates**, designed around a roughly 3–20
trading-session swing horizon. ACTIONABLE means the candidate passed these engineering rules;
it is neither a fill, an order, a recommendation nor evidence of profitability.

## Architecture and references

`AnalysisService` builds one as-of `AnalysisContext`, computes existing analysis and Strategy,
then calls `TradePlanner` with that context, Strategy, Risk and the same market session.
`StockAnalysisResult.tradePlan` exposes the result. OverallScore and setup scoring are unchanged.
`TradePlanningRules` centralizes planning constants; StrategyRules owns shared lookbacks and
freshness. `TradePlan` carries symbol, evaluation/trading dates, setup/score reference, status,
entry method/price, stop, targets, risk/reward amounts and reward/risk ratios, calculation inputs,
explanations and invalidation reason. Missing target 2 is null, never a synthetic zero.

## Eligibility and causality

Risk UNAVAILABLE/null score => UNAVAILABLE. NONE/NOT_ELIGIBLE => NOT_ACTIONABLE.
Inactive or unknown stock eligibility, zero current volume and stale sessions cannot produce
actionable plans. Require a current symbol, 21 distinct valid OHLCV bars, one aligned positive
ATR14, and a detected Strategy reference matching the evaluation and trading dates.
Invalid/missing/duplicate required history => UNAVAILABLE; invalid long price relationships =>
NOT_ACTIONABLE. A rejected calculated plan retains its levels for inspection.

The symbol date must equal the latest stored market-wide date <= evaluation cutoff. A new
conservative shared guard rejects that reference when it is more than **7 calendar days** old.
This bounds global staleness but is not an exchange calendar: missing sessions within the grace
period can escape detection and an unusually long exchange closure can be falsely rejected.
`active=false` and zero volume are available suspension proxies; no live suspension feed exists.
An unflagged suspension with a previously traded bar on the reference session is unknowable here.

The factory excludes future rows before any component runs. Planning independently filters
prices to the trading date, selects ATR/EMA from that date, and derives overhead from strictly
prior bars. It does not use future swing pivots, intraday fills or subsequent closes. Callers
must supply Risk/Strategy computed from the same context, and completed evaluation bars.
Stored indicators are trusted to have been calculated causally; revised history is not a
point-in-time vintage archive. No new market data is fetched.

## Exact entry rules

Let A = ATR14 on the evaluation bar, H/L/C = its high/low/close.

* **BREAKOUT**: R = maximum high of the 20 strictly prior bars. Entry E = R + 0.10A.
  It is a conditional **retest limit** for the next session, not today's close or a claim that
  a historical order filled. The close must still satisfy Strategy's R + [0.10, 1.50]A band.
  If price never retests the candidate entry, there is no assumed trade.
* **PULLBACK**: E = H + 0.10A, a conditional **buy-stop above the completed recovery candle**.
  Strategy supplies the prior retracement/support evidence. The planner also checks a green
  recovery close above the previous high and at/above current EMA20; EMA20 is not the entry.

These are next-session candidates. Re-evaluate after the next completed session rather than
carrying an old plan indefinitely. Gaps through entry or stop require fresh validation; V1
models no execution or order lifetime. Its R:R assumes the stated entry exactly.

## Exact stops

Structural anchor B:

* BREAKOUT: min(R, evaluation-bar low).
* PULLBACK: minimum low across five prior bars plus the recovery bar (six total).

Buffered structural stop S_struct = B - 0.25A.
Final stop S = min(S_struct, E - 1.00A).
Risk per share D = E - S. Require 0 < S < E and D <= 3.00A (inclusive).
This preserves structural invalidation, adds an ATR cushion and prevents sub-ATR noise stops.
A structure requiring more than 3 ATR risk is explicitly rejected; the stop is never tightened
just to qualify. ATR-scale limits are horizon heuristics, not calibrated risk estimates.

## Targets and reward/risk

Search up to **60 strictly prior bars** (all available, minimum 20). O is the smallest observed
high strictly above E. O is an observed overhead price reference, not a confirmed resistance
pivot. This deliberately conservative cap can reject continuation setups near recent highs.

* Uncapped T1 = E + 2D; T2 = E + 3D.
* If O exists, T1 = min(E + 2D, O), T2 = min(E + 3D, O).
* Otherwise retain explicit 2R/3R objectives; they are not fabricated resistance levels.
* Omit T2 and its reward/ratio when T2 <= T1.
* Reward_i = T_i - E; displayed reward/risk_i = Reward_i / D.
* Minimum acceptable **T1 reward/risk = 1.50 inclusive**. Lower ratios => NOT_ACTIONABLE,
  with calculated levels and the failed threshold retained. T2 cannot rescue a failing T1.

Price arithmetic uses BigDecimal without tick rounding. Division uses DECIMAL128 (34-digit
precision); the eligibility comparison uses exact cross multiplication Reward1 >= 1.50D,
so quotient rounding cannot change boundary decisions. Ratios are reward divided by risk:
1.50 corresponds to risk:reward 1:1.50. Fees, taxes, spread, slippage and gap losses are excluded.

Daily recovery/breakout structures, a five-session pullback, a 20-session resistance window,
ATR-scale risk and 2R/3R objectives make this a small, explainable swing-horizon baseline.
Nothing guarantees targets are reachable within 3–20 sessions; holding-time exits and empirical
validation belong to later backtesting. Thresholds have not been tuned against current stocks.

## Validation and opt-in stored-data audit

Unit/integration tests use synthetic data and mocked repositories, without live PostgreSQL or
external APIs. They cover both real Strategy-to-plan paths, formulas, exact threshold boundaries,
overhead rejection, noise/structural stops, eligibility/missing data, deterministic results,
and future-row exclusion both directly and through AnalysisContextFactory/AnalysisService.

Run `./gradlew test check` for automated validation. An optional explicit audit is available:

```
./gradlew validateStoredPlans -PasOf=2026-09-22
```

Use `-PdbProperties=/path/to/properties` to override the datasource properties file. This tool
opens a read-only transaction, reads stored histories at/before the cutoff, calls the real
AnalysisService pipeline, prints counts, setup components/reasons and candidate calculations,
and rolls back. It never starts Spring, triggers startup modes, writes market data or contacts
a market API. It is not invoked by test/check. The as-of date must be supplied explicitly.

## Deferred and limitations

No position sizing, account capital, portfolio rules, execution, brokerage integration,
frontend/API redesign, parameter optimization or backtesting. No tick-size/order validation,
cost model, exchange calendar, corporate-action repair, live suspension feed or liquidity rule.
Existing Risk quarantine remains intact. History loading follows the existing architecture.
The nearest-high cap is intentionally conservative; it is not a sophisticated supply-zone model.
Position Sizing may consume these candidates next, but live-trading readiness requires later
backtesting, data validation and execution/risk controls.
