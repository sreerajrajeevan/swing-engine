# CROSS_SECTIONAL_RELATIVE_STRENGTH_V1

This is an isolated DEVELOPMENT implementation, not a production strategy. The exact parameters, gates, execution conventions and calendar hash were predeclared in `cross-sectional-relative-strength-v1-protocol.json` before the first results. No previous experiment or reserved partition is reopened.

The V3 dataset fingerprint is `b225b7a77798e3204929131d794c3efa6e7ca791a7a92b55648912ef9c98c37f`. The read-only V3 database role and guarded views are the only strategy data interface. Signal sessions require clean V3 eligibility and precisely 253 consecutive canonical sessions, including t. Historical prices are causally adjusted using only official factors effective and observed by t. Missing sessions are never bridged. Execution reads guarded raw bars: entry eligibility is frozen at t, not filtered using the following session's close/liquidity. Protected dates and lookbacks are rejected before any query.

Research range: 2016-01-01 through 2022-12-30, with 2015 used solely for warmup. ₹1,000,000 starting cash. Weekly ISO-week final actual session, including special sessions. Population volatility of arithmetic daily close returns. Midrank percentiles; deterministic securityId ties; top-decile and top-quartile counts rounded up.

At each session: value existing holdings at open; execute previously scheduled exits; allocate competing next-open entries in descending frozen score; apply daily hard stops; make closing rank/time decisions. Next open at/below initial stop cancels entry. Stop gap exits open; otherwise low at/below stop exits stop. Entry session counts as holding session 1; the 20th completed holding session schedules next-open exit. Stops stay fixed. No target. No forced final-day liquidation. Cash includes fees; holdings share one portfolio. Reserved capital is zero until open allocation because order quantity/open price is unknown. Allocation enforces 0.5% stop risk, 12.5% stock notional, 10 positions, cash and no leverage. The stock cap is an allocation cap, not an additional daily rebalance rule.

Costs: existing frozen research convention of 5bp adverse entry slippage, 5bp adverse exit slippage and 10bp fee per side. Stress adds 10bp fee per side and resimulates the shared portfolio in the same research invocation. No parameter search.

An unresolved action/source/instrument quarantine or missing bar for an OPEN holding stops the whole simulation. It does not fabricate a settlement, use a raw split loss, discard the trade retrospectively or avoid the entry with future knowledge. Partial trade metrics are diagnostic only; portfolio CAGR/drawdown are withheld and classification is INSUFFICIENT EVIDENCE. A new holding's quality failure also invalidates the run instead of becoming an entry filter.

Calendar: `tools/research-calendar/manifest.json` and evidence directory contain official NSE CM annual circulars 2015–2021, 2019 election revisions, official special-session bhavcopies, and the existing canonical 2022 resource. The separate calendar does not change V1/V2/V3 or the application calendar. Seed missing sessions: 2019-10-27, 2020-02-01, 2020-11-14, 2022-05-11. No unexpected observed dates. No 2016/2021 revision was needed: the published exchange holiday dates agree with the seed. Annual calendar-year blocks 2016–2022 are frozen; empty blocks fail the positive-block gate.

Gates: 200 completed trades, 100 distinct completed securities, 18 completed-entry months, expectancy >=0.10R, PF >=1.20, at least75% positive annual blocks, positive stressed expectancy, positive expectancy after removing best5 R trades and top2 net-PnL stocks. Concentration numeric limits were unspecified; these removal checks were predeclared before results. A small/incomplete sample is INSUFFICIENT EVIDENCE, otherwise failed gates mean FAILED. Only all passing means PASSED; no retuning.

Run once from backend (Python dependency path already used by the seed pipeline):

```sh
PYTHONPATH=/tmp/nsedata-audit/python:tools python3 tools/CrossSectionalRelativeStrengthV1.py
```

The fixed `docs/research-runs/cross-sectional-relative-strength-v1/claim.json` is exclusively created before results. An existing claim blocks another run. Pure deterministic replay tests do not consume real research data. Result and manifest contain input/implementation/calendar/protocol/result hashes, git commit, costs and timestamp. Timestamp is excluded from the deterministic result fingerprint. Do not delete the claim to treat a consumed run as fresh.

V3 remains DEVELOPMENT_ONLY: retrospective third-party action masks and conservative candidate classification are not authoritative point-in-time company membership or final-validation provenance. Protected forward/holdout and the prospective paper journal remain separate.
