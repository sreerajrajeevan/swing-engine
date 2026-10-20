# Phase 5A V4 audit and rerun status

V4 was materialized and frozen separately from V1, V2, and V3. Its database
fingerprint is `924ea305f626cb63b8ede8c8d82b3b3c5b0d8d7e63ee5e79b880068fb1c51f32`
and its tag is `DEVELOPMENT_ONLY`. The V3 fingerprint recorded as its parent is
`b225b7a77798e3204929131d794c3efa6e7ca791a7a92b55648912ef9c98c37f`.

The official JAYAGROGN action was persisted as confirmed action
`0a08b1ba-7c3f-505e-b65d-1467fc5fc503`: BONUS 1:1, ISIN `INE785A01026`,
ex-date 2017-08-01, first observed 2017-07-31, one resolved security identity,
and four links to the raw BC observations. Its analytical factor is 1/2 and its
share multiplier is 2. No November/December 2016 action was created; the
unsupported 2016 claims remain rejected in the evidence audit. Raw prices were
not changed.

The four verified official sessions were imported with their source hashes:

| Session | Source file | SHA-256 |
|---|---|---|
| 2019-10-27 | `cm27OCT2019bhav.csv.zip` | `b881a41ca300bb9c91d3e532e85cfa6e4f0b79b52840bfee5b921f19e6b38481` |
| 2020-02-01 | `cm01FEB2020bhav.csv.zip` | `ebed0938cc885e7f450c19d751fc70dcb8f905384fc96617bec889b9004ffd90` |
| 2020-11-14 | `cm14NOV2020bhav.csv.zip` | `652f8a54ba1481baa92032062aec5d3aa00a9db9e919001fec624d69771f1610` |
| 2022-05-11 | `cm11MAY2022bhav.csv.zip` | `836f70fed22fc84dc43c5e1a576ccc771ab4b420c4af1f06b541d70fe05cda30` |

Those sessions added 6,318 official price rows and four calendar sessions. V4
contains 5,444,225 eligibility rows across 2,905 observed sessions. V3 had
5,437,907 rows across 2,901 sessions.

## Scope check

The rebuilt V4 does **not** satisfy the instruction that only the five stated
corrections change the V3 development universe. Importing the two whole 2017 PR
ZIPs also supplied unrelated ETF/SME and corporate-action observations to the
existing causal pipeline. On shared security/session rows this changed:

| Measure | Changed rows |
|---|---:|
| V1 base eligibility | 129,335 |
| Instrument exclusion | 49,457 |
| Action quarantine | 543 |
| Development research eligibility | 81,725 |

Across datasets, development-eligible rows changed from 1,969,144 to 1,894,701
(-74,443); action-quarantined rows changed from 297,423 to 297,191 (-232).
The yearly median daily usable-universe counts changed as follows:

| Year | V3 median | V4 median | V3→V4 eligible-row sum |
|---|---:|---:|---:|
| 2016 | 1,124 | 1,124 | 269,135 → 269,135 |
| 2017 | 1,094 | 1,075 | 270,628 → 246,065 |
| 2018 | 1,113 | 861.5 | 271,869 → 230,942 |
| 2019 | 1,140 | 1,129 | 276,796 → 275,178 |
| 2020 | 1,144 | 1,135.5 | 286,536 → 286,771 |
| 2021 | 1,163 | 1,148 | 286,215 → 282,408 |
| 2022 | 1,258 | 1,237.5 | 306,643 → 302,902 |

This is material collateral classification/evidence impact from the added PR
archives, so V4 must not be treated as the requested isolated-correction
dataset or used to draw strategy conclusions. The immutable V4 database
manifest stores row/session counts and source/factor hashes; the companion
Phase 5A audit records the additional canonical-action counts and scope check.

JAYAGROGN is no longer marked `action_quarantined` on 2017-08-01, and the
official factor is available from the ex-date. However, its V4 row is still
`development_research_eligible=false` with
`BASE_CAUSAL_UNIVERSE_EXCLUDED`, inherited from the V1 base layer. This means
the existing rebuild path does not fully restore the intended clean eligibility
for the resolved event.

## Frozen strategy rerun

A separate one-time claim was created at
`docs/research-runs/cross-sectional-relative-strength-v1-v4-rerun-1/`. It
references the original frozen strategy implementation hash, protocol, costs,
calendar, and parameters. The original V3 interrupted artifact remains
unchanged; its six files still match the SHA-256 values in the prior evidence
audit.

The portfolio run started from the beginning of DEVELOPMENT and stopped on
2017-08-01. The frozen portfolio had an open JAYAGROGN position across the
confirmed 1:1 bonus, but has no share-entitlement accounting. The safety guard
stopped before the raw ex-date discontinuity could be treated as a trading
loss. The artifact is therefore `INSUFFICIENT EVIDENCE`; its partial trades and
statistics are not complete-run performance results. No exit was invented and
no second replay was run on this nonconforming V4 dataset.

The protected-range reader rejected a NEW_FORWARD date-range read. No
protected strategy outcomes or paper-trading data were read.

## Required correction before another run

Create a new immutable dataset version from the V3 materialized inputs while
applying only the JAYAGROGN factor/canonical event and four restored sessions.
Keep the additional PR observations as raw evidence, but prevent unrelated
2017 ETF/SME and action observations from changing the V3 universe snapshot.
Then ensure the confirmed factor clears the base quarantine for JAYAGROGN
without changing raw bars. Separately, add exact split/bonus share-entitlement
accounting to a versioned portfolio simulator before attempting a complete
portfolio replay across that event. Never overwrite V4 or reuse this stopped
claim as a fresh run.
