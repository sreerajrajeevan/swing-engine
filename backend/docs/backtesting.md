# Backtesting Engine V1

Research replay of the unchanged LONG BREAKOUT and PULLBACK rules. No strategy tuning,
scanner/UI changes, execution integration, or portfolio allocation.

## Architecture and causal contract

`BacktestEngine.run(histories, exchangeSessions, config)` is a database-free entry point.
`runStored(stocks, exchangeSessions, config)` loads prices and indicators once per stock.
A caller must supply a complete exchange-session calendar, including suspension/missing-bar
dates. Dates are sorted, duplicates rejected; stock symbols must be unique. Start/end are
inclusive evaluation bounds; **end is also the outcome observation cutoff**. Sessions outside
those bounds cannot contribute signals or exits. Late orders/positions are censored as DATA_END,
not fabricated expired orders or timeout trades. Supply a longer end date for mature outcomes;
V1 evaluates that longer interval too, so inspect censoring and signal dates when comparing runs.

For each stock/session T, `HistoricalContextBuilder` filters both histories to <= T **before**
passing anything to the shared `AnalysisService` overload. It requires exact price/indicator
alignment on T, previous-session indicator alignment, valid/unique OHLCV, and initialized
inputs for trend/momentum/volume/risk. Null/undated source rows invalidate history because their
causal location is unknowable. Default warmup is 250 price sessions (configurable, minimum 200);
missing indicators are never substituted with zeros. All available earlier history is retained.
Stored indicator values are expected to come from the existing forward-running indicator
calculators on consistent price data; this replay does not recompute indicators, refresh data,
or certify externally supplied indicator provenance. Point-in-time data revisions remain a limitation.

The same production trend, momentum, volume, risk, overall, strategy and planning components run.
Risk UNAVAILABLE/discontinuity quarantine and current stock eligibility remain intact. The resulting
TradePlan is immutable and contains frozen prices, setup score, reasons and calculation breakdown.
Only `TradeSimulator` receives subsequent bars; it cannot call analysis or change the plan. Tests
use real analyzers/planner and prove that appending/changing future prices AND indicators cannot
alter the signal/plan at T. Inputs must not be mutated concurrently during a run.

Every candidate stock/date has an audit Evaluation with analysis or an exclusion reason.
History-unavailable, risk-unavailable and no-actionable-plan totals are separate. Every actionable
plan is one signal, even if it overlaps another signal for the same stock. No deduplication,
cooldown, cash constraint or overlapping-position assumption is implied.

## Exact order and exit policy

- Orders become active on the next supplied exchange session strictly after T. Never signal-close fills.
- BREAKOUT uses the actual `RESISTANCE_RETEST_LIMIT`: fill when low <= planned entry.
  If open <= limit, raw fill is open; otherwise raw fill is the limit. Entry slippage may worsen
  price but is capped at the buy limit. A gap upward above the limit does not fill unless price retests.
- PULLBACK uses `RECOVERY_HIGH_STOP`: fill when high >= trigger. Raw fill is open when
  open >= trigger, otherwise trigger. There is no favorable trigger-price fill across an upward gap.
- The same default expiry of 3 exchange sessions applies to both setups; configurable centrally.
  Filling on the final expiry session is allowed. No-volume bars count toward expiry but cannot fill.
- Full position exits at **T1 only**. T2 is retained in the frozen plan for audit/future extensions.
  No partial exits, trailing stops or breakeven stop moves.
- For a position present at the open (including an opening entry), open <= stop exits at open.
  Open >= T1 exits at T1, without favorable gap improvement. Opening events resolve chronology
  before intraday high/low; a target-gap open can therefore exit before a later low below stop.
- Otherwise a low touching stop exits at stop **before** considering target. A candle touching both
  always stops first. This also applies on the entry bar, pessimistically assuming a low may occur
  after a buy-stop entry even when intraday order is unknowable.
- For an intraday retest-limit entry, a high at T1 might have occurred before entry: do not award
  that target unless close >= T1 proves a subsequent recovery. On later bars or opening fills,
  high >= T1 suffices. For intraday buy-stop entries, reaching T1 necessarily crosses the trigger.
- A limit opening below stop buys at open and immediately stops at that open (plus friction).
  A buy-stop opening above T1 buys at open then exits at T1: deliberately pessimistic and may lose.
  V1 does not replan, improve R:R, or cancel these orders based on future gap information.
- Holding counts the fill session as **1**. Default maximum 20, configurable 1..20. Stop/target
  checks take precedence on the last allowed bar; otherwise exit at its close. The intended horizon
  is roughly 3–20 sessions, but protective exits can occur on session 1; there is no minimum hold.
- Missing/duplicate/invalid outcome bars are UNAVAILABLE, with any known entry preserved and no
  invented realized P&L. No-volume bars cannot exit; they count toward holding. A no-volume mandatory
  timeout is UNAVAILABLE. An insufficient observation window is DATA_END, not a completed trade.

## Explicit execution costs and normalized sizing

Costs are required configuration: `Costs(enabled, entrySlippageBps, exitSlippageBps, feeBpsPerSide)`.
All amounts must be >= 0 and < 10,000 bps; disabled mode requires all zero.
`Costs.frictionlessResearch()` is an explicitly labeled research control, not realistic live performance.
There is no implicit production brokerage-cost default. Enabled zero values are allowed when an
individual friction component is intentionally omitted. Synthetic test/audit assumptions are not
estimates of any broker's charges.

- entry fill = raw entry * (1 + entry bps / 10000), capped at entry limit for limit orders;
- exit fill = raw exit * (1 - exit bps / 10000), including stop/target/timeout exits;
- fees/share = (entry fill + exit fill) * fee bps / 10000;
- gross P&L/share = raw exit - raw entry, before slippage and fees;
- net P&L/share = exit fill - entry fill - fees/share;
- **realized R = net P&L/share / (frozen planned entry - frozen planned stop)**.

The denominator deliberately stays planned risk, so worse gap fills remain visible as larger
risk/loss rather than being normalized away. Monetary arithmetic is BigDecimal; R and divisions
use DECIMAL128. Stop-loss risk is not a bound on realized loss. Trigger checks use raw OHLC;
slippage is a cost approximation and can fall outside candle extremes for market/stop executions.

V1 reports normalized per-trade results. The retained TradePlan can be passed to the existing
`PositionSizer.size(plan, explicitAccountRiskProfile)` for an isolated planned-size illustration.
A gap fill can exceed that illustration's risk/exposure assumptions. V1 does not sum those
illustrations as a portfolio equity curve or reuse/compound account capital.

## Metrics

Combined and separate BREAKOUT/PULLBACK summaries include signals, filled trades, completed
trades, unfilled entries, expired entries, censored/invalid outcomes, wins, losses, breakeven,
win rate, average winning R, average losing R (negative), expectancy/average R, median R,
profit factor, target/stop/timeout rates, average holding sessions and maximum win/loss streaks.
Unfilled includes expired AND still-pending/censored signals. Filled includes censored positions;
completed is a separate denominator. Status counts must be inspected alongside realized metrics.

Wins/losses/breakeven use exact net P&L sign (equivalently R sign), not exit reason.
All rates are fractions of **completed trades**. Expectancy = sum(net R)/completed trades,
including breakeven; average winning/losing R use their own counts. Profit factor = sum(positive R)
/ abs(sum(negative R)); zero losses with wins yields null + NO_LOSSES (unbounded), while no nonzero
completed P&L yields null + NO_COMPLETED_PNL. All losing trades yield finite 0. Empty averages/rates
are null, not zero. Median averages the two middle R values for even counts. Streaks sort by exit
date, symbol, then signal date; breakeven resets both. Overlapping observations are not independent.
No portfolio max drawdown, cumulative equity claim, or exact MFE/MAE is reported. MFE/MAE is deferred
because entry/exit-bar extremes may occur outside the actual holding interval.

## Bounded read-only stored-data runner

The opt-in runner never starts Spring or calls market APIs. It uses a read-only repeatable-read
JDBC transaction, a caller-selected date window, a capped alphabetical sample (1..100 stocks),
all available prior warmup, and explicit friction. The runner uses the versioned official-source
NSE equity-session calendar and fails closed outside its 2025-2026 coverage. Missing symbol rows
remain missing and are never synthesized.

```sh
./gradlew backtestStored --offline \
  -Pstart=2026-06-01 -Pend=2026-08-31 -PmaxStocks=20 \
  -PcostMode=enabled -PentryBps=5 -PexitBps=5 -PfeeBps=10
```

These are synthetic illustrative costs, not validated brokerage assumptions. Optional
`-PdbProperties=/path/to/properties` selects credentials without printing them. The runner reports
configuration, exact symbols, evaluation count, metrics, exclusions, outcomes and wall time.
The task is never part of `test`/`check`. Unit tests require neither PostgreSQL nor external APIs.

## Recorded bounded run (2026-09-23)

Window: 2026-06-01 through 2026-08-31 inclusive; 20 stocks, 65 stored sessions,
1,300 stock/date evaluations. Default 250-session warmup, 3-session expiry, 20-session maximum;
synthetic enabled costs: 5 bps entry slippage, 5 bps exit slippage, 10 bps fees per side.
Read-only replay/data loading runtime: 1,360 ms (Gradle/source launch overhead excluded).

Sample symbols: 360ONE, 3MINDIA, AADHARHFC, AARTIIND, AAVAS, ABB, ABBOTINDIA, ABCAPITAL,
ABDL, ABFRL, ABLBL, ABREL, ABSLAMC, ACC, ACE, ACMESOLAR, ACUTAAS, ADANIENSOL, ADANIENT, ADANIGREEN.

| Metric | Combined | BREAKOUT | PULLBACK |
| --- | ---: | ---: | ---: |
| Signals | 8 | 7 | 1 |
| Filled / completed | 5 / 5 | 5 / 5 | 0 / 0 |
| Expired | 2 | 2 | 0 |
| DATA_END pending | 1 | 0 | 1 |
| Wins / losses / breakeven | 0 / 5 / 0 | 0 / 5 / 0 | 0 / 0 / 0 |
| Win rate | 0% | 0% | undefined |
| Mean / expectancy R | -1.068646 | -1.068646 | undefined |
| Median R | -1.074081 | -1.074081 | undefined |
| Average losing R | -1.068646 | -1.068646 | undefined |
| Average winning R | undefined | undefined | undefined |
| Profit factor | 0 | 0 | undefined |
| Target / stop / timeout rates | 0% / 100% / 0% | 0% / 100% / 0% | undefined |
| Mean holding sessions | 6.6 | 6.6 | undefined |
| Maximum win / loss streak | 0 / 5 | 0 / 5 | 0 / 0 |

Excluded evaluations: 18 insufficient price warmup, 632 Risk UNAVAILABLE, 642 no actionable plan.
The last group comprised 631 dates with no qualifying strategy and 11 rejected trade plans.
No market refresh, adjustments, threshold changes or parameter tuning were performed.
The first runner attempt used Java 17 and was corrected to the repository's Java 21 toolchain.
A diagnostic pass exposed an inherited audit-mapper convention that missed terminal-capital
columns (`stochasticK/D`); the new runner now honors explicit column annotations, handles the
stored names, and fails loudly on unmapped fields instead of silently treating them as null.
The table reflects the corrected runner with the original sample/configuration unchanged.

Five completed trades are far too few and the sample is biased. These results establish no
positive strategy evidence. The engine is ready for a larger **untuned validation**, after
reviewing data quality and quarantine exclusions; no optimization or live-readiness claim follows.

## Limits and next validation

OHLC cannot establish tick order, queue position, liquidity, price bands, spread or market impact.
No-volume handling does not prove tradeability. Gaps/corporate actions after entry can distort outcomes;
V1 neither adjusts prices nor infers splits/dividends. Existing signal-time risk quarantine is preserved,
but does not certify stored corporate-action treatment. Current active flags and a present-day stored
universe introduce survivorship/universe bias; missing/delisted stocks and historical membership must
be audited. Stored indicator provenance, adjusted/unadjusted consistency, revisions, missing sessions,
warmup convergence, overlapping signals and censored endpoints all limit conclusions.

The completed data audit and larger predeclared validation are recorded in
`historical-data-audit-validation.md`. The unchanged strategy produced negative overall expectancy
and was unstable across periods. Passing engineering tests is not evidence of a profitable strategy,
and historical performance does not establish future profitability.
