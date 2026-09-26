# Prospective paper/shadow trading journal

This journal collects genuinely prospective Baseline V1 evidence. It never places broker orders and it does not replay historical strategy signals. Breakout V2 and V3 remain rejected experiment identifiers and cannot open a production journal.

## Stored model

`paper_journal` records the strategy version, the actual first processed NSE session, and the last processed session. Its watermark refuses backdated processing.

`paper_signal` is the immutable decision snapshot. Its database identity is unique across strategy version, symbol, evaluation date, and setup. Plan prices, scores, Risk status, reasons, calculation inputs, creation time, source price date, strategy version, and optional sizing are non-updatable columns and have no domain setters. Only lifecycle status changes.

`paper_trade` stores execution assumptions and outcomes separately. Costs, expiry, and holding limits are frozen when the signal is created. Entry and exit facts are write-once and verified on rerun. Holding progress and conservative excursion information may advance while a trade remains open. Unknown daily chronology sets `daily_ohlc_ambiguous`; it is never resolved favorably.

## Lifecycle

The only production version is `BASELINE_V1`. An actionable plan starts in `WAITING_FOR_ENTRY`. Each later run reconstructs the exact frozen `TradePlan` and invokes the shared `TradeSimulator` over canonical NSE sessions:

`WAITING_FOR_ENTRY -> FILLED -> STOPPED | TARGET_HIT | TIMEOUT`

An unfilled order becomes `ENTRY_EXPIRED` on the existing three-session boundary. Invalid or missing outcome data becomes `UNAVAILABLE`. A fill and exit on the same daily bar passes through `FILLED` within the same transaction. Existing gap, stop-gap, target-gap, slippage, fee, 20-session timeout, and adverse-first rules are unchanged.

Conservative MFE/MAE uses fills on uncertain entry/exit bars and full OHLC only while the position was known to exist for the full bar. A +0.5R date is stored only when the move is safely established by a held full bar, a post-entry close, or a target exit.

## Explicit enablement and daily run

Paper trading is disabled by default. Choose the first future NSE session that will be genuinely prospective and configure it explicitly:

```properties
application.mode=PAPER_TRADING
paper.trading.enabled=true
paper.trading.enabled-from-session=YYYY-MM-DD
```

The first successful run creates the journal at the actual session processed; it never fills missed sessions between the configured activation session and that run. Repeating the same session finds the unique frozen signal and only advances outcomes when new data exists.

The manual and scheduled flows are:

1. select the latest safe completed NSE session;
2. append missing daily prices using the existing provider path;
3. append indicators;
4. run the existing causal analysis and Baseline V1 planner;
5. persist new immutable actionable signals;
6. update active paper orders/trades through the selected session;
7. log the daily summary.

Angel One does not currently prove same-day daily-candle finality. The journal selector therefore passes no same-day finality claim and falls back to the prior confirmed completed session.

## Optional scheduling

Scheduling requires both explicit switches:

```properties
paper.trading.enabled=true
paper.trading.schedule-enabled=true
paper.trading.enabled-from-session=YYYY-MM-DD
paper.trading.cron=0 15 18 * * MON-FRI
```

The default schedule is 18:15 Asia/Kolkata on weekdays. Holidays safely resolve to the latest confirmed completed session, making the run idempotent. Scheduler failures are logged and do not rewrite prior plan or outcome facts.

## Optional position sizing

Per-share and R tracking always works. Sizing is included only when the three required account values are configured together:

```properties
paper.trading.account-capital=100000
paper.trading.risk-percent-per-trade=1
paper.trading.max-position-exposure-percent=50
# paper.trading.max-position-value=50000
```

The account values, quantity, risk budget, actual planned risk, exposure, and limiting constraints are copied into the immutable signal. Later configuration changes do not alter older signals.

## Read-only performance report

Use `application.mode=PAPER_PERFORMANCE` to print a read-only report grouped by strategy version and setup. It reports dates, signals, fills, completed/open/expired trades, outcome counts, win rate, expectancy, average wins/losses, profit factor, exit rates, holding time, distinct symbols, and sample status.

Sample status is descriptive: fewer than 30 completed trades is `INSUFFICIENT_SAMPLE`, 30–49 is `EARLY_SAMPLE`, and 50 or more is `MEANINGFUL_SAMPLE`. It is not a profitability verdict.

## Operational boundary

The versioned canonical NSE calendar currently ends on 2026-12-31 and fails closed outside coverage. Extend it from an authoritative source before prospective operation beyond that date. No live refresh or prospective record was created while implementing this infrastructure.
