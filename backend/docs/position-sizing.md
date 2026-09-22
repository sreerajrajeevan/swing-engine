# Position Sizing V1

Engineering/research sizing for long NSE equity whole shares. This is not a recommendation
of any account risk percentage, an order, or a guarantee of maximum realized loss.

## Integration and configuration

Inject the stateless Spring `PositionSizer` component and call
`size(analysisResult.getTradePlan(), explicitAccountRiskProfile)` after existing analysis.
The immutable `AccountRiskProfile` is the centralized, per-call account configuration.
No account defaults, startup balances, database fields, or changes to AnalysisService,
StockAnalysisResult, strategy, trade planning, or scores are introduced.

All profile inputs are BigDecimal: accountCapital > 0; riskPercentPerTrade and
maxPositionExposurePercent in (0, 100], inclusive upper bound; optional maxPositionValue > 0.
Percentages use percentage points: `1` means 1%, `0.01` means 0.01%, and `100` means 100%.
The 100% risk ceiling is a mathematical no-leverage validation bound, not a prudent-risk
recommendation. Applications can enforce stricter policy before constructing the profile.
Missing required values or invalid configuration throw IllegalArgumentException, including
a null profile passed to size(). No fallback values are supplied. All money must use the
same currency (INR for these plans); there is no currency conversion.

## Exact calculation

For entry E, stop S, capital C, risk percentage r and exposure percentage x:

- D = E - S; require E > S > 0. If TradePlan.riskPerShare exists, require exact numeric
  equality to D (scale differences allowed). Otherwise derive D.
- R = C * r / 100; X = C * x / 100.
- qRisk = floor(R / D); qExposure = floor(X / E).
- Optional qAbsolute = floor(maxPositionValue / E).
- q = minimum of all configured quantity limits.
- Planned risk = q * D; position value = q * E.
- Position exposure percentage = 100 * position value / C.

Money multiplication/subtraction and budgets are exact BigDecimal operations, with no
intermediate rounding. Divisions for quantities explicitly floor to integers, stored as
BigInteger to avoid long overflow. Only the reported exposure percentage rounds (12 decimal
places, HALF_UP); this display value does not control eligibility. No currency or tick rounding.
Exact invariants: qD <= R; qE <= X <= C; qE <= optional absolute cap.

All constraints whose floored quantity equals q are reported, in stable risk/exposure/absolute
order. This includes whole-share ties even when unrounded capacities differ. Breakdown records
each quantity bound. Setup type, setup score and Overall Score have no influence on size.

## Status and references

SIZED requires an ACTIONABLE plan and q >= 1. q = 0 returns NOT_ACTIONABLE with zero actual
risk/value and the calculated limits; never force a share. A NOT_ACTIONABLE plan returns
NOT_ACTIONABLE with null quantity/actual amounts. Missing/UNAVAILABLE/statusless plans and
invalid or inconsistent prices/risk return UNAVAILABLE with null quantity/actual amounts.
Profile and allowed budgets remain visible; symbol, evaluation/trading dates, setup and
entry/stop references are copied when available. Lists/maps produced by the component are
immutable. Sizing does not refresh or revalidate the age of a plan: caller must supply a
current, trusted plan and rerun planning when prices or account inputs change.

## Synthetic examples (not production defaults)

C = INR 100,000, r = 1%, E = INR 1,000, S = INR 960:
R = 1,000; D = 40; qRisk = 25. At x = 50%, qExposure = 50, so q = 25,
planned risk = 1,000, value = 25,000, exposure = 25%, limited by risk.
At x = 20%, q = 20, risk = 800, value = 20,000, limited by exposure.
With x = 50% and an absolute cap of 12,500, q = 12, risk = 480, value = 12,000.

## Validation and limitations

PositionSizerTest covers budgets, ties, flooring, rejection, exact decimal invariants,
maximal feasible whole-share quantities, determinism, large values and score independence.
Tests need no live PostgreSQL, market APIs or market refresh.

Single-position snapshot only: no simultaneous allocation, existing holdings/reserved cash,
portfolio correlation, leverage, margin, shorts, lot constraints, execution or broker integration.
Entry/stop assume exact prices; gaps, costs, taxes and slippage can exceed planned risk.
No backtesting, optimization or profitability validation is included. Ready for subsequent
Backtesting Engine engineering; this does not establish live-trading readiness.
