# Canonical corporate actions — Phase 3A

`CorporateActionCanonicalizer.canonicalize()` explicitly builds or updates only canonical records and evidence links. It does not run on startup or automatically during imports. Raw CorporateActionObservation is Hibernate-immutable. HistoricalDailyPrice is only read.

Grouping uses symbol, ex/record/book-closure/no-delivery dates, and purpose normalized for case and whitespace. SERIES and archive session are excluded. All source observations remain linked. Undated observations remain separate. Existing canonical IDs survive reruns.

Classification uses purpose text only. Exact complete `FV SPLT FRM RS n TO RS m` and `BONUS n : m` patterns populate separate positive ratio operands; reverse splits have an increased face value. No factors are calculated. Mixed event types remain UNKNOWN.

Identity requires exactly one security ID evidenced by that symbol within 31 calendar days around exDate (recordDate fallback), and no later than firstObservedSession. No identity merging occurs. This intentionally leaves sparse or competing evidence unresolved.

Status precedence: unknown/missing ex-date/unparsed mechanical action → AMBIGUOUS; unresolved security → UNRESOLVED_IDENTITY; recognized unsupported action → UNSUPPORTED; otherwise CONFIRMED.

Only confirmed, exactly parsed split/reverse-split/bonus events receive MECHANICAL_ADJUSTABLE. Confirmed dividends receive NON_PRICE_ADJUSTING_V1. Other events remain QUARANTINE. `effectEligibleAt(t)` requires evidence availability and exDate <= t; it does not apply an effect.

Diagnostics count distinct extra series and extra archive sessions per canonical group. These are independent overlap measures, not an additive partition of eliminated rows.
