# Completed NSE session selection

Audited 2026-09-26. The previous refresh hardcoded the canonical session on/before
IST yesterday. This prevented same-day ingestion regardless of provider readiness.

`CompletedNseSessionSelector` now separates time eligibility from source finality:

- All decisions use an injected Clock converted to Asia/Kolkata.
- Non-session days select the latest canonical session on/before today.
- Normal sessions before 16:00 IST select the previous canonical session. The
  30-minute buffer after normal close is a conservative eligibility threshold, not
  proof that a provider candle is complete.
- At/after 16:00, today is selectable only when the source positively confirms a
  final daily candle for that symbol/session. False or failed confirmation falls
  back to the previous session. Downloaded OHLCV still undergoes batch validation.
- Special sessions have no close-time metadata in the current canonical artifact.
  Their same-day eligibility therefore remains disabled. On later dates they are
  selected as ordinary completed canonical sessions, including official weekends.
- Unknown calendar coverage fails closed. In-coverage non-session provider rows
  are rejected before persistence. No holidays, special closing times, or bars are
  synthesized.

## Current source limitation — intentionally conservative

The configured Angel ONE_DAY DTO exposes status, message, and candle data, but no
closed/final marker or publication watermark. OHLC validity, a successful request,
and wall-clock time alone cannot prove finality. `AngelOneClient.isDailySessionFinal`
therefore returns false without a speculative API request. **Current Angel behavior
still excludes today's bar, even after close.** The new source-confirmed path is
covered using test doubles, not claimed as a live Angel capability. Enabling it
requires documented source-backed finality evidence; no operator bypass was added.
Existing current analysis remains consistent with this conservative previous-day
boundary. No operational refresh was performed in this task.

## Files for Part A

- `src/main/java/com/sree/swingengine/market/calendar/CompletedNseSessionSelector.java`
- `src/main/java/com/sree/swingengine/market/DailyPriceService.java`
- `src/main/java/com/sree/swingengine/market/client/angel/AngelOneClient.java`
- `src/test/java/com/sree/swingengine/market/calendar/CompletedNseSessionSelectorTest.java`
- `src/test/java/com/sree/swingengine/market/DailyPriceServiceTest.java`
- This document.

Tests cover before close, publication buffer, after close with/without positive
source confirmation, source failure, holiday, weekend, official special Sunday,
next-day selection of that Sunday, UTC/IST date boundaries, unknown calendar
coverage, non-session bars, source-confirmed current-day persistence, and existing
append-only/invalid/duplicate batch protection. No tests call external APIs.
