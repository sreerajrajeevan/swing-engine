# Mechanical position entitlement accounting V1

Accounting version: `MECHANICAL_ENTITLEMENT_V1`.

At each session open, confirmed and resolved mechanical action factors from the guarded canonical factor view are applied to positions carried into that session. This is before open exits/stops, and before new entries. An entitlement changes quantity and per-share accounting bases by reciprocal exact factors; it does not itself change cash, entry cash basis, fees, realized P&L, initial cash risk, or holding-session count. The canonical combined factor is consumed once per action ID.

The portfolio ledger stores the action ID, exact factor and multiplier, before/after position values, and invariant cash-basis/risk fields. Reapplying the same action ID to a position is idempotent. Non-mechanical, ambiguous, unresolved, non-deterministic, or fractional-share outcomes stop the simulation; cash-in-lieu is not fabricated. Raw price bars remain unchanged. New-entry stop lookbacks continue to use the existing causal analytical series.

The version is an execution/accounting rule only; it does not alter strategy parameters. No strategy run was performed while introducing this version.
