# OPS / Research Console V1

The console is a set of Spring Boot application modes. It reuses the production refresh, indicator,
analysis, paper-journal, and backtest services. Run commands from `backend` with Java 21. Adding
`--spring.main.web-application-type=none` makes the command exit after the selected operation.

## Routine operation

System status (read-only):

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=OPS_STATUS'
```

Normal manual paper cycle:

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=PAPER_TRADING --paper.trading.enabled=true --paper.trading.schedule-enabled=false --paper.trading.enabled-from-session=2026-09-29'
```

`PAPER_TRADING` uses `CompletedNseSessionSelector`; there is no date argument and no console path for
historical paper backfill. The immutable journal start and watermark remain authoritative. Repeating
the same safe session is idempotent.

Active paper signals and trades:

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=PAPER_ACTIVE'
```

Completed paper trades:

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=PAPER_COMPLETED'
```

Paper performance:

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=PAPER_PERFORMANCE'
```

The performance report includes signals, fills, completed/open/expired trades, wins/losses, win rate,
expectancy, average win/loss R, profit factor, exit rates, holding time, setup, symbol breadth, and a
sample-size warning. A zero or small sample is not described as evidence of profitability.

For scheduled operation retain:

```properties
application.mode=NONE
paper.trading.enabled=true
paper.trading.schedule-enabled=true
paper.trading.enabled-from-session=2026-09-29
paper.trading.cron=0 15 18 * * MON-FRI
```

The schedule runs at 18:15 Asia/Kolkata. The completed-session selector still fails closed when the
current daily candle is not proven final.

## Market-data operation

Safe price refresh followed by indicator update and an integrity report:

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=DATA_REFRESH'
```

The refresh is append-only, uses the latest safely completed NSE session, and does not synthesize
bars. Existing individual modes remain available:

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=LOAD_DAILY_PRICES'
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=CALCULATE_INDICATORS'
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=ANALYZE_STOCKS'
```

Read-only integrity check:

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=DATA_INTEGRITY'
```

Status and integrity output show global price/indicator watermarks, the safe completed session,
calendar coverage, journal start/watermark, scheduler state, active/completed paper counts, stale
symbols, per-symbol indicator lag, duplicate stock/session keys, and rows after the safe session.

## Frozen research registry

List datasets, partitions, strategies, hashes, statuses, and fingerprint verification:

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=RESEARCH_LIST'
```

The registry currently knows:

- `NSE-RESEARCH-2022PREFIX-V1`, whose 2023 confirmation partition is `CONSUMED`.
- `NSE-RESEARCH-2023PREFIX-V1`, whose `DEVELOPMENT`, `DEV_A`, and `DEV_B` partitions are `CONSUMED`.
- `NEW_FORWARD` and `NEW_HISTORICAL_HOLDOUT`, both `UNUSED_SEALED`.
- production `BASELINE_V1`, plus frozen Breakout V2–V5, Trend Pullback V1, Momentum Continuation V1,
  and Mean Reversion V1 artifacts with their final statuses.

The console verifies the pinned manifest and every hashed snapshot payload. It also verifies the
selected strategy artifact before a research run.

## Allowed historical reproduction

Consumed evidence can only be rerun with the explicit `REPRODUCE_CONSUMED` intent. Its report is
marked `REPRODUCTION_ONLY_NOT_FRESH_EVIDENCE`:

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=RESEARCH_RUN --ops.research.dataset-id=NSE-RESEARCH-2023PREFIX-V1 --ops.research.strategy-id=BASELINE_V1 --ops.research.partition=DEVELOPMENT --ops.research.intent=REPRODUCE_CONSUMED'
```

Result text and a SHA-256 sidecar are written beneath `docs/operations-console/results/`. Standard
metrics include signals, fills, completed trades, breadth, wins/losses, win rate, expectancy, profit
factor, average/median and average win/loss R, exit rates, holding time, maximum symbol concentration,
and expectancy after removing the best five trades or top two symbols.

Rejected/frozen experimental strategies are `ARCHIVE_ONLY`. When a matching consumed partition has a
pinned result, `RESEARCH_RUN` returns that verified archived report and labels it `NOT RERUN / NOT
FRESH EVIDENCE`. It never executes the hypothesis again. For example:

```bash
./gradlew bootRun --args='--spring.main.web-application-type=none --application.mode=RESEARCH_RUN --ops.research.dataset-id=NSE-RESEARCH-2023PREFIX-V1 --ops.research.strategy-id=BREAKOUT_V5_CONTINUATION_SAMPLE_LIMITED_V1 --ops.research.partition=DEV_B --ops.research.intent=REPRODUCE_CONSUMED'
```

## Protected one-time research claim

`NEW_FORWARD` and `NEW_HISTORICAL_HOLDOUT` are blocked by default. `RESEARCH_RUN` refuses them unless
all of the following are present:

1. `ops.research.intent=ONE_TIME_PROTECTED`.
2. A pre-existing claim file under `research-claims/`.
3. Exact dataset and strategy hashes, exact partition, timestamp, unique claim ID, `APPROVED` state,
   and the acknowledgement `ONE_TIME_PROTECTED_RESEARCH_RUN`.
4. No existing `.used` marker for that claim.

Claim shape:

```json
{
  "claim_id": "unique-approved-id",
  "state": "APPROVED",
  "acknowledgement": "ONE_TIME_PROTECTED_RESEARCH_RUN",
  "dataset_id": "NSE-RESEARCH-2023PREFIX-V1",
  "dataset_hash": "pinned manifest SHA-256",
  "strategy_id": "registered strategy ID",
  "strategy_hash": "registered strategy SHA-256",
  "partition": "NEW_FORWARD",
  "created_at": "ISO-8601 timestamp"
}
```

The console consumes the claim before reading protected data, creates the `.used` audit marker with
`CREATE_NEW`, and logs the dataset, strategy, partition, and marker path. A consumed claim cannot be
reused. There is deliberately no command that creates or approves a protected claim, and this V1
does not ship a bypass flag.
